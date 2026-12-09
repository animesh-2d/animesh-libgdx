package com.jb.rts.player;

import com.badlogic.gdx.utils.IntArray;
import com.jb.rts.mesh.vat.VatAnimationData;
import com.jb.rts.mesh.vat.VatFormat;

import java.util.Arrays;
import java.util.List;

/**
 * The <b>pose-continuity follow-ups</b> of a loaded file: for every clip that plays once, the clips
 * whose <em>first</em> pose is the same as that clip's <em>last</em> pose.
 *
 * <p>An export is usually authored as a chain of one-shot clips that hand over seamlessly
 * ({@code jump_l} ends in the pose {@code fly_l} starts with, {@code fly_l} ends where
 * {@code land_l} begins, {@code land_l} ends on {@code walk_l}'s first frame). Neither the clip
 * names nor the export carry that information — only the baked poses do, and those are exactly what
 * this class compares.</p>
 *
 * <h3>What counts as a follow-up</h3>
 * <ul>
 *   <li>Only a <b>non-looping</b> clip is a <em>chain start</em>: a looping clip has no end pose it
 *       could hand over from (its last frame is not played as a resting pose), and a single-frame
 *       clip has no second pose at all.</li>
 *   <li>Its last frame's baked bone matrices are compared element-wise with the first frame's
 *       matrices of every other clip; a candidate matches when the largest absolute difference stays
 *       within {@link #DEFAULT_EPSILON} (matrix translation columns included).</li>
 *   <li>Both clips must have the same {@link VatAnimationData#boneCount()}, otherwise the rows mean
 *       different things and a "match" would be coincidence. A bone-less export bakes its expanded
 *       vertex rows as bones, so the same test compares vertex poses there — the same poses the
 *       editor authored.</li>
 *   <li><b>All</b> matches are kept. {@link #followUp(int)} reports a successor only when it is
 *       unique, so an ambiguous hand-off (two clips that both start with that pose, e.g. a mirrored
 *       variant) is shown on the graph but never chained automatically.</li>
 * </ul>
 *
 * <h3>Cost</h3>
 * Built once per load: {@code O(clips² × bones)} float comparisons with an early exit on the first
 * difference, and only {@code int[]} per state is kept — the (potentially large) matrix arrays of
 * the clips can still be garbage-collected with their batches. {@link #followUps(int)} hands out a
 * shared array, so nothing is allocated while the graph draws.
 *
 * <p>GL-free and dependency-free (only the baked {@link VatAnimationData}), so it runs headless.
 *
 * @see PlayerAnimationFsm#followUp(int)
 */
public final class FollowUpAnalysis {

    /**
     * Largest absolute difference between two bone-matrix elements that still counts as the same
     * pose. A file whose clips were authored as one continuous chain matches with {@code 0}, so the
     * tolerance only absorbs float noise from baking.
     */
    public static final float DEFAULT_EPSILON = 1e-3f;

    /** Shared empty result — a state without a follow-up never gets a fresh array. */
    private static final int[] NONE = new int[0];

    /** Follow-up target indices per state; every entry is non-null and must not be modified. */
    private final int[][] followUps;

    private FollowUpAnalysis(int[][] followUps) {
        this.followUps = followUps;
    }

    /**
     * An analysis without any follow-up (nothing loaded, or a file whose poses never line up).
     *
     * @param stateCount number of states the machine knows
     */
    public static FollowUpAnalysis none(int stateCount) {
        int count = Math.max(0, stateCount);
        int[][] empty = new int[count][];
        Arrays.fill(empty, NONE);
        return new FollowUpAnalysis(empty);
    }

