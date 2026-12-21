package com.jb.rts.player;

import com.badlogic.gdx.files.FileHandle;
import com.jb.rts.mesh.blend.BlendableMesh;
import com.jb.rts.mesh.blend.MeshExport;
import com.jb.rts.mesh.blend.MeshExportLoader;
import com.jb.rts.mesh.blend.MeshSkin;
import com.jb.rts.mesh.blend.MeshSkinClip;
import com.jb.rts.mesh.vat.VatFormat;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the <b>per-group</b> bake decision of {@link ClipBakePlan}: a skinned export whose odd clip
 * cannot use the shared skin must keep the shared-skin (blendable) path for every other animation
 * and only pose-bake the odd one. Before that split the whole export fell back to
 * {@code VatPoseBaker}, which lost every blend and inflated the matrix texture to one row per
 * vertex for all clips.
 *
 * <p>No GL context is needed â€” {@link ClipBakePlan} is deliberately GL-free, which is exactly why
 * the decision is testable here ({@code MeshClipLoader} only performs the bakes).
 */
class ClipBakePlanTest {

    /** Shared example with a real {@code skin} block; relative to the {@code player} module. */
    private static final Path SKINNED_EXAMPLE = Path.of("..", "test-assets", "meshes",
        "dino_longneck-export.json");

    /** Shared example without any bones (the pose path must handle all of it). */
    private static final Path BONE_LESS_EXAMPLE = Path.of("..", "test-assets", "meshes",
        "fire-export.json");

    /** Six expanded vertices (two triangles) â€” the smallest expanded mesh VAT accepts. */
    private static final float[] BIND = {
        0f, 0f, 0f,
        1f, 0f, 0f,
        0f, 1f, 0f,
        1f, 1f, 0f,
        2f, 0f, 0f,
        2f, 1f, 0f
    };

    private static final short[] INDICES = {0, 1, 2, 3, 4, 5};
    private static final int[] COLORS = {0, 0, 0, 0, 0, 0};

    private static BlendableMesh pose(String animation, int index, float dx) {
        float[] offsets = new float[BIND.length];
        for (int i = 0; i < offsets.length; i += BlendableMesh.POSITION_FLOATS) {
            offsets[i] = dx;
        }
        return new BlendableMesh("demo_" + animation + "_" + index, BIND, offsets, COLORS, INDICES,
            "demo", animation, index);
    }

    /** One bone row, three influences per vertex, every influence on that row. */
    private static MeshSkin singleBoneSkin() {
        int influences = VatFormat.INFLUENCES;
        int vertices = BIND.length / BlendableMesh.POSITION_FLOATS;
        int[] boneIds = new int[vertices * influences];
        float[] weights = new float[vertices * influences];
        for (int v = 0; v < vertices; v++) {
            weights[v * influences] = 1f;
        }
        return new MeshSkin(new String[]{"bone"}, influences, boneIds, weights, null, -1,
            new float[]{0f}, new float[]{0f}, new float[]{1f}, new float[]{0f});
    }

    /** An identity clip with {@code frames} keyframes on {@link #singleBoneSkin()}. */
    private static MeshSkinClip identityClip(String name, int frames) {
        float[] times = new float[frames];
        for (int f = 0; f < frames; f++) times[f] = f / 30f;
        float[] matrices = new float[frames * MeshSkinClip.FLOATS_PER_MATRIX];
        for (int f = 0; f < frames; f++) {
            int base = f * MeshSkinClip.FLOATS_PER_MATRIX;
            matrices[base] = 1f;     // m00
            matrices[base + 4] = 1f; // m11
        }
        return new MeshSkinClip(name, false, 30f, 1, times, matrices);
    }

    /** Groups the export's poses by animation name, exactly like {@code MeshClipLoader}. */
    private static Map<String, List<BlendableMesh>> groupPoses(MeshExport export) {
        Map<String, List<BlendableMesh>> byName = new LinkedHashMap<>();
        for (BlendableMesh mesh : export.meshes) {
            byName.computeIfAbsent(mesh.poseName, key -> new ArrayList<>()).add(mesh);
        }
        return byName;
    }

