package com.gs8.navtbox.leahtts;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Читает файл голоса Leah, который лежит у установленной Karta Auto, и по имени отдаёт PCM.
 * Сам файл в приложение не копируется. Декодированные фразы кэшируются в памяти (около 3 МБ).
 */
final class ClipStore {
    private static final String TAG = "LeahTts";
    static final String KARTA_PRODUCTS =
            "/sdcard/kartaAutomotive/com.kartatech.kartaauto.roctec.gac60ui/products";
    static final String PREFIX = "LEAHRU_VOICE_LEGACY";

    private static ClipStore instance;

    private byte[] file;
    private Map<String, EpaReader.Clip> clips;
    private PhraseComposer composer;
    private final Map<String, ClipDecoder.Pcm> cache = new HashMap<>();
    private String loadedFrom;

    static synchronized ClipStore get() {
        if (instance == null) instance = new ClipStore();
        return instance;
    }

    static File find(String dir) {
        File[] l = new File(dir).listFiles();
        if (l == null) return null;
        for (File f : l) if (f.getName().startsWith(PREFIX)) return f;
        return null;
    }

    /** Возвращает null при успехе или текст ошибки. */
    synchronized String ensureLoaded() {
        if (clips != null) return null;
        File f = find(KARTA_PRODUCTS);
        if (f == null) return "Файл " + PREFIX + ".* не найден в " + KARTA_PRODUCTS;
        try {
            byte[] d = readAll(f);
            Map<String, EpaReader.Clip> c = EpaReader.read(d);
            if (c.isEmpty()) return "В файле нет фраз";
            file = d; clips = c; composer = new PhraseComposer(c.keySet()); loadedFrom = f.getPath();
            Log.i(TAG, "loaded " + c.size() + " clips from " + f);
            return null;
        } catch (Exception e) {
            return "Не удалось прочитать " + f + ": " + e;
        }
    }

    synchronized int clipCount() { return clips == null ? 0 : clips.size(); }
    synchronized String loadedFrom() { return loadedFrom; }
    synchronized PhraseComposer composer() { return composer; }
    synchronized java.util.Set<String> names() { return clips.keySet(); }

    synchronized ClipDecoder.Pcm pcm(String name) throws IOException {
        ClipDecoder.Pcm p = cache.get(name);
        if (p != null) return p;
        EpaReader.Clip c = clips.get(name);
        if (c == null) throw new IOException("нет фразы " + name);
        p = ClipDecoder.decode(file, c.offset, c.length);
        cache.put(name, p);
        return p;
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) f.length());
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
