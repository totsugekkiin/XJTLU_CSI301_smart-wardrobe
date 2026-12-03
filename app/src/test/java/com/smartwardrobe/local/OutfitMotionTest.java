package com.smartwardrobe.local;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class OutfitMotionTest {
    private static final class Actions implements OutfitMotion.Actions {
        final List<Integer> focus = new ArrayList<>();
        final List<Integer> steps = new ArrayList<>();
        int shuffles;
        public void focus(int row) { focus.add(row); }
        public void step(int direction) { steps.add(direction); }
        public void shuffle() { shuffles++; }
    }

    @Test public void heldPitchRequiresReturnToNeutralBeforeAnotherFocus() {
        Actions actions = new Actions();
        OutfitMotion motion = new OutfitMotion(actions);
        motion.posture(0, 0, 0);
        motion.posture(19, 0, 500);
        motion.posture(25, 0, 1100);
        motion.posture(13, 0, 1700);
        motion.posture(-25, 0, 2300);
        assertEquals(List.of(1), actions.focus);
        motion.posture(12, 0, 2400);
        motion.posture(-19, 0, 2500);
        assertEquals(List.of(1, 0), actions.focus);
    }

    @Test public void pitchBoundariesAndCooldownRemainStrict() {
        Actions actions = new Actions();
        OutfitMotion motion = new OutfitMotion(actions);
        motion.posture(0, 0, 0);
        motion.posture(18, 0, 500);
        assertTrue(actions.focus.isEmpty());
        motion.posture(19, 0, 600);
        motion.posture(-12, 0, 700);
        motion.posture(-19, 0, 1099);
        assertEquals(List.of(1), actions.focus);
        motion.posture(-19, 0, 1100);
        assertEquals(List.of(1, 0), actions.focus);
    }

    @Test public void releaseDoesNotRearmHeldPitchButCalibrationDoes() {
        Actions actions = new Actions();
        OutfitMotion motion = new OutfitMotion(actions);
        motion.posture(10, 0, 0);
        motion.posture(30, 0, 500);
        motion.release();
        motion.posture(30, 0, 1200);
        assertEquals(List.of(1), actions.focus);
        motion.reset();
        motion.posture(30, 0, 1300);
        motion.posture(50, 0, 1800);
        assertEquals(List.of(1, 1), actions.focus);
    }

    @Test public void rollRepeatsAndShakeCooldownStillWorkWhilePitchLatched() {
        Actions actions = new Actions();
        OutfitMotion motion = new OutfitMotion(actions);
        motion.posture(0, 0, 0);
        motion.posture(19, 16, 500);
        motion.posture(19, 16, 900);
        motion.posture(19, 12, 1000);
        motion.posture(19, -16, 1100);
        assertEquals(List.of(1, 1, -1), actions.steps);
        assertEquals(List.of(1), actions.focus);
        motion.acceleration(13, 1200);
        motion.acceleration(14, 1200);
        motion.acceleration(14, 1999);
        motion.acceleration(14, 2000);
        assertEquals(2, actions.shuffles);
    }
}
