package cn.suishen.workshop.motion.posequery;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class PoseQueryTest {
    private static final String ARMS = "把双臂从身侧举过头顶，再放回身侧";
    private static final String FLOOR = "俯身双手撑地，将双脚向后蹬至腿伸直，再收脚回到站姿";

    @Test public void readsOnlyCompletelyAccountedForRequirements() {
        for (String label : new String[]{ARMS, FLOOR, "双臂向两侧平举，然后放下",
                "先把左手举过头，再把右手举过头", "Raise both hands overhead, then lower them",
                "lift your right arm above your head and lower it"}) {
            assertNotNull(label, PoseQuery.parse(label));
        }
        for (String label : new String[]{"拿着水杯把双手举过头", ARMS + "三次", ARMS + "，然后击掌",
                "双手不要举过头顶", "只举左手过头顶，右手握拳", "快速把双手举过头顶",
                "raise both hands overhead while holding a book", "双腿向后蹬至腿伸直或挥手"}) {
            assertNull(label, PoseQuery.parse(label));
        }
    }

    @Test public void understandsTheWholeJoinedFloorInstructionAndTheIndependentSingleArmStep() {
        for (String s : new String[]{"双手撑地将双腿向后蹬直", "双手撑地并将双腿向后蹬直", "左手举过头顶"}) {
            assertNotNull(s, PoseQuery.parse(s));
        }
        assertNull(PoseQuery.parse("双手撑地并将左腿向后蹬直"));
        assertNotEquals(PoseQuery.parse("从站姿双手撑地并将双腿向后蹬直").key(),
                PoseQuery.parse("双手撑地并将双腿向后蹬直").key());
        assertNull(PoseQuery.parse("双手撑地并将双腿向后蹬直，然后拍两下"));
        assertNull(PoseQuery.parse("双手撑地，双脚向后跳成平板"));
        assertNull(PoseQuery.parse("plant both hands on the ground and kick both legs back into a plank"));
        assertNull(PoseQuery.parse("左手举过头顶，然后"));
    }

    @Test public void requiresBothWristsInTimeAndCanSelectTheAnatomicalSide() {
        List<PoseFrame> timeline = new ArrayList<>();
        for (int i = 0; i <= 10; i++) {
            timeline.add(frame(i * 140L, i >= 3 && i <= 6, false));
        }
        assertTrue(PoseQuery.parse(ARMS).evaluate(timeline, 1434).hits.isEmpty());
        assertTrue(PoseQuery.parse("把右手举过头顶，再放下").evaluate(timeline, 1434).hits.isEmpty());
        PoseQuery.Result left = PoseQuery.parse("把左手举过头顶，再放下").evaluate(timeline, 1434);
        assertEquals(1, left.hits.size());
        assertTrue(left.hits.get(0).get(0) < left.hits.get(0).get(2));
    }

    @Test public void doesNotConnectAcrossOcclusionOrCreditALoweredOrStillPoseAsALift() {
        List<PoseFrame> hidden = new ArrayList<>();
        List<PoseFrame> still = new ArrayList<>();
        List<PoseFrame> staticHigh = new ArrayList<>();
        for (int i = 0; i <= 10; i++) {
            hidden.add(i == 4 ? new PoseFrame(i * 140L, null) : frame(i * 140L, i == 3, i == 3));
            still.add(frame(i * 140L, false, false));
            staticHigh.add(frame(i * 140L, true, true));
        }
        PoseQuery q = PoseQuery.parse(ARMS);
        assertTrue(q.evaluate(hidden, 1434).hits.isEmpty());
        assertTrue(q.evaluate(still, 1434).absent);
        assertTrue(q.evaluate(staticHigh, 1434).hits.isEmpty());
        assertFalse("A recording that starts overhead cannot show the prior lift", q.evaluate(staticHigh, 1434).absent);
        List<PoseFrame> invisible = new ArrayList<>();
        for (int i = 0; i <= 10; i++) invisible.add(new PoseFrame(i * 140L, null));
        assertFalse(q.evaluate(invisible, 1434).absent);
        assertFalse(q.evaluate(still.subList(0, 4), 6000).absent);
    }

    @Test public void identifiesWhichEndMovedBetweenTheTuckedAndPlankPoses() {
        PoseQuery q = PoseQuery.parse("双手撑地将双腿向后蹬直");
        List<PoseFrame> feetTravel = new ArrayList<>();
        List<PoseFrame> handsTravel = new ArrayList<>();
        for (int i = 0; i <= 6; i++) {
            feetTravel.add(groundFrame(i * 140L, .5, .57 + .072 * i));
            handsTravel.add(groundFrame(i * 140L, .5 - .072 * i, .57));
        }
        assertFalse("Feet move backwards relative to planted hands", q.evaluate(feetTravel, 873).hits.isEmpty());
        assertTrue("Walking the hands forward with fixed feet is a different motion", q.evaluate(handsTravel, 873).hits.isEmpty());
    }

    @Test public void wristOcclusionBreaksTheSequenceWhileTheTorsoStaysInView() {
        PoseQuery left = PoseQuery.parse("左手举过头顶，再放下");
        List<PoseFrame> longGap = new ArrayList<>();
        List<PoseFrame> singleMiss = new ArrayList<>();
        for (int i = 0; i < 18; i++) {
            PoseFrame a = frame(i * 140L, i >= 12 && i <= 15, false);
            PoseFrame b = frame(i * 140L, i >= 12 && i <= 15, false);
            if (i >= 2 && i < 12) a.p[15] = null;
            if (i == 11) b.p[15] = null;
            b.p[16] = null;
            longGap.add(a);
            singleMiss.add(b);
        }
        assertTrue(left.evaluate(longGap, 2413).hits.isEmpty());
        assertFalse(left.evaluate(singleMiss, 2413).hits.isEmpty());
        assertEquals(PoseQuery.parse("左手举过头顶").key(), PoseQuery.parse("把左手举过头顶").key());
        assertNotEquals(PoseQuery.parse("左手举过头顶").key(), PoseQuery.parse("右手举过头顶").key());
    }

    @Test public void duckingBeneathAStationaryHandDoesNotRaiseThatHand() {
        List<PoseFrame> timeline = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            PoseFrame source = frame(i * 140L, false, false);
            for (double[] joint : source.p) if (joint != null) joint[1] += .04 * i;
            source.p[15][1] = .45;
            timeline.add(new PoseFrame(source.time, source.p));
        }
        assertTrue(PoseQuery.parse("左手举过头顶").evaluate(timeline, 1293).hits.isEmpty());
    }

    private static PoseFrame groundFrame(long t, double hand, double foot) {
        double[][] p = new double[33][];
        for (int i = 0; i < 2; i++) {
            double offset = i * .012;
            p[11+i] = new double[]{hand + offset, .44};
            p[15+i] = new double[]{hand + offset, .67};
            p[23+i] = new double[]{hand + .18 + offset, .51};
            p[25+i] = new double[]{(hand + .18 + foot) / 2 + offset, .575};
            p[27+i] = new double[]{foot + offset, .64};
        }
        return new PoseFrame(t, p);
    }

    private static PoseFrame frame(long t, boolean leftUp, boolean rightUp) {
        double[][] p = new double[33][];
        p[0] = new double[]{.5, .22};
        for (int i = 0; i < 2; i++) {
            double x = i == 0 ? .42 : .58;
            p[11 + i] = new double[]{x, .35};
            p[13 + i] = new double[]{x, .48};
            p[15 + i] = new double[]{x, (i == 0 ? leftUp : rightUp) ? .08 : .67};
            p[23 + i] = new double[]{x, .65};
            p[25 + i] = new double[]{x, .80};
            p[27 + i] = new double[]{x, .96};
        }
        return new PoseFrame(t, p);
    }
}
