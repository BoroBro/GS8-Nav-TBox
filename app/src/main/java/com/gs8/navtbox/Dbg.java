package com.gs8.navtbox;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * Кольцевой буфер диагностики. Наши собственные лог-строки (хост, сервис) складываем сюда,
 * а бокс периодически гонит хвост на ГУ по UDP (PORT_DIAG). Так весь боксовый лог виден
 * на ГУ в файле, который можно забрать adb-ом — без прямого adb к боксу.
 */
public final class Dbg {
    private static final int MAX = 300;
    private static final ArrayDeque<String> BUF = new ArrayDeque<>();
    private static final SimpleDateFormat TS = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    /** Журнал событий пишется только в режиме отладки (иначе тратит ЦПУ). */
    public static volatile boolean enabled = false;

    private Dbg() {}

    public static synchronized void log(String tag, String msg) {
        if (!enabled) { android.util.Log.i(tag, msg); return; }
        String line = TS.format(new Date()) + " " + tag + ": " + msg;
        android.util.Log.i(tag, msg);
        BUF.addLast(line);
        while (BUF.size() > MAX) BUF.removeFirst();
    }

    public static synchronized String tail(int n) {
        if (n <= 0 || n > BUF.size()) n = BUF.size();
        StringBuilder sb = new StringBuilder();
        int skip = BUF.size() - n;
        int i = 0;
        for (String s : BUF) { if (i++ < skip) continue; sb.append(s).append('\n'); }
        return sb.toString();
    }
}
