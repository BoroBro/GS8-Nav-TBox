package com.gs8.navtbox;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Управление настройками ГУ с бокса, протокол CFG1 (UDP 50510). Описание: docs/cfg1-remote-control.md.
 * Простой обмен без защиты (решение Alex): на ГУ команды принимаются, только если включён режим
 * «Управление с бокса». Набор ключей и диапазоны из CfgSchema нужны для экранов и защиты от мусора, а не как безопасность.
 * Пакет: CFG1,TYPE,id,body. GET → SNAP; SET → ACK. Не затрагивает GB2/NV1: отдельный порт и поток.
 */
public final class RemoteCfg {
    private RemoteCfg() {}
    private static final String TAG = "NavTBox.Cfg";
    public static final int PORT = 50510;
    public static final int SCHEMA = 11;   // 11: + tts_sel, tts_m_*. 10: + tts_vol, tts_alert. 9: + tts_cam_only, tts_cam_win, tts_cam_w30/w50/w70, tts_cam_reach_s. 8: + tts_lim_on, tts_over_on, tts_over_margin, tts_over_gap_s. 7: + tts_lead_m. 6: + x_snapofs. 5: + x_fastscan. 4: + x_snapmove. 3: + x_snapdn. 2: + x_near1m, x_icmspd. Менять при каждом изменении CfgSchema.ALL

    public static final String K_REMOTE_ON = "cfg_remote_on";   // ГУ: режим «Управление с бокса»
    public static final String K_BOX_USE = "cfg_box_use";       // бокс: канал к ГУ включён (после первого открытия панели «ГУ»)
    public static final String K_REV = "cfg_rev";               // ГУ: ревизия настроек
    public static final String K_SNAP = "cfg_snap";             // ГУ: снимок на момент последней ревизии
    public static final String K_CACHE = "cfg_cache";           // бокс: последний снимок ГУ
    public static final String K_QUEUE = "cfg_queue";           // бокс: очередь правок k=v;k=v
    public static final String K_QUEUE_TS = "cfg_queue_ts";     // бокс: время первой правки в очереди

    private static final long QUEUE_TTL_MS = 24L * 3600 * 1000;
    private static final long LINK_OK_MS = 7000;

    private static final Object LOCK = new Object();
    private static final SecureRandom RND = new SecureRandom();
    private static volatile Context sCtx;
    private static volatile SharedPreferences sPrefs;
    private static volatile boolean sGu;
    private static volatile Runnable sReload;
    private static volatile DatagramSocket sSock;
    private static volatile Thread sThread;
    private static volatile boolean sRun;

    // состояние для UI
    public static volatile long GU_LAST_CMD_MS = 0;       // ГУ: когда принято последнее удалённое изменение
    public static volatile String GU_LAST_KEYS = "";
    public static volatile long GU_LINK_MS = 0;           // ГУ: elapsedRealtime последнего пакета от бокса
    public static volatile long BOX_LINK_MS = 0;          // бокс: elapsedRealtime последнего ответа ГУ
    public static volatile String BOX_NOTICE = "";        // сообщение пользователю (конфликт, отклонено, очередь сброшена)
    private static final Map<String, String> sCache = new LinkedHashMap<String, String>();
    private static final Map<String, String> sQueue = new LinkedHashMap<String, String>();
    private static final Map<String, String> sInFlight = new HashMap<String, String>();
    private static final Map<String, String> sRej = new HashMap<String, String>();
    private static volatile long sCacheTs = 0, sRev = -1, sLastTx = 0;
    private static volatile String sGuVer = "", sInFlightId = "";
    private static volatile int sGuSchema = 0;

    /** Нужен ли сервису работать ради канала (чтобы он не остановился, если всё остальное выключено). */
    public static boolean wantRun(SharedPreferences p, boolean gu) {
        return p.getBoolean(gu ? K_REMOTE_ON : K_BOX_USE, false);
    }

    /** ГУ: настройки заблокированы, ими управляет бокс. */
    public static boolean locked(SharedPreferences p) { return p.getBoolean(K_REMOTE_ON, false); }

