package com.gs8.navtbox;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.location.Location;
import android.os.IBinder;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.view.Surface;

import androidx.car.app.AppInfo;
import androidx.car.app.HandshakeInfo;
import androidx.car.app.IAppHost;
import androidx.car.app.ICarApp;
import androidx.car.app.ICarHost;
import androidx.car.app.IOnDoneCallback;
import androidx.car.app.ISurfaceCallback;
import androidx.car.app.SurfaceContainer;
import androidx.car.app.navigation.INavigationHost;
import androidx.car.app.serialization.Bundleable;
import androidx.car.app.model.CarText;
import androidx.car.app.model.Distance;
import androidx.car.app.navigation.model.Maneuver;
import androidx.car.app.navigation.model.Step;
import androidx.car.app.navigation.model.TravelEstimate;
import androidx.car.app.navigation.model.Trip;

import java.util.List;
import java.util.Locale;

/**
 * Хост androidx.car.app для Yango (ФАЗА 1: рукопожатие + лог Trip) с ПОДРОБНОЙ диагностикой.
 * Все шаги пишем в Dbg (бокс гонит их на ГУ). Проверяем, держим ли TEMPLATE_RENDERER.
 */
public class YangoHost {
    public static final String TAG = "GS8YangoHost";
    public static final String ACTION = "androidx.car.app.CarAppService";
    public static final String PERM_RENDERER = "android.car.permission.TEMPLATE_RENDERER";
    private static final int HOST_MAX_API = 6;

    public static volatile String  state = "выкл";
    public static volatile boolean bound = false, handshakeOk = false, navStarted = false;
    public static volatile boolean permHeld = false;
    public static volatile int     tripCount = 0;
    public static volatile String  lastTripText = "(ещё не приходило)";
    public static volatile String  lastErr = "";
    public static volatile String  pkg = "";
    public static volatile NavParsers.NavManeuver lastManeuver;
    public static volatile long    lastManeuverMs = 0;
    static volatile YangoHost sInstance;
    public static volatile Surface displaySurface;
    public static volatile int dispW, dispH, dispDpi;

    private Context ctx;
    private volatile ICarApp app;
    private ServiceConnection conn;
    private boolean started = false;
    private volatile ISurfaceCallback mSurfaceCb;
    private Surface mSurface; private SurfaceTexture mSurfTex;

