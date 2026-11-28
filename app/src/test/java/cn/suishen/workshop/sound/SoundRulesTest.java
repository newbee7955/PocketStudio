package cn.suishen.workshop.sound;

import org.junit.Test;
import static org.junit.Assert.*;
import java.util.List;

public class SoundRulesTest {
    @Test public void captionsKeepRecognizedWordsAndSplitAtMeasuredPause() {
        List<SoundRules.Cue> cues = SoundRules.captions(
            new String[]{"▁HEL", "LO", "▁THERE", "镜", "头"},
            new float[]{0.1f, 0.2f, 0.4f, 2.1f, 2.3f}, 2700);
        assertEquals(2, cues.size());
        assertEquals("HELLO THERE", cues.get(0).text);
        assertEquals("镜头", cues.get(1).text);
        assertEquals(2100, cues.get(1).start);
        assertTrue(cues.get(0).end < cues.get(1).start);
        assertTrue(SoundRules.srt(cues).contains("00:00:02,100 --> 00:00:02,700"));
    }
    @Test public void emptyRecognitionKeepsEmptyCaptions() {
        assertTrue(SoundRules.captions(new String[]{}, new float[]{}, 2000).isEmpty());
    }
    @Test public void repeatedWindowDoesNotFloodAndQuietRearms() {
        SoundRules.Gate gate = new SoundRules.Gate();
        assertFalse(gate.detect("Speech", .8f, .03f, 0));
        assertTrue(gate.detect("Speech", .8f, .03f, 480));
        assertFalse(gate.detect("Speech", .9f, .03f, 960));
        assertFalse(gate.detect("Speech", .95f, 0f, 1440));
        assertFalse(gate.detect("Speech", .8f, .03f, 5000));
        assertTrue(gate.detect("Speech", .8f, .03f, 5480));
    }
    @Test public void subtitleEditRejectsOverlapAndOutOfMediaEdges() {
        List<SoundRules.Cue> cues = java.util.Arrays.asList(new SoundRules.Cue(0, 500, "a"), new SoundRules.Cue(900, 1400, "b"));
        assertFalse(SoundRules.canEdit(cues, 1, 400, 1300, 1500, "b"));
        assertFalse(SoundRules.canEdit(cues, 1, 500, 1501, 1500, "b"));
        assertTrue(SoundRules.canEdit(cues, 1, 500, 1500, 1500, "b"));
    }
    @Test public void aBriefHighConfidenceKnockCanAlertInOneWindow() {
        SoundRules.Gate gate = new SoundRules.Gate();
        assertTrue(gate.detect("Knock", .91f, .12f, 0));
        assertFalse(gate.detect("Knock", .93f, .12f, 480));
        assertFalse(gate.detect("", 0f, 0f, 960));
        assertFalse(gate.detect("Knock", .92f, .12f, 1440));
    }
}