    private static ClipBakePlan.Group groupNamed(ClipBakePlan plan, String name) {
        for (ClipBakePlan.Group group : plan.groups()) {
            if (group.name().equals(name)) return group;
        }
        throw new AssertionError("plan has no group '" + name + "'");
    }

    /** Two poses, one skin: {@code walk} aligns (2 frames), {@code run} does not (3 frames). */
    private static List<BlendableMesh> walkPoses() {
        return List.of(pose("walk", 0, 0f), pose("walk", 1, 0.5f));
    }

    private static Map<String, List<BlendableMesh>> alignedAndMismatchedClips() {
        Map<String, List<BlendableMesh>> byName = new LinkedHashMap<>();
        byName.put("walk", walkPoses());
        byName.put("run", List.of(pose("run", 0, 0f), pose("run", 1, 0.25f)));
        return byName;
    }

    private static ClipBakePlan mixedPlan() {
        return ClipBakePlan.decide(singleBoneSkin(),
            List.of(identityClip("walk", 2), identityClip("run", 3)),
            pose("rest", 0, 0f), alignedAndMismatchedClips());
    }

    // ------------------------------------------------------------------ the decision

    @Test
    void onlyTheClipThatCannotAlignWithItsPosesFallsBack() {
        ClipBakePlan plan = mixedPlan();

        ClipBakePlan.Group walk = groupNamed(plan, "walk");
        assertEquals(ClipBakePlan.Kind.SKINNED, walk.kind(),
            "a clip with one pose per frame must keep the shared-skin path");
        assertNotNull(walk.clip(), "a skinned group carries its clip");
        assertNull(walk.reason(), "a skinned group needs no fallback reason");

        ClipBakePlan.Group run = groupNamed(plan, "run");
        assertEquals(ClipBakePlan.Kind.POSE, run.kind(),
            "three clip frames cannot describe two exported poses");
        assertNull(run.clip(), "a pose group must not expose a clip the loader would bake");
        assertNotNull(run.reason());
        assertTrue(run.reason().contains("cannot be aligned"),
            "the reason must name the cause, was: " + run.reason());

        assertEquals(1, plan.skinnedGroups().size(), "only 'walk' shares the skin");
        assertTrue(plan.hasSkinned(), "one skinned group is enough for blending");
    }

    @Test
    void aRestPoseWithoutClipStaysOnTheSharedSkin() {
        Map<String, List<BlendableMesh>> byName = alignedAndMismatchedClips();
        byName.put(MeshExportLoader.REST_POSE_NAME, List.of(pose("rest", 0, 0f)));

        ClipBakePlan plan = ClipBakePlan.decide(singleBoneSkin(), List.of(identityClip("walk", 2)),
            pose("rest", 0, 0f), byName);

        ClipBakePlan.Group rest = groupNamed(plan, MeshExportLoader.REST_POSE_NAME);
        assertEquals(ClipBakePlan.Kind.REST, rest.kind(),
            "the rest pose needs one identity frame, not a vertex-row bake");
        assertNull(rest.reason());
        assertFalse(plan.skinnedGroups().contains(rest),
            "the rest group is not part of the shared bakeAll call");
        assertTrue(rest.bindPose(), "the rest group is the bind pose, not an authored animation");
        assertFalse(groupNamed(plan, "walk").bindPose(), "a clipped animation is not the bind pose");
    }

