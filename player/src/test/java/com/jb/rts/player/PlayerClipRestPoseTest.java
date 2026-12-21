package com.jb.rts.player;

import com.badlogic.gdx.files.FileHandle;
import com.jb.rts.mesh.blend.BlendableMesh;
import com.jb.rts.mesh.blend.MeshExport;
import com.jb.rts.mesh.blend.MeshExportLoader;
import com.jb.rts.mesh.blend.MeshSkinClip;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards that the export's <b>synthetic {@code rest} (bind) pose</b> never reaches the player's
 * animation list.
 *
 * <p>Every export carries its default pose as an extra pose group named {@code rest}
 * ({@code MeshExportLoader.REST_POSE_NAME}) — a bone-less export gets the same group for its
 * default pose. The player used to list it like any animation, so every file showed a clip called
 * {@code rest} that only ever held the default position (and started on it). The clip is still
 * built (it shares the export's skin and mesh, so it can be crossfaded with a skinned clip, and a
 * static export has nothing else to draw), but it is flagged {@link PlayerClip#synthetic} and
 * {@link PlayerClip#listed(List)} leaves it out.</p>
 *
 * <p>GL-free: the test rebuilds the loader's grouping and baking plan
 * ({@code MeshClipLoader.groupPoses} + {@link ClipBakePlan}) without a window, so the decision is
 * pinned end-to-end from the real exports in {@code ../test-assets/meshes}.</p>
 */
class PlayerClipRestPoseTest {

    /** Skinned example: authored clips plus the export's rest pose. */
    private static final Path SKINNED_EXAMPLE =
        Path.of("..", "test-assets", "meshes", "dino_longneck-export.json");

    /** Bone-less example: one authored clip plus the export's rest pose. */
    private static final Path BONE_LESS_EXAMPLE =
        Path.of("..", "test-assets", "meshes", "fire-export.json");

    /**
     * A static export: one triangle, no {@code animations} array at all. Its mesh <em>is</em> the
     * bind pose, so the only clip the loader can build is the synthetic rest pose.
     */
    private static final String STATIC_EXPORT = """
        {
          "name": "static",
          "colors": [ { "name": "grey", "red": 128, "green": 128, "blue": 128, "alpha": 1 } ],
          "vertices": [ { "x": 0, "y": 0 }, { "x": 1, "y": 0 }, { "x": 0, "y": 1 } ],
          "objects": [ { "name": "body", "triangles": [
            { "vertices": [0, 1, 2], "colors": [0, 0, 0] }
          ] } ]
        }
        """;

    // ------------------------------------------------------------------ the rule itself

    @Test
    void theListedClipsDropTheSyntheticRestPose() {
        List<PlayerClip> clips = List.of(
            new PlayerClip("rest", 1, null, null, true),
            new PlayerClip("idle", 3, null, null),
            new PlayerClip("walk", 2, null, null));

        assertEquals(List.of("idle", "walk"), names(PlayerClip.listed(clips)),
            "the bind pose must not be listed as an animation");
        assertEquals(List.of("idle", "walk"), names(PlayerClip.playable(clips)),
            "playable() is the plain filter behind listed()");
        assertTrue(clips.get(0).synthetic, "the rest clip carries the flag");
        assertFalse(clips.get(1).synthetic, "an authored animation is not synthetic");
        assertFalse(new PlayerClip("idle", 2, null, null).synthetic,
            "the 4-argument constructor builds an authored animation");
    }

    @Test
    void aStaticFileKeepsItsBindPoseAsTheOnlyEntry() {
        List<PlayerClip> bindPoseOnly = List.of(new PlayerClip("rest", 1, null, null, true));

        assertEquals(List.of("rest"), names(PlayerClip.listed(bindPoseOnly)),
            "a mesh with nothing but a bind pose must still be drawn");
        assertTrue(PlayerClip.playable(bindPoseOnly).isEmpty(),
            "…while playable() stays the strict filter");
    }

    @Test
    void nullListsFilterToEmpty() {
        assertTrue(PlayerClip.playable(null).isEmpty());
        assertTrue(PlayerClip.listed(null).isEmpty());
    }

    // ------------------------------------------------------------------ real exports

    @Test
    void aSkinnedExportListsEveryAuthoredClipAndHidesItsRestPose() {
        Assumptions.assumeTrue(Files.isRegularFile(SKINNED_EXAMPLE),
            "skinned example missing: " + SKINNED_EXAMPLE);
        MeshExport export = MeshExportLoader.load(new FileHandle(SKINNED_EXAMPLE.toFile()));
        Assumptions.assumeTrue(export.skin != null, "example has no skin");

        List<PlayerClip> clips = clipsOf(export);
        List<String> authored = new ArrayList<>();
        for (MeshSkinClip clip : export.skinClips) authored.add(clip.name);

        assertEquals(authored, names(PlayerClip.listed(clips)),
            "exactly the export's animations are listed");
        assertTrue(hasSynthetic(clips), "the export's rest pose is still built (for blending)");
        assertEquals(clips.size() - 1, PlayerClip.listed(clips).size(),
            "one clip (the bind pose) is hidden");
    }

    @Test
    void aBoneLessExportListsEveryAuthoredClipAndHidesItsRestPose() {
        Assumptions.assumeTrue(Files.isRegularFile(BONE_LESS_EXAMPLE),
            "bone-less example missing: " + BONE_LESS_EXAMPLE);
        MeshExport export = MeshExportLoader.load(new FileHandle(BONE_LESS_EXAMPLE.toFile()));
        Assumptions.assumeTrue(export.skin == null, "example unexpectedly carries a skin");
        Assumptions.assumeTrue(!export.animationFrameTimes.isEmpty(),
            "example carries no animation");

        List<PlayerClip> clips = clipsOf(export);

        assertEquals(new ArrayList<>(export.animationFrameTimes.keySet()),
            names(PlayerClip.listed(clips)),
            "a bone-less export lists its animations, not the default pose");
        assertTrue(hasSynthetic(clips),
            "the bone-less rest group is the bind pose too, not an animation");
    }

    @Test
    void aStaticExportOnlyHasTheBindPose() {
        MeshExport export = MeshExportLoader.loadFromString(STATIC_EXPORT);
        assertTrue(export.animationFrameTimes.isEmpty(), "the fixture carries no animation");

        List<PlayerClip> clips = clipsOf(export);

        assertEquals(1, clips.size(), "the file only has its default pose");
        assertEquals(List.of(MeshExportLoader.REST_POSE_NAME), names(PlayerClip.listed(clips)),
            "a static export keeps its bind pose, so its mesh still draws");
        assertTrue(clips.get(0).synthetic, "…flagged as the bind pose");
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The clips {@code MeshClipLoader.buildClips} would build for {@code export}, without baking:
     * the same pose grouping and the same {@link ClipBakePlan}, with the batch left {@code null}.
     */
    private static List<PlayerClip> clipsOf(MeshExport export) {
        Map<String, List<BlendableMesh>> byName = new LinkedHashMap<>();
        for (BlendableMesh mesh : export.meshes) {
            String animation = mesh.poseName();
            if (animation == null || animation.isEmpty()) {
                animation = MeshExportLoader.REST_POSE_NAME;
            }
            byName.computeIfAbsent(animation, key -> new ArrayList<>()).add(mesh);
        }
        ClipBakePlan plan = ClipBakePlan.of(export, byName);
        List<PlayerClip> clips = new ArrayList<>(plan.groups().size());
        for (ClipBakePlan.Group group : plan.groups()) {
            clips.add(new PlayerClip(group.name(), group.frames().size(), null, null,
                group.bindPose()));
        }
        return clips;
    }

    private static List<String> names(List<PlayerClip> clips) {
        List<String> names = new ArrayList<>(clips.size());
        for (PlayerClip clip : clips) names.add(clip.name);
        return names;
    }

    private static boolean hasSynthetic(List<PlayerClip> clips) {
        for (PlayerClip clip : clips) {
            if (clip.synthetic) return true;
        }
        return false;
    }
}