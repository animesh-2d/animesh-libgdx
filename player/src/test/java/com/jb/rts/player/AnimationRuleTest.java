package com.jb.rts.player;

import com.jb.rts.mesh.vat.VatAnimationData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link AnimationRule#infer}: <b>looping follows the clip's own {@code looping}
 * flag, never its name.</b> That is what makes a bone-less (pose-baked) and a skinned export behave
 * identically, and what lets a clip such as {@code runf_l} loop exactly as the file declares.
 */
class AnimationRuleTest {

    /** Three frames over one second, with the given looping flag. */
    private static VatAnimationData clip(boolean looping) {
        return new VatAnimationData("clip", 1, 3, 2f, looping, new float[]{0f, 0.5f, 1f},
            new float[48]);
    }

    @Test
    void loopingFlagMakesAnyNameLoop() {
        // Regression: runf_l / runf_r declared "looping": true but the old rule only looped a
        // hard-coded set of names, so "runf" fell through to a one-shot that stopped and returned.
        for (String name : new String[]{"runf_l", "runf_r", "walk", "walk_l", "run", "spin",
                                        "attack", "idle"}) {
            assertEquals(AnimationRule.LOOPING, AnimationRule.infer(name, clip(true)),
                name + " declares looping=true and must loop");
        }
    }

    @Test
    void notLoopingFlagMakesAnyNamePlayOnce() {
        // The name must not force a loop either: a "walk" that says looping=false plays once.
        for (String name : new String[]{"walk", "run", "runf_l", "idle", "spin"}) {
            assertEquals(AnimationRule.ONE_SHOT, AnimationRule.infer(name, clip(false)),
                name + " declares looping=false and must not loop");
        }
    }

    @Test
    void terminalNamesHoldTheLastFrameWhenTheyDoNotLoop() {
        for (String name : new String[]{"die", "death", "dead", "dying"}) {
            assertEquals(AnimationRule.TERMINAL, AnimationRule.infer(name, clip(false)),
                name + " must hold its last frame");
        }
    }

    @Test
    void anExplicitLoopingFlagOverridesTheTerminalConvention() {
        // Honor the data: if the file says a "die" clip loops, it loops.
        assertEquals(AnimationRule.LOOPING, AnimationRule.infer("die", clip(true)));
    }

    @Test
    void unknownOrMissingClipBakesToAOneShot() {
        assertEquals(AnimationRule.ONE_SHOT, AnimationRule.infer("spin", null));
        assertEquals(AnimationRule.ONE_SHOT, AnimationRule.infer(null, null));
        assertEquals(AnimationRule.ONE_SHOT, AnimationRule.infer("", null));
    }

    @Test
    void singleFrameClipsNeverLoop() {
        // A one-pose clip cannot visibly loop; keep it a one-shot even if it declares looping.
        VatAnimationData onePose = new VatAnimationData("rest", 1, 1, 1f, true,
            new float[]{0f}, new float[16]);
        assertEquals(AnimationRule.ONE_SHOT, AnimationRule.infer("rest", onePose));
    }

    @Test
    void terminalNamesStillMatchCaseAndSeparatorInsensitively() {
        assertEquals(AnimationRule.TERMINAL, AnimationRule.infer("Die (hit)", clip(false)));
        assertEquals(AnimationRule.TERMINAL, AnimationRule.infer("  DEAD  ", clip(false)));
    }

    @Test
    void ruleLabelsAreTheOnesTheGraphShows() {
        assertEquals("Looping", AnimationRule.LOOPING.label());
        assertEquals("One-Shot \u2192 Idle", AnimationRule.ONE_SHOT.label());
        assertEquals("Terminal", AnimationRule.TERMINAL.label());
    }
}
