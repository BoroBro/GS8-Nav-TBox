package com.gs8.navtbox;

import android.app.Notification;
import android.content.SharedPreferences;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Входное звено на боксе: читает навигационные уведомления (любого навигатора),
 * разбирает манёвр через NavParsers (профиль авто/ручной) и держит результат для
 * отправки на ГУ. Параллельно пишет сырой дамп в лог — для диагностики формата
 * (в т.ч. неизвестных навигаторов). Только чтение.
 */
public class NavNotificationListener extends NotificationListenerService {

    public static final String TAG = "GS8NavNtf";

    // живая сводка для экрана/моста
    public static volatile NavParsers.NavManeuver last;
    public static volatile String lastRawDump = "(нет навигационных уведомлений)";
    public static volatile String lastPackage = "—";
    public static volatile int count = 0;
    public static volatile long lastMs = 0;
    public static volatile boolean connected = false;

    private final SimpleDateFormat ts = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private PrintWriter out;
    private SharedPreferences prefs;

    @Override public void onListenerConnected() {
        connected = true;
        prefs = getSharedPreferences(BridgeService.PREFS, MODE_PRIVATE);
        openLog();
        line("---- слушатель подключён ----");
        StatusBarNotification[] act = getActiveNotifications();
        if (act != null) for (StatusBarNotification s : act) handle(s);
    }

    @Override public void onListenerDisconnected() { connected = false; }

