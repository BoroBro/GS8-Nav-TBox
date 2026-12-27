package com.gs8.navtbox;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * Плавающая плашка поверх всех окон: режим арбитра, координаты, точность,
 * спутники и скорость. Двигается пальцем, позицию помнит между запусками.
 *
 * Живёт в BridgeService, а не в активности, — чтобы оставаться на экране,
 * когда приложение свёрнуто.
 */
public class OverlayWidget {

    private static final String TAG = "NavTBoxOverlay";
    private static final int REFRESH_MS = 500;

    private final Context mCtx;
    private final SharedPreferences mPrefs;
    private final Handler mH = new Handler(Looper.getMainLooper());

    private WindowManager mWm;
    private WindowManager.LayoutParams mLp;
    private LinearLayout mRoot;
    private TextView mMode, mCoord, mAcc, mSats, mLim;
    private GradientDrawable mBg;
    private String mSig = "";
    private boolean mShown = false;

    public OverlayWidget(Context ctx) {
        mCtx = ctx.getApplicationContext();
        mPrefs = mCtx.getSharedPreferences(BridgeService.PREFS, Context.MODE_PRIVATE);
    }

    /** Есть ли разрешение «поверх других приложений». */
    public static boolean canShow(Context c) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        return Settings.canDrawOverlays(c);
    }

    public boolean isShown() { return mShown; }

    // ------------------------------------------------------------------ показ

    @SuppressLint("ClickableViewAccessibility")
    public void show() {
        if (mShown) return;
        if (!canShow(mCtx)) {
            Log.w(TAG, "нет разрешения SYSTEM_ALERT_WINDOW");
            return;
        }
        try {
            mWm = (WindowManager) mCtx.getSystemService(Context.WINDOW_SERVICE);
            build();

            int type = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            mLp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    android.graphics.PixelFormat.TRANSLUCENT);
            mLp.gravity = Gravity.TOP | Gravity.START;
            mLp.x = mPrefs.getInt(BridgeService.K_OVL_X, 24);
            mLp.y = mPrefs.getInt(BridgeService.K_OVL_Y, 120);

            mRoot.setOnTouchListener(new Drag());
            mWm.addView(mRoot, mLp);
            mShown = true;
            mH.post(mTick);
            Log.i(TAG, "виджет показан в " + mLp.x + "," + mLp.y);
        } catch (Exception e) {
            Log.w(TAG, "show: " + e);
            mShown = false;
        }
    }

    public void hide() {
        mH.removeCallbacks(mTick);
        if (mRoot != null && mWm != null) {
            try { mWm.removeView(mRoot); } catch (Exception ignore) {}
        }
        mRoot = null;
        mShown = false;
    }

    // ------------------------------------------------------------------ вид

    private int dp(float v) { return (int) (v * mCtx.getResources().getDisplayMetrics().density + 0.5f); }

    private void build() {
        mRoot = new LinearLayout(mCtx);
        mRoot.setOrientation(LinearLayout.VERTICAL);
        mRoot.setPadding(dp(10), dp(4), dp(10), dp(4));   // 3.18: шире на ~30%, выше на ~10% относительно 3.17
        mRoot.setMinimumWidth(dp(110));

        mBg = new GradientDrawable();
        mBg.setCornerRadius(dp(9));
        mBg.setStroke(dp(1), Color.argb(120, 255, 255, 255));
        mRoot.setBackground(mBg);

        mMode  = row(16f, boldMono());   // «● МАШИНА 62 км/ч»: режим и скорость в одной строке
        mCoord = row(12f, null);
        mAcc   = row(12f, null);         // «±3.2 м · ГУ 12/20»: точность и спутники в одной строке
        mLim   = row(12f, null);         // «лимит 60 (порог 70) · камера 340 м»: что поймали с Yango (для озвучки лимита)
        mSats  = row(13f, null);         // оставлен для совместимости, не показывается
        mSats.setTextColor(Color.argb(210, 255, 255, 255));
        mSig = "";
    }

    /** Размер / прозрачность / состав — из настроек «Виджет». */
    private void applyStyle() {
        int size = mPrefs.getInt(BridgeService.K_OVL_SIZE, 1);          // 0 минимум, 1 малый, 2 средний, 3 крупный
        int alpha = mPrefs.getInt(BridgeService.K_OVL_ALPHA, 80);       // 30..100 %
        boolean coord = mPrefs.getBoolean(BridgeService.K_OVL_COORD, false);
        boolean sats = mPrefs.getBoolean(BridgeService.K_OVL_SATS, true);
        String sig = size + "/" + alpha + "/" + coord + "/" + sats;
        if (sig.equals(mSig)) return;
        mSig = sig;
        float k = size == 3 ? 1.5f : size == 2 ? 1.2f : 1f;
        mBg.setColor(Color.argb(Math.round(255 * alpha / 100f), 8, 12, 18));
        mMode.setTextSize(13f * k);
        mLim.setTextSize(11f * k); mCoord.setTextSize(11f * k); mAcc.setTextSize(11f * k); mSats.setTextSize(11f * k);
        boolean min = size == 0;
        mSats.setVisibility(View.GONE);
        mCoord.setVisibility(min || !coord ? View.GONE : View.VISIBLE);
        mAcc.setVisibility(min ? View.GONE : View.VISIBLE);   // точность и скорость показываем всегда (скорость только здесь)
        if (mWm != null && mRoot != null) { try { mWm.updateViewLayout(mRoot, mLp); } catch (Exception ignore) {} }
    }

    private android.graphics.Typeface boldMono() {
        return android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE,
                android.graphics.Typeface.BOLD);
    }

    private TextView row(float size, android.graphics.Typeface tf) {
        TextView t = new TextView(mCtx);
        t.setTextSize(size);
        t.setTextColor(Color.WHITE);
        t.setTypeface(tf != null ? tf : android.graphics.Typeface.MONOSPACE);
        t.setIncludeFontPadding(false);
        mRoot.addView(t);
        return t;
    }

    // ------------------------------------------------------------------ данные

    private final Runnable mTick = new Runnable() {
        @Override public void run() {
            if (!mShown) return;
            update();
            mH.postDelayed(this, REFRESH_MS);
        }
    };

    private void update() {
        if (mMode == null) return;
        applyStyle();

        boolean sink = BridgeService.SINK_ON;
        boolean car  = BridgeService.MOCK_ACTIVE;
        // мост кладёт фикс ГУ в нативный gps-провайдер: координаты тогда ГУ, а не бокса
        boolean bridgeOn = !car && BridgeService.GPS_SRC == BridgeService.SRC_BRIDGE
                && android.os.SystemClock.elapsedRealtime() - BridgeService.GPS_SRC_RT < 5000;

        if (!BridgeService.RUNNING) {
            mMode.setText("— СТОП —");
            mMode.setTextColor(Color.argb(255, 180, 180, 180));
        } else if (!sink && !BridgeService.SRC_ON) {
            mMode.setText("МОНИТОР");
            mMode.setTextColor(Color.argb(255, 170, 170, 170));
        } else if (!sink) {
            mMode.setText("ИСТОЧНИК");
            mMode.setTextColor(Color.argb(255, 120, 190, 255));
        } else if (car) {
            mMode.setText("●МАШИНА");
            mMode.setTextColor(Color.argb(255, 0, 230, 90));
        } else if (bridgeOn) {
            mMode.setText("●" + BridgeService.widgetSource(false, BridgeService.LOC_OUT, true));
            mMode.setTextColor(Color.argb(255, 0, 210, 200));
        } else {
            mMode.setText("●БОКС");
            mMode.setTextColor(Color.argb(255, 255, 185, 0));
        }

        // В режиме МАШИНА достоверный источник — сам пакет от ГУ.
        // Эхо собственного слушателя GPS_PROVIDER (EFF_*) приходит не на всех прошивках:
        // если слушатель не поднялся, поля остались бы пустыми при верном режиме.
        double lat, lon;
        float acc, spd;
        if (car || bridgeOn) {
            lat = BridgeService.CAR_LAT;  lon = BridgeService.CAR_LON;
            acc = BridgeService.CAR_ACC;  spd = BridgeService.CAR_SPD;
            // если пакета ещё не было — пробуем эхо
            if (lat == 0 && lon == 0) {
                lat = BridgeService.EFF_LAT; lon = BridgeService.EFF_LON;
                acc = BridgeService.EFF_ACC; spd = BridgeService.EFF_SPD;
            }
        } else {
            lat = BridgeService.EFF_LAT;  lon = BridgeService.EFF_LON;
            acc = BridgeService.EFF_ACC;  spd = BridgeService.EFF_SPD;
        }

        if (lat == 0 && lon == 0) mCoord.setText("координат нет");
        else mCoord.setText(String.format(Locale.US, "%.5f, %.5f", lat, lon));
        float wk = BridgeService.widgetSpeedKmh(HudOut.hasMeter(mCtx), spd);
        String spdTxt = wk >= 0 ? (String.format(Locale.US, "%.0f", wk) + "") : "—";
        String ld = BridgeService.limDiag(HudOut.hasMeter(mCtx));
        mLim.setText(ld);
        mLim.setVisibility(ld.isEmpty() || mPrefs.getInt(BridgeService.K_OVL_SIZE, 1) == 0 ? View.GONE : View.VISIBLE);
        mMode.setText(mMode.getText() + " " + spdTxt);   // скорость одна, рядом с режимом
        String accTxt = acc > 0 ? ("±" + String.format(Locale.US, "%.0f", acc) + "м") : "±—";

        if (HudOut.hasMeter(mCtx)) {
            // На самом ГУ "свои" спутники — это и есть спутники машины: отдельный виджет
            // "в фиксе из скольки видимых", без сравнения с боксом (Task #19).
            mAcc.setText(accTxt + (mPrefs.getBoolean(BridgeService.K_OVL_SATS, true)
                    ? String.format(Locale.US, " %d/%d", BridgeService.OWN_USED, BridgeService.OWN_VIEW) : ""));
        } else {
            // На боксе — сравнение: спутники ГУ (из пакета) vs свои спутники бокса.
            String carSats = BridgeService.CAR_SATS < 0 ? "—"
                    : BridgeService.CAR_SATS + "/" + (BridgeService.CAR_VIEW < 0 ? "?" : String.valueOf(BridgeService.CAR_VIEW));
            mAcc.setText(accTxt + (mPrefs.getBoolean(BridgeService.K_OVL_SATS, true)
                    ? String.format(Locale.US, " ГУ%s Б%d/%d", carSats, BridgeService.OWN_USED, BridgeService.OWN_VIEW) : ""));
        }
    }

    // ------------------------------------------------------------------ перенос

    private class Drag implements View.OnTouchListener {
        private int startX, startY;
        private float touchX, touchY;
        private boolean moved;

        @Override public boolean onTouch(View v, MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    startX = mLp.x; startY = mLp.y;
                    touchX = e.getRawX(); touchY = e.getRawY();
                    moved = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    int nx = startX + (int) (e.getRawX() - touchX);
                    int ny = startY + (int) (e.getRawY() - touchY);
                    if (Math.abs(nx - startX) > dp(2) || Math.abs(ny - startY) > dp(2)) moved = true;
                    mLp.x = nx; mLp.y = ny;
                    try { mWm.updateViewLayout(mRoot, mLp); } catch (Exception ignore) {}
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (moved) {
                        clamp();
                        mPrefs.edit()
                              .putInt(BridgeService.K_OVL_X, mLp.x)
                              .putInt(BridgeService.K_OVL_Y, mLp.y)
                              .apply();
                        Log.i(TAG, "позиция сохранена " + mLp.x + "," + mLp.y);
                    } else {
                        openApp();   // короткий тап -> открыть приложение
                    }
                    return true;
            }
            return false;
        }
    }

    private void openApp() {
        try {
            android.content.Intent i = new android.content.Intent(mCtx, MainActivity.class);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            mCtx.startActivity(i);
        } catch (Exception e) { Log.w(TAG, "openApp: " + e); }
    }

    /** Не даём уехать за край экрана. */
    private void clamp() {
        try {
            int sw = mCtx.getResources().getDisplayMetrics().widthPixels;
            int sh = mCtx.getResources().getDisplayMetrics().heightPixels;
            int w = mRoot.getWidth() > 0 ? mRoot.getWidth() : dp(150);
            int h = mRoot.getHeight() > 0 ? mRoot.getHeight() : dp(80);
            int margin = dp(4);
            if (mLp.x < margin) mLp.x = margin;
            if (mLp.y < margin) mLp.y = margin;
            if (mLp.x > sw - w - margin) mLp.x = Math.max(margin, sw - w - margin);
            if (mLp.y > sh - h - margin) mLp.y = Math.max(margin, sh - h - margin);
            mWm.updateViewLayout(mRoot, mLp);
        } catch (Exception ignore) {}
    }
}
