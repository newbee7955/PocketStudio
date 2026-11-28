package cn.suishen.workshop.live;

import org.junit.Test;
import static org.junit.Assert.*;

public class LiveRulesTest {
    @Test public void gestureRequiresContinuousHoldAndFiresOnce() {
        LiveRules.Hold h = new LiveRules.Hold();
        assertNull(h.step("Open_Palm", 0));
        assertNull(h.step("", 280));
        assertNull(h.step("Open_Palm", 310));
        assertNull(h.step("Open_Palm", 620));
        assertEquals(Boolean.TRUE, h.step("Open_Palm", 710));
        assertNull(h.step("Open_Palm", 900));
        assertNull(h.step("Closed_Fist", 1000));
        assertEquals(Boolean.FALSE, h.step("Closed_Fist", 1400));
        h.reset();
        assertNull(h.step("Open_Palm", 2000));
        assertNull(h.step("Open_Palm", 4000));
    }
    @Test public void squatNeedsStableStartAndRecoveryAfterOcclusion() {
        LiveRules.Squat s = new LiveRules.Squat();
        assertFalse(s.step(90., 0));
        assertFalse(s.step(170., 150));
        assertFalse(s.step(90., 240));
        assertFalse(s.step(170., 340));
        assertFalse(s.step(170., 600));
        assertFalse(s.step(95., 800));
        assertFalse(s.step(null, 900));
        assertFalse(s.step(170., 1000));
        assertFalse(s.step(170., 1300));
        assertFalse(s.step(95., 1500));
        assertFalse(s.step(170., 1650));
        assertTrue(s.step(170., 1930));
        assertFalse(s.step(170., 2100));
    }
    @Test public void pinchingHasSeparateReleaseThreshold() {
        assertTrue(LiveRules.pinched(false,.2));
        assertTrue(LiveRules.pinched(true,.35));
        assertFalse(LiveRules.pinched(false,.35));
        assertFalse(LiveRules.pinched(true,.65));
    }

    @Test public void sampleDepthCountsWhilePartialDipAndUnfinishedRepDoNot() {
        LiveRules.Squat s = new LiveRules.Squat();
        double[] knees = {176, 176, 173, 139, 119, 113, 110, 138, 157, 164, 170,
                173, 132, 148, 162, 170, 175, 154, 120, 97, 136};
        int count = 0;
        for (int i=0; i<knees.length; i++) {
            if (s.step(knees[i], i * 200L)) count++;
        }
        assertEquals(1,count);
    }
}
