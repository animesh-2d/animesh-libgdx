package com.jb.rts.player;

import com.jb.rts.mesh.vat.VatAnimationData;
import com.jb.rts.mesh.vat.VatFormat;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link FollowUpAnalysis}: the pose-continuity chains an export authors by ending one
 * clip in the pose the next one starts with. GL-free, so it runs headless.
 *
 * <p>Each test protects one documented rule of the analysis — which clips may chain at all, how the
 * last pose is compared with the first, the tolerance, and how ambiguity is reported.</p>
 */
class FollowUpAnalysisTest {

    private static final int BONES = 2;
    private static final int FRAMES = 3;

    // ------------------------------------------------------------------ helpers

    /**
     * A clip whose frames are filled with the given pose values, one per frame. Every bone of a frame
     * gets {@code pose + boneIndex}, so bones stay distinguishable while a whole pose is one number.
     */
    private static VatAnimationData clip(String name, boolean looping, float... poses) {
        int frames = poses.length;
        float[] times = new float[frames];
        float[] matrices = new float[BONES * frames * VatFormat.FLOATS_PER_MATRIX];
        for (int frame = 0; frame < frames; frame++) {
            times[frame] = frame / 30f;
            for (int bone = 0; bone < BONES; bone++) {
                int offset = VatFormat.matrixFloatOffset(bone, frame, frames);
                Arrays.fill(matrices, offset, offset + VatFormat.FLOATS_PER_MATRIX,
                    poses[frame] + bone);
            }
        }
        return new VatAnimationData(name, BONES, frames, 30f, looping, times, matrices);
    }

    /** A one-shot clip that starts at pose {@code first} and ends at {@code last}. */
    private static VatAnimationData ramp(String name, float first, float last) {
        return clip(name, false, first, (first + last) / 2f, last);
    }

    /** The analysed state list of the classic authored chain (walk loops, everything else does not). */
    private static FollowUpAnalysis authoredChain() {
        List<VatAnimationData> clips = new ArrayList<>();
        clips.add(clip("walk_l", true, 40f, 40f, 40f));
        clips.add(ramp("jump_l", 10f, 20f));
        clips.add(ramp("fly_l", 20f, 30f));
        clips.add(ramp("land_l", 30f, 40f));
        return FollowUpAnalysis.of(clips);
    }

    // ------------------------------------------------------------------ detected chains

    @Test
    void lastPoseThatEqualsTheNextFirstPoseIsAFollowUp() {
        FollowUpAnalysis analysis = authoredChain();
        assertEquals(4, analysis.stateCount());
        assertFalse(analysis.isEmpty());

        assertEquals(2, analysis.followUp(1), "jump_l ends where fly_l starts");
        assertEquals(3, analysis.followUp(2), "fly_l ends where land_l starts");
        assertEquals(0, analysis.followUp(3), "land_l ends on walk_l's first frame");
        assertTrue(analysis.hasFollowUp(3, 0));
    }

    @Test
    void aLoopingClipNeverStartsAChain() {
        FollowUpAnalysis analysis = authoredChain();
        assertEquals(-1, analysis.followUp(0), "walk_l loops: its last frame is not a resting pose");
        assertEquals(0, analysis.followUps(0).length);
    }

    @Test
    void aChainMayEndInALoopingClip() {
        FollowUpAnalysis analysis = authoredChain();
        assertEquals(0, analysis.followUp(3), "land_l hands over to the looping walk_l");
        int[] targets = analysis.followUps(3);
        assertEquals(1, targets.length, "exactly one clip continues land_l");
        assertEquals(0, targets[0], "and it is the looping walk_l");
    }

    // ------------------------------------------------------------------ rejected candidates

    @Test
    void clipsThatDoNotShareThePoseHaveNoFollowUp() {
        List<VatAnimationData> clips = List.of(ramp("a", 10f, 20f), ramp("b", 21f, 30f));
        FollowUpAnalysis analysis = FollowUpAnalysis.of(clips);
        assertEquals(-1, analysis.followUp(0), "20 is not 21");
        assertTrue(analysis.isEmpty());
    }

    @Test
    void aClipIsNeverItsOwnFollowUp() {
        // A clip that ends exactly where it began would otherwise chain into itself forever.
        List<VatAnimationData> clips = List.of(ramp("punch", 7f, 7f));
        FollowUpAnalysis analysis = FollowUpAnalysis.of(clips);
        assertEquals(-1, analysis.followUp(0));
    }

