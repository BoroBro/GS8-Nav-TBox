package com.gs8.navtbox;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.util.Log;

import com.zhonghong.navi_client.INaviStateInterface;

/**
 * Сторож штатной навигации (сторона ГУ). Пока включён вывод манёвров на HUD из бокса,
 * штатная «Карта» не должна вести маршрут — иначе она кормит приборку параллельно с нами
 * и поля конфликтуют. Биндимся к ZHLauncher (exported, без permission), узнаём
 * isNavigationRunning() и при необходимости гасим ведение командой stopNavigation (10046).
 *
 * Это не «запрет запуска приложения» (без рута нельзя), а подавление ВЕДЕНИЯ: как только
 * штатная навигация стартует — мы её останавливаем. Для приборки эффект тот же.
 */
public class StockNavGuard {

    private static final String TAG = "GS8StockGuard";
    private static final String PKG = "com.zhonghong.launcher";
    private static final String ACTION = "com.zhonghong.navi_client_action";
    private static final int CMD_STOP_NAVIGATION = 10046;

    public static volatile boolean bound = false;
    public static volatile int stopped = 0;

    private INaviStateInterface mI;
    private Context mCtx;
    private boolean mBinding = false;

    public void bind(Context c) {
        mCtx = c.getApplicationContext();
        if (mBinding || mI != null) return;
        mBinding = true;
        try {
            Intent i = new Intent(ACTION).setPackage(PKG);
            mCtx.bindService(i, mConn, Context.BIND_AUTO_CREATE);
        } catch (Exception e) { Log.w(TAG, "bind: " + e); mBinding = false; }
    }

    private final ServiceConnection mConn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n, IBinder b) {
            mI = INaviStateInterface.Stub.asInterface(b); bound = true;
            Log.i(TAG, "привязан к ZHLauncher");
        }
        @Override public void onServiceDisconnected(ComponentName n) { mI = null; bound = false; }
    };

    public boolean isRunning() {
        if (mI == null) return false;
        try { return mI.isNavigationRunning(); } catch (Exception e) { return false; }
    }

    /** Останавливает штатное ведение. */
    public void stop(Context c) {
        try {
            c.startService(new Intent(ACTION).setPackage(PKG).putExtra("cmd", CMD_STOP_NAVIGATION));
            stopped++;
        } catch (Exception e) { Log.w(TAG, "stop: " + e); }
    }

    public void unbind() {
        try { if (mCtx != null) mCtx.unbindService(mConn); } catch (Exception ignore) {}
        mI = null; bound = false; mBinding = false;
    }
}
