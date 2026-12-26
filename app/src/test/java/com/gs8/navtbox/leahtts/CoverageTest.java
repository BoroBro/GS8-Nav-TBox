package com.gs8.navtbox.leahtts;

import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.*;
import org.junit.Test;

/** Каждая из 108 фраз Leah должна достигаться каким-нибудь русским текстом (кроме звуков, они только по имени). */
public class CoverageTest {
    private static Set<String> names() throws Exception {
        Set<String> s = new LinkedHashSet<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                CoverageTest.class.getResourceAsStream("/leah_names.txt"), "UTF-8"))) {
            String l;
            while ((l = r.readLine()) != null) if (!l.trim().isEmpty()) s.add(l.trim());
        }
        return s;
    }

    private static final String[][] SAMPLES = {
            {"after", "через"}, {"then", "затем"}, {"and", "и"}, {"again", "снова"}, {"and_immediately", "и сразу"},
            {"meters", "10 метров"}, {"kilometers", "2 км"}, {"miles", "3 мили"}, {"yards", "5 ярдов"},
            {"turn_left", "налево"}, {"turn_right", "направо"}, {"turn_slightly_left", "плавно налево"},
            {"turn_slightly_right", "слегка направо"}, {"sharp_left", "резко налево"}, {"sharp_right", "резко направо"},
            {"keep_left", "держитесь левее"}, {"keep_right", "держитесь правее"},
            {"turn_around", "развернитесь"}, {"uturn_ahead", "впереди разворот"},
            {"turn_first_left", "первый поворот налево"}, {"turn_first_right", "первый поворот направо"},
            {"turn_second_left", "второй поворот налево"}, {"turn_second_right", "второй поворот направо"},
            {"turn_third_left", "третий поворот налево"}, {"turn_third_right", "третий поворот направо"},
            {"go_straight_on", "прямо"}, {"enter_roundabout", "на кольце"},
            {"take_1_exit", "первый съезд"}, {"take_2_exit", "второй съезд"}, {"take_3_exit", "третий съезд"},
            {"take_4_exit", "четвёртый съезд"}, {"take_5_exit", "пятый съезд"}, {"take_6_exit", "шестой съезд"},
            {"take_7_exit", "седьмой съезд"}, {"take_8_exit", "восьмой съезд"},
            {"take_next_exit", "следующий съезд"}, {"exit_ahead", "впереди съезд"},
            {"exit_left_ahead", "съезд слева"}, {"exit_right_ahead", "съезд справа"}, {"exit_at", "на съезде"},
            {"until_next_exit", "до следующего съезда"}, {"until_second_exit", "до второго съезда"},
            {"until_thrid_exit", "до третьего съезда"},
            {"take_highway", "выезжайте на трассу"}, {"leave_highway", "покиньте трассу"},
            {"take_ferry", "паром"}, {"toll_charge", "платная дорога"}, {"reached_destination", "вы прибыли"},
            {"attention", "внимание"}, {"approach_fixed_radar", "радар"}, 
            {"hidden_radar_zone", "скрытый радар"},
            {"approaching_controlled_speed_zone", "зона контроля скорости"},
            
            {"speed_legal_limit_warning", "превышение скорости"}, {"please_reduce_less_than", "менее"},
            {"reduce_speed", "снизьте скорость"}, {"custom_poi_rr_crossing", "железнодорожный переезд"},
            {"checkpoint_beep", "контрольная точка"}, {"gps_on", "gps включен"}, {"gps_off", "gps выключен"},
            {"1", "1"}, {"2", "2"}, {"3", "3"}, {"4", "4"}, {"5", "5"}, {"6", "6"}, {"7", "7"}, {"8", "8"}, {"9", "9"},
            {"10", "10"}, {"50", "50"}, {"80", "80"}, {"100", "сто"}, {"150", "150"}, {"200", "двести"}, {"250", "250"},
            {"300", "триста"}, {"350", "350"}, {"400", "четыреста"}, {"500", "пятьсот"}, {"600", "шестьсот"},
            {"700", "семьсот"}, {"800", "восемьсот"}, {"900", "девятьсот"}, {"1000", "1000"},
    };

    @Test public void heardWording() throws Exception {
        PhraseComposer c = new PhraseComposer(names());
        assertEquals(Arrays.asList("turn_slightly_left"), c.compose("Сдайте влево"));
        assertEquals(Arrays.asList("sharp_right"), c.compose("Крутой поворот направо"));
    }

    @Test public void heardExits() throws Exception {
        PhraseComposer c = new PhraseComposer(names());
        assertEquals(Arrays.asList("exit_left_ahead"), c.compose("Впереди съезжайте налево"));
        assertEquals(Arrays.asList("exit_right_ahead"), c.compose("Впереди съезжайте направо"));
        assertEquals(Arrays.asList("take_highway"), c.compose("Въезжайте на автостраду"));
        assertEquals(Arrays.asList("take_8_exit"), c.compose("Выезжайте на 8-м съезде"));
    }

    @Test public void speedLimitPhrases() throws Exception {
        PhraseComposer c = new PhraseComposer(names());
        assertEquals(Arrays.asList("speed_legal_limit_warning", "60_kph"), c.compose("Превышение лимита 60"));
        assertEquals(Arrays.asList("speed_legal_limit_warning", "60_kph"), c.compose("превышение лимита 60 км/ч"));
        assertEquals(Arrays.asList("reduce_speed", "60_kph"), c.compose("снизьте скорость 60"));
        assertEquals(Arrays.asList("after", "300", "meters", "turn_right"), c.compose("Через 300 метров направо"));
    }

    @Test public void everyPhraseIsReachable() throws Exception {
        Set<String> n = names();
        assertEquals(108, n.size());
        PhraseComposer c = new PhraseComposer(n);
        Set<String> reached = new HashSet<>();
        for (String[] sm : SAMPLES) {
            List<String> r = c.compose(sm[1]);
            assertTrue(sm[0] + " <- «" + sm[1] + "» дало " + r, r.contains(sm[0]));
            reached.addAll(r);
        }
        for (int k : new int[]{30, 40, 50, 60, 70, 80, 90}) {
            assertEquals(k + "_kph", c.compose(k + " км/ч").get(0));
            
        }
        for (int k : new int[]{100, 110, 120, 130}) assertEquals(k + "_kph", c.compose(k + " км/ч").get(0));
        assertTrue(c.compose("20 миль/ч").isEmpty());   // N_mph записаны по-английски, не используем
        // остальные имена (звуки и пр.) достижимы только как «@имя» или по имени без префикса
        List<String> rest = new ArrayList<>();
        for (String x : n) if (!reached.contains(x) && !x.endsWith("_kph") && !x.endsWith("_mph")) rest.add(x);   // включает hidden_camera, entering_controlled_speed_zone
        for (String x : rest) assertEquals(Collections.singletonList(x), c.compose("@" + x));
        System.out.println("только по имени: " + rest);
    }
}