    public synchronized void start(Context c, String navPkg) {
        if (started) { Dbg.log(TAG, "start: уже запущен, пропуск"); return; }
        ctx = c.getApplicationContext();
        pkg = navPkg;
        sInstance = this;
        state = "бинд…"; lastErr = "";
        permHeld = ctx.checkSelfPermission(PERM_RENDERER) == PackageManager.PERMISSION_GRANTED;
        Dbg.log(TAG, "START pkg=" + navPkg + " TEMPLATE_RENDERER=" + (permHeld ? "ЕСТЬ" : "НЕТ!"));
        Intent i = new Intent(ACTION).setPackage(navPkg);
        conn = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n, IBinder b) {
                bound = true; state = "подключён, рукопожатие…";
                Dbg.log(TAG, "onServiceConnected " + n);
                try {
                    app = ICarApp.Stub.asInterface(b);
                    Dbg.log(TAG, "getAppInfo →");
                    app.getAppInfo(new Done("appInfo") {
                        @Override void ok(Bundleable bl) throws Exception { onAppInfo(bl); }
                    });
                } catch (Throwable t) { fail("asInterface/getAppInfo", t); }
            }
            @Override public void onServiceDisconnected(ComponentName n) {
                bound = false; handshakeOk = false; state = "сервис отвалился";
                Dbg.log(TAG, "onServiceDisconnected " + n);
            }
            @Override public void onBindingDied(ComponentName n) {
                Dbg.log(TAG, "onBindingDied " + n);
            }
            @Override public void onNullBinding(ComponentName n) {
                Dbg.log(TAG, "onNullBinding " + n + " (сервис вернул null — валидатор отверг хост?)");
                state = "null binding (отказ валидатора?)";
            }
        };
        try {
            boolean ok = ctx.bindService(i, conn, Context.BIND_AUTO_CREATE);
            Dbg.log(TAG, "bindService=" + ok);
            if (!ok) state = "bindService=false (нет сервиса/видимости пакета?)";
            started = true;
        } catch (Throwable t) { fail("bindService", t); }
    }

    public synchronized void stop() {
        if (!started) return;
        Dbg.log(TAG, "STOP");
        try { if (conn != null && ctx != null) ctx.unbindService(conn); } catch (Throwable ignore) {}
        started = false; bound = false; handshakeOk = false; navStarted = false;
        sInstance = null;
        state = "выкл"; app = null;
        try { if (mSurface != null) mSurface.release(); if (mSurfTex != null) mSurfTex.release(); } catch (Throwable ignore) {}
        mSurface = null; mSurfTex = null; mSurfaceCb = null;
    }

    private void onAppInfo(Bundleable bl) throws Exception {
        AppInfo info = (AppInfo) bl.get();
        int appMin = info.getMinCarAppApiLevel();
        int appLatest = info.getLatestCarAppApiLevel();
        int level = Math.max(appMin, Math.min(appLatest, HOST_MAX_API));
        state = "AppInfo api " + appMin + ".." + appLatest + " (lib " + info.getLibraryDisplayVersion()
                + "), берём " + level;
        Dbg.log(TAG, "AppInfo: " + state);
        HandshakeInfo hi = new HandshakeInfo(ctx.getPackageName(), level);
        Dbg.log(TAG, "onHandshakeCompleted → host=" + ctx.getPackageName() + " level=" + level);
        app.onHandshakeCompleted(Bundleable.create(hi), new Done("handshake") {
            @Override void ok(Bundleable b2) throws Exception { onHandshake(); }
        });
    }

    private void onHandshake() throws Exception {
        handshakeOk = true; state = "рукопожатие ок, onAppCreate…";
        Dbg.log(TAG, "handshake OK → onAppCreate");
        Configuration cfg = ctx.getResources().getConfiguration();
        Intent start = new Intent(ACTION).setPackage(pkg);
        app.onAppCreate(mCarHost, start, cfg, new Done("appCreate") {
            @Override void ok(Bundleable bl) throws Exception {
                Dbg.log(TAG, "onAppCreate ok → onAppStart");
                app.onAppStart(new Done("appStart") {
                    @Override void ok(Bundleable b2) throws Exception {
                        Dbg.log(TAG, "onAppStart ok → onAppResume");
                        app.onAppResume(new Done("appResume") {
                            @Override void ok(Bundleable b3) { state = "сессия активна, ждём Trip"; Dbg.log(TAG, "onAppResume ok — ждём Trip"); }
                        });
                    }
                });
            }
        });
    }

    private final ICarHost.Stub mCarHost = new ICarHost.Stub() {
        @Override public IBinder getHost(String type) {
            Dbg.log(TAG, "getHost(" + type + ")");
            if ("navigation".equals(type)) return mNavHost;
            if ("app".equals(type)) return mAppHost;
            // "hardware" и прочее -> null (валидный ответ; чужой биндер роняет Yango)
            Dbg.log(TAG, "getHost: неизвестный тип " + type + " -> null");
            return null;
        }
        @Override public void finish() { state = "навигатор: finish()"; Dbg.log(TAG, "ICarHost.finish()"); }
        @Override public void startCarApp(Intent i) { Dbg.log(TAG, "startCarApp " + i); }
    };

    private final IAppHost.Stub mAppHost = new IAppHost.Stub() {
        @Override public void invalidate() { Dbg.log(TAG, "IAppHost.invalidate()"); }
        @Override public void showToast(CharSequence text, int duration) { Dbg.log(TAG, "toast: " + text); }
        @Override public void setSurfaceCallback(ISurfaceCallback cb) {
            Dbg.log(TAG, "setSurfaceCallback(" + (cb != null) + ")");
            mSurfaceCb = cb;
            if (cb != null) provideSurface(cb);
        }
        @Override public void sendLocation(Location l) {}
        @Override public void showAlert(Bundleable alert) {}
        @Override public void dismissAlert(int id) {}
        @Override public Bundleable openMicrophone(Bundleable req) { return null; }
    };

    private final INavigationHost.Stub mNavHost = new INavigationHost.Stub() {
        @Override public void navigationStarted() { navStarted = true; state = "навигация началась"; Dbg.log(TAG, "navigationStarted"); }
        @Override public void navigationEnded() { navStarted = false; lastManeuver = null; lastManeuverMs = 0; state = "навигация завершена"; Dbg.log(TAG, "navigationEnded"); }
        @Override public void updateTrip(Bundleable trip) {
            tripCount++;
            try {
                Object o = trip.get();
                if (o instanceof Trip) parseTrip((Trip) o);
                lastTripText = String.valueOf(o);
            } catch (Throwable e) { lastTripText = "разбор Trip: " + e; }
            if (tripCount <= 3 || tripCount % 20 == 0)
                Dbg.log(TAG, "updateTrip #" + tripCount + ": " + (lastTripText.length() > 200 ? lastTripText.substring(0, 200) + "…" : lastTripText));
        }
    };

    private void provideSurface(ISurfaceCallback cb) {
        try {
            Surface surf; int w, h, dpi;
            if (displaySurface != null) {
                surf = displaySurface;
                w = dispW > 0 ? dispW : 1080; h = dispH > 0 ? dispH : 600; dpi = dispDpi > 0 ? dispDpi : 160;
                Dbg.log(TAG, "поверхность: ВИДИМАЯ " + w + "x" + h + " dpi" + dpi);
            } else {
                if (mSurfTex == null) {
                    mSurfTex = new SurfaceTexture(0);
                    mSurfTex.setDefaultBufferSize(1080, 600);
                    mSurface = new Surface(mSurfTex);
                }
                surf = mSurface; w = 1080; h = 600; dpi = 160;
                Dbg.log(TAG, "поверхность: пустышка (карта не открыта)");
            }
            SurfaceContainer sc = new SurfaceContainer(surf, w, h, dpi);
            cb.onSurfaceAvailable(Bundleable.create(sc), noop("surfAvail"));
            Rect r = new Rect(0, 0, w, h);
            cb.onVisibleAreaChanged(r, noop("visArea"));
            cb.onStableAreaChanged(r, noop("stableArea"));
        } catch (Throwable t) { fail("provideSurface", t); }
    }

    private IOnDoneCallback noop(final String tag) {
        return new Done(tag) { @Override void ok(Bundleable b) {} };
    }

    /** Активити карты зовёт при появлении/смене/уходе видимой поверхности. */
    public static void updateDisplaySurface(Surface s, int w, int h, int dpi) {
        displaySurface = s; dispW = w; dispH = h; dispDpi = dpi;
        Dbg.log(TAG, "updateDisplaySurface " + (s != null) + " " + w + "x" + h);
        YangoHost self = sInstance;
        if (self != null && self.mSurfaceCb != null) self.provideSurface(self.mSurfaceCb);
    }

    // --- проброс касаний из активити карты в навигатор ---
    private static ISurfaceCallback cb() { YangoHost self = sInstance; return self == null ? null : self.mSurfaceCb; }
    public static void fwdClick(float x, float y) { ISurfaceCallback c = cb(); if (c != null) try { c.onClick(x, y); } catch (Throwable ignore) {} }
    public static void fwdScroll(float dx, float dy) { ISurfaceCallback c = cb(); if (c != null) try { c.onScroll(dx, dy); } catch (Throwable ignore) {} }
    public static void fwdFling(float vx, float vy) { ISurfaceCallback c = cb(); if (c != null) try { c.onFling(vx, vy); } catch (Throwable ignore) {} }
    public static void fwdScale(float fx, float fy, float factor) { ISurfaceCallback c = cb(); if (c != null) try { c.onScale(fx, fy, factor); } catch (Throwable ignore) {} }

    /** Разбор Trip -> наш манёвр (тип стрелки, дистанция до манёвра и до цели). */
    private void parseTrip(Trip t) {
        NavParsers.NavManeuver m = new NavParsers.NavManeuver();
        m.navigating = true; m.sourcePkg = pkg; m.profile = "CARAPP";
        List<Step> steps = t.getSteps();
        if (steps != null && !steps.isEmpty() && steps.get(0) != null) {
            Step s0 = steps.get(0);
            Maneuver mv = s0.getManeuver();
            if (mv != null) m.tbt = NavParsers.carAppTypeToTbt(mv.getType());
            CarText cue = s0.getCue();
            if (cue != null) m.maneuverText = cue.toString();
        }
        List<TravelEstimate> se = t.getStepTravelEstimates();
        if (se != null && !se.isEmpty() && se.get(0) != null)
            m.distMeters = distMeters(se.get(0).getRemainingDistance());
        List<TravelEstimate> de = t.getDestinationTravelEstimates();
        if (de != null && !de.isEmpty() && de.get(0) != null) {
            int dm = distMeters(de.get(0).getRemainingDistance());
            if (dm >= 0) m.remaining = (dm >= 1000)
                    ? String.format(Locale.US, "%.1f", dm / 1000.0).replace('.', ',') + " км"
                    : dm + " м";
            long secs = de.get(0).getRemainingTimeSeconds();
            if (secs > 0) m.duration = (secs / 60) + " мин";
        }
        // Trip без шагов и без дистанции (маршрут закончен / загрузка) — не манёвр
        if (m.tbt == NavParsers.TBT_UNKNOWN && m.distMeters < 0) { lastManeuver = null; lastManeuverMs = 0; return; }
        lastManeuver = m; lastManeuverMs = System.currentTimeMillis();
        try { BridgeService b = BridgeService.INSTANCE; if (b != null) b.pushNavNow(); } catch (Throwable ignore) {}
    }

    private static int distMeters(Distance d) {
        if (d == null) return -1;
        double v = d.getDisplayDistance();
        switch (d.getDisplayUnit()) {
            case Distance.UNIT_KILOMETERS: case Distance.UNIT_KILOMETERS_P1: return (int) Math.round(v * 1000);
            case Distance.UNIT_MILES: case Distance.UNIT_MILES_P1: return (int) Math.round(v * 1609.34);
            case Distance.UNIT_FEET: return (int) Math.round(v * 0.3048);
            case Distance.UNIT_YARDS: return (int) Math.round(v * 0.9144);
            default: return (int) Math.round(v);
        }
    }

    private void fail(String where, Throwable t) {
        Throwable c = t.getCause() != null ? t.getCause() : t;
        lastErr = where + ": " + c;
        state = "ошибка: " + lastErr;
        Dbg.log(TAG, "ОШИБКА " + where + ": " + c);
    }

    private abstract class Done extends IOnDoneCallback.Stub {
        final String tag;
        Done(String tag) { this.tag = tag; }
        abstract void ok(Bundleable b) throws Exception;
        @Override public void onSuccess(Bundleable b) {
            try { ok(b); } catch (Throwable t) { fail(tag + ".ok", t); }
        }
        @Override public void onFailure(Bundleable b) {
            String msg; try { msg = String.valueOf(b == null ? null : b.get()); } catch (Throwable e) { msg = "?"; }
            lastErr = tag + " onFailure: " + msg; state = "отказ: " + lastErr;
            Dbg.log(TAG, "onFailure " + tag + ": " + msg);
        }
    }
}
