package com.gs8.navtbox;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Locale;

/**
 * GS8-Nav-TBox — GPS Bridge.
 * Режим ИСТОЧНИК (на GS8): читает реальный GPS и шлёт его по UDP.
 * Режим ПРИЁМНИК (на боксе TBox): принимает UDP и инъектит как mock в провайдер "gps",
 *   чтобы карты бокса (и SpeedPlay) использовали позицию машины, даже когда бокс спрятан.
 */
public class MainActivity extends Activity {

    private static final String TAG = "NavTBox";
    private static final int REQ_PERM = 10;
    private static final int BRIDGE_PORT = 50505;

    private LocationManager mLm;
    private TextView mStatus;
    private EditText mPeerIp;
    private final Handler mUi = new Handler(Looper.getMainLooper());

    // GNSS (источник)
    private boolean mGnssOn = false;
    private Location mLastFix;
    private String mSat = "спутники: —";

    // мост
    private boolean mSrcOn = false;
    private volatile boolean mSinkRun = false;
    private Thread mSinkThread;
    private DatagramSocket mSinkSock;
    private boolean mSinkProviderUp = false;
    private int mSrcSent = 0, mSinkRecv = 0;
    private String mLastRx = "—";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        mLm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(20, 20, 20, 20);

        TextView title = new TextView(this);
        title.setText("GS8-Nav-TBox — GPS Bridge (v0.1)");
        title.setTextSize(18);
        root.addView(title);

        TextView hintSrc = new TextView(this);
        hintSrc.setText("\nНа GS8 → ИСТОЧНИК.  На боксе → ПРИЁМНИК.");
        hintSrc.setTextColor(Color.parseColor("#90A4AE"));
        root.addView(hintSrc);

        // IP приёмника (для источника)
        LinearLayout ipRow = new LinearLayout(this);
        ipRow.setOrientation(LinearLayout.HORIZONTAL);
        mPeerIp = new EditText(this);
        mPeerIp.setHint("IP приёмника (бокса)");
        mPeerIp.setSingleLine(true);
        ipRow.addView(mPeerIp, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button autoIp = new Button(this);
        autoIp.setText("Авто-IP (шлюз)"); autoIp.setAllCaps(false);
        autoIp.setOnClickListener(v -> autoFillGateway());
        ipRow.addView(autoIp);
        root.addView(ipRow);

        addBtn(root, "GNSS: старт/стоп (источник)", v -> toggleGnss());
        addBtn(root, "ИСТОЧНИК → слать по UDP: старт/стоп", v -> toggleSource());
        addBtn(root, "ПРИЁМНИК ← принимать UDP (mock): старт/стоп", v -> toggleSink());
        addBtn(root, "Настройки локации", v ->
                startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
        addBtn(root, "Настройки разработчика (выбрать mock-приложение)", v -> {
            try { startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
            catch (Exception e) { toast("Откройте Настройки → Для разработчиков"); }
        });

        mStatus = new TextView(this);
        mStatus.setTextSize(13);
        mStatus.setTypeface(android.graphics.Typeface.MONOSPACE);
        mStatus.setTextColor(Color.parseColor("#00C853"));
        mStatus.setBackgroundColor(Color.BLACK);
        mStatus.setPadding(12, 12, 12, 12);
        ScrollView sv = new ScrollView(this);
        sv.addView(mStatus);
        root.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        render();
    }

    private void addBtn(LinearLayout p, String t, View.OnClickListener l) {
        Button btn = new Button(this);
        btn.setText(t); btn.setAllCaps(false); btn.setOnClickListener(l);
        p.addView(btn);
    }

    @Override protected void onDestroy() { super.onDestroy(); stopGnss(); stopSink(); }

    private boolean hasPerm() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    // ------------------------------------------------------------- GNSS (источник)
    private void toggleGnss() { if (mGnssOn) stopGnss(); else startGnss(); }

    private void startGnss() {
        if (!hasPerm()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_PERM);
            return;
        }
        if (mGnssOn) return;
        try {
            mLm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, mLocListener);
            mLm.registerGnssStatusCallback(mGnss, mUi);
            mGnssOn = true;
        } catch (SecurityException e) { Log.w(TAG, "perm: " + e); }
        render();
    }

