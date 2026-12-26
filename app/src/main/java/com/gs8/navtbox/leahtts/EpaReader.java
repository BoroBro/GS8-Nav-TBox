package com.gs8.navtbox.leahtts;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Читает контейнер EPA1.0 (пакет голоса Karta, legacy: записанные фразы Ogg Vorbis).
 * Формат восстановлен по файлу LEAHRU_VOICE_LEGACY (см. docs/leah-phrases.md):
 * свойства, затем таблица-префиксное дерево имён, затем данные; смещения в таблице
 * отсчитываются от первого потока OggS.
 */
public final class EpaReader {

    public static final class Clip {
        public final String name;
        public final int offset;
        public final int length;

        Clip(String name, int offset, int length) {
            this.name = name;
            this.offset = offset;
            this.length = length;
        }
    }

    private static final class Node {
        String label;
        List<Integer> children = new ArrayList<>();
    }

    private EpaReader() {}

    private static int u32(byte[] d, int p) {
        return (d[p] & 0xff) | (d[p + 1] & 0xff) << 8 | (d[p + 2] & 0xff) << 16 | (d[p + 3] & 0xff) << 24;
    }

    private static boolean isOggStart(byte[] d, int p) {
        return p >= 0 && p + 6 <= d.length && d[p] == 'O' && d[p + 1] == 'g' && d[p + 2] == 'g'
                && d[p + 3] == 'S' && d[p + 4] == 0 && d[p + 5] == 2;
    }

    private static int indexOf(byte[] d, byte[] pat, int from) {
        outer:
        for (int i = from; i + pat.length <= d.length; i++) {
            for (int j = 0; j < pat.length; j++) if (d[i + j] != pat[j]) continue outer;
            return i;
        }
        return -1;
    }

    /** Имя фразы -> положение Ogg-данных в файле. Порядок сохраняется как в таблице. */
    public static Map<String, Clip> read(byte[] d) {
        if (d.length < 64 || d[0] != 'E' || d[1] != 'P' || d[2] != 'A' || d[3] != '1')
            throw new IllegalArgumentException("not EPA1.x");
        int base = -1;
        for (int i = 0; i + 6 <= d.length; i++) if (isOggStart(d, i)) { base = i; break; }
        if (base < 0) throw new IllegalArgumentException("no Ogg data");
        int v = indexOf(d, "version\0".getBytes(), 0);
        if (v < 0 || v > base) throw new IllegalArgumentException("no version property");
        int p = v + 8;
        p += 4 + u32(d, p);              // значение свойства version
        int tableStart = p + 8;          // счётчик и размер таблицы

        // 1. листья: [tag=2*(len+1)][имя][000][смещение][длина]
        Map<Integer, String> leafName = new HashMap<>();
        Map<Integer, int[]> leafData = new HashMap<>();
        Map<Integer, Integer> leafEnd = new HashMap<>();
        for (int q = tableStart; q < base; q++) {
            int t = d[q] & 0xff;
            if (t < 2 || (t & 1) != 0) continue;
            int len = t / 2 - 1;
            if (q + 1 + len + 3 + 8 > d.length) continue;
            boolean ok = true;
            for (int i = 0; i < len; i++) {
                int c = d[q + 1 + i] & 0xff;
                if (c < 32 || c >= 127) { ok = false; break; }
            }
            if (!ok) continue;
            if (d[q + 1 + len] != 0 || d[q + 2 + len] != 0 || d[q + 3 + len] != 0) continue;
            long off = (long) u32(d, q + 4 + len) & 0xffffffffL;
            int ln = u32(d, q + 8 + len);
            long abs = off + base;
            if (abs >= d.length || !isOggStart(d, (int) abs) || ln <= 0 || abs + ln > d.length) continue;
            leafName.put(q, new String(d, q + 1, len, java.nio.charset.StandardCharsets.ISO_8859_1));
            leafData.put(q, new int[]{(int) abs, ln});
            leafEnd.put(q, q + 4 + len + 8);
        }

        // 2. внутренние узлы идут между листьями: [tag][метка][2 или 3 байта флагов][u32 дети...]
        Map<Integer, Node> nodes = new HashMap<>();
        java.util.Set<Integer> starts = new java.util.HashSet<>(leafName.keySet());
        int q = tableStart;
        while (q < base) {
            Integer le = leafEnd.get(q);
            if (le != null) { q = le; continue; }
            int t = d[q] & 0xff;
            int len = t / 2;
            if (q + 1 + len + 3 > d.length) break;
            Node n = new Node();
            n.label = new String(d, q + 1, len, java.nio.charset.StandardCharsets.ISO_8859_1);
            int pp = q + 1 + len + ((t & 1) != 0 ? 3 : 2);
            while (pp + 4 <= d.length && pp < base) {
                int val = u32(d, pp);
                if (starts.contains(val)) { n.children.add(val); pp += 4; } else break;
            }
            if (n.children.isEmpty()) break;
            nodes.put(q, n);
            starts.add(q);
            q = pp;
        }

        Map<Integer, Integer> parent = new HashMap<>();
        for (Map.Entry<Integer, Node> e : nodes.entrySet())
            for (int c : e.getValue().children) parent.put(c, e.getKey());

        Map<String, Clip> out = new LinkedHashMap<>();
        List<Integer> order = new ArrayList<>(leafName.keySet());
        java.util.Collections.sort(order);
        for (int leaf : order) {
            StringBuilder sb = new StringBuilder();
            int cur = leaf;
            List<String> parts = new ArrayList<>();
            parts.add(leafName.get(leaf));
            while (parent.containsKey(cur)) {
                cur = parent.get(cur);
                parts.add(nodes.get(cur).label);
            }
            for (int i = parts.size() - 1; i >= 0; i--) sb.append(parts.get(i));
            int[] dt = leafData.get(leaf);
            out.put(sb.toString(), new Clip(sb.toString(), dt[0], dt[1]));
        }
        return out;
    }
}
