package com.jb.rts.mesh.vat;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.math.Matrix4;
import com.jb.rts.mesh.blend.BlendableMesh;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the editor's <b>zero-length switch pair</b>: a gated attachment (a bone with scale 0 while
 * it is off) changes state between two frames that share one timestamp. The pair is the only
 * switch marker a {@code .vat} file or a pose bake carries, so it has to survive every runtime
 * path — time to frame conversion, instance phase offsets, the binary container and the bake
 * itself — without a format version bump or a shader change.
 */
class VatSwitchSamplesTest {

    private static final float EPS = 1e-5f;

    /**
     * Five frames in one second; frames {@code 2} and {@code 3} share {@code 0.5 s}, i.e. the
     * attachment is placed up to frame 2 and gated from frame 3 on.
     */
    private static final float[] SWITCH_TIMES = {0f, 0.25f, 0.5f, 0.5f, 1f};

    /** Frame at which the gated state starts (the later half of the pair). */
    private static final int SWITCH_FRAME = 3;

    /**
     * Two-bone clip: bone 0 is always placed, bone 1 is placed up to frame {@link #SWITCH_FRAME}
     * and collapsed to scale 0 from there on (exactly what the editor now exports).
     */
    private static VatAnimationData gatedClip() {
        int frames = SWITCH_TIMES.length;
        float[] matrices = new float[VatFormat.matrixFloatCount(2, frames)];
        Matrix4 placed = new Matrix4().idt();
        Matrix4 gated = new Matrix4().idt().scale(0f, 0f, 1f);
        for (int frame = 0; frame < frames; frame++) {
            Matrix4 bone1 = frame >= SWITCH_FRAME ? gated : placed;
            System.arraycopy(placed.val, 0, matrices,
                VatFormat.matrixFloatOffset(0, frame, frames), VatFormat.FLOATS_PER_MATRIX);
            System.arraycopy(bone1.val, 0, matrices,
                VatFormat.matrixFloatOffset(1, frame, frames), VatFormat.FLOATS_PER_MATRIX);
        }
        return new VatAnimationData("gate", 2, frames, 4f, true, SWITCH_TIMES, matrices);
    }

    // =======================================================================
    // The pair rule
    // =======================================================================

    @Test
    void onlyTheLaterHalfOfThePairIsASwitchSample() {
        VatAnimationData clip = gatedClip();

        assertFalse(clip.isSwitchSample(0), "frame 0 has no predecessor");
        assertFalse(clip.isSwitchSample(1));
        assertFalse(clip.isSwitchSample(2), "the pair's earlier frame is the old state");
        assertTrue(clip.isSwitchSample(SWITCH_FRAME), "frame 3 shares frame 2's timestamp");
        assertFalse(clip.isSwitchSample(4), "the pair is over after one frame");
        assertFalse(clip.isSwitchSample(-1));
        assertFalse(clip.isSwitchSample(99), "out of range is never a switch");

        assertTrue(clip.hasSwitchSamples());
        assertFalse(VatAnimationData.uniform("uniform", 2, 5, 4f, true, new float[2 * 5 * 16])
            .hasSwitchSamples(), "a uniform grid has no pairs");
    }

    @Test
    void aSwitchPairCountsAsAStepEvenWithoutAnExportMask() {
        VatAnimationData clip = gatedClip();

        // No stepFrames mask: `.vat` files cannot store one, so the pair must provide the flag.
        assertEquals(0, clip.stepFrames().length);
        assertTrue(clip.hasStepFrames(), "the pair alone makes the clip a stepping clip");
        assertTrue(clip.isStepFrame(SWITCH_FRAME));
        assertFalse(clip.isStepFrame(SWITCH_FRAME - 1));

        // An explicit mask keeps working and is OR-ed with the pair.
        boolean[] mask = {false, true, false, false, false};
        float[] matrices = new float[VatFormat.matrixFloatCount(1, 5)];
        VatAnimationData masked = new VatAnimationData("mask", 1, 5, 4f, true,
            SWITCH_TIMES, matrices, 0, null, mask);
        assertTrue(masked.isStepFrame(1), "the export's own flag survives");
        assertTrue(masked.isStepFrame(SWITCH_FRAME), "the pair still counts");
        assertFalse(masked.isStepFrame(0));
    }

    // =======================================================================
    // Time -> frame
    // =======================================================================

    @Test
    void frameAtNeverReturnsAnIndexInsideThePair() {
        VatAnimationData clip = gatedClip();

        // On the shared timestamp the later sample wins, so the new state starts there.
        assertEquals(SWITCH_FRAME, clip.frameAt(0.5f), EPS);
        assertEquals(1f, clip.frameAt(0.25f), EPS, "the pair's earlier frame is its own keyframe");
        assertEquals(1.96f, clip.frameAt(0.49f), EPS, "still approaching the old state");

        for (float seconds = 0f; seconds <= 1f; seconds += 0.005f) {
            float frame = clip.frameAt(seconds);
            assertFalse(frame > 2f + 1e-3f && frame < 3f - 1e-3f,
                "t=" + seconds + " returned " + frame + ", inside the zero-length pair");
        }
        assertEquals(4f, clip.frameAt(5f), EPS, "clamped to the last frame");
    }

