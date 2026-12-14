package com.jb.rts.mesh.vat;

import com.badlogic.gdx.files.FileHandle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The optional <b>pattern UV</b> section of the {@code .vat} container (version 12).
 *
 * <p>An unpainted bake must stay byte-identical to a pre-pattern file (the section is simply not
 * written), a painted bake must round-trip the dedicated {@code a_patternUv} pairs, and the
 * legacy {@code PAT1} coverage block must be skipped instead of misinterpreted.
 */
class VatFilePatternTest {

    private static VatAnimationData clip(int frameCount) {
        float[] matrices = new float[VatFormat.matrixFloatCount(2, frameCount)];
        for (int i = 0; i < matrices.length; i++) matrices[i] = i * 0.25f;
        float[] times = new float[frameCount];
        for (int i = 0; i < frameCount; i++) times[i] = i * 0.1f;
        return new VatAnimationData("walk", 2, frameCount, 10f, true, times, matrices);
    }

    /** One triangle, optional pattern UVs. */
    private static VatMeshData mesh(float[] patternUvs) {
        return mesh(patternUvs, null);
    }

    /** One triangle, optional pattern and island-local planar UVs. */
    private static VatMeshData mesh(float[] patternUvs, float[] patternLocalUvs) {
        return mesh(patternUvs, patternLocalUvs, null);
    }

    /** One triangle, optional pattern UVs, planar UVs and version-14 flow indices. */
    private static VatMeshData mesh(float[] patternUvs, float[] patternLocalUvs,
                                    float[] patternFlow) {
        float[] positions = {0, 0, 0, 1, 0, 0, 0, 1, 0};
        float[] colors = {1, 0, 0, 1, 0, 1, 0, 1, 0, 0, 1, 1};
        int[] ids = {0, 0, 0, 1, 1, 1, 0, 1, 0};
        float[] weights = {1, 0, 0, 1, 0, 0, 0.5f, 0.5f, 0};
        return new VatMeshData(positions, colors, ids, weights, null,
            new String[]{"a", "b"}, null, null, null, patternUvs, patternLocalUvs, patternFlow);
    }

    @Test
    void paintedMeshRoundTripsItsPatternUvs(@TempDir File dir) {
        VatMeshData mesh = mesh(new float[]{0f, 0f, 0.5f, 0.25f, 1f, 1f});
        FileHandle file = new FileHandle(new File(dir, "painted.vat"));
        VatFile.writeAll(file, mesh, List.of(clip(2)));

        VatFile.FileContent loaded = VatFile.loadAll(file);

        assertTrue(loaded.mesh().hasPatternUvs(),
            "the dedicated UV channel must survive a container round trip");
        assertArrayEquals(new float[]{0f, 0f, 0.5f, 0.25f, 1f, 1f},
            loaded.mesh().patternUvs(), 1e-6f);
    }

    @Test
    void localPlanarSectionRoundTripsAfterPat2(@TempDir File dir) {
        VatMeshData mesh = mesh(new float[]{0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f},
            new float[]{0f, 0f, 0.25f, 0f, 0f, 0.5f});
        FileHandle file = new FileHandle(new File(dir, "planar.vat"));
        VatFile.writeAll(file, mesh, List.of(clip(2)));

        VatFile.FileContent loaded = VatFile.loadAll(file);

        assertTrue(loaded.mesh().hasPatternUvs());
        assertTrue(loaded.mesh().hasPatternLocalUvs());
        assertArrayEquals(new float[]{0f, 0f, 0.25f, 0f, 0f, 0.5f},
            loaded.mesh().patternLocalUvs(), 1e-6f);
        assertEquals(unpaintedLength(dir)
                + VatFormat.patternSectionBytes(3) + VatFormat.patternLocalSectionBytes(3),
            file.length(), "both pattern sections are additive and independently sized");
    }

    /** Length of the same bake without either pattern section. */
    private static long unpaintedLength(File dir) {
        FileHandle file = new FileHandle(new File(dir, "plain_for_length.vat"));
        VatFile.writeAll(file, mesh(null), List.of(clip(2)));
        return file.length();
    }

    @Test
    void perObjectFlowIndicesRoundTripInTheirOwnSection(@TempDir File dir) {
        VatMeshData mesh = mesh(new float[]{0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f},
            new float[]{0f, 0f, 0.25f, 0f, 0f, 0.5f},
            new float[]{0f, 0f, 3f});
        FileHandle file = new FileHandle(new File(dir, "per_object.vat"));
        VatFile.writeAll(file, mesh, List.of(clip(2)));

        VatFile.FileContent loaded = VatFile.loadAll(file);

        assertTrue(loaded.mesh().hasPatternFlow(),
            "the version-14 flow indices must survive a container round trip");
        assertArrayEquals(new float[]{0f, 0f, 3f},
            loaded.mesh().patternFlow(), 1e-6f);
        assertEquals(unpaintedLength(dir) + VatFormat.patternSectionBytes(3)
                + VatFormat.patternLocalSectionBytes(3) + VatFormat.patternFlowSectionBytes(3),
            file.length(), "PAT4 is additive and independently sized");
    }

