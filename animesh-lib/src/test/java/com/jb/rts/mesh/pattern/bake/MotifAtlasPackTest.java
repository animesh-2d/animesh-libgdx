package com.jb.rts.mesh.pattern.bake;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests of the atlas packer: tile placement, the per-layer rectangles the shader samples with and
 * the guards around a layer without a motif.
 */
class MotifAtlasPackTest {

    private static final double[] SQUARE = {0, 0, 1, 0, 1, 1, 0, 1};
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
    private static final int[] COLORS = {1, 1, 1, 1, 1, 1};
    /** Palette entries 0..5, all opaque. */
    private static final float[] OPAQUE = {1f, 1f, 1f, 1f, 1f, 1f};

    @Test
    void packsTilesLeftToRightAndReportsTheirRects() {
        MotifTileBake.Tile tile = MotifTileBake.bake(256, SQUARE, TRIANGLES, COLORS, OPAQUE);
        MotifAtlasPack.Atlas atlas = MotifAtlasPack.pack(
            new MotifTileBake.Tile[]{tile, null, tile}, 2048);

        assertEquals(2048, atlas.size());
        assertEquals(2048 * 2048, atlas.pixels().length);
        assertEquals(3, atlas.layers().length);

        MotifAtlasPack.LayerTile first = atlas.layers()[0];
        assertTrue(first.bound());
        assertEquals(MotifAtlasPack.GUTTER / 2048f, first.u0(), 1e-6f);
        assertEquals(MotifAtlasPack.GUTTER / 2048f, first.v0(), 1e-6f);
        assertEquals((MotifAtlasPack.GUTTER + 256) / 2048f, first.u1(), 1e-6f);
        assertEquals(1, first.dominantIndex());
        assertEquals(1f, first.averageCoverage(), 1e-3f);

        assertFalse(atlas.layers()[1].bound(), "a layer without motif stays unbound");
        assertEquals(0f, atlas.layers()[1].u1());

        MotifAtlasPack.LayerTile third = atlas.layers()[2];
        assertTrue(third.bound());
        assertEquals((2 * MotifAtlasPack.GUTTER + 256) / 2048f, third.u0(), 1e-6f,
            "the second tile follows the first with one gutter between them");

        // The tile pixels landed at the reported rect: a covered texel matches the tile's own.
        int x = Math.round((first.u0() + first.u1()) * 0.5f * 2048);
        int y = Math.round((first.v0() + first.v1()) * 0.5f * 2048);
        assertEquals(tile.pixels()[128 * 256 + 128], atlas.pixels()[y * 2048 + x]);
    }

    @Test
    void theAtlasEdgeIsClampedAndOverflowStaysUnbound() {
        MotifAtlasPack.Atlas small = MotifAtlasPack.pack(new MotifTileBake.Tile[]{null}, 64);
        assertEquals(256, small.size(), "atlas edge is clamped to 256..4096");
        assertEquals(4096, MotifAtlasPack.pack(null, 8192).size());
        assertEquals(0, MotifAtlasPack.pack(null, 2048).layers().length);

        // A 256-px tile needs 8 + 256 + 8 = 272 px, so nothing fits a 256-px atlas: every layer
        // stays unbound instead of overlapping its neighbour.
        MotifTileBake.Tile tile = MotifTileBake.bake(256, SQUARE, TRIANGLES, COLORS, OPAQUE);
        MotifAtlasPack.Atlas full = MotifAtlasPack.pack(
            new MotifTileBake.Tile[]{tile, tile, tile, tile, tile}, 256);
        assertFalse(full.layers()[0].bound(), "8 + 256 + 8 does not fit a 256-px atlas");
        assertFalse(full.layers()[1].bound(), "no space left -> unbound instead of overlapping");
        assertEquals(0, full.pixels()[30 * 256 + 30], "nothing was blitted");
    }

    @Test
    void tilesWrapIntoTheNextRowWhenTheEdgeIsExhausted() {
        MotifTileBake.Tile tile = MotifTileBake.bake(240, SQUARE, TRIANGLES, COLORS, OPAQUE);
        // 512 = 8 + 240 + 8 + 240 + 8 + 8: two tiles fit one row, the third wraps to the next.
        MotifAtlasPack.Atlas atlas = MotifAtlasPack.pack(
            new MotifTileBake.Tile[]{tile, tile, tile}, 512);
        assertTrue(atlas.layers()[1].bound());
        assertEquals(atlas.layers()[0].v0(), atlas.layers()[1].v0(), "same row");
        assertEquals((2 * MotifAtlasPack.GUTTER + 240) / 512f, atlas.layers()[1].u0(), 1e-6f,
            "second tile in the row");
        assertTrue(atlas.layers()[2].bound());
        assertEquals(MotifAtlasPack.GUTTER / 512f, atlas.layers()[2].u0(), 1e-6f, "wrapped to x=0");
        assertEquals((2 * MotifAtlasPack.GUTTER + 240) / 512f, atlas.layers()[2].v0(), 1e-6f,
            "one row down");
    }

    @Test
    void packRejectsNothingButNeverInventsATile() {
        MotifAtlasPack.Atlas atlas = MotifAtlasPack.pack(
            new MotifTileBake.Tile[]{null, null}, 512);
        assertEquals(0, atlas.pixels()[0]);
        assertEquals(MotifAtlasPack.LayerTile.UNBOUND, atlas.layers()[0]);
        assertEquals(MotifAtlasPack.LayerTile.UNBOUND, atlas.layers()[1]);
    }
}
