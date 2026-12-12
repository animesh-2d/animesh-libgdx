package com.jb.rts.mesh.vat;

import com.badlogic.gdx.files.FileHandle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The optional <b>pattern coverage</b> section of the {@code .vat} container.
 *
 * <p>Two properties keep the format compatible: an unpainted bake must stay byte-identical to a
 * pre-pattern file (the section is simply not written), and a painted bake must round-trip the mask
 * so an authored marking survives the pipeline. The section lives at the very end, so readers that
 * stop after the payload — every older build — are unaffected.
 */
class VatFilePatternTest {

    private static VatAnimationData clip(int frameCount) {
        float[] matrices = new float[VatFormat.matrixFloatCount(2, frameCount)];
        for (int i = 0; i < matrices.length; i++) matrices[i] = i * 0.25f;
        float[] times = new float[frameCount];
        for (int i = 0; i < frameCount; i++) times[i] = i * 0.1f;
        return new VatAnimationData("walk", 2, frameCount, 10f, true, times, matrices);
    }

    /** One triangle, optional coverage. */
    private static VatMeshData mesh(float[] coverage) {
        float[] positions = {0, 0, 0, 1, 0, 0, 0, 1, 0};
        float[] colors = {1, 0, 0, 1, 0, 1, 0, 1, 0, 0, 1, 1};
        int[] ids = {0, 0, 0, 1, 1, 1, 0, 1, 0};
        float[] weights = {1, 0, 0, 1, 0, 0, 0.5f, 0.5f, 0};
        return new VatMeshData(positions, colors, ids, weights, null,
            new String[]{"a", "b"}, null, null, null, coverage);
    }

    @Test
    void paintedMeshRoundTripsItsCoverage(@TempDir File dir) {
        VatMeshData mesh = mesh(new float[]{0f, 0.5f, 1f});
        FileHandle file = new FileHandle(new File(dir, "painted.vat"));
        VatFile.writeAll(file, mesh, List.of(clip(2)));

        VatFile.FileContent loaded = VatFile.loadAll(file);

        assertTrue(loaded.mesh().hasPatterns(), "the mask must survive a container round trip");
        assertArrayEquals(new float[]{0f, 0.5f, 1f}, loaded.mesh().patternWeights(), 1e-6f);
    }

    @Test
    void singleClipFileRoundTripsItsCoverage(@TempDir File dir) {
        VatMeshData mesh = mesh(new float[]{0.25f, 0.25f, 0.25f});
        FileHandle file = new FileHandle(new File(dir, "painted_v1.vat"));
        VatFile.write(file, mesh, clip(2));

        VatFile.Content loaded = VatFile.load(file);

        assertTrue(loaded.mesh().hasPatterns());
        assertArrayEquals(new float[]{0.25f, 0.25f, 0.25f}, loaded.mesh().patternWeights(), 1e-6f);
    }

    @Test
    void unpaintedBakeAppendsNoSection(@TempDir File dir) {
        FileHandle plain = new FileHandle(new File(dir, "plain.vat"));
        VatFile.writeAll(plain, mesh(null), List.of(clip(2)));

        FileHandle painted = new FileHandle(new File(dir, "painted2.vat"));
        VatFile.writeAll(painted, mesh(new float[]{1f, 0f, 0f}), List.of(clip(2)));

        assertFalse(containsMarker(plain.readBytes()),
            "an unpainted bake must not contain a pattern section");
        assertTrue(containsMarker(painted.readBytes()));
        assertEquals(plain.length() + VatFormat.patternSectionBytes(3), painted.length(),
            "the section is the only difference between a painted and an unpainted bake");
        assertFalse(VatFile.loadAll(plain).mesh().hasPatterns());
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
    void coverageOnTheWrongVertexCountIsRejected(@TempDir File dir) {
        // Same vertex count as the header, then a corrupted second word: the reader must refuse
        // instead of painting the wrong corners.
        FileHandle file = new FileHandle(new File(dir, "corrupt.vat"));
        VatFile.writeAll(file, mesh(new float[]{1f, 0f, 0f}), List.of(clip(2)));

        byte[] bytes = file.readBytes();
        // The count word is the last 8 + 3*4 bytes' second int; overwrite it with 4.
        int countOffset = bytes.length - VatFormat.patternSectionBytes(3) + 4;
        bytes[countOffset] = 0;
        bytes[countOffset + 1] = 0;
        bytes[countOffset + 2] = 0;
        bytes[countOffset + 3] = 4;   // big-endian 4

        assertThrows(com.badlogic.gdx.utils.GdxRuntimeException.class,
            () -> VatFile.readAll(bytes, "corrupt.vat"));
    }
}