    @Test
    void boneLessExportsPoseBakeEveryGroup() {
        Assumptions.assumeTrue(java.nio.file.Files.isRegularFile(BONE_LESS_EXAMPLE),
            "bone-less example missing: " + BONE_LESS_EXAMPLE);
        MeshExport export = MeshExportLoader.load(new FileHandle(BONE_LESS_EXAMPLE.toFile()));
        Assumptions.assumeTrue(export.skin == null, "example unexpectedly carries a skin");

        ClipBakePlan plan = ClipBakePlan.of(export, groupPoses(export));

        assertFalse(plan.hasSkinned());
        assertTrue(plan.skinnedGroups().isEmpty());
        assertFalse(plan.groups().isEmpty());
        for (ClipBakePlan.Group group : plan.groups()) {
            assertEquals(ClipBakePlan.Kind.POSE, group.kind(), group.name());
            assertTrue(group.reason().contains("no skin"), group.reason());
        }
        // The pose path has no REST kind, so the bind pose is recognised by its reserved name:
        // exactly one group of a bone-less export is the default pose, never an animation.
        int bindPoses = 0;
        for (ClipBakePlan.Group group : plan.groups()) {
            if (group.bindPose()) bindPoses++;
        }
        assertEquals(1, bindPoses, "only the export's rest pose is the bind pose");
    }

    @Test
    void aGroupWithoutClipKeepsEveryOtherGroupOnTheSharedSkin() {
        Assumptions.assumeTrue(java.nio.file.Files.isRegularFile(SKINNED_EXAMPLE),
            "skinned example missing: " + SKINNED_EXAMPLE);
        MeshExport export = MeshExportLoader.load(new FileHandle(SKINNED_EXAMPLE.toFile()));
        Assumptions.assumeTrue(export.skin != null, "example has no skin");

        Map<String, List<BlendableMesh>> byName = groupPoses(export);
        String donor = byName.keySet().iterator().next();
        byName.put("ghost", byName.get(donor)); // the poses exist, the clip does not

        ClipBakePlan plan = ClipBakePlan.of(export, byName);

        assertTrue(plan.hasSkinned(), "the export's real clips must keep the shared skin");
        assertEquals(ClipBakePlan.Kind.POSE, groupNamed(plan, "ghost").kind());
        assertNotNull(groupNamed(plan, "ghost").reason());
        for (ClipBakePlan.Group group : plan.groups()) {
            if (group.name().equals("ghost")
                    || group.name().equals(MeshExportLoader.REST_POSE_NAME)) {
                continue;
            }
            assertEquals(ClipBakePlan.Kind.SKINNED, group.kind(),
                "group '" + group.name() + "' must not lose its clip because of 'ghost'");
            assertNotNull(group.clip(), "group '" + group.name() + "' keeps its clip");
        }
    }

    @Test
    void aFailedSharedBakeDemotesOnlyTheSkinnedGroups() {
        Map<String, List<BlendableMesh>> byName = alignedAndMismatchedClips();
        byName.put(MeshExportLoader.REST_POSE_NAME, List.of(pose("rest", 0, 0f)));
        ClipBakePlan plan = ClipBakePlan.decide(singleBoneSkin(),
            List.of(identityClip("walk", 2), identityClip("run", 3)),
            pose("rest", 0, 0f), byName);

        ClipBakePlan demoted = plan.withoutSkinned("the shared skin bake failed: boom");

        assertFalse(demoted.hasSkinned(), "nothing can share a skin that failed to bake");
        ClipBakePlan.Group walk = groupNamed(demoted, "walk");
        assertEquals(ClipBakePlan.Kind.POSE, walk.kind());
        assertTrue(walk.reason().contains("boom"), walk.reason());
        assertEquals(ClipBakePlan.Kind.REST,
            groupNamed(demoted, MeshExportLoader.REST_POSE_NAME).kind(),
            "the rest pose keeps its one-frame identity clip");
        assertTrue(groupNamed(demoted, "run").reason().contains("cannot be aligned"),
            "an already pose-baked group keeps its own reason");
        assertTrue(plan.hasSkinned(), "the original plan is not modified");
    }

    @Test
    void aPlanWithoutSkinnedGroupsIsReturnedUnchanged() {
        ClipBakePlan plan = ClipBakePlan.decide(singleBoneSkin(),
            List.of(identityClip("run", 3)), pose("rest", 0, 0f), alignedAndMismatchedClips());

        assertFalse(plan.hasSkinned());
        assertSame(plan, plan.withoutSkinned("boom"));
    }
}
