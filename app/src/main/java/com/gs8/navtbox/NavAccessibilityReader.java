package com.gs8.navtbox;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Display;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.Executor;

import java.util.ArrayList;
import java.util.List;

/**
 * Второй, ПЕРЕДНЕПЛАНОВЫЙ источник манёвров (на боксе). Уведомление навигатора живёт
 * только пока приложение свёрнуто; как только пользователь смотрит на карту — оно
 * пропадает, и NavNotificationListener «сохнет». AccessibilityService же срабатывает
 * на изменения видимого экрана: читаем карточку манёвра прямо с переднего плана.
 *
 * Разбор — через NavParsers.fromScreen (эвристика по текстам/contentDescription).
 * Плюс всегда держим компактный дамп дерева узлов: если карточка нарисована не вьюхами,
 * а канвасом/GL — дамп будет пустой/без стрелки, и мы это сразу увидим в машине.
 * Только чтение, ничего не нажимаем.
 */
public class NavAccessibilityReader extends AccessibilityService {

    public static final String TAG = "GS8NavAcc";

    public static volatile boolean connected = false;
    public static volatile NavParsers.NavManeuver last;
    public static volatile long   lastMs = 0;
    public static volatile int    count = 0;
    public static volatile String lastPackage = "—";
    public static volatile int    lastNodes = 0;
    public static volatile String lastTreeDump = "(карточка ещё не прочитана)";

    // ——— сбор кадров экрана (диагностика скриншот-пути) ———
    public static volatile int    capOk = 0, capErr = 0;
    public static volatile String capLast = "—";
    public static volatile long   capLastMs = 0;
    private HandlerThread mCapHt;
    private Handler mCapH;
    private int mCapSeq = 0;
    private volatile boolean mCapBusy = false;
    private static final long CAP_INTERVAL_MS = 1200;

    private SharedPreferences prefs;
    private long lastProc = 0;

