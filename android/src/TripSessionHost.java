package app.asx.adaptercheck;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Pure-JVM process-scoped host for continuous Trip Recording sessions.
 * Survives Activity onStop()/recreate() when the user locks the screen or switches to navigation,
 * fuses unique fresh GPS fixes pushed by TripRecorderService, bounds every serial exchange with
 * a monotonic deadline watchdog (#98), guards all session state under one lock (#111), and only
 * reports "Trip saved" after atomic Trip Vault persistence succeeds (#97).
 */
final class TripSessionHost {
    static final long DEFAULT_EXCHANGE_TIMEOUT_MS = 8_000L;

    enum ForegroundState {
        STARTING,
        ACTIVE_WITH_GPS,
        ACTIVE_OBD_ONLY,
        UNAVAILABLE,
        SAVING
    }

    static String foregroundBannerText(ForegroundState state) {
        if (state == null) state = ForegroundState.STARTING;
        switch (state) {
            case ACTIVE_WITH_GPS:
                return "Background recording active (OBD + GPS) — safe to lock screen or open navigation. Auto-stops 10 s after ignition OFF.";
            case ACTIVE_OBD_ONLY:
                return "Background recording active (OBD-only; GPS unavailable) — safe to lock screen. Auto-stops 10 s after ignition OFF.";
            case SAVING:
                return "Stopping & saving trip to Trip Vault — keep app alive until save completes…";
            case UNAVAILABLE:
                return "Background service unavailable — keep Diamond Controller open on screen (locking screen may stop recording). Auto-stops 10 s after ignition OFF.";
            case STARTING:
            default:
                return "Starting background recording service… Auto-stops 10 s after ignition OFF.";
        }
    }

    /**
     * Computes Android 12+ compliant runtime permissions for starting Trip Recorder (#109, #138).
     * Both initial requests and approximate-to-precise upgrades MUST include COARSE alongside FINE.
     */
    static java.util.List<String> buildTripPermissionRequest(boolean hasFine, boolean hasCoarse,
                                                             boolean upgradeToPrecise, boolean needNotifications) {
        java.util.List<String> needed = new java.util.ArrayList<>();
        if (!hasFine && (!hasCoarse || upgradeToPrecise)) {
            needed.add("android.permission.ACCESS_FINE_LOCATION");
            needed.add("android.permission.ACCESS_COARSE_LOCATION");
        }
        if (needNotifications) {
            needed.add("android.permission.POST_NOTIFICATIONS");
        }
        return needed;
    }

    interface Listener {
        void onTripStatus(String text);
        void onTripProgress(TripRecorder.LiveState state, String summary);
        void onTripCompleted(Completion completion);
        default void onForegroundStateChanged(ForegroundState state) {}
    }

    interface ServiceBridge {
        void onNotificationUpdate(String line);
        void onTripEnded();
    }

    static final class Completion {
        final String message;
        final TripRecorder.TripSummary summary;
        final File savedFile;
        final boolean persisted;
        final boolean saveFailed;

        Completion(String message, TripRecorder.TripSummary summary, File savedFile,
                   boolean persisted, boolean saveFailed) {
            this.message = message == null ? "" : message;
            this.summary = summary;
            this.savedFile = savedFile;
            this.persisted = persisted;
            this.saveFailed = saveFailed;
        }
    }

    private static final TripSessionHost SHARED = new TripSessionHost();

    static TripSessionHost shared() { return SHARED; }

    private final Object lock = new Object();
    private boolean running;
    private long sessionSeq;
    private long activeSessionSeq;
    private long tripStartWallMs;
    private boolean stopRequested;
    private boolean timedOut;
    private long exchangeTimeoutMs = DEFAULT_EXCHANGE_TIMEOUT_MS;
    private boolean exchangeActive;
    private long exchangeDeadlineNs;
    private TripRecorder.GpsFix latestGps;
    private WriteSessionHost.Transport activeTransport;
    private Runnable activeCloseTransport;
    private String currentStatus = "";
    private String currentSummary = "";
    private TripRecorder.LiveState currentLiveState;
    private ForegroundState foregroundState = ForegroundState.STARTING;
    private Listener listener;
    private ServiceBridge serviceBridge;
    private Completion deferredCompletion;
    private volatile VehicleCheck.MonotonicClock monotonicClock = () -> System.nanoTime() / 1_000_000L;

    void setMonotonicClock(VehicleCheck.MonotonicClock clock) {
        this.monotonicClock = clock != null ? clock : (() -> System.nanoTime() / 1_000_000L);
    }

    void setExchangeTimeoutMs(long timeoutMs) {
        synchronized (lock) {
            this.exchangeTimeoutMs = Math.max(50L, timeoutMs);
        }
    }

    boolean isRunning() {
        synchronized (lock) {
            return running;
        }
    }

    long tripStartWallMs() {
        synchronized (lock) {
            return running ? tripStartWallMs : 0L;
        }
    }

    ForegroundState foregroundState() {
        synchronized (lock) {
            return foregroundState;
        }
    }

    void setForegroundState(ForegroundState state) {
        Listener l;
        ForegroundState next = state == null ? ForegroundState.UNAVAILABLE : state;
        synchronized (lock) {
            if (!running) return;
            // Never revert out of SAVING back to ACTIVE/STARTING while stopping & persisting (#208).
            if (foregroundState == ForegroundState.SAVING && next != ForegroundState.SAVING) return;
            if (foregroundState == next) return;
            foregroundState = next;
            l = listener;
        }
        if (l != null) l.onForegroundStateChanged(next);
    }

    TripRecorder.LiveState latestLiveState() {
        synchronized (lock) {
            return currentLiveState;
        }
    }

    String latestStatus() {
        synchronized (lock) {
            return currentStatus;
        }
    }

    String latestSummaryText() {
        synchronized (lock) {
            return currentSummary;
        }
    }

    /**
     * Accepts only valid, in-order, trip-scoped GPS fixes with provider & accuracy arbitration (#104, #196, #207):
     * ignores pre-trip cached fixes, ignores NETWORK_PROVIDER while a recent (< 10 s) GPS fix is active,
     * and rejects materially coarser fixes while an accurate fix is active.
     */
    void updateGpsFix(TripRecorder.GpsFix fix) {
        if (fix == null || !fix.validCoords() || fix.timestampMs <= 0L) return;
        synchronized (lock) {
            if (!running) return;
            if (tripStartWallMs > 0L && fix.timestampMs < tripStartWallMs - 1_000L) return;
            if (latestGps != null) {
                if (fix.timestampMs < latestGps.timestampMs) return;
                long gapMs = fix.timestampMs - latestGps.timestampMs;
                if (gapMs < 10_000L) {
                    if (TripRecorder.isGpsProvider(latestGps.provider) && TripRecorder.isNetworkProvider(fix.provider)) {
                        return;
                    }
                    if (latestGps.hasAccuracy && fix.hasAccuracy
                            && latestGps.accuracyM <= 50f
                            && fix.accuracyM > Math.max(80f, latestGps.accuracyM * 3f)) {
                        return;
                    }
                }
            }
            latestGps = fix;
        }
    }

    TripRecorder.GpsFix currentGpsFix() {
        TripRecorder.GpsFix f;
        synchronized (lock) {
            if (!running) return null;
            f = latestGps;
        }
        if (f == null || f.timestampMs <= 0L) return null;
        long ageMs = System.currentTimeMillis() - f.timestampMs;
        if (ageMs < -5_000L || ageMs > TripRecorder.GPS_STALE_MS) return null;
        return f;
    }

    void attachService(ServiceBridge bridge) {
        boolean shouldEnd = false;
        synchronized (lock) {
            this.serviceBridge = bridge;
            if (!running && bridge != null) {
                shouldEnd = true;
            }
        }
        if (shouldEnd) bridge.onTripEnded();
    }

    void detachService(ServiceBridge bridge) {
        synchronized (lock) {
            if (this.serviceBridge == bridge) this.serviceBridge = null;
        }
    }

    Completion attach(Listener l) {
        synchronized (lock) {
            this.listener = l;
            Completion pending = deferredCompletion;
            deferredCompletion = null;
            return pending;
        }
    }

    void detach(Listener l) {
        synchronized (lock) {
            if (this.listener == l) this.listener = null;
        }
    }

    void deferCompletion(Completion c) {
        deferCompletion(null, c);
    }

    /**
     * Re-buffers a completion rejected by a destroyed/stopped Activity, or hands it immediately to a
     * newer attached listener so recreation races never strand completion (#198, #208).
     */
    void deferCompletion(Listener from, Completion c) {
        if (c == null) return;
        Listener handoff = null;
        synchronized (lock) {
            if (running) return; // Never let a stale prior trip overwrite state while a new trip runs (#208).
            if (listener != null && listener != from) {
                handoff = listener;
            } else if (deferredCompletion == null) {
                deferredCompletion = c;
            }
        }
        if (handoff != null) handoff.onTripCompleted(c);
    }

    void requestStop() {
        final Runnable closer;
        final Listener l;
        final ServiceBridge sb;
        synchronized (lock) {
            if (!running) return;
            stopRequested = true;
            foregroundState = ForegroundState.SAVING;
            currentStatus = "Stopping & saving trip to Trip Vault…";
            closer = activeCloseTransport;
            l = listener;
            sb = serviceBridge;
            lock.notifyAll();
        }
        if (l != null) {
            l.onForegroundStateChanged(ForegroundState.SAVING);
            l.onTripStatus("Stopping & saving trip to Trip Vault…");
        }
        if (sb != null) {
            sb.onNotificationUpdate("Stopping & saving trip to Trip Vault…");
        }
        if (closer != null) {
            Thread t = new Thread(closer, "trip-stop-close");
            t.setDaemon(true);
            t.start();
        }
    }

    boolean start(WriteSessionHost.Transport transport, File tripsDir,
                  String profileKey, String maskedVin, Listener initialListener) {
        final long mySeq;
        final long timeoutMs;
        final AtomicBoolean closed = new AtomicBoolean(false);
        final Runnable closeThisTransport = () -> {
            if (closed.compareAndSet(false, true)) {
                try { transport.close(); } catch (RuntimeException ignored) {}
            }
        };
        synchronized (lock) {
            if (running) return false;
            mySeq = ++sessionSeq;
            activeSessionSeq = mySeq;
            tripStartWallMs = System.currentTimeMillis();
            running = true;
            stopRequested = false;
            timedOut = false;
            exchangeActive = false;
            exchangeDeadlineNs = 0L;
            latestGps = null; // Always reset GPS fix at trip boundary (#104).
            deferredCompletion = null;
            currentLiveState = null;
            foregroundState = ForegroundState.STARTING;
            currentStatus = "Connecting adapter for continuous trip recording…";
            currentSummary = "";
            if (initialListener != null) this.listener = initialListener;
            this.activeTransport = transport;
            this.activeCloseTransport = closeThisTransport;
            timeoutMs = this.exchangeTimeoutMs;
        }

        Thread watchdog = new Thread(() -> runWatchdog(mySeq, timeoutMs, closeThisTransport),
                "diamond-trip-watchdog-" + mySeq);
        watchdog.setDaemon(true);
        watchdog.start();

        Thread worker = new Thread(() -> runTrip(mySeq, transport, closeThisTransport, tripsDir, profileKey, maskedVin),
                "diamond-trip-recorder-" + mySeq);
        worker.start();
        return true;
    }

    private void armDeadline(long mySeq, long timeoutMs) {
        synchronized (lock) {
            if (!running || activeSessionSeq != mySeq) return;
            exchangeActive = true;
            exchangeDeadlineNs = System.nanoTime() + timeoutMs * 1_000_000L;
            lock.notifyAll();
        }
    }

    private void clearDeadline(long mySeq) {
        synchronized (lock) {
            if (activeSessionSeq != mySeq) return;
            exchangeActive = false;
            exchangeDeadlineNs = 0L;
        }
    }

    private void runWatchdog(long mySeq, long timeoutMs, Runnable closeThisTransport) {
        long pollMs = Math.max(15L, Math.min(100L, timeoutMs / 4L));
        while (true) {
            boolean shouldTimeout = false;
            synchronized (lock) {
                if (!running || activeSessionSeq != mySeq) return;
                if (stopRequested || timedOut) return;
                if (exchangeActive && System.nanoTime() >= exchangeDeadlineNs) {
                    timedOut = true;
                    exchangeActive = false;
                    shouldTimeout = true;
                } else {
                    try {
                        lock.wait(pollMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
            if (shouldTimeout) {
                // Close ONLY this session's transport so blocked Probe.readReply unblocks immediately (#98).
                closeThisTransport.run();
                return;
            }
        }
    }

    private boolean isStopRequested(long mySeq) {
        synchronized (lock) {
            return activeSessionSeq != mySeq || stopRequested;
        }
    }

    private boolean isTimedOut(long mySeq) {
        synchronized (lock) {
            return activeSessionSeq == mySeq && timedOut;
        }
    }

    private void runTrip(long mySeq, WriteSessionHost.Transport transport, Runnable closeThisTransport,
                         File tripsDir, String profileKey, String maskedVin) {
        String message = "Trip recording ended unexpectedly.";
        TripRecorder.TripSummary summary = null;
        File savedFile = null;
        boolean persisted = false;
        boolean saveFailed = false;
        boolean linked = false;
        final long timeoutMs;
        synchronized (lock) { timeoutMs = this.exchangeTimeoutMs; }

        try {
            try {
                emitStatus(mySeq, "Connecting Bluetooth adapter for trip recording…");
                armDeadline(mySeq, timeoutMs);
                try {
                    transport.connect();
                } finally {
                    clearDeadline(mySeq);
                }
                linked = true;
                if (isStopRequested(mySeq)) {
                    message = "Trip cancelled before start.";
                } else if (isTimedOut(mySeq)) {
                    message = "Trip stopped: communication timeout while connecting.";
                } else {
                    emitStatus(mySeq, "Waiting for adapter startup…");
                    InputStream in = transport.input();
                    armDeadline(mySeq, timeoutMs);
                    try {
                        transport.settle(in);
                    } finally {
                        clearDeadline(mySeq);
                    }
                    OutputStream out = transport.output();
                    VehicleCheck check = new VehicleCheck(in, out, text -> {
                        synchronized (lock) {
                            if (activeSessionSeq == mySeq) currentSummary = text;
                        }
                    }, () -> isStopRequested(mySeq));
                    check.setTimedOutCheck(() -> isTimedOut(mySeq));
                    check.setExchangeObserver(new VehicleCheck.ExchangeObserver() {
                        @Override public void onExchangeStart(String command) {
                            armDeadline(mySeq, timeoutMs);
                        }
                        @Override public void onExchangeEnd(String command) {
                            clearDeadline(mySeq);
                        }
                    });
                    check.setTripProfile(profileKey, maskedVin);
                    check.setMonotonicClock(monotonicClock);
                    check.setGpsProvider(this::currentGpsFix);
                    check.setTripListener(state -> {
                        String line = state.notificationLine();
                        String sumSnap;
                        synchronized (lock) {
                            if (activeSessionSeq != mySeq) return;
                            currentLiveState = state;
                            currentStatus = "Trip recording · " + line;
                            sumSnap = currentSummary;
                        }
                        emitProgress(mySeq, state, sumSnap, line);
                    });
                    emitStatus(mySeq, "Discovering all supported Mode 01 PIDs…");
                    message = check.run(VehicleCheck.Mode.TRIP_RECORD);
                    summary = check.lastTripSummary();
                }
            } catch (SecurityException e) {
                message = "Trip stopped: Bluetooth permission denied or revoked.";
            } catch (IOException e) {
                if (isTimedOut(mySeq)) {
                    message = "Trip stopped: communication timeout (adapter prompt missing).";
                } else if (isStopRequested(mySeq)) {
                    message = "Trip stopped by user.";
                } else {
                    message = linked ? "Trip ended: Bluetooth connection lost."
                            : "Could not open Bluetooth connection for trip recording.";
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                message = "Trip recording interrupted.";
            } catch (RuntimeException e) {
                message = "Trip stopped: unexpected error (" + e.getClass().getSimpleName() + ").";
            } finally {
                clearDeadline(mySeq);
                closeThisTransport.run();
            }

            // Persist ONLY after worker finished and announce "Trip saved" ONLY if write succeeded (#97).
            // Foreground service stays alive (running == true) until save finishes (#127).
            try {
                if (summary != null && summary.totalSamples > 0) {
                    setForegroundState(ForegroundState.SAVING);
                    emitStatus(mySeq, "Saving trip to Trip Vault…");
                    savedFile = TripRecorder.saveToDirectory(tripsDir, summary);
                    if (savedFile != null) {
                        persisted = true;
                        summary = summary.withSavedFileName(savedFile.getName());
                        message = "Trip saved: " + summary.headline() + " (" + summary.stopReason + ")";
                    } else {
                        saveFailed = true;
                        RetainedDiagnostics.shared().setUnsavedTripRecovery(summary);
                        message = "Trip UNSAVED (vault write failed): " + summary.headline()
                                + " (" + summary.stopReason + "). Use Export or Retry save now.";
                    }
                } else {
                    if (isTimedOut(mySeq)) {
                        message = "Trip stopped: communication timeout (adapter prompt missing). No samples recorded.";
                    } else if (summary != null) {
                        message = "Trip finished with 0 samples (" + summary.stopReason + "). Nothing saved.";
                    }
                }
            } catch (RuntimeException e) {
                if (summary != null && summary.totalSamples > 0) {
                    saveFailed = true;
                    RetainedDiagnostics.shared().setUnsavedTripRecovery(summary);
                    message = "Trip UNSAVED (unexpected save error: " + e.getClass().getSimpleName()
                            + "). Use Export or Retry save now.";
                } else {
                    message = "Trip ended with unexpected error (" + e.getClass().getSimpleName() + ").";
                }
            }
        } finally {
            Completion completion = new Completion(message, summary, savedFile, persisted, saveFailed);
            Listener l;
            ServiceBridge sb;
            synchronized (lock) {
                running = false;
                tripStartWallMs = 0L;
                exchangeActive = false;
                activeTransport = null;
                activeCloseTransport = null;
                latestGps = null; // Reset fix at trip boundary (#104).
                currentStatus = message;
                l = listener;
                sb = serviceBridge;
                if (l == null) {
                    deferredCompletion = completion;
                }
                lock.notifyAll();
            }
            if (sb != null) {
                try { sb.onTripEnded(); } catch (RuntimeException ignored) {}
            }
            if (l != null) {
                try { l.onTripCompleted(completion); } catch (RuntimeException ignored) {}
            }
        }
    }

    private void emitStatus(long mySeq, String text) {
        Listener l;
        ServiceBridge sb;
        synchronized (lock) {
            if (activeSessionSeq != mySeq || !running) return;
            currentStatus = text;
            l = listener;
            sb = serviceBridge;
        }
        if (l != null) l.onTripStatus(text);
        if (sb != null) sb.onNotificationUpdate(text);
    }

    private void emitProgress(long mySeq, TripRecorder.LiveState state, String summary, String notifLine) {
        Listener l;
        ServiceBridge sb;
        synchronized (lock) {
            if (activeSessionSeq != mySeq || !running) return;
            l = listener;
            sb = serviceBridge;
        }
        if (l != null) l.onTripProgress(state, summary);
        if (sb != null) sb.onNotificationUpdate(notifLine);
    }
}
