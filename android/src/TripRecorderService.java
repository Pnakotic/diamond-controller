package app.asx.adaptercheck;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * Lightweight Android Foreground Service that keeps Bluetooth + GPS trip recording alive
 * while the phone screen is off or the driver switches to navigation (Android API 23–35).
 *
 * Hardening (#104, #110, #115, #122):
 *  - Preserves Location.getTime() acquisition timestamps without overwriting them on receipt.
 *  - Checks both runtime permission AND system location-service availability before requesting
 *    FOREGROUND_SERVICE_TYPE_LOCATION, falling back to CONNECTED_DEVICE only (never 2-arg
 *    startForeground on API 29+) when location cannot be started.
 *  - Marshals all ServiceBridge callbacks onto the main thread Handler and stops via stopService().
 *  - Zero deprecation warnings under Android SDK 35 javac -Xlint:deprecation.
 */
public final class TripRecorderService extends Service {
    static final String ACTION_START = "app.asx.adaptercheck.TRIP_START";
    static final String ACTION_STOP = "app.asx.adaptercheck.TRIP_STOP";
    private static final String CHANNEL_ID = "diamond_trip_recorder";
    private static final int NOTIF_ID = 1401;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private LocationManager locationManager;
    private boolean locationRegistered;
    private boolean foregroundStarted;
    private boolean destroyed;
    private long lastNotifMs;

    private final LocationListener locationListener = new LocationListener() {
        @Override public void onLocationChanged(Location loc) {
            if (loc == null || destroyed) return;
            long acquiredMs = loc.getTime();
            if (acquiredMs <= 0L) return;
            TripRecorder.GpsFix fix = new TripRecorder.GpsFix(
                    acquiredMs,
                    loc.getLatitude(),
                    loc.getLongitude(),
                    loc.getAltitude(),
                    loc.hasAltitude(),
                    loc.hasSpeed() ? (loc.getSpeed() * 3.6) : 0.0,
                    loc.hasSpeed(),
                    loc.hasBearing() ? loc.getBearing() : 0f,
                    loc.hasBearing(),
                    loc.hasAccuracy() ? loc.getAccuracy() : 0f,
                    loc.hasAccuracy(),
                    loc.getProvider());
            TripSessionHost.shared().updateGpsFix(fix);
        }

        @SuppressWarnings("deprecation")
        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
        @Override public void onProviderEnabled(String provider) {}
        @Override public void onProviderDisabled(String provider) {}
    };

    private final TripSessionHost.ServiceBridge bridge = new TripSessionHost.ServiceBridge() {
        @Override public void onNotificationUpdate(String line) {
            mainHandler.post(() -> handleNotificationUpdateMain(line));
        }

        @Override public void onTripEnded() {
            mainHandler.post(() -> handleTripEndedMain());
        }
    };

    static void startRecordingService(Context ctx) {
        Intent i = new Intent(ctx, TripRecorderService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    /** Stops the service cleanly via stopService() instead of launching a new startService(ACTION_STOP) (#115). */
    static void stopRecordingService(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx, TripRecorderService.class));
        } catch (RuntimeException ignored) {}
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            TripSessionHost.shared().requestStop();
            stopLocationUpdatesMain();
            if (TripSessionHost.shared().isRunning()) {
                // Keep foreground service alive until TripSessionHost finishes saving to Trip Vault (#127).
                ensureChannel();
                Notification savingNotif = buildNotification("Stopping & saving trip to Trip Vault…");
                if (!foregroundStarted) {
                    startForegroundConnectedOnly(savingNotif);
                } else {
                    notifyNowMain(savingNotif);
                }
                TripSessionHost.shared().attachService(bridge);
                return START_NOT_STICKY;
            }
            if (foregroundStarted) {
                stopForegroundCompat();
                foregroundStarted = false;
            }
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!TripSessionHost.shared().isRunning()) {
            // Trip already ended before service command was delivered; promote minimally if needed, then stop cleanly.
            ensureChannel();
            startForegroundConnectedOnly(buildNotification("Finishing trip recording…"));
            stopForegroundCompat();
            foregroundStarted = false;
            stopSelf();
            return START_NOT_STICKY;
        }

        ensureChannel();
        boolean canUseLocation = canRegisterLocation();
        Notification notif = buildNotification(canUseLocation
                ? "Starting continuous OBD-II + GPS trip recording…"
                : "Starting OBD-only trip recording (GPS disabled or unavailable)…");
        boolean locationFgsActive = startForegroundWithFallback(notif, canUseLocation);
        if (!foregroundStarted) {
            // Foreground promotion failed completely; warn UI honestly while in-app host continues OBD recording (#127).
            TripSessionHost.shared().setForegroundState(TripSessionHost.ForegroundState.UNAVAILABLE);
            stopSelf();
            return START_NOT_STICKY;
        }
        TripSessionHost.shared().setForegroundState(locationFgsActive
                ? TripSessionHost.ForegroundState.ACTIVE_WITH_GPS
                : TripSessionHost.ForegroundState.ACTIVE_OBD_ONLY);
        if (locationFgsActive) {
            startLocationUpdatesMain();
        }
        TripSessionHost.shared().attachService(bridge);
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        destroyed = true;
        mainHandler.removeCallbacksAndMessages(null);
        if (TripSessionHost.shared().isRunning()) {
            TripSessionHost.shared().setForegroundState(TripSessionHost.ForegroundState.UNAVAILABLE);
        }
        TripSessionHost.shared().detachService(bridge);
        stopLocationUpdatesMain();
        if (foregroundStarted) {
            stopForegroundCompat();
            foregroundStarted = false;
        }
        super.onDestroy();
    }

    private void notifyNowMain(Notification notif) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            try { nm.notify(NOTIF_ID, notif); }
            catch (RuntimeException ignored) {}
        }
    }

    private void handleNotificationUpdateMain(String line) {
        if (destroyed || !foregroundStarted) return;
        boolean urgent = line != null && (line.startsWith("Saving") || line.startsWith("Stopping"));
        long now = android.os.SystemClock.elapsedRealtime();
        if (!urgent && lastNotifMs > 0L && (now - lastNotifMs) < 1500L) return;
        lastNotifMs = now;
        notifyNowMain(buildNotification(line));
    }

    private void handleTripEndedMain() {
        if (destroyed) return;
        stopLocationUpdatesMain();
        if (foregroundStarted) {
            stopForegroundCompat();
            foregroundStarted = false;
        }
        stopSelf();
    }

    private boolean canRegisterLocation() {
        boolean hasFine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean hasCoarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (!hasFine && !hasCoarse) return false;
        LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return false;
        return isLocationEnabledCompat(lm);
    }

    private static boolean isLocationEnabledCompat(LocationManager lm) {
        if (Build.VERSION.SDK_INT >= 28) {
            try { return lm.isLocationEnabled(); }
            catch (RuntimeException ignored) {}
        }
        try {
            return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Promotes to foreground safely on API 23–35 (#110):
     *  - On API 29+, requests CONNECTED_DEVICE | LOCATION only when permission AND system location
     *    are both available. If that fails, falls back explicitly to CONNECTED_DEVICE only (never
     *    to 2-arg startForeground which re-requests every manifest type on Android 14+).
     *  - Returns true iff location FGS promotion succeeded.
     */
    private boolean startForegroundWithFallback(Notification notif, boolean wantLocation) {
        if (Build.VERSION.SDK_INT >= 29) {
            if (wantLocation) {
                try {
                    startForeground(NOTIF_ID, notif,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
                    foregroundStarted = true;
                    return true;
                } catch (RuntimeException ignored) {
                    // Fall through to connected-device-only mode (OBD only) without repeating location type (#110).
                }
            }
            return startForegroundConnectedOnly(
                    buildNotification("Recording OBD-only trip (location service unavailable)…")) && false;
        }
        try {
            startForeground(NOTIF_ID, notif);
            foregroundStarted = true;
            return wantLocation;
        } catch (RuntimeException ignored) {
            foregroundStarted = false;
            return false;
        }
    }

    private boolean startForegroundConnectedOnly(Notification notif) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, notif);
            }
            foregroundStarted = true;
            return true;
        } catch (RuntimeException ignored) {
            foregroundStarted = false;
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (RuntimeException ignored) {}
    }

    private void startLocationUpdatesMain() {
        if (locationRegistered || destroyed) return;
        boolean hasFine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean hasCoarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (!hasFine && !hasCoarse) return;
        locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (locationManager == null || !isLocationEnabledCompat(locationManager)) return;
        try {
            if (hasFine && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 2f, locationListener, Looper.getMainLooper());
                Location last = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                if (last != null && last.getTime() > 0L
                        && (System.currentTimeMillis() - last.getTime()) <= TripRecorder.GPS_STALE_MS) {
                    locationListener.onLocationChanged(last);
                }
                locationRegistered = true;
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 5f, locationListener, Looper.getMainLooper());
                locationRegistered = true;
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void stopLocationUpdatesMain() {
        if (locationManager != null && locationRegistered) {
            try { locationManager.removeUpdates(locationListener); }
            catch (RuntimeException ignored) {}
        }
        locationRegistered = false;
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Trip Recorder", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Active continuous OBD-II + GPS trip recording");
        nm.createNotificationChannel(ch);
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder createNotificationBuilder() {
        return Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent openPi = PendingIntent.getActivity(this, 1401, open, piFlags);

        Intent stop = new Intent(this, TripRecorderService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1402, stop, piFlags);

        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                "Stop & Save",
                stopPi).build();

        return createNotificationBuilder()
                .setContentTitle("Diamond Controller · Recording Trip")
                .setContentText(text == null ? "Recording OBD-II + GPS…" : text)
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(stopAction)
                .build();
    }
}
