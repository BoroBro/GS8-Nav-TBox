package com.gs8.navtbox.leahtts;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.Map;
import org.junit.Test;

/** Нужен файл голоса из Karta: путь в переменной окружения LEAH_FILE (в репозитории его нет). */
public class EpaReaderTest {
    @Test
    public void readsAll108Clips() throws Exception {
        String p = System.getenv("LEAH_FILE");
        assumeTrue(p != null && new File(p).isFile());
        Map<String, EpaReader.Clip> m = EpaReader.read(Files.readAllBytes(new File(p).toPath()));
        assertEquals(108, m.size());
        for (String n : new String[]{"after", "meters", "300", "turn_left", "turn_slightly_right",
                "take_8_exit", "reached_destination", "110_kph", "50_mph", "until_thrid_exit"})
            assertTrue(n, m.containsKey(n));
    }
}
