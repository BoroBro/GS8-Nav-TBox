package com.gs8.navtbox;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Источник манёвров по СКРИНШОТУ (CV). Под root снимает экран бокса, распознаёт панель Yango
 * через {@link NavVision} и кладёт результат в {@link #last}/{@link #lastMs}, после чего пинает
 * {@link BridgeService#pushNavNow()}.
 *
 * Приоритет: когда панель видна — это основной источник; когда карты свёрнуты/перекрыты и панели
 * нет, last протухает и freshestManeuver() падает на фоновые ридеры (нотификации/accessibility).
 */
public class ScreenNavReader {
    public static final String TAG = "GS8ScreenNav";

    public static volatile NavParsers.NavManeuver last = null;
    public static volatile long   lastMs = 0;         // когда CV увидел панель (System.currentTimeMillis)
    public static volatile String lastLimit = "?";    // ограничение скорости с карты Yango (для HUD, п.3)
    public static volatile String status = "выкл";
    public static volatile int    frames = 0;
    public static volatile long   lastProcMs = 0;     // сколько занял разбор последнего кадра, мс

    private static volatile boolean running = false;
    private static Thread thread;
    private static long intervalMs = 500;

    // шаблоны (грузятся один раз из assets/nav_templates)
    private static List<NavVision.Tmpl> arrows, lanes;
    private static boolean[][][] digM, digB;
    private static boolean[][] uMm, uMkm, uBm, uBkm;
    private static volatile boolean loaded = false;

    public static synchronized void start(Context ctx) {
        if (running) return;
        try { if (!loaded) loadTemplates(ctx.getApplicationContext().getAssets()); }
        catch (Throwable t) { status = "ошибка шаблонов: " + t; Log.e(TAG, "load", t); return; }
        running = true;
        thread = new Thread(new Runnable() { public void run() { loop(); } }, "gs8-screen-cv");
        thread.setDaemon(true);
        thread.start();
        status = "включён";
        Log.i(TAG, "ScreenNavReader запущен (шаблонов: arrows=" + arrows.size() + " lanes=" + lanes.size() + ")");
    }

    public static synchronized void stop() {
        running = false;
        last = null; lastMs = 0;
        status = "выкл";
    }

    public static boolean isRunning() { return running; }

    private static void loop() {
        while (running) {
            long t0 = SystemClock.elapsedRealtime();
            try {
                Bitmap bm = grabScreen();
                if (bm != null) {
                    int w = bm.getWidth(), h = bm.getHeight();
                    int[] px = new int[w * h];
                    bm.getPixels(px, 0, w, 0, 0, w, h);
                    bm.recycle();
                    NavVision.Result r = NavVision.recognize(px, w, h, arrows, lanes, digM, digB, uMm, uMkm, uBm, uBkm);
                    frames++;
                    long now = System.currentTimeMillis();
                    if (r.ok() && r.distMeters() >= 0) {
                        NavParsers.NavManeuver m = new NavParsers.NavManeuver();
                        m.navigating = true;
                        m.tbt = r.tbt;
                        m.distMeters = r.distMeters();
                        m.maneuverText = r.maneuver;
                        m.hasIcon = r.tbt > 0;
                        m.sourcePkg = "screen-cv";
                        m.profile = "CV";
                        last = m; lastMs = now; lastLimit = r.limit;
                        status = "манёвр: " + r;
                        BridgeService svc = BridgeService.INSTANCE;
                        if (svc != null) svc.pushNavNow();
                    } else {
                        status = "панель не видна (" + r.type + ")";
                        // last не трогаем — протухнет, тогда сработает фолбэк на фон
                    }
                } else {
                    status = "screencap пуст";
                }
            } catch (Throwable t) {
                status = "ошибка кадра: " + t;
                Log.w(TAG, "frame", t);
            }
            long dt = SystemClock.elapsedRealtime() - t0;
            lastProcMs = dt;
            long sleep = intervalMs - dt;
            if (sleep > 40) { try { Thread.sleep(sleep); } catch (InterruptedException e) { return; } }
        }
    }

    /** Снимок экрана под root (PNG в stdout → Bitmap). */
    private static Bitmap grabScreen() throws Exception {
        Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "screencap -p"});
        ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 20);
        InputStream is = p.getInputStream();
        byte[] buf = new byte[65536]; int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        p.waitFor();
        byte[] png = bos.toByteArray();
        if (png.length < 100) return null;
        return BitmapFactory.decodeByteArray(png, 0, png.length);
    }

    // ---------------- загрузка шаблонов ----------------
    private static void loadTemplates(AssetManager am) throws Exception {
        arrows = new ArrayList<>(); lanes = new ArrayList<>();
        digM = new boolean[10][][]; digB = new boolean[10][][];
        String[] files = am.list("nav_templates");
        if (files == null || files.length == 0) throw new Exception("assets/nav_templates пуст");
        for (String f : files) {
            if (!f.endsWith(".png")) continue;
            boolean[][] m = loadMask(am, "nav_templates/" + f);
            String name = f.substring(0, f.length() - 4);
            if (name.startsWith("arrow__"))      arrows.add(new NavVision.Tmpl(name.substring(7), m));
            else if (name.startsWith("lane__"))  lanes.add(new NavVision.Tmpl(name.substring(6), m));
            else if (name.startsWith("digM__"))  digM[Integer.parseInt(name.substring(6))] = m;
            else if (name.startsWith("digB__"))  digB[Integer.parseInt(name.substring(6))] = m;
            else if (name.equals("unitM__m"))    uMm = m;
            else if (name.equals("unitM__km"))   uMkm = m;
            else if (name.equals("unitB__m"))    uBm = m;
            else if (name.equals("unitB__km"))   uBkm = m;
        }
        if (arrows.isEmpty() || lanes.isEmpty() || uMm == null || uMkm == null || uBm == null || uBkm == null)
            throw new Exception("не все шаблоны загрузились");
        for (int d = 0; d < 10; d++) if (digM[d] == null || digB[d] == null) throw new Exception("нет цифры " + d);
        loaded = true;
    }

    private static boolean[][] loadMask(AssetManager am, String path) throws Exception {
        InputStream is = am.open(path);
        Bitmap b = BitmapFactory.decodeStream(is);
        is.close();
        int W = b.getWidth(), H = b.getHeight();
        boolean[][] m = new boolean[H][W];
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) m[y][x] = (b.getPixel(x, y) & 0xFF) > 127;
        b.recycle();
        return m;
    }
}
