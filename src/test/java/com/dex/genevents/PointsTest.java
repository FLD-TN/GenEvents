package com.dex.genevents;

import com.dex.genevents.points.Points;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PointsTest {

    @Test
    void periodsRankingAndSeasonTotal() {
        Points p = Points.memory();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        p.add(1, a, 100, "koth");
        p.add(1, b, 150, "stronghold");
        p.add(2, a, 200, "koth");
        p.add(3, b, 10, "outpost");
        List<Points.Entry> first = p.top(1, false, 3);
        assertEquals(b, first.get(0).clan());
        assertEquals(150, first.get(0).points());
        List<Points.Entry> season = p.top(3, true, 3);
        assertEquals(a, season.get(0).clan(), "300 over 160 across the season");
        assertEquals(300, p.total(a, 3));
        assertEquals(100, p.total(a, 1));
        assertEquals(0, p.of(3, a));
        p.forget(b);
        assertTrue(p.top(3, true, 3).stream().noneMatch(e -> e.clan().equals(b)));
    }

    @Test
    void payoutPeriods() {
        // weeks 1-2 = period 1, 3-4 = 2, 5-6 = 3, later weeks stay in the last period
        int per = 2;
        int weeks = 6;
        int[] expected = {1, 1, 2, 2, 3, 3, 3};
        for (int w = 1; w <= 7; w++) {
            int clamped = Math.max(1, Math.min(w, weeks));
            assertEquals(expected[w - 1], (clamped - 1) / per + 1, "week " + w);
        }
    }
}
