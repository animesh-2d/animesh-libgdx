package com.jb.rts;

import com.jb.rts.mesh.blend.BlendableMesh;
import com.jb.rts.mesh.blend.MeshExport;
import com.jb.rts.mesh.blend.MeshExportLoader;
import com.jb.rts.mesh.vat.VatAnimationData;
import com.jb.rts.mesh.vat.VatPoseBaker;
import com.jb.rts.player.AnimationRule;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards that a clip's own {@code "looping"} flag is honored for a <b>bone-less</b> (pose) export,
 * and that {@link AnimationRule} then loops it — regardless of the clip's name.
 *
 * <p>Regression: an export whose animation {@code runf_l} declared {@code "looping": true} played
 * as a one-shot because {@link VatPoseBaker} wrote a hard-coded {@code looping = false} and the FSM
 * only looped a fixed set of names ({@code run} was in it, {@code runf} was not). Both reasons are
 * gone: the flag travels from the JSON through {@link MeshExport#animationLooping} into the baked
 * clip. The bake below mirrors {@code MeshPlayer}'s own bone-less path, so no GL context is needed.
 */
class LoopingFlagExportTest {

    /** Two animations: {@code runf_l} loops, {@code attack} does not. No skin/bones — pose path. */
    private static final String EXPORT = """
        {
          "name": "unit",
          "colors": [ { "name": "grey", "red": 128, "green": 128, "blue": 128, "alpha": 1 } ],
          "vertices": [
            { "x": 0, "y": 0 }, { "x": 1, "y": 0 }, { "x": 0, "y": 1 },
            { "x": 1, "y": 1 }, { "x": 2, "y": 0 }, { "x": 2, "y": 1 }
          ],
          "objects": [ { "name": "body", "triangles": [
            { "vertices": [0, 1, 2], "colors": [0, 0, 0] },
            { "vertices": [3, 4, 5], "colors": [0, 0, 0] }
          ] } ],
          "animations": [
            { "name": "runf_l", "looping": true, "fps": 30, "frameTimes": [0, 0.1, 0.2],
              "frames": [ {}, {}, {} ] },
            { "name": "attack", "looping": false, "fps": 30, "frameTimes": [0, 0.1, 0.2],
              "frames": [ {}, {}, {} ] }
          ]
        }
        """;

    @Test
    void theLoaderExposesEachAnimationsLoopingFlag() {
        MeshExport export = MeshExportLoader.loadFromString(EXPORT);
        assertEquals(Boolean.TRUE, export.animationLooping.get("runf_l"));
        assertEquals(Boolean.FALSE, export.animationLooping.get("attack"));
    }

    @Test
    void poseBakeCarriesTheFlagAndTheRuleLoopsOnIt() {
        MeshExport export = MeshExportLoader.loadFromString(EXPORT);

        VatAnimationData runf = bake(export, "runf_l");
        assertTrue(runf.looping(), "runf_l declared looping=true and must bake as looping");
        assertEquals(AnimationRule.LOOPING, AnimationRule.infer("runf_l", runf),
            "a looping clip loops whatever its name looks like");

        VatAnimationData attack = bake(export, "attack");
        assertFalse(attack.looping(), "attack declared looping=false and must bake as one-shot");
        assertEquals(AnimationRule.ONE_SHOT, AnimationRule.infer("attack", attack));
    }

    /** The player's own bone-less bake: group the poses and pass the export's looping flag. */
    private static VatAnimationData bake(MeshExport export, String animation) {
        List<BlendableMesh> frames = new ArrayList<>();
        for (BlendableMesh mesh : export.meshes) {
            if (animation.equals(mesh.poseName())) frames.add(mesh);
        }
        assertFalse(frames.isEmpty(), "no poses for '" + animation + "'");
        boolean looping = Boolean.TRUE.equals(export.animationLooping.get(animation));
        return VatPoseBaker.bake(export.name + "_" + animation, frames, export.palette,
            30f, looping, export.animationFrameTimes.get(animation),
            export.stepVertices, export.animationStepFrames.get(animation), export.uvs)
            .animation();
    }
}
