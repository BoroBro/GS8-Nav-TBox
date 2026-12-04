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
import android.os.Build;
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
 * GS8-Nav-TBox GPS Bridge v0.2
 * ИСТОЧНИК (GS8): шлёт реальный GPS по UDP (+ число спутников, + тест-сдвиг).
 * ПРИЁМНИК (бокс): арбитр MOCK<->PASS. По умолчанию отдаёт свой GPS (PASS);
 *   когда машинный фид здоров — перехватывает провайдер "gps" нашим mock (MOCK);
 *   фид просел/пропал (глушилка и т.п.) — снимает mock, бокс едет на своём; восстановился — снова MOCK.
 */
public class MainActivity extends Activity {

    private static final String TAG = "NavTBox";
    private static final int REQ_PERM = 10;
    private static final int BRIDGE_PORT = 50505;

    // пороги здоровья машинного фида (для арбитра на приёмнике)
    private static final long  STALE_MS   = 3000;  // пакет старше -> фид считаем пропавшим
    private static final float ACC_MAX    = 25f;   // точность хуже -> нездоров
    private static final int   MIN_SATS   = 4;     // спутников в фиксе меньше -> нездоров
    private static final long  EVAL_MS    = 1000;  // период оценки
    private static final int   UP_STREAK  = 2;     // здоровых подряд -> включить MOCK
    private static final int   DOWN_STREAK= 3;     // нездоровых подряд -> вернуть PASS

    private LocationManager mLm;
    private TextView mStatus;
    private EditText mPeerIp;
    private final Handler mUi = new Handler(Looper.getMainLooper());

    // --- общий / источник ---
    private boolean mGnssOn = false;
    private Location mLastFix;
    private int mSatUsed = -1, mSatView = -1; // свои спутники (и на источнике, и на приёмнике)
    private float mCn0Max = 0;
    private boolean mSrcOn = false;
    private boolean mTestOffset = false;      // тест: сдвиг +1 км
    private int mSrcSent = 0;

    // --- приёмник (арбитр) ---
    private volatile boolean mSinkRun = false;
    private android.net.wifi.WifiManager.MulticastLock mMcLock;
    private Thread mSinkThread;
    private DatagramSocket mSinkSock;
    private boolean mProviderAdded = false;   // наш test-provider сейчас активен
    private boolean mMockActive = false;      // MOCK(true) / PASS(false)
    private int mSinkRecv = 0;
    private long mLastPktMs = 0;
    private float mCarAcc = -1; private int mCarSats = -1;
    private Location mCarLoc;                  // последняя машинная точка (для инъекции)
    private int mUpCnt = 0, mDownCnt = 0;
    private String mReason = "—";
    private boolean mMockDenied = false;   // addTestProvider запрещён (не назначен mock-провайдер)
    private String  mMockErr = "";          // последний текст ошибки setMock (для диагностики на экране)
    private final Runnable mEval = new Runnable() { public void run() {
        if (mSinkRun) { evaluate(); mUi.postDelayed(this, EVAL_MS); }
    } };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        mLm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(20, 20, 20, 20);

        TextView title = new TextView(this);
        title.setText("GS8-Nav-TBox — GPS Bridge (v0.6)");
        title.setTextSize(18);
        root.addView(title);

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

