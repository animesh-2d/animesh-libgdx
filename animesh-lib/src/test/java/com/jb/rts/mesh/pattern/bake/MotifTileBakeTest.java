package com.jb.rts.mesh.pattern.bake;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests of the GL-free motif tile bake: the index-pair layout, the source-over coverage, the
 * palette-alpha handling and the guards that keep a broken motif from producing an empty tile.
 */
class MotifTileBakeTest {

    /** Unit square: two triangles, corners 0..3, all in palette entry 1. */
    private static final double[] SQUARE = {0, 0, 1, 0, 1, 1, 0, 1};
    private static final int[] SQUARE_TRIANGLES = {0, 1, 2, 0, 2, 3};
    private static final int[] ONE_COLOR = {1, 1, 1, 1, 1, 1};

    @Test
    void bakesAnOpaqueMotifIntoPaletteIndexTexels() {
        MotifTileBake.Tile tile = MotifTileBake.bake(64, SQUARE, SQUARE_TRIANGLES, ONE_COLOR,
            new float[]{1f, 1f, 1f});
        assertNotNull(tile);
        assertEquals(64, tile.size());
        assertEquals(64 * 64, tile.pixels().length);
        assertEquals(1, tile.dominantIndex(), "every texel is palette entry 1");
        assertEquals(1f, tile.averageCoverage(), 1e-3f);

        // The tile is centred and scaled by sqrt(0.5), so the very corner stays empty while the
        // middle is opaque entry 1: A = coverage, R = index A, G = index B, B = blend.
        int centre = tile.pixels()[32 * 64 + 32];
        assertEquals(0xFF, (centre >>> 24) & 0xFF, "centre coverage");
        assertEquals(1, (centre >> 16) & 0xFF, "R = palette index A");
        assertEquals(1, (centre >> 8) & 0xFF, "G = palette index B");
        assertEquals(0, centre & 0xFF, "B = blend (single index needs none)");
        int corner = tile.pixels()[0];
        assertEquals(0, corner, "the rotated tile never reaches the square's corner");
    }

    @Test
    void theTwoStrongestCornersWinTheIndexPair() {
        // One triangle: corner 0 is palette entry 2, corners 1 and 2 are entry 5. Every covered
        // texel therefore carries the pair (2, 5); which one is "A" depends on the barycentric
        // weights, and the texels in between carry a blend between the two.
        double[] xy = {0, 0, 1, 0, 1, 1, 0, 1};
        int[] triangles = {0, 1, 2, 0, 2, 3};
        int[] colors = {2, 5, 5, 2, 5, 2};
        MotifTileBake.Tile tile = MotifTileBake.bake(64, xy, triangles, colors,
            new float[]{1f, 1f, 1f, 1f, 1f, 1f});
        assertNotNull(tile);
        boolean sawTwoFirst = false;
        boolean sawFiveFirst = false;
        boolean sawPartialBlend = false;
        boolean sawPureEnd = false;
        for (int pixel : tile.pixels()) {
            if (((pixel >>> 24) & 0xFF) == 0) continue;
            int a = (pixel >> 16) & 0xFF;
            int b = (pixel >> 8) & 0xFF;
            int blend = pixel & 0xFF;
            assertTrue((a == 2 && b == 5) || (a == 5 && b == 2),
                "a two-colour motif only ever carries the pair (2, 5), was (" + a + ", " + b + ")");
            if (a == 2) sawTwoFirst = true;
            else sawFiveFirst = true;
            if (blend > 8 && blend < 247) sawPartialBlend = true;
            if (blend <= 8) sawPureEnd = true;
        }
        assertTrue(sawTwoFirst, "near corner 0 entry 2 dominates");
        assertTrue(sawFiveFirst, "near corners 1/2 entry 5 dominates");
        assertTrue(sawPureEnd, "texels at the corners carry (almost) no blend");
        assertTrue(sawPartialBlend, "texels between the corners blend 2 <-> 5");
    }

    @Test
    void aTransparentPaletteBakesNothing() {
        assertNull(MotifTileBake.bake(64, SQUARE, SQUARE_TRIANGLES, ONE_COLOR,
            new float[]{1f, 0f}), "entry 1 is fully transparent");
    }

    @Test
    void degenerateOrEmptyMotifsReturnNull() {
        assertNull(MotifTileBake.bake(64, null, SQUARE_TRIANGLES, ONE_COLOR, null));
        assertNull(MotifTileBake.bake(64, SQUARE, new int[0], ONE_COLOR, null));
        assertNull(MotifTileBake.bake(64, SQUARE, new int[]{0, 1, 9}, ONE_COLOR, null),
            "a triangle referencing a missing vertex is not drawable");
        assertNull(MotifTileBake.bake(64, new double[]{0, 0, 1, 0, 2, 0}, new int[]{0, 1, 2},
            ONE_COLOR, null), "a zero-area motif has no extent to scale to");
    }

    @Test
    void aMissingPaletteEntryDefaultsToOpaqueAndTheSizeIsClamped() {
        MotifTileBake.Tile tile = MotifTileBake.bake(4096, SQUARE, SQUARE_TRIANGLES, ONE_COLOR,
            new float[]{1f});
        assertNotNull(tile);
        assertEquals(1024, tile.size(), "tile size is clamped to 16..1024");
        assertNotNull(MotifTileBake.bake(4, SQUARE, SQUARE_TRIANGLES, ONE_COLOR, null));
        assertEquals(16, MotifTileBake.bake(4, SQUARE, SQUARE_TRIANGLES, ONE_COLOR, null).size());
    }

    @Test
    void theBakeIsDeterministic() {
        MotifTileBake.Tile first = MotifTileBake.bake(48, SQUARE, SQUARE_TRIANGLES, ONE_COLOR, null);
        MotifTileBake.Tile second = MotifTileBake.bake(48, SQUARE, SQUARE_TRIANGLES, ONE_COLOR,
            null);
        assertEquals(first.dominantIndex(), second.dominantIndex());
        assertEquals(first.averageCoverage(), second.averageCoverage());
        assertSame(first.pixels().getClass(), second.pixels().getClass());
        for (int i = 0; i < first.pixels().length; i++) {
            assertEquals(first.pixels()[i], second.pixels()[i], "texel " + i);
        }
    }
}
