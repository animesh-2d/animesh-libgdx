package com.jb.rts.player;

import com.jb.rts.mesh.blend.BlendableMesh;
import com.jb.rts.mesh.blend.ColorPalette;
import com.jb.rts.mesh.vat.VatAnimationData;
import com.jb.rts.mesh.vat.VatFormat;
import com.jb.rts.mesh.vat.VatMeshData;
import com.jb.rts.mesh.vat.VatPoseBaker;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the crossfade rule of {@link AnimationBlend}: two clips may only be mixed when their matrix
 * rows mean the same thing. A skinned export bakes one row per <em>bone</em>, the
 * {@link VatPoseBaker} fallback one row per <em>vertex</em> — since {@code MeshClipLoader} can now
 * mix both in one export (option C, per-clip fallback), a pair must be refused instead of letting
 * matching row counts trick {@link com.jb.rts.mesh.vat.VatAnimationBlender} into blending unrelated
 * matrices.
 *
 * <p>Headless: the helper under test never touches GL (only the batches would).</p>
 */
class AnimationBlendLayoutTest {

    /** Two expanded triangles — the smallest VAT mesh. Positions are irrelevant for the rule. */
    private static final int VERTICES = 6;

    private static final float[] BIND = {
        0f, 0f, 0f,
        1f, 0f, 0f,
        0f, 1f, 0f,
        1f, 1f, 0f,
        2f, 0f, 0f,
        2f, 1f, 0f
    };

    private static VatPoseBaker.Result bakePose(String name) {
        BlendableMesh frame = new BlendableMesh(name + "_0", BIND, new float[BIND.length],
            new int[]{0, 0, 0, 0, 0, 0}, new short[]{0, 1, 2, 3, 4, 5}, name, name, 0);
        ColorPalette palette = new ColorPalette();
        palette.addColor("red", 1f, 0f, 0f, 1f);
        return VatPoseBaker.bake(name, List.of(frame), palette);
    }

    private static VatAnimationData animation(String name, int bones) {
        return VatAnimationData.uniform(name, bones, 1, 24f, false, new float[bones * 16]);
    }

    /**
     * A hand-built skinned export: {@code bones} matrix rows, every vertex weighted 1 to
     * {@code v % bones}. With {@code bones == VERTICES} the row count matches a pose bake, which is
     * exactly the coincidence the rule must survive.
     */
    private static VatMeshData skinnedMesh(int bones) {
        int[] boneIds = new int[VERTICES * VatFormat.INFLUENCES];
        float[] weights = new float[VERTICES * VatFormat.INFLUENCES];
        for (int v = 0; v < VERTICES; v++) {
            boneIds[v * VatFormat.INFLUENCES] = bones == VERTICES ? v / 2 : v % bones;
            weights[v * VatFormat.INFLUENCES] = 1f;
        }
        String[] names = new String[bones];
        for (int b = 0; b < bones; b++) {
            names[b] = "bone" + b;
        }
        return new VatMeshData(BIND, new float[VERTICES * 4], boneIds, weights, null, names);
    }

    /** The {@code SKINNED}/{@code REST} groups of one export share one mesh instance. */
    @Test
    void clipsOnTheSameSkinShareTheirMatrixLayout() {
        VatMeshData mesh = skinnedMesh(3);
        VatAnimationData walk = animation("walk", 3);
        VatAnimationData rest = animation("rest", 3);

        assertTrue(AnimationBlend.sameMatrixLayout(mesh, walk, mesh, rest),
            "one shared skin = identical rows, so any two of its clips may crossfade");
    }

    /** Two pose bakes own separate meshes but the same per-vertex row layout. */
    @Test
    void poseBakedClipsBlendThoughEachOwnsItsMesh() {
        VatPoseBaker.Result walk = bakePose("demo_walk");
        VatPoseBaker.Result run = bakePose("demo_run");

        assertNotSame(walk.mesh(), run.mesh(), "the fallback bakes one mesh per animation group");
        assertTrue(AnimationBlend.sameMatrixLayout(walk.mesh(), walk.animation(),
            run.mesh(), run.animation()), "both are one-row-per-vertex bakes and must blend");
    }

    /** The mixed case option C makes possible: a skinned clip next to a pose-baked one. */
    @Test
    void skinnedClipIsNeverMixedWithAPoseBake() {
        VatPoseBaker.Result pose = bakePose("demo_walk");
        VatMeshData skinned = skinnedMesh(3);
        VatAnimationData skinnedWalk = animation("walk", 3);

        assertFalse(AnimationBlend.sameMatrixLayout(pose.mesh(), pose.animation(),
            skinned, skinnedWalk), "bone rows cannot be mixed with vertex rows");
        assertFalse(AnimationBlend.sameMatrixLayout(skinned, skinnedWalk,
            pose.mesh(), pose.animation()), "the rule must hold in both directions");
    }

    /** Equal row counts alone must not make a skinned clip look like a pose bake. */
    @Test
    void matchingRowCountsDoNotMakeASkinnedClipAPoseBake() {
        VatPoseBaker.Result pose = bakePose("demo_walk");
        VatMeshData skinned = skinnedMesh(VERTICES);
        VatAnimationData skinnedWalk = animation("walk", VERTICES);

        assertFalse(AnimationBlend.sameMatrixLayout(pose.mesh(), pose.animation(),
            skinned, skinnedWalk), "the bone ids, not the count, decide the layout");
    }

    /**
     * A vertex shared between two bones means real skinning, so the mesh is not a per-vertex pose
     * bake even though the row count still equals the vertex count. (The two weights must sum to 1
     * — {@link VatMeshData} normalizes them, so halving a single weight would be undone.)
     */
    @Test
    void poseBakeSignatureRequiresFullWeightOnItsOwnRow() {
        VatPoseBaker.Result pose = bakePose("demo_walk");
        float[] weights = pose.mesh().weights().clone();
        weights[0] = 0.5f;
        weights[1] = 0.5f;
        VatMeshData shared = new VatMeshData(pose.mesh().positions(), pose.mesh().colors(),
            pose.mesh().boneIds(), weights, null, pose.mesh().boneNames());

        assertFalse(AnimationBlend.sameMatrixLayout(pose.mesh(), pose.animation(),
            shared, pose.animation()), "rows must skin their own vertex with weight 1");
    }
}