    public static void start(Context c, SharedPreferences p, boolean gu, Runnable reload) {
        sCtx = c.getApplicationContext(); sPrefs = p; sGu = gu; sReload = reload;
        if (!wantRun(p, gu)) { stop(); return; }
        if (sRun && sThread != null && sThread.isAlive()) return;
        if (!gu) loadBoxState();
        sRun = true;
        sThread = new Thread(new Runnable() { public void run() { loop(); } }, "navtbox-cfg1");
        sThread.start();
    }

    public static void stop() {
        sRun = false;
        DatagramSocket s = sSock;
        if (s != null) { try { s.close(); } catch (Exception ignore) {} }
        sSock = null;
    }

    // ---------------------------------------------------------------- бокс: действия из UI

    public static boolean boxLinked() { return BOX_LINK_MS > 0 && SystemClock.elapsedRealtime() - BOX_LINK_MS < LINK_OK_MS; }
    public static boolean guLinked() { return GU_LINK_MS > 0 && SystemClock.elapsedRealtime() - GU_LINK_MS < LINK_OK_MS; }
    public static long boxCacheAgeMs() { return sCacheTs == 0 ? -1 : System.currentTimeMillis() - sCacheTs; }
    public static String boxGuVersion() { return sGuVer; }
    public static boolean boxSchemaMismatch() { return sGuSchema != 0 && sGuSchema != SCHEMA; }
    public static boolean boxHasData() { synchronized (LOCK) { return !sCache.isEmpty(); } }

    /** Значение для показа на боксе: правка в очереди, иначе последнее известное с ГУ, иначе null. */
    public static String boxValue(String key) {
        synchronized (LOCK) { String q = sQueue.get(key); return q != null ? q : sCache.get(key); }
    }
    public static boolean boxPending(String key) { synchronized (LOCK) { return sQueue.containsKey(key); } }
    public static int boxQueueSize() { synchronized (LOCK) { return sQueue.size(); } }
    public static String boxRejected(String key) { synchronized (LOCK) { return sRej.get(key); } }

    /** Правка с бокса: сразу в очередь, уйдёт при ближайшем тике (или когда вернётся связь). */
    public static void boxSet(String key, String val) {
        CfgSchema.Def d = CfgSchema.find(key);
        if (d == null || CfgSchema.validate(d, val) != null) return;
        SharedPreferences p = sPrefs;
        synchronized (LOCK) {
            if (sQueue.isEmpty() && p != null) p.edit().putLong(K_QUEUE_TS, System.currentTimeMillis()).apply();
            sQueue.put(key, val); sRej.remove(key);
            if (sQueue.size() > 20) sQueue.remove(sQueue.keySet().iterator().next());
            saveQueue();
        }
        sLastTx = 0;
    }

    // ---------------------------------------------------------------- цикл

    private static void loop() {
        DatagramSocket s = null;
        try {
            s = new DatagramSocket(null);
            s.setReuseAddress(true);
            s.bind(new java.net.InetSocketAddress(PORT));
            s.setSoTimeout(1000);
            sSock = s;
            byte[] buf = new byte[2048];
            int burst = 0; long burstT = 0;
            while (sRun) {
                try {
                    DatagramPacket pk = new DatagramPacket(buf, buf.length);
                    s.receive(pk);
                    long now = SystemClock.elapsedRealtime();
                    if (now - burstT > 1000) { burstT = now; burst = 0; }
                    if (++burst > 20) continue;   // не более 20 пакетов в секунду
                    String str = new String(pk.getData(), 0, pk.getLength(), "UTF-8");
                    if (sGu) handleGu(s, pk, str); else handleBox(str);
                } catch (java.net.SocketTimeoutException te) { /* тик */ }
                catch (Exception e) { if (sRun) Log.w(TAG, "rx: " + e); }
                if (!sGu) { try { boxTick(s); } catch (Exception e) { Log.w(TAG, "tick: " + e); } }
            }
        } catch (Exception e) { Log.w(TAG, "cfg loop: " + e); }
        finally {
            if (s != null) { try { s.close(); } catch (Exception ignore) {} }
            sSock = null; sRun = false;
        }
    }

    // ---------------------------------------------------------------- ГУ: приём