    /**
     * Analyses the poses of one loaded file.
     *
     * @param clips the baked clips, in animation order; entries may be {@code null} for an animation
     *              that failed to bake, and the list itself may be {@code null}
     * @return the analysis, never {@code null}
     */
    public static FollowUpAnalysis of(List<VatAnimationData> clips) {
        int count = clips != null ? clips.size() : 0;
        int[][] found = new int[count][];
        for (int from = 0; from < count; from++) {
            VatAnimationData end = clips.get(from);
            found[from] = NONE;
            if (!canChainFrom(end)) continue;
            IntArray targets = null;
            for (int to = 0; to < count; to++) {
                if (to == from) continue;
                VatAnimationData start = clips.get(to);
                if (start == null || start == end) continue;
                if (samePose(end, start, DEFAULT_EPSILON)) {
                    if (targets == null) targets = new IntArray(2);
                    targets.add(to);
                }
            }
            if (targets != null) found[from] = targets.toArray();
        }
        return new FollowUpAnalysis(found);
    }

    /**
     * True when {@code clip} may start a chain: it plays once and has more than one pose to compare.
     *
     * @param clip the baked clip, or {@code null}
     */
    public static boolean canChainFrom(VatAnimationData clip) {
        return clip != null && clip.frameCount() > 1 && !clip.looping();
    }

    /**
     * Compares the <b>last</b> pose of {@code end} with the <b>first</b> pose of {@code start}.
     *
     * @param end     the clip that finishes
     * @param start   the clip that would continue
     * @param epsilon largest accepted absolute difference per matrix element
     * @return {@code true} when every bone matrix of both poses is within {@code epsilon}
     */
    public static boolean samePose(VatAnimationData end, VatAnimationData start, float epsilon) {
        if (end == null || start == null) return false;
        if (end.boneCount() != start.boneCount()) return false;
        float[] a = end.boneMatrices();
        float[] b = start.boneMatrices();
        int perBone = VatFormat.FLOATS_PER_MATRIX;
        int strideA = end.frameCount() * perBone;
        int strideB = start.frameCount() * perBone;
        int oa = VatFormat.matrixFloatOffset(0, end.frameCount() - 1, end.frameCount());
        int ob = VatFormat.matrixFloatOffset(0, 0, start.frameCount());
        for (int bone = 0; bone < end.boneCount(); bone++, oa += strideA, ob += strideB) {
            for (int i = 0; i < perBone; i++) {
                // `!(… <= epsilon)` also rejects NaN, which would otherwise compare as "equal".
                if (!(Math.abs(a[oa + i] - b[ob + i]) <= epsilon)) return false;
            }
        }
        return true;
    }

    /** Number of states this analysis was built for. */
    public int stateCount() {
        return followUps.length;
    }

    /** True when the file has no follow-up at all (the graph can skip the pass). */
    public boolean isEmpty() {
        for (int[] targets : followUps) {
            if (targets.length > 0) return false;
        }
        return true;
    }

    /**
     * Every clip whose first pose continues the last pose of state {@code source}, in animation
     * order.
     *
     * @param source index into the loaded animation list
     * @return the targets (empty when there is none, or the index is out of range); <b>shared</b> —
     *         do not modify
     */
    public int[] followUps(int source) {
        return source >= 0 && source < followUps.length ? followUps[source] : NONE;
    }

    /**
     * The <b>unique</b> follow-up of {@code source} — what the machine chains into when that clip
     * finishes.
     *
     * @param source index into the loaded animation list
     * @return the target index, or {@code -1} when there is none or the hand-off is ambiguous
     *         (more than one clip starts with that pose)
     */
    public int followUp(int source) {
        int[] targets = followUps(source);
        return targets.length == 1 ? targets[0] : -1;
    }

    /**
     * True when {@code target} continues {@code source} (one of possibly several candidates).
     *
     * @param source index of the clip that finishes
     * @param target index of the clip that starts with its last pose
     */
    public boolean hasFollowUp(int source, int target) {
        int[] targets = followUps(source);
        for (int i = 0; i < targets.length; i++) {
            if (targets[i] == target) return true;
        }
        return false;
    }
}
