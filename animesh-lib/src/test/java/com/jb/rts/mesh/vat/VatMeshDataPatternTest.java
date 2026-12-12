package com.jb.rts.mesh.vat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Protects the optional per-vertex <b>surface-pattern coverage</b> of {@link VatMeshData} — the
 * {@code 0..1} mask the fragment shader multiplies with the projected, tiled pattern texture.
 *
 * <p>Two properties matter for the pipeline: an export <b>without</b> the channel must stay valid
 * (older {@code .vat} files, meshes never painted in the editor), and a value outside {@code 0..1}
 * must never reach the GPU — it would smear a marking across the whole mesh instead of failing
 * visibly in the editor.
 */
class VatMeshDataPatternTest {

    /** One triangle = three expanded vertices. */
    private static final int VERTICES = 3;

    private static VatMeshData meshData(float[] patternWeights) {
        int influences = VatFormat.INFLUENCES;
        float[] positions = new float[VERTICES * 3];
        float[] colors = new float[VERTICES * 4];
        int[] boneIds = new int[VERTICES * influences];
        float[] weights = new float[VERTICES * influences];
        for (int v = 0; v < VERTICES; v++) {
            weights[v * influences] = 1f;
        }
        return new VatMeshData(positions, colors, boneIds, weights, null,
                new String[]{"bone"}, null, null, null, patternWeights);
    }

    @Test
    void nullCoverageMeansNoPattern() {
        VatMeshData data = meshData(null);

        assertEquals(0, data.patternWeights().length, "no channel = an empty table");
        assertFalse(data.hasPatterns(), "a mesh without coverage never reports patterns");
    }

    @Test
    void emptyCoverageMeansNoPattern() {
        // What a loader produces for an export whose pattern section is absent.
        VatMeshData data = assertDoesNotThrow(() -> meshData(new float[0]),
                "an empty table must be accepted as 'not painted'");

        assertFalse(data.hasPatterns());
    }

    @Test
    void fullCoverageIsKept() {
        VatMeshData data = meshData(new float[]{0f, 0.5f, 1f});

        assertTrue(data.hasPatterns(), "one value per vertex is a complete channel");
        assertArrayEquals(new float[]{0f, 0.5f, 1f}, data.patternWeights());
    }

    @Test
    void coverageIsClampedToTheUnitRange() {
        VatMeshData data = meshData(new float[]{1.5f, -0.25f, Float.NaN});

        float[] coverage = data.patternWeights();
        assertEquals(1f, coverage[0], "over-painted coverage clamps to 1");
        assertEquals(0f, coverage[1], "negative coverage clamps to 0");
        assertEquals(0f, coverage[2], "a non-finite coverage becomes 'not painted'");
    }

    @Test
    void coverageIsCopiedSoTheCallerCannotChangeItLater() {
        float[] source = {0.25f, 0.5f, 0.75f};
        VatMeshData data = meshData(source);

        source[0] = 1f;

        assertEquals(0.25f, data.patternWeights()[0],
                "the GPU data must not alias the caller's array");
    }

    @Test
    void wrongLengthCoverageIsRejected() {
        // Half a table would paint the wrong vertices — fail loudly instead.
        assertThrows(IllegalArgumentException.class, () -> meshData(new float[]{1f, 0f}));
    }
}
