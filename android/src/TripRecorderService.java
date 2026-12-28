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
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;

/**
 * Lightweight Android Foreground Service that keeps Bluetooth + GPS trip recording alive
 * while the phone screen is off or the driver switches to navigation (Android API 23–35).
 */
public final class TripRecorderService extends Service {
    static final String ACTION_START = "app.asx.adaptercheck.TRIP_START";
    static final String ACTION_STOP = "app.asx.adaptercheck.TRIP_STOP";
    private static final String CHANNEL_ID = "diamond_trip_recorder";
    private static final int NOTIF_ID = 1401;

    private LocationManager locationManager;
    private boolean locationRegistered;
    private long lastNotifMs;

    private final LocationListener locationListener = new LocationListener() {
        @Override public void onLocationChanged(Location loc) {
            if (loc == null) return;
            TripRecorder.GpsFix fix = new TripRecorder.GpsFix(
                    System.currentTimeMillis(),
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

        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
        @Override public void onProviderEnabled(String provider) {}
        @Override public void onProviderDisabled(String provider) {}
    };

    private final TripSessionHost.ServiceBridge bridge = new TripSessionHost.ServiceBridge() {
        @Override public void onNotificationUpdate(String line) {
            long now = System.currentTimeMillis();
            if (now - lastNotifMs < 1500L) return;
            lastNotifMs = now;
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                try { nm.notify(NOTIF_ID, buildNotification(line)); }
                catch (RuntimeException ignored) {}
            }
        }

        @Override public void onTripEnded() {
            stopLocationUpdates();
            stopForegroundCompat();
            stopSelf();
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

    static void stopRecordingService(Context ctx) {
        Intent i = new Intent(ctx, TripRecorderService.class).setAction(ACTION_STOP);
        try { ctx.startService(i); }
        catch (RuntimeException ignored) {}
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            TripSessionHost.shared().requestStop();
            stopLocationUpdates();
            stopForegroundCompat();
            stopSelf();
            return START_NOT_STICKY;
        }

        ensureChannel();
        Notification notif = buildNotification("Starting continuous trip recording…");
        startForegroundCompat(notif);
        startLocationUpdates();
        TripSessionHost.shared().attachService(bridge);
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        TripSessionHost.shared().detachService(bridge);
        stopLocationUpdates();
        super.onDestroy();
    }

    private void startForegroundCompat(Notification notif) {
        if (Build.VERSION.SDK_INT >= 29) {
            boolean hasFine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            boolean hasCoarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            int fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
            if (hasFine || hasCoarse) {
                fgsType |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
            }
            try {
                startForeground(NOTIF_ID, notif, fgsType);
                return;
            } catch (RuntimeException ignored) {
                // Fall back to basic startForeground on older OEM quirks.
            }
        }
        startForeground(NOTIF_ID, notif);
    }

    private void stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
    }

    private void startLocationUpdates() {
        if (locationRegistered) return;
        boolean hasFine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean hasCoarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (!hasFine && !hasCoarse) return;
        locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (locationManager == null) return;
        try {
            if (hasFine && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 2f, locationListener);
                Location last = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                if (last != null && (System.currentTimeMillis() - last.getTime()) < 60_000L) {
                    locationListener.onLocationChanged(last);
                }
                locationRegistered = true;
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 5f, locationListener);
                locationRegistered = true;
            }
        } catch (RuntimeException ignored) {
        }
    }

    private void stopLocationUpdates() {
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

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = Build.VERSION.SDK_INT >= 23
                ? (PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent openPi = PendingIntent.getActivity(this, 1401, open, piFlags);

        Intent stop = new Intent(this, TripRecorderService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1402, stop, piFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setContentTitle("Diamond Controller · Recording Trip")
         .setContentText(text == null ? "Recording OBD-II + GPS…" : text)
         .setSmallIcon(android.R.drawable.ic_menu_mylocation)
         .setOngoing(true)
         .setContentIntent(openPi)
         .addAction(0, "Stop & Save", stopPi);
        return b.build();
    }
}
