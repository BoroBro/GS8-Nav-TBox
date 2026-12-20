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
}