    private static void handleGu(DatagramSocket s, DatagramPacket pk, String str) throws Exception {
        SharedPreferences p = sPrefs;
        if (p == null || !p.getBoolean(K_REMOTE_ON, false)) return;
        String[] f = str.split(",", 4);
        if (f.length != 4 || !"CFG1".equals(f[0])) return;
        String type = f[1], id = f[2], body = f[3];
        GU_LINK_MS = SystemClock.elapsedRealtime();

        String snap = CfgSchema.snapshot(p);
        long rev = p.getLong(K_REV, 0);
        if (!snap.equals(p.getString(K_SNAP, ""))) {   // меняли вручную (до включения режима): новая ревизия
            rev++; p.edit().putLong(K_REV, rev).putString(K_SNAP, snap).apply();
        }
        if ("GET".equals(type)) {
            reply(s, pk, "SNAP", id, SCHEMA + "|" + appVer() + "|" + rev + "|" + snap);
        } else if ("SET".equals(type)) {
            String[] sb = body.split("\\|", 2);
            long base; try { base = Long.parseLong(sb[0]); } catch (Exception e) { return; }
            if (base != rev) { reply(s, pk, "ACK", id, "conflict|" + rev + "||" + snap); return; }
            String pairs = sb.length > 1 ? sb[1] : "";
            StringBuilder rej = new StringBuilder(), okk = new StringBuilder();
            SharedPreferences.Editor e = p.edit();
            for (String kv : pairs.split(";")) {
                if (kv.isEmpty()) continue;
                int i = kv.indexOf('=');
                String k = i < 0 ? kv : kv.substring(0, i), v = i < 0 ? "" : kv.substring(i + 1);
                CfgSchema.Def d = CfgSchema.find(k);
                String why = d == null ? "unknown" : CfgSchema.validate(d, v);
                if (why == null && BridgeService.K_SPEED_SOURCE.equals(k) && "AUTO_CAN".equals(v) && !CanBridge.hasCanService(sCtx)) why = "unsupported";
                if (why != null) { if (rej.length() > 0) rej.append(';'); rej.append(k).append(':').append(why); continue; }
                CfgSchema.write(e, d, v);
                if (okk.length() > 0) okk.append(';'); okk.append(k);
            }
            long newRev = rev;
            if (okk.length() > 0) {
                newRev = rev + 1;
                e.putLong(K_REV, newRev).apply();
                p.edit().putString(K_SNAP, CfgSchema.snapshot(p)).apply();
                GU_LAST_CMD_MS = System.currentTimeMillis(); GU_LAST_KEYS = okk.toString();
                Runnable r = sReload; if (r != null) r.run();
            }
            reply(s, pk, "ACK", id, (okk.length() > 0 ? "ok" : "denied") + "|" + newRev + "|" + rej + "|" + CfgSchema.snapshot(p));
        }
    }

    private static void reply(DatagramSocket s, DatagramPacket to, String type, String id, String body) throws Exception {
        byte[] out = ("CFG1," + type + "," + id + "," + body).getBytes("UTF-8");
        s.send(new DatagramPacket(out, out.length, to.getSocketAddress()));
    }

    // ---------------------------------------------------------------- бокс: клиент

    private static InetAddress guAddr() {
        String a = BridgeService.HU_ADDR;
        if (a == null || a.isEmpty()) a = BridgeService.PEER;
        if (a == null || a.isEmpty()) return null;
        try { return InetAddress.getByName(a); } catch (Exception e) { return null; }
    }

    private static void send(DatagramSocket s, InetAddress to, String type, String id, String body) throws Exception {
        byte[] out = ("CFG1," + type + "," + id + "," + body).getBytes("UTF-8");
        s.send(new DatagramPacket(out, out.length, to, PORT));
    }

    private static String newId() { return Integer.toHexString(RND.nextInt() & 0xffffff); }

    private static void boxTick(DatagramSocket s) throws Exception {
        SharedPreferences p = sPrefs;
        if (p == null) return;
        synchronized (LOCK) {
            if (!sQueue.isEmpty() && System.currentTimeMillis() - p.getLong(K_QUEUE_TS, 0) > QUEUE_TTL_MS) {
                sQueue.clear(); saveQueue();
                BOX_NOTICE = "Правки старше суток сброшены, чтобы не применились неожиданно";
            }
        }
        InetAddress to = guAddr();
        if (to == null) return;
        boolean hasQ = boxQueueSize() > 0;
        long now = SystemClock.elapsedRealtime();
        if (now - sLastTx < (hasQ ? 1500 : 3000)) return;
        sLastTx = now;
        if (hasQ && sRev >= 0) {
            StringBuilder sb = new StringBuilder();
            synchronized (LOCK) {
                sInFlight.clear(); sInFlight.putAll(sQueue);
                for (Map.Entry<String, String> en : sQueue.entrySet()) {
                    if (sb.length() > 0) sb.append(';'); sb.append(en.getKey()).append('=').append(en.getValue());
                }
            }
            String id = newId(); sInFlightId = id;
            send(s, to, "SET", id, sRev + "|" + sb);
        } else {
            send(s, to, "GET", newId(), "");   // ревизии ещё нет или очередь пуста: берём снимок
        }
    }