        addBtn(root, "GNSS: старт/стоп", v -> toggleGnss());
        addBtn(root, "ИСТОЧНИК (GS8) → UDP: старт/стоп", v -> toggleSource());
        addBtn(root, "ТЕСТ: сдвиг +1 км (вкл/выкл)", v -> {
            mTestOffset = !mTestOffset; toast(mTestOffset ? "Сдвиг +1 км ВКЛ" : "Сдвиг выкл"); render();
        });
        addBtn(root, "ПРИЁМНИК (бокс) ← арбитр: старт/стоп", v -> toggleSink());
        addBtn(root, "Настройки локации", v ->
                startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
        addBtn(root, "Настройки разработчика (mock-приложение)", v -> {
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

    // ------------------------------------------------------------- GNSS (свои спутники)
    private void toggleGnss() { if (mGnssOn) stopGnss(); else startGnss(); }

    private void startGnss() {
        if (!hasPerm()) { requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_PERM); return; }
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
            // На приёмнике, пока активен наш mock, сюда приходит НАШ же mock — игнорируем для источника.
            if (!mMockActive) mLastFix = loc;
            else mLastFix = loc; // для отображения; источник на боксе обычно не включают
            if (mSrcOn) sendUdp(loc);
            render();
        }
        @Override public void onStatusChanged(String p, int s, Bundle e) {}
        @Override public void onProviderEnabled(String p) { render(); }
        @Override public void onProviderDisabled(String p) { render(); }
    };

    private final GnssStatus.Callback mGnss = new GnssStatus.Callback() {
        @Override public void onSatelliteStatusChanged(GnssStatus st) {
            int n = st.getSatelliteCount(), used = 0; float mx = 0;
            for (int i = 0; i < n; i++) {
                if (st.usedInFix(i)) used++;
                float c = st.getCn0DbHz(i); if (c > mx) mx = c;
            }
            mSatView = n; mSatUsed = used; mCn0Max = mx;
            render();
        }
    };

    // ------------------------------------------------------------- Источник (UDP send)
    private void toggleSource() {
        if (mSrcOn) { mSrcOn = false; stopEngineSvcIfIdle(); toast("Источник выключен"); render(); return; }
        if (!mGnssOn) startGnss();
        mSrcOn = true;
        startEngineSvc();
        String ip = mPeerIp.getText().toString().trim();
        toast(ip.isEmpty() ? ("Источник: broadcast :" + BRIDGE_PORT) : ("Источник: broadcast + " + ip));
        render();
    }

    private void sendUdp(final Location loc) {
        final String ip = mPeerIp.getText().toString().trim();
        final double lat = loc.getLatitude() + (mTestOffset ? 0.009 : 0.0); // +1км на север для теста
        final double lon = loc.getLongitude();
        final float acc = loc.hasAccuracy() ? loc.getAccuracy() : 5f;
        final double alt = loc.hasAltitude() ? loc.getAltitude() : 0.0;
        final float brg = loc.hasBearing() ? loc.getBearing() : 0f;
        final float spd = loc.hasSpeed() ? loc.getSpeed() : 0f;
        final long t = loc.getTime();
        final int su = mSatUsed, sv = mSatView;
        new Thread(() -> {
            try {
                String msg = String.format(Locale.US, "GB2,%.7f,%.7f,%.2f,%.1f,%.2f,%.3f,%d,%d,%d",
                        lat, lon, acc, alt, brg, spd, t, su, sv);
                byte[] data = msg.getBytes("UTF-8");
                DatagramSocket s = new DatagramSocket();
                s.setBroadcast(true);
                InetAddress b = broadcastAddr();
                if (b != null) s.send(new DatagramPacket(data, data.length, b, BRIDGE_PORT));
                if (!ip.isEmpty()) {
                    try { s.send(new DatagramPacket(data, data.length, InetAddress.getByName(ip), BRIDGE_PORT)); } catch (Exception ignore) {}
                }
                s.close();
                mSrcSent++;
            } catch (Exception e) { Log.w(TAG, "udp send err: " + e); }
        }).start();
    }

    // ------------------------------------------------------------- Приёмник (арбитр)
    private void toggleSink() { if (mSinkRun) stopSink(); else startSink(); }

    private void startSink() {
        if (!hasPerm()) { requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_PERM); return; }
        mSinkRun = true;
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            mMcLock = wm.createMulticastLock("navtbox"); mMcLock.setReferenceCounted(false); mMcLock.acquire();
        } catch (Exception ignore) {}
        mMockActive = false; mProviderAdded = false; mUpCnt = 0; mDownCnt = 0; mReason = "старт (PASS)";
        // следим за своими спутниками бокса (для решения о падении фида)
        if (!mGnssOn) startGnss();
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
                        mUi.post(() -> onSinkPacket(s));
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
        startEngineSvc();
        mUi.postDelayed(mEval, EVAL_MS);
        toast("Приёмник (арбитр) включён на :" + BRIDGE_PORT);
        render();
    }

    private void stopSink() {
        mSinkRun = false;
        mUi.removeCallbacks(mEval);
        if (mMcLock != null) { try { mMcLock.release(); } catch (Exception ignore) {} mMcLock = null; }
        if (mSinkSock != null) { try { mSinkSock.close(); } catch (Exception ignore) {} }
        setMock(false);  // снять mock, вернуть родной GPS
        stopEngineSvcIfIdle();
        render();
    }

    // приём машинного пакета
    private void onSinkPacket(String s) {
        try {
            if (!s.startsWith("GB1,") && !s.startsWith("GB2,")) return;
            String[] f = s.split(",");
            Location loc = new Location(LocationManager.GPS_PROVIDER);
            loc.setLatitude(Double.parseDouble(f[1]));
            loc.setLongitude(Double.parseDouble(f[2]));
            mCarAcc = Float.parseFloat(f[3]);
            loc.setAccuracy(mCarAcc);
            loc.setAltitude(Double.parseDouble(f[4]));
            loc.setBearing(Float.parseFloat(f[5]));
            loc.setSpeed(Float.parseFloat(f[6]));
            mCarSats = (f.length > 8) ? Integer.parseInt(f[8]) : -1; // satsUsed из GB2
            loc.setTime(System.currentTimeMillis());
            loc.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            mCarLoc = loc;
            mLastPktMs = SystemClock.elapsedRealtime();
            mSinkRecv++;
            if (mMockActive && mProviderAdded) {
                try { mLm.setTestProviderLocation(LocationManager.GPS_PROVIDER, loc); }
                catch (Exception e) { Log.w(TAG, "inject err: " + e); }
            }
            render();
        } catch (Exception e) { Log.w(TAG, "sink parse err: " + e + " [" + s + "]"); }
    }

    // периодическая оценка: здоров ли машинный фид -> MOCK/PASS с гистерезисом
    private void evaluate() {
        long age = (mLastPktMs == 0) ? Long.MAX_VALUE : (SystemClock.elapsedRealtime() - mLastPktMs);
        boolean fresh   = age < STALE_MS;
        boolean accOk   = mCarAcc > 0 && mCarAcc <= ACC_MAX;
        boolean satsOk  = (mCarSats < 0) || (mCarSats >= MIN_SATS); // если нет данных о спутниках — не блокируем
        boolean healthy = fresh && accOk && satsOk;

        if (healthy) { mUpCnt++; mDownCnt = 0; } else { mDownCnt++; mUpCnt = 0; }

        if (!mMockActive && healthy && mUpCnt >= UP_STREAK) {
            setMock(true);
            mReason = mMockActive ? "машина здорова -> MOCK"
                    : (mMockDenied ? "машина здорова, но MOCK ЗАПРЕЩЁН: назначьте это приложение mock-провайдером (Настройки разработчика)"
                                   : "машина здорова, но MOCK не включился: " + mMockErr);
        } else if (mMockActive && !healthy && mDownCnt >= DOWN_STREAK) {
            setMock(false);
            mReason = !fresh ? "фид машины пропал -> PASS (свой GPS)"
                    : (!accOk ? "точность машины плохая -> PASS" : "мало спутников машины -> PASS");
        }
        render();
    }

    // включить/выключить наш mock-перехват провайдера "gps"
    private void setMock(boolean on) {
        if (on == mMockActive && on == mProviderAdded) return;
        if (on) {
            try {
                try { mLm.removeTestProvider(LocationManager.GPS_PROVIDER); } catch (Exception ignore) {}
                // powerRequirement 1..3 (POWER_LOW), accuracy 1=FINE 2=COARSE — Android 12+ проверяет строго
                mLm.addTestProvider(LocationManager.GPS_PROVIDER, false, false, false, false, true, true, true, 1, 1);
                mLm.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true);
                mProviderAdded = true; mMockActive = true; mMockDenied = false; mMockErr = "";
                if (mCarLoc != null) { try { mLm.setTestProviderLocation(LocationManager.GPS_PROVIDER, mCarLoc); } catch (Exception ignore) {} }
            } catch (SecurityException e) {
                mMockActive = false; mProviderAdded = false; mMockDenied = true;
                mMockErr = "SEC: " + e.getMessage();
                toast("Назначьте это приложение mock-приложением (Настройки разработчика)");
            } catch (Exception e) { mMockErr = "ERR: " + e; Log.w(TAG, "setMock on err: " + e); }
        } else {
            mMockActive = false;
            if (mProviderAdded) {
                try { mLm.setTestProviderEnabled(LocationManager.GPS_PROVIDER, false); } catch (Exception ignore) {}
                try { mLm.removeTestProvider(LocationManager.GPS_PROVIDER); } catch (Exception ignore) {}
                mProviderAdded = false;
            }
        }
    }

    private InetAddress broadcastAddr() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            DhcpInfo d = wm.getDhcpInfo();
            if (d != null && d.ipAddress != 0 && d.netmask != 0) {
                int bc = (d.ipAddress & d.netmask) | ~d.netmask;
                byte[] q = new byte[]{ (byte)(bc & 0xff), (byte)(bc >> 8 & 0xff), (byte)(bc >> 16 & 0xff), (byte)(bc >> 24 & 0xff) };
                return InetAddress.getByAddress(q);
            }
        } catch (Exception ignore) {}
        try { return InetAddress.getByName("255.255.255.255"); } catch (Exception e) { return null; }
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

    // --- foreground-сервис подогрева GNSS ---
    private void startEngineSvc() {
        Intent i = new Intent(this, BridgeService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
        else startService(i);
    }
    private void stopEngineSvcIfIdle() {
        if (mSrcOn || mSinkRun) return;           // ещё что-то активно — держим сервис
        try { stopService(new Intent(this, BridgeService.class)); } catch (Exception ignore) {}
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------- render
    private void render() {
        StringBuilder sb = new StringBuilder();
        boolean gpsOn = false;
        try { gpsOn = mLm.isProviderEnabled(LocationManager.GPS_PROVIDER); } catch (Exception ignore) {}
        sb.append("FINE_LOCATION: ").append(hasPerm() ? "есть" : "НЕТ").append("   GPS провайдер: ").append(gpsOn ? "вкл" : "выкл").append('\n');
        sb.append("свои спутники: видно ").append(mSatView).append(", в фиксе ").append(mSatUsed)
          .append(", C/N0 ").append(String.format(Locale.US, "%.0f", mCn0Max)).append('\n');
        sb.append("-- ИСТОЧНИК --\n");
        sb.append(mSrcOn ? ("ВКЛ -> " + mPeerIp.getText() + ":" + BRIDGE_PORT) : "выкл")
          .append("  послано ").append(mSrcSent).append(mTestOffset ? "   [СДВИГ +1км]" : "").append('\n');
        sb.append("-- ПРИЁМНИК (арбитр) --\n");
        if (mSinkRun) {
            long age = (mLastPktMs == 0) ? -1 : (SystemClock.elapsedRealtime() - mLastPktMs);
            sb.append("режим: ").append(mMockActive ? ">>> MOCK (отдаём GPS машины)" : "PASS (свой GPS бокса)")
              .append(mMockDenied ? "  [MOCK ЗАПРЕЩЁН: назначьте mock-приложение]" : "").append('\n');
            if (!mMockErr.isEmpty()) sb.append("mock-ошибка: ").append(mMockErr).append('\n');
            sb.append("причина: ").append(mReason).append('\n');
            sb.append("машинный фид: пакетов ").append(mSinkRecv)
              .append(", возраст ").append(age < 0 ? "—" : (age + " мс"))
              .append(", точн ").append(mCarAcc < 0 ? "—" : (String.format(Locale.US, "%.1f", mCarAcc) + " м"))
              .append(", спутн ").append(mCarSats < 0 ? "?" : String.valueOf(mCarSats)).append('\n');
            if (mCarLoc != null)
                sb.append("машина: ").append(String.format(Locale.US, "%.5f, %.5f", mCarLoc.getLatitude(), mCarLoc.getLongitude())).append('\n');
        } else sb.append("выкл\n");
        sb.append("провайдеры: ").append(providers()).append("\n\n");
        if (mLastFix != null) {
            Location f = mLastFix;
            sb.append(String.format(Locale.US, "последний фикс (%s): %.6f, %.6f  точн %.1f м",
                    f.getProvider(), f.getLatitude(), f.getLongitude(), f.hasAccuracy() ? f.getAccuracy() : -1f));
        }
        mStatus.setText(sb.toString());
    }

    private String providers() {
        try {
            java.util.List<String> ps = mLm.getProviders(true);
            return ps == null || ps.isEmpty() ? "—" : android.text.TextUtils.join(", ", ps);
        } catch (Exception e) { return "—"; }
    }
}