    @Override public void onNotificationPosted(StatusBarNotification sbn) { handle(sbn); }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (n != null && isNav(sbn.getPackageName(), n.category) && last != null) {
            last.navigating = false;
            lastMs = 0;   // уведомление убрано: источник не должен считаться свежим
        }
    }

    private boolean isNav(String pkg, String cat) {
        if (Notification.CATEGORY_NAVIGATION.equals(cat)) return true;
        return pkg != null && (pkg.contains("yandex") || pkg.contains("yango")
                || pkg.contains("navi") || pkg.contains("maps"));
    }

    private void handle(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (n == null) return;
        String pkg = sbn.getPackageName();
        if (!isNav(pkg, n.category)) return;

        count++;
        lastPackage = pkg;
        lastMs = System.currentTimeMillis();

        NavParsers.Raw raw = new NavParsers.Raw();
        raw.pkg = pkg;
        Bundle ex = n.extras;
        if (ex != null) {
            raw.title = cs(ex.getCharSequence(Notification.EXTRA_TITLE));
            raw.text  = cs(ex.getCharSequence(Notification.EXTRA_TEXT));
            raw.sub   = cs(ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
            raw.hasCustomView = ex.getBoolean("android.contains.customView");
        }

        RemoteViews rv = null;
        try { rv = n.bigContentView; } catch (Throwable ignore) {}
        if (rv == null) { try { rv = n.contentView; } catch (Throwable ignore) {} }
        if (rv != null) {
            try {
                View root = rv.apply(getApplicationContext(), new FrameLayout(getApplicationContext()));
                walk(root, raw);
            } catch (Throwable t) {
                Log.w(TAG, "inflate: " + t);
            }
        }

        // профиль из настройки (AUTO по умолчанию)
        NavParsers.Profile forced = NavParsers.Profile.AUTO;
        try {
            String pv = prefs == null ? null : prefs.getString(BridgeService.K_NAV_PROFILE, "AUTO");
            forced = NavParsers.Profile.valueOf(pv);
        } catch (Throwable ignore) {}

        NavParsers.NavManeuver m = NavParsers.parse(raw, forced);
        last = m;

        // сырой дамп (для диагностики)
        StringBuilder sb = new StringBuilder();
        sb.append("pkg=").append(pkg).append(" id=").append(sbn.getId())
          .append(" cat=").append(n.category).append('\n');
        sb.append("title=").append(raw.title).append(" | text=").append(raw.text).append('\n');
        sb.append("customView=").append(raw.hasCustomView).append('\n');
        for (java.util.Map.Entry<String,String> e : raw.viewTexts.entrySet())
            sb.append("  TEXT [").append(e.getKey()).append("] ").append(e.getValue()).append('\n');
        for (java.util.Map.Entry<String,String> e : raw.viewIcons.entrySet())
            sb.append("  ICON [").append(e.getKey()).append("] ").append(e.getValue()).append('\n');
        sb.append("=> ").append(m.toString());
        lastRawDump = sb.toString();
        line("NAV " + m.toString());
        line(lastRawDump);
    }

    private void walk(View v, NavParsers.Raw raw) {
        String id = idName(v);
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            String s = t == null ? "" : t.toString().trim();
            if (!s.isEmpty() && !raw.viewTexts.containsKey(id)) raw.viewTexts.put(id, s);
        } else if (v instanceof ImageView) {
            Drawable d = ((ImageView) v).getDrawable();
            if (d != null && !raw.viewIcons.containsKey(id)) {
                String info = d.getIntrinsicWidth() + "x" + d.getIntrinsicHeight();
                if (BridgeService.DEBUG_ON && id.startsWith("lane")) info += " " + dumpLane(id, d);
                raw.viewIcons.put(id, info);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) walk(g.getChildAt(i), raw);
        }
    }

    private final java.util.HashMap<String, Integer> laneHash = new java.util.HashMap<>();
    private int laneSeq = 0;

    /** Отладка: класс Drawable, число непрозрачных пикселей; PNG сохраняется, когда картинка полосы изменилась. */
    private String dumpLane(String id, Drawable d) {
        try {
            int w = Math.max(1, d.getIntrinsicWidth()), h = Math.max(1, d.getIntrinsicHeight());
            android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(bm);
            d.setBounds(0, 0, w, h);
            d.draw(cv);
            int[] px = new int[w * h];
            bm.getPixels(px, 0, w, 0, 0, w, h);
            int opaque = 0;
            for (int p : px) if ((p >>> 24) > 16) opaque++;
            int hash = java.util.Arrays.hashCode(px);
            String res = d.getClass().getSimpleName() + " opaque=" + opaque + "/" + (w * h) + " h=" + Integer.toHexString(hash);
            Integer prev = laneHash.get(id);
            if (opaque > 0 && (prev == null || prev != hash)) {
                laneHash.put(id, hash);
                File dir = new File(getExternalFilesDir(null), "lanes");
                dir.mkdirs();
                File[] old = dir.listFiles();
                if (old != null && old.length > 300) {
                    java.util.Arrays.sort(old);
                    for (int i = 0; i < old.length - 300; i++) old[i].delete();
                }
                File f = new File(dir, String.format(Locale.US, "lane-%s-%05d-%s.png",
                        new SimpleDateFormat("HHmmss", Locale.US).format(new Date()), laneSeq++, id));
                java.io.FileOutputStream fo = new java.io.FileOutputStream(f);
                bm.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, fo);
                fo.close();
                res += " png=" + f.getName();
            }
            bm.recycle();
            return res;
        } catch (Throwable t) { return "dump-err:" + t; }
    }

    private String idName(View v) {
        if (v.getId() == View.NO_ID) return "no-id";
        try { return v.getResources().getResourceEntryName(v.getId()); }
        catch (Throwable t) { return "?" + v.getId(); }
    }

    private String cs(CharSequence c) { return c == null ? "" : c.toString(); }

    private void openLog() {
        if (out != null) return;
        try {
            File dir = getExternalFilesDir(null);
            if (dir != null && !dir.exists()) dir.mkdirs();
            File f = new File(dir, "navntf-" +
                    new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".log");
            out = new PrintWriter(new FileWriter(f, true), true);
            Log.i(TAG, "журнал: " + f.getAbsolutePath());
        } catch (Throwable t) { Log.w(TAG, "лог не открылся: " + t); }
    }

    private void line(String s) {
        String l = ts.format(new Date()) + "  " + s;
        Log.i(TAG, l);
        if (out != null) out.println(l);
    }
}