    private static void handleBox(String str) {
        String[] f = str.split(",", 4);
        if (f.length != 4 || !"CFG1".equals(f[0])) return;
        String type = f[1], id = f[2], body = f[3];
        BOX_LINK_MS = SystemClock.elapsedRealtime();
        if ("SNAP".equals(type)) {
            String[] b = body.split("\\|", 4);
            if (b.length < 4) return;
            try { sGuSchema = Integer.parseInt(b[0]); sRev = Long.parseLong(b[2]); } catch (NumberFormatException e) { return; }
            sGuVer = b[1];
            updateCache(b[3]);
        } else if ("ACK".equals(type)) {
            String[] b = body.split("\\|", 4);
            if (b.length < 4 || !id.equals(sInFlightId)) return;
            try { sRev = Long.parseLong(b[1]); } catch (NumberFormatException e) { return; }
            synchronized (LOCK) {
                if ("conflict".equals(b[0])) {
                    sQueue.clear(); BOX_NOTICE = "На ГУ настройки изменились, показаны актуальные. Повторите правку";
                } else {
                    for (Map.Entry<String, String> en : sInFlight.entrySet()) {
                        if (en.getValue().equals(sQueue.get(en.getKey()))) sQueue.remove(en.getKey());
                    }
                    sRej.clear();
                    for (String r : b[2].split(";")) {
                        int i = r.indexOf(':');
                        if (i > 0) { sRej.put(r.substring(0, i), r.substring(i + 1)); sQueue.remove(r.substring(0, i)); }
                    }
                    if (!sRej.isEmpty()) BOX_NOTICE = "ГУ отклонил: " + b[2];
                }
                sInFlight.clear(); sInFlightId = "";
                saveQueue();
            }
            updateCache(b[3]);
        }
    }

    private static void updateCache(String snap) {
        synchronized (LOCK) {
            sCache.clear();
            for (String kv : snap.split(";")) { int i = kv.indexOf('='); if (i > 0) sCache.put(kv.substring(0, i), kv.substring(i + 1)); }
            sCacheTs = System.currentTimeMillis();
            SharedPreferences p = sPrefs;
            if (p != null) p.edit().putString(K_CACHE, sCacheTs + "|" + sGuVer + "|" + sGuSchema + "|" + sRev + "|" + snap).apply();
        }
    }

    private static void loadBoxState() {
        SharedPreferences p = sPrefs;
        synchronized (LOCK) {
            sCache.clear(); sQueue.clear();
            String[] b = p.getString(K_CACHE, "").split("\\|", 5);
            if (b.length == 5) {
                try {
                    sCacheTs = Long.parseLong(b[0]); sGuVer = b[1]; sGuSchema = Integer.parseInt(b[2]); sRev = Long.parseLong(b[3]);
                    for (String kv : b[4].split(";")) { int i = kv.indexOf('='); if (i > 0) sCache.put(kv.substring(0, i), kv.substring(i + 1)); }
                } catch (NumberFormatException ignore) {}
            }
            for (String kv : p.getString(K_QUEUE, "").split(";")) { int i = kv.indexOf('='); if (i > 0) sQueue.put(kv.substring(0, i), kv.substring(i + 1)); }
        }
    }

    private static void saveQueue() {
        SharedPreferences p = sPrefs;
        if (p == null) return;
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> en : sQueue.entrySet()) { if (sb.length() > 0) sb.append(';'); sb.append(en.getKey()).append('=').append(en.getValue()); }
        p.edit().putString(K_QUEUE, sb.toString()).apply();
    }

    private static String appVer() {
        try { return sCtx.getPackageManager().getPackageInfo(sCtx.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }
}
