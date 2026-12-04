package com.gs8.navtbox;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;

/**
 * Foreground-сервис «подогрева» GNSS.
 * Держит подписку на GPS, чтобы чип не засыпал и процесс не попадал под фоновый
 * троттлинг локации, пока открыт источник/приёмник. Вся логика моста остаётся в
 * MainActivity; сервис лишь удерживает процесс в приоритете и чип — «тёплым».
 */
public class BridgeService extends Service {
    private static final String TAG = "NavTBox.Svc";
    private static final String CH_ID = "navtbox_bridge";
    private static final int NOTIF_ID = 1;

    private LocationManager mLm;
    private boolean mKeepGnss = false;

    private final LocationListener mKeepAlive = new LocationListener() {
        @Override public void onLocationChanged(Location loc) { /* только подогрев чипа */ }
        @Override public void onStatusChanged(String p, int s, Bundle e) {}
        @Override public void onProviderEnabled(String p) {}
        @Override public void onProviderDisabled(String p) {}
    };

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        mLm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try { startForeground(NOTIF_ID, buildNotif()); }
        catch (Exception e) { Log.w(TAG, "startForeground: " + e); }
        startKeepAlive();
        return START_STICKY;
    }

    private void startKeepAlive() {
        if (mKeepGnss) return;
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) return;
        try {
            mLm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, mKeepAlive);
            mKeepGnss = true;
        } catch (SecurityException e) { Log.w(TAG, "keepalive perm: " + e); }
    }

    @Override
    public void onDestroy() {
        if (mKeepGnss) { try { mLm.removeUpdates(mKeepAlive); } catch (Exception ignore) {} mKeepGnss = false; }
        super.onDestroy();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CH_ID, "GPS мост",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotif() {
        Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CH_ID)
                : new Notification.Builder(this);
        return b.setContentTitle("GS8-Nav-TBox активен")
                .setContentText("GPS-мост держит соединение и спутники")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setOngoing(true)
                .build();
    }
}
