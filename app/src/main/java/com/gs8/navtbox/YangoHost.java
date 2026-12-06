package com.gs8.navtbox;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.res.Configuration;
import android.location.Location;
import android.os.IBinder;
import android.util.Log;

import androidx.car.app.AppInfo;
import androidx.car.app.HandshakeInfo;
import androidx.car.app.IAppHost;
import androidx.car.app.ICarApp;
import androidx.car.app.ICarHost;
import androidx.car.app.IOnDoneCallback;
import androidx.car.app.ISurfaceCallback;
import androidx.car.app.navigation.INavigationHost;
import androidx.car.app.serialization.Bundleable;

/**
 * Хост androidx.car.app для Yango/Яндекс.Навигатора (ФАЗА 1: рукопожатие + лог Trip).
 *
 * Биндит автомобильный сервис навигатора (NavigationCarAppService, action
 * androidx.car.app.CarAppService), проходит рукопожатие и поднимает сессию. После этого
 * навигатор шлёт нам Trip в INavigationHost.updateTrip — НЕЗАВИСИМО от того, на переднем
 * плане он или свёрнут (это и решает проблему «манёвры только в фоне»).
 *
 * Проверку хоста обходим самообъявленным разрешением android.car.permission.TEMPLATE_RENDERER
 * (бокс — обычный Android, это имя в системе никем не занято; разрешение выдаётся нам).
 *
 * Фаза 1 — только приём и лог сырого Trip (trip.toString()). Разбор полей (манёвр/дистанция/
 * полосность) и подача в конвейер — фаза 2. Поверхность/шаблоны добавим, только если без них
 * навигатор Trip не присылает.
 */
public class YangoHost {
    public static final String TAG = "GS8YangoHost";
    public static final String ACTION = "androidx.car.app.CarAppService";
    private static final int HOST_MAX_API = 6;  // макс. CarApp API level, который заявляем

    public static volatile String  state = "выкл";
    public static volatile boolean bound = false, handshakeOk = false, navStarted = false;
    public static volatile int     tripCount = 0;
    public static volatile String  lastTripText = "(ещё не приходило)";
    public static volatile String  lastErr = "";
    public static volatile String  pkg = "";

    private Context ctx;
    private volatile ICarApp app;
    private ServiceConnection conn;
    private boolean started = false;

    public synchronized void start(Context c, String navPkg) {
        if (started) return;
        ctx = c.getApplicationContext();
        pkg = navPkg;
        state = "бинд…"; lastErr = "";
        Intent i = new Intent(ACTION).setPackage(navPkg);
        conn = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n, IBinder b) {
                bound = true; state = "подключён, рукопожатие…";
                try {
                    app = ICarApp.Stub.asInterface(b);
                    app.getAppInfo(new Done("appInfo") {
                        @Override void ok(Bundleable bl) throws Exception { onAppInfo(bl); }
                    });
                } catch (Throwable t) { fail("asInterface/getAppInfo", t); }
            }
            @Override public void onServiceDisconnected(ComponentName n) {
                bound = false; handshakeOk = false; state = "сервис отвалился";
            }
        };
        try {
            boolean ok = ctx.bindService(i, conn, Context.BIND_AUTO_CREATE);
            if (!ok) state = "bindService=false (нет сервиса/видимости пакета?)";
            started = true;
        } catch (Throwable t) { fail("bindService", t); }
    }

    public synchronized void stop() {
        if (!started) return;
        try { if (conn != null && ctx != null) ctx.unbindService(conn); } catch (Throwable ignore) {}
        started = false; bound = false; handshakeOk = false; navStarted = false;
        state = "выкл"; app = null;
    }

    private void onAppInfo(Bundleable bl) throws Exception {
        AppInfo info = (AppInfo) bl.get();
        int appMin = info.getMinCarAppApiLevel();
        int appLatest = info.getLatestCarAppApiLevel();
        int ourLatest = HOST_MAX_API;
        int level = Math.max(appMin, Math.min(appLatest, ourLatest));
        state = "AppInfo api " + appMin + ".." + appLatest + " (lib " + info.getLibraryDisplayVersion()
                + "), берём " + level;
        HandshakeInfo hi = new HandshakeInfo(ctx.getPackageName(), level);
        app.onHandshakeCompleted(Bundleable.create(hi), new Done("handshake") {
            @Override void ok(Bundleable b2) throws Exception { onHandshake(); }
        });
    }

    private void onHandshake() throws Exception {
        handshakeOk = true; state = "рукопожатие ок, onAppCreate…";
        Configuration cfg = ctx.getResources().getConfiguration();
        Intent start = new Intent(ACTION).setPackage(pkg);
        app.onAppCreate(mCarHost, start, cfg, new Done("appCreate") {
            @Override void ok(Bundleable bl) throws Exception {
                app.onAppStart(new Done("appStart") {
                    @Override void ok(Bundleable b2) throws Exception {
                        app.onAppResume(new Done("appResume") {
                            @Override void ok(Bundleable b3) { state = "сессия активна, ждём Trip"; }
                        });
                    }
                });
            }
        });
    }

    // ---------------- host-side stubs ----------------

    private final ICarHost.Stub mCarHost = new ICarHost.Stub() {
        @Override public IBinder getHost(String type) {
            if ("navigation".equals(type)) return mNavHost;
            return mAppHost;                       // "app" и всё прочее
        }
        @Override public void finish() { state = "навигатор: finish()"; }
        @Override public void startCarApp(Intent i) {}
    };

    private final IAppHost.Stub mAppHost = new IAppHost.Stub() {
        @Override public void invalidate() {}
        @Override public void showToast(CharSequence text, int duration) {}
        @Override public void setSurfaceCallback(ISurfaceCallback cb) {}
        @Override public void sendLocation(Location l) {}
        @Override public void showAlert(Bundleable alert) {}
        @Override public void dismissAlert(int id) {}
        @Override public Bundleable openMicrophone(Bundleable req) { return null; }
    };

    private final INavigationHost.Stub mNavHost = new INavigationHost.Stub() {
        @Override public void navigationStarted() { navStarted = true; state = "навигация началась"; }
        @Override public void navigationEnded() { navStarted = false; state = "навигация завершена"; }
        @Override public void updateTrip(Bundleable trip) {
            tripCount++;
            try { lastTripText = String.valueOf(trip.get()); }
            catch (Throwable e) { lastTripText = "разбор Trip: " + e; }
        }
    };

    private void fail(String where, Throwable t) {
        Throwable c = t.getCause() != null ? t.getCause() : t;
        lastErr = where + ": " + c;
        state = "ошибка: " + lastErr;
        Log.w(TAG, where, t);
    }

    /** Общий IOnDoneCallback: ok() — при успехе, лог при отказе/ошибке. */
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
            Log.w(TAG, "onFailure " + tag + ": " + msg);
        }
    }
}