    @Test
    void wrapFramePullsAnInstancePhaseOutOfThePair() {
        VatAnimationData clip = gatedClip();

        assertEquals(2f, clip.wrapFrame(2.5f), EPS,
            "a phase inside the pair holds the old state instead of blending two states");
        assertEquals(1.5f, clip.wrapFrame(1.5f), EPS, "ordinary intervals stay fractional");
        assertEquals(3.5f, clip.wrapFrame(3.5f), EPS, "after the pair normal blending resumes");
        // 5 frames per cycle: the second cycle's pair is frames 2/3 again.
        assertEquals(2f, clip.wrapFrame(5f + 2.5f), EPS);
        assertEquals(2f, clip.wrapFrame(-2.5f), EPS, "negative phases wrap into the pair as well");
    }

    // =======================================================================
    // Binary container
    // =======================================================================

    @Test
    void vatRoundTripKeepsTheSwitch(@TempDir File dir) {
        VatAnimationData clip = gatedClip();
        VatMeshData mesh = new VatMeshData(
            new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0},
            new float[]{1, 0, 0, 1, 0, 1, 0, 1, 0, 0, 1, 1},
            new int[]{0, 0, 0, 1, 1, 1, 0, 1, 0},
            new float[]{1, 0, 0, 1, 0, 0, 0.5f, 0.5f, 0},
            null, new String[]{"a", "b"});

        FileHandle single = new FileHandle(new File(dir, "gate.vat"));
        VatFile.write(single, mesh, clip);
        VatAnimationData loaded = VatFile.load(single).animation();

        assertArrayEquals(SWITCH_TIMES, loaded.frameTimes(), 0f, "times are stored verbatim");
        assertTrue(loaded.isSwitchSample(SWITCH_FRAME));
        assertTrue(loaded.hasStepFrames(), "the loaded clip still steps, without a mask block");
        assertEquals(SWITCH_FRAME, loaded.frameAt(0.5f), EPS);

        FileHandle multi = new FileHandle(new File(dir, "gate2.vat"));
        VatFile.writeAll(multi, mesh, List.of(clip, clip));
        VatAnimationData fromContainer = VatFile.loadAll(multi).animations().get(1);

        assertArrayEquals(SWITCH_TIMES, fromContainer.frameTimes(), 0f);
        assertTrue(fromContainer.isStepFrame(SWITCH_FRAME));
        assertEquals(SWITCH_FRAME, fromContainer.frameAt(0.5f), EPS);
    }

    // =======================================================================
    // Pose bake (an export without a skin block)
    // =======================================================================

    @Test
    void poseBakeKeepsTheAuthoredTimesAndTheCollapsedPose() {
        float[] bind = {0, 0, 0, 1, 0, 0, 0, 1, 0};
        short[] indices = {0, 1, 2};
        int[] colorIndices = {0, 1, 2};

        // Frames 0..2 move normally; frames 3 and 4 collapse every vertex onto one point, i.e. the
        // pose export's version of a size-0 attachment gate.
        BlendableMesh[] poses = new BlendableMesh[SWITCH_TIMES.length];
        for (int frame = 0; frame < poses.length; frame++) {
            float[] offsets = new float[bind.length];
            boolean gated = frame >= SWITCH_FRAME;
            for (int v = 0; v < 3; v++) {
                offsets[v * 3]     = gated ? 0.5f - bind[v * 3]     : 0.1f * frame;
                offsets[v * 3 + 1] = gated ? 0.5f - bind[v * 3 + 1] : 0.2f * frame;
            }
            poses[frame] = new BlendableMesh("gate_" + frame, bind, offsets, colorIndices, indices,
                "demo", "gate", frame);
        }

        VatAnimationData animation = VatPoseBaker.bake("demo_gate", List.of(poses), null, 4f,
            SWITCH_TIMES, null, null, null).animation();

        assertArrayEquals(SWITCH_TIMES, animation.frameTimes(), 0f,
            "the pose path must not replace the authored times with a uniform grid");
        assertTrue(animation.isStepFrame(SWITCH_FRAME), "the pair marks the switch here too");
        assertEquals(SWITCH_FRAME, animation.frameAt(0.5f), EPS);

        // The gated frames really are collapsed: every vertex sits on the same point.
        Matrix4 m = new Matrix4();
        for (int v = 0; v < 3; v++) {
            animation.boneMatrix(v, SWITCH_FRAME, m);
            float x = m.val[0] * bind[v * 3] + m.val[4] * bind[v * 3 + 1] + m.val[12];
            float y = m.val[1] * bind[v * 3] + m.val[5] * bind[v * 3 + 1] + m.val[13];
            assertEquals(0.5f, x, EPS, "vertex " + v + " x of the collapsed frame");
            assertEquals(0.5f, y, EPS, "vertex " + v + " y of the collapsed frame");
        }
    }
}