    @Test
    void oldBakesWithoutPat4KeepAnEmptyFlowTable(@TempDir File dir) {
        FileHandle file = new FileHandle(new File(dir, "v13.vat"));
        VatFile.writeAll(file, mesh(new float[]{1f, 0f, 0f, 1f, 1f, 1f},
            new float[]{0f, 0f, 0.25f, 0f, 0f, 0.5f}, null), List.of(clip(2)));

        VatFile.FileContent loaded = VatFile.loadAll(file);

        assertTrue(loaded.mesh().hasPatternUvs());
        assertFalse(loaded.mesh().hasPatternFlow(),
            "a pre-14 bake falls back to the layer's flow index");
    }

    @Test
    void singleClipFileRoundTripsItsPatternUvs(@TempDir File dir) {
        VatMeshData mesh = mesh(new float[]{0.25f, 0.25f, 0.25f, 0.25f, 0.25f, 0.25f});
        FileHandle file = new FileHandle(new File(dir, "painted_v1.vat"));
        VatFile.write(file, mesh, clip(2));

        VatFile.Content loaded = VatFile.load(file);

        assertTrue(loaded.mesh().hasPatternUvs());
        assertArrayEquals(new float[]{0.25f, 0.25f, 0.25f, 0.25f, 0.25f, 0.25f},
            loaded.mesh().patternUvs(), 1e-6f);
    }

    @Test
    void unpaintedBakeAppendsNoSection(@TempDir File dir) {
        FileHandle plain = new FileHandle(new File(dir, "plain.vat"));
        VatFile.writeAll(plain, mesh(null), List.of(clip(2)));

        FileHandle painted = new FileHandle(new File(dir, "painted2.vat"));
        VatFile.writeAll(painted, mesh(new float[]{1f, 0f, 0f, 1f, 1f, 1f}), List.of(clip(2)));

        assertFalse(containsMarker(plain.readBytes()),
            "an unpainted bake must not contain a pattern section");
        assertTrue(containsMarker(painted.readBytes()));
        assertEquals(plain.length() + VatFormat.patternSectionBytes(3), painted.length(),
            "the section is the only difference between a painted and an unpainted bake");
        assertFalse(VatFile.loadAll(plain).mesh().hasPatternUvs());
    }

    @Test
    void legacyCoverageSectionIsSkipped(@TempDir File dir) throws IOException {
        FileHandle plain = new FileHandle(new File(dir, "legacy.vat"));
        VatFile.writeAll(plain, mesh(null), List.of(clip(2)));

        byte[] bytes = appendLegacyCoverage(plain.readBytes(), new float[]{0.25f, 0.5f, 1f});
        VatFile.FileContent loaded = VatFile.readAll(bytes, "legacy.vat");

        assertFalse(loaded.mesh().hasPatternUvs(),
            "the old single-coverage block cannot feed the v12 layer shader");
    }

    private static byte[] appendLegacyCoverage(byte[] base, float[] coverage) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(base.length + 8 + coverage.length * 4);
        out.write(base);
        try (DataOutputStream data = new DataOutputStream(out)) {
            data.writeInt(VatFormat.PATTERN_MARKER_V1);
            data.writeInt(coverage.length);
            for (float v : coverage) data.writeFloat(v);
        }
        return out.toByteArray();
    }

    /** True when the big-endian {@link VatFormat#PATTERN_MARKER} appears as a 4-byte word. */
    private static boolean containsMarker(byte[] bytes) {
        for (int i = 0; i + 3 < bytes.length; i++) {
            int word = ((bytes[i] & 0xff) << 24) | ((bytes[i + 1] & 0xff) << 16)
                | ((bytes[i + 2] & 0xff) << 8) | (bytes[i + 3] & 0xff);
            if (word == VatFormat.PATTERN_MARKER) return true;
        }
        return false;
    }

    @Test
    void patternUvsOnTheWrongVertexCountAreRejected(@TempDir File dir) {
        FileHandle file = new FileHandle(new File(dir, "corrupt.vat"));
        VatFile.writeAll(file, mesh(new float[]{1f, 0f, 0f, 1f, 1f, 1f}), List.of(clip(2)));

        byte[] bytes = file.readBytes();
        int countOffset = bytes.length - VatFormat.patternSectionBytes(3) + 4;
        bytes[countOffset] = 0;
        bytes[countOffset + 1] = 0;
        bytes[countOffset + 2] = 0;
        bytes[countOffset + 3] = 4;   // big-endian 4

        assertThrows(com.badlogic.gdx.utils.GdxRuntimeException.class,
            () -> VatFile.readAll(bytes, "corrupt.vat"));
    }
}
