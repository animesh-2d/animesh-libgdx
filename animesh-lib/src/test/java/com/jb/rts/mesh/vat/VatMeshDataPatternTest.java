package com.jb.rts.mesh.vat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Protects the optional per-vertex <b>pattern UV</b> channel of {@link VatMeshData} — the
 * dedicated {@code a_patternUv} pair the version-12 layer shader samples.
 *
 * <p>Two properties matter for the pipeline: an export <b>without</b> the channel must stay valid
 * (older {@code .vat} files, meshes never painted in the editor), and a table must describe every
 * expanded vertex, otherwise an atlas rectangle would be projected across arbitrary triangles.
 */
class VatMeshDataPatternTest {

    /** One triangle = three expanded vertices. */
    private static final int VERTICES = 3;

    private static VatMeshData meshData(float[] patternUvs) {
        return meshData(patternUvs, null);
    }

    private static VatMeshData meshData(float[] patternUvs, float[] patternLocalUvs) {
        int influences = VatFormat.INFLUENCES;
        float[] positions = new float[VERTICES * 3];
        float[] colors = new float[VERTICES * 4];
        int[] boneIds = new int[VERTICES * influences];
        float[] weights = new float[VERTICES * influences];
        for (int v = 0; v < VERTICES; v++) {
            weights[v * influences] = 1f;
        }
        return new VatMeshData(positions, colors, boneIds, weights, null,
                new String[]{"bone"}, null, null, null, patternUvs, patternLocalUvs);
    }

    @Test
    void nullUvsMeansNoPattern() {
        VatMeshData data = meshData(null);

        assertEquals(0, data.patternUvs().length, "no channel = an empty table");
        assertFalse(data.hasPatternUvs(), "a mesh without UVs never reports patterns");
    }

    @Test
    void emptyUvsMeansNoPattern() {
        // What a loader produces for an export whose pattern section is absent.
        VatMeshData data = assertDoesNotThrow(() -> meshData(new float[0]),
                "an empty table must be accepted as 'not painted'");

        assertFalse(data.hasPatternUvs());
    }

    @Test
    void fullUvTableIsKept() {
        VatMeshData data = meshData(new float[]{0f, 0f, 0.5f, 0.5f, 1f, 1f});

        assertTrue(data.hasPatternUvs(), "two values per vertex is a complete channel");
        assertArrayEquals(new float[]{0f, 0f, 0.5f, 0.5f, 1f, 1f}, data.patternUvs());
    }

    @Test
    void nonFiniteComponentsBecomeZero() {
        VatMeshData data = meshData(new float[]{Float.NaN, 0.25f, Float.POSITIVE_INFINITY, -1f,
            0.5f, 0.75f});

        float[] uvs = data.patternUvs();
        assertEquals(0f, uvs[0], "a non-finite UV must not reach the GPU");
        assertEquals(0.25f, uvs[1]);
        assertEquals(0f, uvs[2]);
        assertEquals(-1f, uvs[3], "unset marker is preserved; the shader clamps it");
    }

    @Test
    void uvsAreCopiedSoTheCallerCannotChangeThemLater() {
        float[] source = {0.25f, 0.5f, 0.75f, 0.1f, 0.2f, 0.3f};
        VatMeshData data = meshData(source);

        source[0] = 1f;

        assertEquals(0.25f, data.patternUvs()[0],
                "the GPU data must not alias the caller's array");
    }

    @Test
    void localPlanarUvsAreOptionalAndComplete() {
        VatMeshData data = meshData(new float[]{0f, 0f, 0.5f, 0.5f, 1f, 1f},
            new float[]{0f, 0f, 0.25f, 0f, 0f, 0.5f});

        assertTrue(data.hasPatternLocalUvs());
        assertArrayEquals(new float[]{0f, 0f, 0.25f, 0f, 0f, 0.5f},
            data.patternLocalUvs());
        assertFalse(meshData(new float[]{0f, 0f, 0.5f, 0.5f, 1f, 1f}, null)
            .hasPatternLocalUvs(), "legacy v12 exports have no local planar channel");
        assertThrows(IllegalArgumentException.class,
            () -> meshData(new float[]{0f, 0f, 0.5f, 0.5f, 1f, 1f}, new float[]{0f, 0f}),
            "a partial local table must not reach the VBO");
    }

    @Test
    void wrongLengthUvTableIsRejected() {
        // Half a table would project the wrong atlas region — fail loudly instead.
        assertThrows(IllegalArgumentException.class,
            () -> meshData(new float[]{1f, 0f, 0.5f, 0.5f}));
    }
}