    private void stopGnss() {
        if (!mGnssOn) return;
        try { mLm.removeUpdates(mLocListener); } catch (Exception ignore) {}
        try { mLm.unregisterGnssStatusCallback(mGnss); } catch (Exception ignore) {}
        mGnssOn = false;
        render();
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] p, int[] r) {
        if (rc == REQ_PERM && r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) startGnss();
        else render();
    }

    private final LocationListener mLocListener = new LocationListener() {
        @Override public void onLocationChanged(Location loc) {
            mLastFix = loc;
            if (mSrcOn) sendUdp(loc);
            render();
        }
        @Override public void onStatusChanged(String p, int s, Bundle e) {}
        @Override public void onProviderEnabled(String p) { render(); }
        @Override public void onProviderDisabled(String p) { render(); }
    };

    private final GnssStatus.Callback mGnss = new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus st) {
            int n = st.getSatelliteCount(), seen = 0, used = 0; float mx = 0;
            for (int i = 0; i < n; i++) {
                seen++;
                if (st.usedInFix(i)) used++;
                float c = st.getCn0DbHz(i); if (c > mx) mx = c;
            }
            mSat = String.format(Locale.US, "спутники: видно %d, в фиксе %d, C/N0 макс %.0f", seen, used, mx);
            render();
        }
    };

    // ------------------------------------------------------------- Источник (UDP send)
    private void toggleSource() {
        if (mSrcOn) { mSrcOn = false; toast("Источник выключен"); render(); return; }
        if (mPeerIp.getText().toString().trim().isEmpty()) { toast("Укажите IP приёмника (или Авто-IP)"); return; }
        if (!mGnssOn) startGnss();
        mSrcOn = true;
        toast("Источник: шлю на " + mPeerIp.getText().toString().trim() + ":" + BRIDGE_PORT);
        render();
    }

    private void sendUdp(final Location loc) {
        final String ip = mPeerIp.getText().toString().trim();
        if (ip.isEmpty()) return;
        new Thread(() -> {
            try {
                String msg = String.format(Locale.US, "GB1,%.7f,%.7f,%.2f,%.1f,%.2f,%.3f,%d",
                        loc.getLatitude(), loc.getLongitude(),
                        loc.hasAccuracy() ? loc.getAccuracy() : 5f,
                        loc.hasAltitude() ? loc.getAltitude() : 0.0,
                        loc.hasBearing() ? loc.getBearing() : 0f,
                        loc.hasSpeed() ? loc.getSpeed() : 0f,
                        loc.getTime());
                byte[] data = msg.getBytes("UTF-8");
                DatagramSocket s = new DatagramSocket();
                s.send(new DatagramPacket(data, data.length, InetAddress.getByName(ip), BRIDGE_PORT));
                s.close();
                mSrcSent++;
            } catch (Exception e) { Log.w(TAG, "udp send err: " + e); }
        }).start();
    }

    // ------------------------------------------------------------- Приёмник (UDP recv -> mock)
    private void toggleSink() { if (mSinkRun) stopSink(); else startSink(); }

    private void startSink() {
        try {
            mLm.addTestProvider(LocationManager.GPS_PROVIDER, false, false, false, false, true, true, true, 0, 5);
            mLm.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true);
            mSinkProviderUp = true;
        } catch (SecurityException e) {
            toast("Выберите это приложение: Настройки разработчика → Прил. фикт. местоположений");
            return;
        } catch (Exception e) { toast("sink provider err: " + e); return; }

        mSinkRun = true;
        mSinkThread = new Thread(() -> {
            try {
                mSinkSock = new DatagramSocket(BRIDGE_PORT);
                mSinkSock.setSoTimeout(2000);
                byte[] buf = new byte[256];
                while (mSinkRun) {
                    try {
                        DatagramPacket pk = new DatagramPacket(buf, buf.length);
                        mSinkSock.receive(pk);
                        final String s = new String(pk.getData(), 0, pk.getLength(), "UTF-8");
                        final String from = pk.getAddress().getHostAddress();
                        mUi.post(() -> onSinkPacket(s, from));
                    } catch (java.net.SocketTimeoutException te) { /* loop */ }
                }
            } catch (Exception e) {
                Log.w(TAG, "sink sock err: " + e);
                mUi.post(() -> { toast("Приёмник: ошибка сокета: " + e); stopSink(); });
            } finally {
                if (mSinkSock != null) { try { mSinkSock.close(); } catch (Exception ignore) {} }
            }
        }, "gps-sink");
        mSinkThread.start();
        toast("Приёмник включён на :" + BRIDGE_PORT);
        render();
    }

    private void stopSink() {
        mSinkRun = false;
        if (mSinkSock != null) { try { mSinkSock.close(); } catch (Exception ignore) {} }
        if (mSinkProviderUp) {
            try { mLm.setTestProviderEnabled(LocationManager.GPS_PROVIDER, false); } catch (Exception ignore) {}
            try { mLm.removeTestProvider(LocationManager.GPS_PROVIDER); } catch (Exception ignore) {}
            mSinkProviderUp = false;
        }
        render();
    }

    private void onSinkPacket(String s, String from) {
        try {
            if (!s.startsWith("GB1,")) return;
            String[] f = s.split(",");
            Location loc = new Location(LocationManager.GPS_PROVIDER);
            loc.setLatitude(Double.parseDouble(f[1]));
            loc.setLongitude(Double.parseDouble(f[2]));
            loc.setAccuracy(Float.parseFloat(f[3]));
            loc.setAltitude(Double.parseDouble(f[4]));
            loc.setBearing(Float.parseFloat(f[5]));
            loc.setSpeed(Float.parseFloat(f[6]));
            loc.setTime(System.currentTimeMillis());
            loc.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            mLm.setTestProviderLocation(LocationManager.GPS_PROVIDER, loc);
            mLastFix = loc;
            mSinkRecv++;
            mLastRx = from + "  " + String.format(Locale.US, "%.5f,%.5f", loc.getLatitude(), loc.getLongitude());
            render();
        } catch (Exception e) { Log.w(TAG, "sink parse err: " + e + " [" + s + "]"); }
    }

    private void autoFillGateway() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            DhcpInfo d = wm.getDhcpInfo();
            if (d != null && d.gateway != 0) {
                int g = d.gateway;
                String ip = String.format(Locale.US, "%d.%d.%d.%d",
                        (g & 0xff), (g >> 8 & 0xff), (g >> 16 & 0xff), (g >> 24 & 0xff));
                mPeerIp.setText(ip);
                toast("Шлюз (вероятно бокс): " + ip);
            } else toast("Не удалось определить шлюз");
        } catch (Exception e) { toast("Авто-IP ошибка: " + e); }
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------- render
    private void render() {
        StringBuilder sb = new StringBuilder();
        boolean gpsOn = false;
        try { gpsOn = mLm.isProviderEnabled(LocationManager.GPS_PROVIDER); } catch (Exception ignore) {}
        sb.append("FINE_LOCATION: ").append(hasPerm() ? "есть ✓" : "НЕТ ✗").append('\n');
        sb.append("GPS провайдер: ").append(gpsOn ? "включён" : "выключен").append('\n');
        sb.append("GNSS слушаем: ").append(mGnssOn ? "да" : "нет").append('\n');
        sb.append("ИСТОЧНИК: ").append(mSrcOn ? ("ВКЛ → " + mPeerIp.getText() + ":" + BRIDGE_PORT) : "выкл")
          .append("  (послано ").append(mSrcSent).append(")\n");
        sb.append("ПРИЁМНИК: ").append(mSinkRun ? ("ВКЛ :" + BRIDGE_PORT) : "выкл")
          .append("  (принято ").append(mSinkRecv).append(")\n");
        sb.append("последний пакет: ").append(mLastRx).append('\n');
        sb.append("провайдеры: ").append(providers()).append("\n\n");
        if (mLastFix != null) {
            Location f = mLastFix;
            sb.append(String.format(Locale.US,
                    "ФИКС (%s)\n  %.6f, %.6f\n  точн: %.1f м  скор: %.1f км/ч  выс: %.0f м\n\n",
                    f.getProvider(), f.getLatitude(), f.getLongitude(),
                    f.hasAccuracy() ? f.getAccuracy() : -1f,
                    f.hasSpeed() ? f.getSpeed() * 3.6f : -1f,
                    f.hasAltitude() ? f.getAltitude() : 0.0));
        } else sb.append("ФИКС: пока нет\n\n");
        sb.append(mSat);
        mStatus.setText(sb.toString());
    }

    private String providers() {
        try {
            java.util.List<String> ps = mLm.getProviders(true);
            return ps == null || ps.isEmpty() ? "—" : android.text.TextUtils.join(", ", ps);
        } catch (Exception e) { return "—"; }
    }
}
