package app.asx.adaptercheck;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Pure-JVM process-scoped host for continuous Trip Recording sessions.
 * Survives Activity onStop()/recreate() when the user locks the screen or switches to navigation,
 * fuses GPS fixes pushed by TripRecorderService, and auto-saves completed trips to the local vault.
 */
final class TripSessionHost {
    interface Listener {
        void onTripStatus(String text);
        void onTripProgress(TripRecorder.LiveState state, String summary);
        void onTripCompleted(Completion completion);
    }

    interface ServiceBridge {
        void onNotificationUpdate(String line);
        void onTripEnded();
    }

    static final class Completion {
        final String message;
        final TripRecorder.TripSummary summary;
        final File savedFile;

        Completion(String message, TripRecorder.TripSummary summary, File savedFile) {
            this.message = message == null ? "" : message;
            this.summary = summary;
            this.savedFile = savedFile;
        }
    }

    private static final TripSessionHost SHARED = new TripSessionHost();

    static TripSessionHost shared() { return SHARED; }

    private final Object lock = new Object();
    private boolean running;
    private volatile boolean stopRequested;
    private volatile TripRecorder.GpsFix latestGps;
    private volatile WriteSessionHost.Transport activeTransport;
    private volatile String currentStatus = "";
    private volatile String currentSummary = "";
    private volatile TripRecorder.LiveState currentLiveState;
    private Listener listener;
    private ServiceBridge serviceBridge;
    private Completion deferredCompletion;

    synchronized boolean isRunning() {
        return running;
    }

    TripRecorder.LiveState latestLiveState() {
        return currentLiveState;
    }

    String latestStatus() {
        return currentStatus;
    }

    String latestSummaryText() {
        return currentSummary;
    }

    void updateGpsFix(TripRecorder.GpsFix fix) {
        if (fix != null && fix.validCoords()) {
            latestGps = fix;
        }
    }

    TripRecorder.GpsFix currentGpsFix() {
        TripRecorder.GpsFix f = latestGps;
        if (f == null) return null;
        // Ignore stale GPS fixes older than 15 seconds.
        if (System.currentTimeMillis() - f.timestampMs > 15_000L) return null;
        return f;
    }

    void attachService(ServiceBridge bridge) {
        synchronized (lock) {
            this.serviceBridge = bridge;
            if (!running && bridge != null) {
                bridge.onTripEnded();
            }
        }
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
        synchronized (lock) {
            if (deferredCompletion == null) deferredCompletion = c;
        }
    }

    void requestStop() {
        stopRequested = true;
        WriteSessionHost.Transport tr = activeTransport;
        if (tr != null) {
            new Thread(tr::close, "trip-stop-close").start();
        }
    }

    boolean start(WriteSessionHost.Transport transport, File tripsDir,
                  String profileKey, String maskedVin, Listener initialListener) {
        synchronized (lock) {
            if (running) return false;
            running = true;
            stopRequested = false;
            deferredCompletion = null;
            currentLiveState = null;
            currentStatus = "Connecting adapter for continuous trip recording…";
            currentSummary = "";
            if (initialListener != null) this.listener = initialListener;
            this.activeTransport = transport;
        }

        Thread worker = new Thread(() -> runTrip(transport, tripsDir, profileKey, maskedVin), "diamond-trip-recorder");
        worker.start();
        return true;
    }

    private void runTrip(WriteSessionHost.Transport transport, File tripsDir,
                         String profileKey, String maskedVin) {
        String message;
        TripRecorder.TripSummary summary = null;
        File savedFile = null;
        boolean linked = false;
        try {
            emitStatus("Connecting Bluetooth adapter for trip recording…");
            transport.connect();
            linked = true;
            if (stopRequested) {
                message = "Trip cancelled before start.";
            } else {
                emitStatus("Waiting for adapter startup…");
                InputStream in = transport.input();
                transport.settle(in);
                OutputStream out = transport.output();
                VehicleCheck check = new VehicleCheck(in, out, text -> {
                    currentSummary = text;
                }, () -> stopRequested);
                check.setTripProfile(profileKey, maskedVin);
                check.setGpsProvider(this::currentGpsFix);
                check.setTripListener(state -> {
                    currentLiveState = state;
                    String line = state.notificationLine();
                    currentStatus = "Trip recording · " + line;
                    emitProgress(state, currentSummary, line);
                });
                emitStatus("Discovering all supported Mode 01 PIDs…");
                message = check.run(VehicleCheck.Mode.TRIP_RECORD);
                summary = check.lastTripSummary();
            }
        } catch (IOException | SecurityException e) {
            message = linked ? "Trip ended: Bluetooth connection lost."
                    : "Could not open Bluetooth connection for trip recording.";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            message = "Trip recording interrupted.";
        } finally {
            try { transport.close(); } catch (RuntimeException ignored) {}
        }

        if (summary != null && summary.totalSamples > 0) {
            savedFile = TripRecorder.saveToDirectory(tripsDir, summary);
            if (savedFile != null) {
                summary = summary.withSavedFileName(savedFile.getName());
            }
        }

        Completion completion = new Completion(message, summary, savedFile);
        Listener l;
        ServiceBridge sb;
        synchronized (lock) {
            running = false;
            activeTransport = null;
            currentStatus = message;
            l = listener;
            sb = serviceBridge;
            if (l == null) {
                deferredCompletion = completion;
            }
        }
        if (sb != null) sb.onTripEnded();
        if (l != null) l.onTripCompleted(completion);
    }

    private void emitStatus(String text) {
        currentStatus = text;
        Listener l;
        ServiceBridge sb;
        synchronized (lock) {
            l = listener;
            sb = serviceBridge;
        }
        if (l != null) l.onTripStatus(text);
        if (sb != null) sb.onNotificationUpdate(text);
    }

    private void emitProgress(TripRecorder.LiveState state, String summary, String notifLine) {
        Listener l;
        ServiceBridge sb;
        synchronized (lock) {
            l = listener;
            sb = serviceBridge;
        }
        if (l != null) l.onTripProgress(state, summary);
        if (sb != null) sb.onNotificationUpdate(notifLine);
    }
}
