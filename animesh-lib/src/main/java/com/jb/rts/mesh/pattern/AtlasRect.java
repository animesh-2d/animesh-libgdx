package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

/**
 * Pixel rectangle of <b>one cell inside a sidecar atlas PNG</b>, written by the mesheditor as
 * {@code "mapRect": [x, y, width, height]} next to the file name the cell lives in.
 *
 * <p>An export owns its pattern images in the {@code <export>.patterns/} folder beside the mesh
 * JSON; the atlas there ({@code atlas.png}) stacks the cells of the model (today the version-16 ink
 * distance map, later the other pattern maps). The runtime never samples the atlas directly:
 * {@link com.jb.rts.mesh.vat.VatInkAssets} cuts the cell out on the CPU into the plain map texture
 * the shader samples with {@code v_patternUv}, so the shader contract does not change and
 * neighbouring cells can never bleed into the map.</p>
 *
 * <p>Absent ({@code null}) when the file holds the map alone — the pre-atlas layout: an export whose
 * {@code mapFile} is a plain {@code pattern_ink.png} keeps loading unchanged.</p>
 *
 * @param x      left texel of the cell (the atlas is row-major from the top, like every PNG)
 * @param y      top texel of the cell
 * @param width  cell width in texels, {@code >= 1}
 * @param height cell height in texels, {@code >= 1}
 */
public record AtlasRect(int x, int y, int width, int height) {

    public AtlasRect {
        x = Math.max(0, x);
        y = Math.max(0, y);
        width = Math.max(1, width);
        height = Math.max(1, height);
    }

    /**
     * Parses {@code "mapRect"} / {@code "atlasRect"} ({@code [x, y, width, height]}).
     *
     * @return the rectangle, or {@code null} when the node is missing or has fewer than four values
     */
    public static AtlasRect fromJson(JsonValue node) {
        if (node == null || node.size < 4) return null;
        return new AtlasRect(node.get(0).asInt(), node.get(1).asInt(),
            node.get(2).asInt(), node.get(3).asInt());
    }

    /** Right texel (exclusive) of the cell. */
    public int maxX() {
        return x + width;
    }

    /** Bottom texel (exclusive) of the cell. */
    public int maxY() {
        return y + height;
    }
}