    @Test
    void singleFrameClipsHaveNoPoseToHandOver() {
        List<VatAnimationData> clips = new ArrayList<>();
        clips.add(clip("pose", false, 5f));
        clips.add(ramp("next", 5f, 9f));
        FollowUpAnalysis analysis = FollowUpAnalysis.of(clips);
        assertEquals(-1, analysis.followUp(0), "one frame: nowhere to come from or go to");
        assertEquals(-1, analysis.followUp(1), "next cannot continue an unplayed clip");
    }

    @Test
    void clipsWithDifferentBoneCountsNeverMatch() {
        VatAnimationData end = new VatAnimationData("end", 1, FRAMES, 30f, false, null,
            new float[FRAMES * VatFormat.FLOATS_PER_MATRIX]);
        VatAnimationData start = new VatAnimationData("start", BONES, FRAMES, 30f, false, null,
            new float[BONES * FRAMES * VatFormat.FLOATS_PER_MATRIX]);
        assertFalse(FollowUpAnalysis.samePose(end, start, FollowUpAnalysis.DEFAULT_EPSILON),
            "different row counts would make the comparison meaningless");
    }

    @Test
    void nullClipsAreTolerated() {
        FollowUpAnalysis none = FollowUpAnalysis.of(null);
        assertEquals(0, none.stateCount());
        assertTrue(none.isEmpty());
        assertEquals(0, none.followUps(0).length);
        assertEquals(-1, none.followUp(-1));

        List<VatAnimationData> withHole = new ArrayList<>();
        withHole.add(null);
        withHole.add(ramp("b", 10f, 20f));
        FollowUpAnalysis analysis = FollowUpAnalysis.of(withHole);
        assertEquals(2, analysis.stateCount(), "a failed bake keeps its state slot");
        assertEquals(-1, analysis.followUp(0));
    }

    // ------------------------------------------------------------------ tolerance

    @Test
    void tinyBakingNoiseStillCountsAsTheSamePose() {
        float noise = FollowUpAnalysis.DEFAULT_EPSILON / 10f;
        VatAnimationData end = clip("jump_l", false, 0f, 20f);
        VatAnimationData start = clip("fly_l", false, 20f + noise, 30f);
        assertTrue(FollowUpAnalysis.samePose(end, start, FollowUpAnalysis.DEFAULT_EPSILON));
    }

    @Test
    void aVisiblyDifferentPoseIsRejected() {
        VatAnimationData end = clip("jump_l", false, 0f, 20f);
        VatAnimationData start = clip("fly_l", false, 20.5f, 30f);
        assertFalse(FollowUpAnalysis.samePose(end, start, FollowUpAnalysis.DEFAULT_EPSILON));
    }

    @Test
    void aNaNMatrixElementIsNeverTheSamePose() {
        VatAnimationData end = clip("a", false, 0f, Float.NaN);
        VatAnimationData start = clip("b", false, Float.NaN, 1f);
        assertFalse(FollowUpAnalysis.samePose(end, start, Float.POSITIVE_INFINITY),
            "NaN must not compare equal just because the tolerance is infinite");
    }

    // ------------------------------------------------------------------ ambiguity

    @Test
    void everyCandidateIsReportedButOnlyAUniqueOneIsChained() {
        // jump ends where BOTH fly variants start (a mirrored pair): the machine cannot pick one.
        List<VatAnimationData> clips = List.of(
            ramp("jump", 10f, 20f),
            ramp("fly_l", 20f, 30f),
            ramp("fly_r", 20f, 31f));
        FollowUpAnalysis analysis = FollowUpAnalysis.of(clips);
        int[] targets = analysis.followUps(0);
        assertEquals(2, targets.length, "the graph shows both dashed edges");
        assertEquals(1, targets[0]);
        assertEquals(2, targets[1]);
        assertEquals(-1, analysis.followUp(0), "but an ambiguous hand-off is never chained");
        assertTrue(analysis.hasFollowUp(0, 2));
        assertFalse(analysis.hasFollowUp(2, 0));
    }

    @Test
    void noneKeepsEveryStateWithoutAFollowUp() {
        FollowUpAnalysis none = FollowUpAnalysis.none(3);
        assertEquals(3, none.stateCount());
        assertTrue(none.isEmpty());
        for (int i = 0; i < 3; i++) {
            assertEquals(0, none.followUps(i).length);
            assertSame(none.followUps(i), none.followUps(i), "the empty result is shared");
        }
    }
}
