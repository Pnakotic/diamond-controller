package app.asx.adaptercheck;

import app.asx.adaptercheck.VehicleCheck.Mode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Process-scoped lifecycle host for active ETACS write/clear sessions (#24).
 * Decouples Bluetooth I/O and DTC-storage cleanup from Activity onStop/onResume so backgrounding
 * or screen rotation detaches the UI without aborting an in-flight write or racing cleanup.
 */
final class WriteSessionHost {
    interface Transport {
        void connect() throws IOException;
        InputStream input() throws IOException;
        OutputStream output() throws IOException;
        void settle(InputStream in) throws IOException, InterruptedException;
        void close();
    }

    interface Listener {
        void onStatus(String text);
        void onProgress(String summary);
        void onCompleted(Completion completion);
    }

    static final class Completion {
        final Mode mode;
        final String started;
        final String message;
        final String summaryText;
        final Etacs.Capture capture;
        final Etacs.WriteOutcome outcome;
        final boolean transportConnected;
        final boolean forceCancelled;
        final boolean preflightRefused;
        final String adapterAddress;

        Completion(Mode mode, String started, String message, String summaryText,
                   Etacs.Capture capture, Etacs.WriteOutcome outcome,
                   boolean transportConnected, boolean forceCancelled, boolean preflightRefused) {
            this(mode, started, message, summaryText, capture, outcome,
                    transportConnected, forceCancelled, preflightRefused, "");
        }

        Completion(Mode mode, String started, String message, String summaryText,
                   Etacs.Capture capture, Etacs.WriteOutcome outcome,
                   boolean transportConnected, boolean forceCancelled, boolean preflightRefused,
                   String adapterAddress) {
            this.mode = mode;
            this.started = started == null ? "" : started;
            this.message = message == null ? "" : message;
            this.summaryText = summaryText == null ? "" : summaryText;
            this.capture = capture;
            this.outcome = outcome;
            this.transportConnected = transportConnected;
            this.forceCancelled = forceCancelled;
            this.preflightRefused = preflightRefused;
            this.adapterAddress = adapterAddress == null ? "" : adapterAddress.trim();
        }
    }

    static final class Snapshot {
        final boolean running;
        final Mode mode;
        final String started;
        final String statusText;
        final String summaryText;
        final Completion pendingCompletion;

        Snapshot(boolean running, Mode mode, String started, String statusText,
                 String summaryText, Completion pendingCompletion) {
            this.running = running;
            this.mode = mode;
            this.started = started;
            this.statusText = statusText;
            this.summaryText = summaryText;
            this.pendingCompletion = pendingCompletion;
        }
    }

    private static final WriteSessionHost SHARED = new WriteSessionHost();

    static WriteSessionHost shared() { return SHARED; }

    private ActiveWrite active;
    private Completion pendingCompletion;
    private Listener listener;

    synchronized boolean isRunning() { return active != null; }

    synchronized Mode activeMode() { return active != null ? active.mode : null; }

    synchronized boolean start(Mode mode, String started, Transport transport,
                               VehicleCheck.WriteRequest writeReq,
                               Etacs.Sleeper sleeper, Etacs.BackupSink backupSink,
                               long timeoutMs, Listener initialListener) {
        return start(mode, started, transport, writeReq, null, sleeper, backupSink, timeoutMs, initialListener, "");
    }

    synchronized boolean start(Mode mode, String started, Transport transport,
                               VehicleCheck.WriteRequest writeReq,
                               VehicleCheck.ClearRequest clearReq,
                               Etacs.Sleeper sleeper, Etacs.BackupSink backupSink,
                               long timeoutMs, Listener initialListener) {
        return start(mode, started, transport, writeReq, clearReq, sleeper, backupSink, timeoutMs, initialListener, "");
    }

    synchronized boolean start(Mode mode, String started, Transport transport,
                               VehicleCheck.WriteRequest writeReq,
                               VehicleCheck.ClearRequest clearReq,
                               Etacs.Sleeper sleeper, Etacs.BackupSink backupSink,
                               long timeoutMs, Listener initialListener, String adapterAddress) {
        if (!VehicleCheck.isWriteMode(mode)) {
            throw new IllegalArgumentException("WriteSessionHost only hosts write modes: " + mode);
        }
        if (active != null) return false;
        pendingCompletion = null;
        listener = initialListener;
        ActiveWrite job = new ActiveWrite(mode, started, transport, writeReq, clearReq, sleeper, backupSink, timeoutMs, adapterAddress);
        active = job;
        Thread worker = new Thread(job, "etacs-write-session");
        worker.start();
        if (timeoutMs > 0) {
            Thread watchdog = new Thread(job::watchTimeout, "etacs-write-timeout");
            watchdog.setDaemon(true);
            watchdog.start();
        }
        return true;
    }

    /**
     * Detaches the Activity UI (e.g. from onStop) without cancelling the write or closing its transport (#24).
     */
    synchronized void detach(Listener l) {
        if (listener == l) listener = null;
    }

    /**
     * Reattaches the Activity UI (e.g. from onResume), returning either the live in-progress snapshot
     * or any buffered completion that finished while the Activity was backgrounded.
     */
    synchronized Snapshot attach(Listener l) {
        listener = l;
        if (active != null) {
            return new Snapshot(true, active.mode, active.started,
                    active.statusText, active.summaryText, null);
        }
        if (pendingCompletion != null) {
            Completion done = pendingCompletion;
            pendingCompletion = null;
            return new Snapshot(false, done.mode, done.started, done.message, done.summaryText, done);
        }
        return null;
    }

    /**
     * Re-buffers a completion if the Activity started finishing between finishJob() and UI delivery,
     * or delivers immediately if a newer live listener is already attached (#198).
     */
    void deferCompletion(Completion completion) {
        deferCompletion(null, completion);
    }

    void deferCompletion(Listener from, Completion completion) {
        if (completion == null) return;
        Listener handoff = null;
        synchronized (this) {
            if (active != null) return;
            if (listener != null && listener != from) {
                handoff = listener;
            } else if (pendingCompletion == null) {
                pendingCompletion = completion;
            }
        }
        if (handoff != null) handoff.onCompleted(completion);
    }

    /**
     * Explicitly force-cancels an active write (user confirmation or timeout) and closes the transport
     * to unwind blocked I/O while keeping active!=null until the worker finishes cleanup.
     */
    boolean forceCancel(String reason) {
        return forceCancel(null, reason);
    }

    boolean forceCancel(ActiveWrite expected, String reason) {
        final ActiveWrite job;
        final Listener currentListener;
        synchronized (this) {
            if (active == null || active.forceCancelled) return false;
            if (expected != null && active != expected) return false; // Never cancel a newer job (#224).
            job = active;
            job.cancelled = true;
            job.forceCancelled = true;
            job.cancelReason = reason;
            job.statusText = "Force-cancelling write…";
            currentListener = listener;
        }
        if (currentListener != null) currentListener.onStatus("Force-cancelling write…");
        Thread closer = new Thread(() -> {
            try { job.transport.close(); } catch (RuntimeException ignored) {}
        }, "etacs-write-close");
        closer.setDaemon(true);
        closer.start();
        return true;
    }

    private void publishStatus(ActiveWrite job, String text) {
        Listener target;
        synchronized (this) {
            if (active != job) return;
            job.statusText = text;
            target = listener;
        }
        if (target != null) target.onStatus(text);
    }

    private void publishProgress(ActiveWrite job, String summary) {
        Listener target;
        synchronized (this) {
            if (active != job) return;
            job.summaryText = summary;
            target = listener;
        }
        if (target != null) target.onProgress(summary);
    }

    private void finishJob(ActiveWrite job, Completion completion) {
        job.doneLatch.countDown();
        Listener target;
        synchronized (this) {
            if (active != job) return;
            active = null;
            target = listener;
            if (target == null) {
                pendingCompletion = completion;
            }
        }
        if (target != null) {
            try { target.onCompleted(completion); } catch (RuntimeException ignored) {}
        }
    }

    private final class ActiveWrite implements Runnable {
        final Mode mode;
        final String started;
        final Transport transport;
        final VehicleCheck.WriteRequest writeReq;
        final VehicleCheck.ClearRequest clearReq;
        final Etacs.Sleeper sleeper;
        final Etacs.BackupSink backupSink;
        final long timeoutMs;
        final String adapterAddress;
        final CountDownLatch doneLatch = new CountDownLatch(1);
        volatile boolean cancelled;
        volatile boolean forceCancelled;
        volatile String cancelReason = "";
        String statusText = "Connecting for ECU operation…";
        String summaryText = "";

        ActiveWrite(Mode mode, String started, Transport transport,
                    VehicleCheck.WriteRequest writeReq, VehicleCheck.ClearRequest clearReq,
                    Etacs.Sleeper sleeper, Etacs.BackupSink backupSink, long timeoutMs, String adapterAddress) {
            this.mode = mode;
            this.started = started == null ? "" : started;
            this.transport = transport;
            this.writeReq = writeReq;
            this.clearReq = clearReq;
            this.sleeper = sleeper;
            this.backupSink = backupSink;
            this.timeoutMs = timeoutMs;
            this.adapterAddress = adapterAddress == null ? "" : adapterAddress.trim();
        }

        void watchTimeout() {
            try {
                if (!doneLatch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                    forceCancel(this, Probe.Outcome.TIMEOUT.title + ". " + Probe.Outcome.TIMEOUT.advice);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        @Override public void run() {
            String result = "Unexpected error during ECU operation. Re-read ETACS to verify state.";
            Etacs.Capture cap = null;
            Etacs.WriteOutcome outcome = null;
            boolean linked = false;
            boolean preflightRefused = false;
            try {
                try {
                    transport.connect();
                    linked = true;
                    if (cancelled) {
                        result = cancelReason.isEmpty() ? "Write force-cancelled by user." : cancelReason;
                    } else {
                        publishStatus(this, "Waiting for Bluetooth startup messages…");
                        InputStream in = transport.input();
                        transport.settle(in);
                        if (cancelled) {
                            result = cancelReason.isEmpty() ? "Write force-cancelled by user." : cancelReason;
                        } else {
                            OutputStream out = transport.output();
                            publishStatus(this, writeReq != null
                                    ? "Verifying safety gates & writing ETACS…"
                                    : (clearReq != null ? "Clearing " + clearReq.moduleName + " trouble codes…"
                                    : "Connecting to ETACS…"));
                            Probe.Display display = text -> publishProgress(this, text);
                            VehicleCheck check = new VehicleCheck(in, out, display, () -> cancelled,
                                    writeReq, sleeper, backupSink);
                            if (clearReq != null) check.setClearRequest(clearReq);
                            result = check.run(mode);
                            cap = check.lastCapture();
                            outcome = check.lastWriteOutcome();
                            preflightRefused = check.wasPreflightRefused();
                            if (forceCancelled && outcome == null) {
                                result = cancelReason.isEmpty()
                                        ? "Write force-cancelled. Re-read ETACS to verify state."
                                        : cancelReason;
                                preflightRefused = false;
                            }
                        }
                    }
                } catch (IOException | SecurityException e) {
                    if (forceCancelled) {
                        result = cancelReason.isEmpty()
                                ? "Write force-cancelled. Re-read ETACS to verify state."
                                : cancelReason;
                    } else {
                        result = linked
                                ? "Incomplete reply during write. Check power and re-read ETACS."
                                : "Could not open a Classic serial connection. Check pairing and close other OBD apps.";
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    result = forceCancelled && !cancelReason.isEmpty()
                            ? cancelReason
                            : "Write interrupted. Re-read ETACS to verify state.";
                } catch (RuntimeException e) {
                    result = linked
                            ? "Unexpected error during write (" + e.getClass().getSimpleName()
                            + "). Write state is uncertain — re-read ETACS to verify state."
                            : "Unexpected error before connecting (" + e.getClass().getSimpleName() + ").";
                    preflightRefused = false;
                } finally {
                    try { transport.close(); } catch (RuntimeException ignored) {}
                }
            } finally {
                String finalSummary;
                synchronized (WriteSessionHost.this) {
                    finalSummary = summaryText;
                }
                finishJob(this, new Completion(mode, started, result, finalSummary, cap, outcome,
                        linked, forceCancelled, preflightRefused, adapterAddress));
            }
        }
    }
}
