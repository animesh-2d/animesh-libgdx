package com.jb.rts.mesh.pattern.bake;

/**
 * GL-free packer that arranges the baked motif tiles ({@link MotifTileBake}) into the one
 * palette-index atlas texture of a pattern set.
 *
 * <p>Since export version 17 the editor ships no {@code patterns_atlas.png}; the runtime bakes the
 * tiles from the JSON motif geometry and this class packs them exactly like the editor's
 * {@code MotifAtlasBuilder}: same tile size, same {@link #GUTTER} pixel spacing, same square
 * atlas edge, so every layer's {@code atlasRect} — and therefore every UV the shader computes —
 * lands on the same texels the editor preview used.</p>
 *
 * <p>The atlas stores index pairs, not colours (see {@link MotifTileBake}) and must never be
 * mip-mapped: averaging palette indices is meaningless. The editor preview and the runtime both
 * sample LOD 0 and fade to {@code dominantIndex} x {@code averageCoverage} at distance.</p>
 */
public final class MotifAtlasPack {

    /** Atlas edge the editor bakes to ({@code JsonMeshExporter.ATLAS_SIZE}). */
    public static final int DEFAULT_ATLAS_SIZE = 2048;
    /** Tile edge the editor bakes each motif to ({@code MotifAtlasBuilder.DEFAULT_TILE_SIZE}). */
    public static final int DEFAULT_TILE_SIZE = 256;
    /** Spacing between two tiles, so a rotated stamp clamped to its rect never reads a neighbour. */
    public static final int GUTTER = 8;

    private MotifAtlasPack() {
    }

    /**
     * Where one layer's tile ended up in the atlas.
     *
     * @param u0..v1         normalised atlas rectangle of the tile ({@code 0,0,0,0} = unbound)
     * @param dominantIndex  palette index covering most of the tile (distance fade)
     * @param averageCoverage mean coverage of the tile (distance fade)
     */
    public record LayerTile(float u0, float v0, float u1, float v1, int dominantIndex,
                            float averageCoverage) {

        /** The rectangle a layer gets when its motif bakes nothing (or the atlas is full). */
        public static final LayerTile UNBOUND = new LayerTile(0f, 0f, 0f, 0f, 0, 0f);

        /** True when the tile has a drawable atlas rectangle. */
        public boolean bound() {
            return u1 > u0 && v1 > v0;
        }
    }

    /**
     * Packed atlas.
     *
     * @param size   atlas edge in texels
     * @param pixels {@code size * size} packed {@code 0xAARRGGBB} index texels ({@link MotifTileBake})
     * @param layers where each layer's tile landed, in layer order
     */
    public record Atlas(int size, int[] pixels, LayerTile[] layers) {
    }

    /**
     * Packs the baked tiles into a square atlas of (at most) {@code atlasSize} texels per edge.
     *
     * @param tiles     one baked tile per layer in draw order ({@code null} = layer without motif)
     * @param atlasSize requested atlas edge, clamped to {@code 256..4096}
     */
    public static Atlas pack(MotifTileBake.Tile[] tiles, int atlasSize) {
        int size = Math.max(256, Math.min(4096, atlasSize));
        int[] pixels = new int[size * size];
        int cursorX = GUTTER, cursorY = GUTTER, rowHeight = 0;
        int count = tiles == null ? 0 : tiles.length;
        LayerTile[] layers = new LayerTile[count];
        for (int i = 0; i < count; i++) {
            MotifTileBake.Tile tile = tiles[i];
            if (tile == null) {
                layers[i] = LayerTile.UNBOUND;
                continue;
            }
            int tileSize = tile.size();
            if (cursorX + tileSize + GUTTER > size) {
                cursorX = GUTTER;
                cursorY += rowHeight + GUTTER;
                rowHeight = 0;
            }
            if (cursorY + tileSize + GUTTER > size) {
                // Out of atlas space: leave the layer unbound rather than overlapping another
                // layer's rectangle.
                layers[i] = LayerTile.UNBOUND;
                continue;
            }
            blit(pixels, size, tile.pixels(), tileSize, cursorX, cursorY);
            layers[i] = new LayerTile((float) cursorX / size, (float) cursorY / size,
                (float) (cursorX + tileSize) / size, (float) (cursorY + tileSize) / size,
                tile.dominantIndex(), tile.averageCoverage());
            cursorX += tileSize + GUTTER;
            rowHeight = Math.max(rowHeight, tileSize);
        }
        return new Atlas(size, pixels, layers);
    }

    private static void blit(int[] target, int targetSize, int[] tile, int tileSize,
                             int x, int y) {
        for (int ty = 0; ty < tileSize; ty++) {
            System.arraycopy(tile, ty * tileSize, target, (y + ty) * targetSize + x, tileSize);
        }
    }
}
