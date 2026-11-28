package cn.suishen.workshop.sound;

import org.junit.Test;
import static org.junit.Assert.*;

public class MicLeaseTest {
    @Test public void pendingBackgroundStartBlocksForegroundAndDuplicateStart() {
        MicLease lease = new MicLease();
        assertTrue(lease.take("background"));
        assertFalse(lease.take("background"));
        assertFalse(lease.take("foreground"));
    }
    @Test public void staleCompletionCannotUnlockANewerRecording() {
        MicLease lease = new MicLease();
        assertTrue(lease.take("first"));
        lease.release("first");
        assertTrue(lease.take("second"));
        lease.release("first");
        assertFalse(lease.take("third"));
        lease.release("second");
        assertTrue(lease.take("third"));
    }
}
