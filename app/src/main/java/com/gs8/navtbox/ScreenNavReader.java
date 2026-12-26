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
    public static volatile long lastLimitMs = 0;
    /** Лимит с экрана Yango, км/ч; 0 — не виден/устарел (старше 8 с). */
    public static int limitKmh() {
        if (lastLimitMs == 0 || System.currentTimeMillis() - lastLimitMs > 8000) return 0;
        try { int v = Integer.parseInt(lastLimit); return v >= 10 && v <= 140 ? v : 0; } catch (Exception e) { return 0; }
    }
    public static volatile String lastLimit = "?";    // ограничение скорости с карты Yango (для HUD, п.3)
    public static volatile String status = "выкл";
    public static volatile int    frames = 0;
    public static volatile long   lastProcMs = 0;     // сколько занял разбор последнего кадра, мс

    private static volatile boolean running = false;
    private static Thread thread;
    private static long intervalMs = 500;          // базовый период (близкий манёвр, метры)
    private static final long INTERVAL_STOPPED_MS  = 3000;  // машина стоит дольше STOP_HOLD_MS
    private static final long INTERVAL_NO_ROUTE_MS = 5000;  // в Yango давно не видно панели навигации вообще
    private static final long DIST_TIER_NEAR_M  = 300;      // <300 м — полная частота (вот-вот исполнять)
    private static final long DIST_TIER_MID_M   = 1000;     // 300..1000 м — раз в секунду
    private static final long INTERVAL_MID_MS   = 1000;
    private static final long INTERVAL_FAR_MS   = 2500;     // >=1 км — редко, дистанция ещё велика
    private static final long NO_ROUTE_HOLD_MS  = 10000;    // сколько ждём перед тем как счесть "маршрута нет"
    private static final float STOP_SPD_MS = 0.4f;          // порог "стоим", м/с (~1.4 км/ч)
    private static final long  STOP_HOLD_MS = 3000;         // держим скорость=0 это время, прежде чем сбавить темп
    private static volatile long mMovingSinceMs = 0;        // когда в последний раз видели движение (0 = давно)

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

    /**
     * Снимок экрана (screencap под root) — самая тяжёлая операция в приложении (процесс su+screencap,
     * декодирование PNG, разбор кадра шаблонами) и, судя по нагреву бокса (~75°), основной источник
     * постоянной загрузки CPU. Пока машина реально стоит, манёвр физически не может поменяться
     * (дистанция не убывает) — сканировать в это время с той же частотой, что и на ходу, смысла нет.
     * Поэтому при устойчивом нуле скорости снижаем частоту в разы; как только поехали — сразу назад.
     */
    /** Частота по дистанции до манёвра: на километровых отрезках нет смысла снимать так же часто,
     *  как при исполнении поворота через 20-100 м — там решает каждая сотня миллисекунд, здесь нет. */
    private static long distanceTierMs() {
        NavParsers.NavManeuver m = last;
        if (m == null || m.distMeters < 0) return intervalMs;  // манёвр неизвестен — не рискуем, быстро
        int d = m.distMeters;
        if (d < DIST_TIER_NEAR_M) return intervalMs;
        if (d < DIST_TIER_MID_M)  return INTERVAL_MID_MS;
        return INTERVAL_FAR_MS;
    }

    private static long effectiveIntervalMs() {
        long base = baseIntervalMs();
        if (!BridgeService.X_FASTSCAN) return base;
        // Опыт x_fastscan: у манёвра чаще. <=250 м — без паузы (темп задаёт сам screencap), и на светофоре не реже 1 с:
        // на стоянке Yango выравнивается по GPS, а 3 с паузы задерживали подтяжку дистанции.
        NavParsers.NavManeuver m = last;
        if (m != null && m.distMeters >= 0 && m.distMeters <= 250 && base < INTERVAL_NO_ROUTE_MS) {
            return base >= INTERVAL_STOPPED_MS ? 1000 : 150;
        }
        return base;
    }

    private static long baseIntervalMs() {
        long now = SystemClock.elapsedRealtime();
        long nowWall = System.currentTimeMillis();

        // 1. В Yango давно не видно панели навигации вообще — маршрута, скорее всего, просто нет
        //    (едем без маршрута). Снимать экран ради этого на полной частоте незачем — изредка
        //    проверяем, не появился ли маршрут, и тут же возвращаемся к обычному темпу, как появится.
        boolean noRoute = (lastMs == 0) || (nowWall - lastMs) > NO_ROUTE_HOLD_MS;
        if (noRoute) return INTERVAL_NO_ROUTE_MS;

        // 2. Скорость машины
        float spd = BridgeService.CAR_SPD;               // м/с, на боксе обновляется из GB2-пакетов ГУ; -1 = нет данных
        long pktAge = (BridgeService.LAST_PKT_MS == 0) ? Long.MAX_VALUE : (now - BridgeService.LAST_PKT_MS);
        boolean haveFreshSpeed = spd >= 0f && pktAge < 3000;
        if (!haveFreshSpeed || spd > STOP_SPD_MS) {
            // нет свежих данных о скорости (например, оборвалась связь с ГУ) — не рискуем по скорости,
            // но частоту всё равно подстраиваем под дистанцию до манёвра; либо реально едем — тоже по дистанции.
            mMovingSinceMs = now;
            return distanceTierMs();
        }
        // сюда попадаем только когда точно знаем: скорость свежая и около нуля
        if (mMovingSinceMs == 0) mMovingSinceMs = now;
        boolean longStopped = (now - mMovingSinceMs) > STOP_HOLD_MS;
        return longStopped ? INTERVAL_STOPPED_MS : distanceTierMs();
    }

    private static void loop() {
        while (running) {
            long t0 = SystemClock.elapsedRealtime();
            long curInterval = effectiveIntervalMs();
            try {
                NavVision.READ_LIMIT = BridgeService.limitWanted();   // знак лимита читаем, только пока нужна озвучка
                Bitmap bm = grabScreen();
                if (bm != null) {
                    int w = bm.getWidth(), h = bm.getHeight();
                    int[] px = new int[w * h];
                    // 3.17: забираем только зону манёвров (лево-верх); остальной экран не читаем.
                    // Если включён опытный READ_LIMIT — читаем весь кадр, как раньше.
                    if (NavVision.READ_LIMIT) bm.getPixels(px, 0, w, 0, 0, w, h);
                    else bm.getPixels(px, 0, w, 0, 0, (int)(w * NavVision.ZONE_W), (int)(h * NavVision.ZONE_H));
                    bm.recycle();
                    NavVision.Result r = NavVision.recognize(px, w, h, arrows, lanes, digM, digB, uMm, uMkm, uBm, uBkm);
                    frames++;
                    if (NavVision.READ_LIMIT && !"?".equals(r.limit)) { lastLimit = r.limit; lastLimitMs = System.currentTimeMillis(); }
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
                        last = m; lastMs = now;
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
            long sleep = curInterval - dt;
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
