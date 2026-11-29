package cn.suishen.workshop.motion.visionlocal;

import static org.junit.Assert.*;
import org.junit.Test;

public class VisualEvidenceTest {
    @Test public void anObjectOrTopicDoesNotEstablishTheRequestedAction() {
        String caption = "A man is playing tennis on a clay court.";
        assertTrue(VisualEvidence.corroborated(caption, "a person playing tennis"));
        assertFalse(VisualEvidence.corroborated(caption, "a person hitting a tennis ball"));
        assertFalse(VisualEvidence.unrelated(caption, "a person hitting a tennis ball"));
        assertTrue(VisualEvidence.unrelated(caption, "a person eating a hamburger"));
        assertFalse(VisualEvidence.unrelated("", "a person playing tennis"));
    }

    @Test public void protectsPolarityAndWhoDidWhat() {
        assertFalse(VisualEvidence.corroborated("A cat chases a dog.", "a dog chasing a cat"));
        assertFalse(VisualEvidence.corroborated("He is not opening the box.", "opening the box"));
        assertTrue(VisualEvidence.corroborated("She opens the box.", "opening the box"));
    }

    @Test public void precisionClaimsHaveAdditionalEvidenceRequirements() {
        assertTrue(VisualEvidence.direction("turn clockwise"));
        assertTrue(VisualEvidence.direction("put the key into the bowl"));
        assertTrue(VisualEvidence.exactTiming("hold the mug for eight seconds"));
        assertTrue(VisualEvidence.exactTiming("tap the drum once"));
        assertFalse(VisualEvidence.exactTiming("show two red cups"));
    }

    @Test public void anOverlayCaptionCannotHideVisibleMotionOrSupplyMissingDetails() {
        VisualEvidence.Descriptions captions = new VisualEvidence.Descriptions("Playing tennis.", "An Adobe Stock logo.");
        assertEquals("Playing tennis.", captions.supportFor("playing tennis"));
        assertEquals("", captions.supportFor("hitting a tennis ball with a racket"));
        assertFalse(captions.unrelatedTo("hitting a tennis ball with a racket"));
        assertTrue(captions.unrelatedTo("eating a hamburger"));
        VisualEvidence.Descriptions conflict = new VisualEvidence.Descriptions("Opening a box.", "He is not opening the box.");
        assertEquals("", conflict.supportFor("opening a box"));
    }

    @Test public void ignoresLowAnswerMassOrAmbiguousScores() {
        assertFalse(new VisualEvidence.Answer(4, .36).yes());
        assertFalse(new VisualEvidence.Answer(-4, .36).no());
        assertFalse(new VisualEvidence.Answer(.18, .99).yes());
        assertFalse(new VisualEvidence.Answer(-.35, .99).no());
    }
}
