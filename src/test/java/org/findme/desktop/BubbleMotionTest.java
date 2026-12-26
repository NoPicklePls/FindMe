package org.findme.desktop;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BubbleMotionTest {
    @Test
    void pushesNeighborsAwayAndSettlesAtRestAfterRelease() {
        var motion = new BubbleMotion();
        assertFalse(motion.advance(0));
        motion.select(2);
        assertTrue(motion.advance(1.0 / 60));
        assertTrue(motion.offset(1) < 0);
        assertEquals(-motion.offset(1), motion.offset(3));
        assertFalse(motion.advance(1));
        assertEquals(1, motion.lift(2));
        assertEquals(-8, motion.offset(0));
        assertEquals(-16, motion.offset(1));
        assertEquals(0, motion.offset(2));
        assertEquals(16, motion.offset(3));

        motion.select(-1);
        assertFalse(motion.advance(1));
        for (int i = 0; i < 4; i++) {
            assertEquals(0, motion.lift(i));
            assertEquals(0, motion.offset(i));
        }
    }

    @Test
    void changingSelectionPreservesMomentumThenReversesDirection() {
        var motion = new BubbleMotion();
        motion.select(0);
        motion.advance(0.03);
        double previous = motion.offset(1);
        motion.select(3);
        assertEquals(previous, motion.offset(1));
        motion.advance(0.004);
        assertTrue(motion.offset(1) > previous);
        assertFalse(motion.advance(1));
        assertEquals(-4, motion.offset(0));
        assertEquals(-8, motion.offset(1));
        assertEquals(0, motion.lift(0));
        assertEquals(1, motion.lift(3));
    }

    @Test
    void usesElapsedTimeAcrossFrameRatesAndSurvivesALongPause() {
        var slow = new BubbleMotion();
        var fast = new BubbleMotion();
        slow.select(0);
        fast.select(0);
        for (int i = 0; i < 3; i++) slow.advance(1.0 / 30);
        for (int i = 0; i < 12; i++) fast.advance(1.0 / 120);
        assertEquals(slow.lift(0), fast.lift(0), 0.001);
        assertEquals(slow.offset(1), fast.offset(1), 0.01);
        assertTrue(slow.offset(1) / 16 > slow.offset(3) / 4);
        assertFalse(slow.advance(20));
        assertEquals(1, slow.lift(0));
        assertEquals(4, slow.offset(3));
    }
}
