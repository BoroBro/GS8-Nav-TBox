package com.gs8.navtbox.leahtts;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import org.junit.Test;

public class PhraseComposerTest {
    private final PhraseComposer c = new PhraseComposer(new HashSet<>(Arrays.asList(
            "after", "meters", "kilometers", "then", "and", "1", "2", "5", "10", "50", "80", "100", "150",
            "200", "300", "400", "500", "1000", "turn_left", "turn_right", "turn_slightly_right",
            "sharp_left", "keep_right", "turn_around", "enter_roundabout", "take_2_exit", "take_next_exit",
            "go_straight_on", "reached_destination")));

    @Test public void distanceAndTurn() {
        assertEquals(Arrays.asList("after", "300", "meters", PhraseComposer.PAUSE, "turn_slightly_right"),
                c.compose("Через 300 метров, плавно направо"));
    }

    @Test public void roundsToNearestAvailable() {
        assertEquals(Arrays.asList("after", "100", "meters", "turn_left"), c.compose("Через 120 метров поверните налево"));
        assertEquals(Arrays.asList("after", "1000", "meters", "turn_right"), c.compose("через 900 метров направо"));
    }

    @Test public void kilometers() {
        assertEquals(Arrays.asList("after", "2", "kilometers", "go_straight_on"), c.compose("Через 2 км прямо"));
    }

    @Test public void keepAndSharp() {
        assertEquals(Arrays.asList("keep_right"), c.compose("Держитесь правее"));
        assertEquals(Arrays.asList("sharp_left"), c.compose("резко налево"));
    }

    @Test public void roundaboutExit() {
        assertEquals(Arrays.asList("enter_roundabout", "take_2_exit"), c.compose("На кольце второй съезд"));
    }

    @Test public void chimeThenSpeed() {
        PhraseComposer p = new PhraseComposer(new HashSet<>(Arrays.asList("approaching_controlled_speed_zone", "60_kph", "70_kph")));
        assertEquals(Arrays.asList("approaching_controlled_speed_zone", "60_kph"), p.compose("@approaching_controlled_speed_zone 60 км/ч"));
    }

    @Test public void rawTokens() {
        List<String> r = c.compose("@turn_left @pause @300");
        assertEquals(Arrays.asList("turn_left", PhraseComposer.PAUSE, "300"), r);
    }
}
