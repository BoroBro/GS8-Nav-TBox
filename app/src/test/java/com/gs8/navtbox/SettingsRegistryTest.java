package com.gs8.navtbox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

/**
 * Защита от расхождения «настройки на ГУ» и «настройки, управляемые с бокса».
 * Каждый ключ K_* = "..." в исходниках обязан быть либо в CfgSchema.ALL (управляется с бокса),
 * либо в CfgSchema.LOCAL (осознанно нет, с причиной). Иначе сборка CI красная. См. docs/settings-registry.md.
 */
public class SettingsRegistryTest {
    private static Set<String> keysInSources() throws Exception {
        File dir = new File("src/main/java/com/gs8/navtbox");
        assertTrue("нет каталога исходников: " + dir.getAbsolutePath(), dir.isDirectory());
        Pattern p = Pattern.compile("\\bK_[A-Z0-9_]+\\s*=\\s*\"([^\"]+)\"");
        Set<String> out = new TreeSet<>();
        File[] fs = dir.listFiles();
        assertNotNull(fs);
        for (File f : fs) {
            if (!f.getName().endsWith(".java")) continue;
            Matcher m = p.matcher(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            while (m.find()) out.add(m.group(1));
        }
        return out;
    }

    @Test public void everyKeyIsClassified() throws Exception {
        Set<String> managed = new HashSet<>(), local = new HashSet<>();
        for (CfgSchema.Def d : CfgSchema.ALL) assertTrue("дубль в ALL: " + d.key, managed.add(d.key));
        for (String[] r : CfgSchema.LOCAL) {
            assertEquals("строка LOCAL: ключ, сторона, причина", 3, r.length);
            assertTrue("дубль в LOCAL: " + r[0], local.add(r[0]));
            assertTrue("причина пуста: " + r[0], !r[2].trim().isEmpty());
        }
        Set<String> both = new TreeSet<>(managed); both.retainAll(local);
        assertTrue("ключ и в ALL, и в LOCAL: " + both, both.isEmpty());

        Set<String> missing = new TreeSet<>();
        for (String k : keysInSources()) if (!managed.contains(k) && !local.contains(k)) missing.add(k);
        assertTrue("Ключи без классификации (добавьте в CfgSchema.ALL или CfgSchema.LOCAL): " + missing, missing.isEmpty());

        Set<String> src = keysInSources();
        Set<String> stale = new TreeSet<>();
        for (String k : managed) if (!src.contains(k)) stale.add(k);
        for (String k : local) if (!src.contains(k)) stale.add(k);
        assertTrue("В реестре ключи, которых нет в коде: " + stale, stale.isEmpty());
    }

    @Test public void defaultsAreValid() {
        for (CfgSchema.Def d : CfgSchema.ALL)
            assertEquals("значение по умолчанию вне диапазона: " + d.key, null, CfgSchema.validate(d, d.dflt));
    }

    @Test public void dependenciesAreConsistent() throws Exception {
        Set<String> src = keysInSources();
        Set<String> inAll = new HashSet<>();
        java.util.Map<String, Integer> pos = new java.util.HashMap<>();
        for (int i = 0; i < CfgSchema.ALL.length; i++) { inAll.add(CfgSchema.ALL[i].key); pos.put(CfgSchema.ALL[i].key, i); }
        Set<String> kids = new HashSet<>();
        for (String[] d : CfgSchema.DEPS) {
            assertEquals("строка DEPS: дочерняя, родительская", 2, d.length);
            assertTrue("дубль дочерней в DEPS: " + d[0], kids.add(d[0]));
            assertTrue("нет ключа в коде: " + d[0], src.contains(d[0]));
            assertTrue("нет ключа в коде: " + d[1], src.contains(d[1]));
            for (CfgSchema.Def a : CfgSchema.ALL)
                if (a.key.equals(d[1])) assertEquals("родитель должен быть булевым: " + d[1], CfgSchema.B, a.type);
            if (inAll.contains(d[0])) {
                assertTrue("дочерняя управляется с бокса, родитель тоже обязан: " + d[1], inAll.contains(d[1]));
                assertTrue("родитель должен идти в ALL раньше дочерней: " + d[0], pos.get(d[1]) < pos.get(d[0]));
            }
            String p = d[1]; int guard = 0;
            while (p != null) { assertTrue("цикл в DEPS: " + d[0], guard++ < 10); p = CfgSchema.parentOf(p); }
        }
    }

    @Test public void enabledFollowsChain() {
        final java.util.Map<String, Boolean> v = new java.util.HashMap<>();
        CfgSchema.BoolVals vals = new CfgSchema.BoolVals() { public Boolean on(String k) { return v.get(k); } };
        assertTrue("без данных не блокируем", CfgSchema.enabled(BridgeService.K_X_SNAPMOVE, vals));
        v.put(BridgeService.K_X_SNAPDN, true); v.put(BridgeService.K_NEAR_ON, false);
        assertTrue("ближний режим выключен: подтяжка серая", !CfgSchema.enabled(BridgeService.K_X_SNAPDN, vals));
        assertTrue("цепочка: на ходу серая, раз выключен ближний режим", !CfgSchema.enabled(BridgeService.K_X_SNAPMOVE, vals));
        v.put(BridgeService.K_NEAR_ON, true);
        assertTrue(CfgSchema.enabled(BridgeService.K_X_SNAPMOVE, vals));
        v.put(BridgeService.K_X_SNAPDN, false);
        assertTrue("подтяжка выключена: на ходу серая", !CfgSchema.enabled(BridgeService.K_X_SNAPMOVE, vals));
        assertTrue("независимая настройка всегда доступна", CfgSchema.enabled(BridgeService.K_X_ICMSPD, vals));
    }

    /** Между родителем и его зависимой строкой в одной группе не должно стоять строк, не зависящих от этого родителя. */
    @Test public void hierarchyIsContiguous() {
        CfgSchema.Def[] all = CfgSchema.ALL;
        for (int i = 0; i < all.length; i++) {
            String parent = CfgSchema.parentOf(all[i].key);
            if (parent == null) continue;
            int pi = -1;
            for (int k = 0; k < all.length; k++) if (all[k].key.equals(parent)) pi = k;
            if (pi < 0 || !all[pi].group.equals(all[i].group)) continue;
            for (int k = pi + 1; k < i; k++) {
                String q = all[k].key; boolean under = false; int guard = 0;
                while (q != null && guard++ < 10) { if (q.equals(parent)) { under = true; break; } q = CfgSchema.parentOf(q); }
                assertTrue("между «" + parent + "» и «" + all[i].key + "» стоит независимая строка «" + all[k].key + "»", under);
            }
        }
    }

    @Test public void advancedKeysAreConsistent() throws Exception {
        Set<String> inAll = new HashSet<>();
        for (CfgSchema.Def d : CfgSchema.ALL) inAll.add(d.key);
        for (String k : CfgSchema.ADV) assertTrue("расширенный ключ должен быть в ALL: " + k, inAll.contains(k));
        for (String[] d : CfgSchema.DEPS)
            if (inAll.contains(d[0]) && CfgSchema.isAdv(d[1]))
                assertTrue("зависимая от расширенной тоже расширенная: " + d[0], CfgSchema.isAdv(d[0]));
    }
}
