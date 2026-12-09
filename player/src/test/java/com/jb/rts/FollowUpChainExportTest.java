package com.jb.rts;

import com.jb.rts.mesh.blend.BlendableMesh;
import com.jb.rts.mesh.blend.MeshExport;
import com.jb.rts.mesh.blend.MeshExportLoader;
import com.jb.rts.mesh.vat.VatAnimationData;
import com.jb.rts.mesh.vat.VatPoseBaker;
import com.jb.rts.player.FollowUpAnalysis;
import com.jb.rts.player.PlayerAnimationFsm;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end guard for the player's <b>authored pose chains</b>: an export whose one-shot clips
 * hand over seamlessly must be recognised as a chain <em>after the real bake</em>, not only on
 * hand-built matrices.
 *
 * <p>The export below is baked exactly like {@code MeshPlayer} bakes a bone-less file
 * ({@link VatPoseBaker}), so the clip rows are the expanded <b>vertex</b> poses. That is the claim
 * {@link FollowUpAnalysis} documents — "a bone-less export bakes its vertex rows as bones, so the
 * same comparison covers vertex poses" — and this test is what keeps it true: if the bake ever
 * changes its row layout, {@code jump_l → fly_l → land_l → walk_l} stops being detected here.</p>
 */
class FollowUpChainExportTest {

    /** Vertices of the test mesh; every vertex of a pose gets its own height offset. */
    private static final int VERTICES = 3;

    /** Clip names in the player's order — {@code walk_l} first, like the authored fixture. */
    private static final List<String> NAMES = List.of("walk_l", "jump_l", "fly_l", "land_l");

    /** Three poses per clip, 0.2 s of authored timing. */
    private static final String TIMES = "[0, 0.1, 0.2]";

    // ------------------------------------------------------------------ the authored file

    @Test
    void bakedPosesOfAnAuthoredChainAreDetected() {
        List<VatAnimationData> clips = bakedClips();
        assertEquals(3, clips.get(1).frameCount(), "every clip keeps its three authored poses");
        assertEquals(VERTICES, clips.get(1).boneCount(), "a bone-less bake rows one entry per vertex");

        FollowUpAnalysis analysis = FollowUpAnalysis.of(clips);
        assertFalse(analysis.isEmpty(), "the file authors a chain");
        assertEquals(-1, analysis.followUp(0), "walk_l loops: it never hands over");
        assertEquals(2, analysis.followUp(1), "jump_l ends in fly_l's first pose");
        assertEquals(3, analysis.followUp(2), "fly_l ends in land_l's first pose");
        assertEquals(0, analysis.followUp(3), "land_l ends in walk_l's first pose");
    }

    @Test
    void theMachinePlaysTheWholeChainByItself() {
        PlayerAnimationFsm fsm = new PlayerAnimationFsm(NAMES, bakedClips());
        fsm.setFadeSeconds(0f);
        fsm.requestState(1);
        assertEquals("jump_l", fsm.current().name());

        fsm.update(0.25f);
        assertEquals("fly_l", fsm.current().name(), "jump_l handed its pose to fly_l");
        fsm.update(0.25f);
        assertEquals("land_l", fsm.current().name(), "fly_l handed its pose to land_l");
        fsm.update(0.25f);
        assertEquals("walk_l", fsm.current().name(), "the chain ends in the looping walk_l");
        fsm.update(0.25f);
        assertEquals("walk_l", fsm.current().name(), "and stops there: a loop never chains on");
    }

    // ------------------------------------------------------------------ fixture

    /**
     * A file with one looping clip and three one-shots that share their poses: {@code jump_l}
     * ends at the pose {@code fly_l} starts with (20), {@code fly_l} ends at {@code land_l}'s first
     * pose (30) and {@code land_l} ends on {@code walk_l}'s only pose (40).
     */
    private static String buildExport() {
        return """
            {
              "name": "chain",
              "colors": [ { "name": "grey", "red": 128, "green": 128, "blue": 128, "alpha": 1 } ],
              "vertices": [ { "x": 0, "y": 0 }, { "x": 1, "y": 0 }, { "x": 0, "y": 1 } ],
              "objects": [ { "name": "body", "triangles": [
                { "vertices": [0, 1, 2], "colors": [0, 0, 0] }
              ] } ],
              "animations": [ %s ]
            }
            """.formatted(String.join(",\n    ",
                animation("walk_l", true, 40f, 40f, 40f),
                animation("jump_l", false, 10f, 15f, 20f),
                animation("fly_l", false, 20f, 25f, 30f),
                animation("land_l", false, 30f, 35f, 40f)));
    }

    /** One animation node; {@code poses} holds one pose per frame. */
    private static String animation(String name, boolean looping, float... poses) {
        return String.format(Locale.ROOT,
            "{ \"name\": \"%s\", \"looping\": %b, \"fps\": 30, \"frameTimes\": " + TIMES
                + ", \"frames\": %s }",
            name, looping, frames(poses));
    }

    /**
     * The frames of one animation. A "pose" is a height: every vertex {@code v} is pushed to
     * {@code y = pose + v}. The export stores these heights as <b>offsets over the default pose</b>,
     * so a hand-over is literally the same numbers at the end of one clip and the start of the next.
     */
    private static String frames(float... poses) {
        StringBuilder json = new StringBuilder("[");
        for (int frame = 0; frame < poses.length; frame++) {
            if (frame > 0) json.append(',');
            json.append("{\"offsets\":[");
            for (int vertex = 0; vertex < VERTICES; vertex++) {
                if (vertex > 0) json.append(',');
                json.append(String.format(Locale.ROOT, "{\"x\":0,\"y\":%.3f,\"z\":0}",
                    poses[frame] + vertex));
            }
            json.append("]}");
        }
        return json.append(']').toString();
    }

    /** The player's own bone-less bake of every animation, in {@link #NAMES} order. */
    private static List<VatAnimationData> bakedClips() {
        MeshExport export = MeshExportLoader.loadFromString(buildExport());
        List<VatAnimationData> clips = new ArrayList<>(NAMES.size());
        for (String animation : NAMES) clips.add(bake(export, animation));
        return clips;
    }

    /** Bakes one animation through the bone-less (pose) path, exactly like {@code MeshPlayer}. */
    private static VatAnimationData bake(MeshExport export, String animation) {
        List<BlendableMesh> frames = new ArrayList<>();
        for (BlendableMesh mesh : export.meshes) {
            if (animation.equals(mesh.poseName())) frames.add(mesh);
        }
        assertFalse(frames.isEmpty(), "no poses for '" + animation + "'");
        boolean looping = Boolean.TRUE.equals(export.animationLooping.get(animation));
        VatAnimationData clip = VatPoseBaker.bake(export.name + "_" + animation, frames,
            export.palette, 30f, looping, export.animationFrameTimes.get(animation),
            export.stepVertices, export.animationStepFrames.get(animation), export.uvs)
            .animation();
        assertTrue(clip != null, "'" + animation + "' must bake");
        return clip;
    }
}