    @Override protected void onServiceConnected() {
        connected = true;
        prefs = getSharedPreferences(BridgeService.PREFS, MODE_PRIVATE);
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) info = new AccessibilityServiceInfo();
            info.eventTypes = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    | AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
            info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            info.notificationTimeout = 200;
            setServiceInfo(info);
        } catch (Throwable t) { Log.w(TAG, "setServiceInfo: " + t); }
        Log.i(TAG, "accessibility подключён");
        startCapture();
    }

    @Override public void onInterrupt() {}

    @Override public void onDestroy() {
        connected = false;
        if (mCapH != null) mCapH.removeCallbacksAndMessages(null);
        if (mCapHt != null) { mCapHt.quitSafely(); mCapHt = null; }
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null) return;
        CharSequence pcs = e.getPackageName();
        String pkg = pcs == null ? "" : pcs.toString();
        if (!NavParsers.isNavPackage(pkg)) return;

        long now = SystemClock.elapsedRealtime();
        if (now - lastProc < 350) return;   // карта «дёргает» content-changed часто — троттлим
        lastProc = now;

        AccessibilityNodeInfo root = null;
        try { root = getRootInActiveWindow(); } catch (Throwable ignore) {}
        if (root == null) { try { root = e.getSource(); } catch (Throwable ignore) {} }
        if (root == null) return;

        List<String> texts = new ArrayList<>();
        List<String> descs = new ArrayList<>();
        StringBuilder dump = new StringBuilder();
        int[] budget = new int[]{600};
        try { collect(root, texts, descs, dump, 0, budget); }
        catch (Throwable t) { Log.w(TAG, "walk: " + t); }

        NavParsers.Profile forced = NavParsers.Profile.AUTO;
        try {
            String pv = prefs == null ? null : prefs.getString(BridgeService.K_NAV_PROFILE, "AUTO");
            if (pv != null) forced = NavParsers.Profile.valueOf(pv);
        } catch (Throwable ignore) {}

        NavParsers.NavManeuver m = NavParsers.fromScreen(texts, descs, pkg, forced);
        // 3.20+: активное окно должно быть самим навигатором, иначе читаем чужой экран и приписываем его Yango
        CharSequence rp = root.getPackageName();
        if (rp == null || !pkg.equals(rp.toString())) m.navigating = false;
        last = m;
        lastMs = System.currentTimeMillis();
        count++;
        lastPackage = pkg;
        lastNodes = 600 - budget[0];

        StringBuilder head = new StringBuilder();
        head.append("pkg=").append(pkg).append(" узлов=").append(lastNodes)
            .append("\n=> ").append(m.toString()).append('\n');
        String body = dump.toString();
        if (body.length() > 1800) body = body.substring(0, 1800) + "…(обрезано)";
        lastTreeDump = head.append(body).toString();
    }

    private void collect(AccessibilityNodeInfo n, List<String> texts, List<String> descs,
                         StringBuilder dump, int depth, int[] budget) {
        if (n == null || budget[0] <= 0 || depth > 40) return;
        budget[0]--;
        CharSequence t = n.getText();
        CharSequence d = n.getContentDescription();
        String ts = t == null ? "" : t.toString().trim();
        String ds = d == null ? "" : d.toString().trim();
        String id = null;
        try { id = n.getViewIdResourceName(); } catch (Throwable ignore) {}
        if (!ts.isEmpty()) texts.add(ts);
        if (!ds.isEmpty()) descs.add(ds);
        if (!ts.isEmpty() || !ds.isEmpty()) {
            dump.append(leaf(id)).append(' ').append(ts);
            if (!ds.isEmpty()) dump.append(" {cd:").append(ds).append('}');
            dump.append('\n');
        }
        int cc = n.getChildCount();
        for (int i = 0; i < cc; i++) {
            AccessibilityNodeInfo c = null;
            try { c = n.getChild(i); } catch (Throwable ignore) {}
            if (c != null) collect(c, texts, descs, dump, depth + 1, budget);
        }
    }

    // ===== захват экрана: раз в ~1.2с снимаем кадр и шлём на ГУ (только диагностика) =====
    private void startCapture() {
        if (mCapHt != null) return;
        mCapHt = new HandlerThread("gs8-screencap");
        mCapHt.start();
        mCapH = new Handler(mCapHt.getLooper());
        mCapH.postDelayed(mCapTick, 1500);
    }

    private final Runnable mCapTick = new Runnable() { public void run() {
        try { tickCapture(); } catch (Throwable t) { capErr++; capLast = "tick: " + t; }
        if (mCapH != null) mCapH.postDelayed(this, CAP_INTERVAL_MS);
    }};

    private void tickCapture() {
        if (!BridgeService.SCAP_ON) return;
        if (Build.VERSION.SDK_INT < 30) { capLast = "нужен Android 11+"; return; }
        if (mCapBusy) return;
        mCapBusy = true;
        final Executor ex = new Executor() { public void execute(Runnable r) { if (mCapH != null) mCapH.post(r); } };
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, ex, new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult res) {
                    try { handleShot(res); } catch (Throwable t) { capErr++; capLast = "shot: " + t; }
                    finally { mCapBusy = false; }
                }
                @Override public void onFailure(int err) {
                    mCapBusy = false;
                    if (err == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) return;
                    capErr++; capLast = "fail=" + err;
                }
            });
        } catch (Throwable t) { mCapBusy = false; capErr++; capLast = "call: " + t; }
    }

    private void handleShot(ScreenshotResult res) {
        if (Build.VERSION.SDK_INT < 30) return;
        HardwareBuffer hb = null; Bitmap hw = null, sw = null, small = null;
        try {
            hb = res.getHardwareBuffer();
            ColorSpace cs = res.getColorSpace();
            hw = Bitmap.wrapHardwareBuffer(hb, cs);
            if (hw == null) { capErr++; capLast = "wrap=null"; return; }
            sw = hw.copy(Bitmap.Config.ARGB_8888, false);
        } finally {
            if (hw != null) hw.recycle();
            if (hb != null) try { hb.close(); } catch (Throwable ignore) {}
        }
        if (sw == null) { capErr++; capLast = "copy=null"; return; }
        int w = sw.getWidth(), h = sw.getHeight();
        if (w <= 0 || h <= 0) { sw.recycle(); return; }
        int tw = 960;
        int th = (int) ((long) h * tw / w);
        small = Bitmap.createScaledBitmap(sw, tw, th, true);
        sw.recycle();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        small.compress(Bitmap.CompressFormat.JPEG, 70, bos);
        small.recycle();
        byte[] jpg = bos.toByteArray();
        int seq = ++mCapSeq;
        BridgeService bs = BridgeService.INSTANCE;
        if (bs != null) bs.sendFrame(jpg, seq, tw, th);
        capOk++; capLastMs = System.currentTimeMillis();
        capLast = "кадр #" + seq + " " + tw + "x" + th + " " + (jpg.length / 1024) + "КБ";
    }

    private String leaf(String id) {
        if (id == null) return "·";
        int s = id.indexOf('/');
        return "[" + (s >= 0 ? id.substring(s + 1) : id) + "]";
    }
}
