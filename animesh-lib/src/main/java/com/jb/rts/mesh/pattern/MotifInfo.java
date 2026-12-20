package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

/**
 * Geometry of one pattern-layer <b>motif object</b> as it travels in a version-17 export
 * ({@code pattern.layers[].motif}).
 *
 * <p>A motif is an authoring object (an emblem, a feather, a hatch) whose pixels used to be baked
 * into {@code patterns_atlas.png}. Since version 17 the export ships its bind-pose geometry
 * instead — the runtime bakes the palette-index tile itself with
 * {@link com.jb.rts.mesh.pattern.bake.MotifTileBake} and packs it with
 * {@link com.jb.rts.mesh.pattern.bake.MotifAtlasPack}, so no image file is needed.</p>
 *
 * <p>The vertices are <b>local</b> to the motif (the export writes only the vertices its triangles
 * reference), so a motif does not depend on the mesh's shared vertex table and can be baked from a
 * {@code <mesh>.pattern.json} sidecar alone.</p>
 *
 * @param xy        bind-pose {@code x, y} pairs, {@code double[2n]}
 * @param triangles {@code 3} vertex indices per triangle, into {@link #xy}
 * @param colors    {@code 3} palette indices per triangle (same order, same corner order)
 */
public record MotifInfo(double[] xy, int[] triangles, int[] colors) {

    public MotifInfo {
        xy = xy != null ? xy : new double[0];
        triangles = triangles != null ? triangles : new int[0];
        colors = colors != null ? colors : new int[0];
        // Whole corners only: a truncated triple would draw a different shape than authored.
        if (triangles.length % 3 != 0) {
            triangles = java.util.Arrays.copyOf(triangles, triangles.length - triangles.length % 3);
        }
        if (colors.length % 3 != 0) {
            colors = java.util.Arrays.copyOf(colors, colors.length - colors.length % 3);
        }
    }

    /** True when the motif has no drawable triangle. */
    public boolean isEmpty() {
        return triangles.length < 3 || xy.length < 2;
    }

    /** Number of local vertices ({@code xy.length / 2}). */
    public int vertexCount() {
        return xy.length / 2;
    }

    /** Number of triangles ({@code triangles.length / 3}). */
    public int triangleCount() {
        return triangles.length / 3;
    }

    /**
     * Parses a {@code pattern.layers[].motif} node.
     *
     * @return the motif, or {@code null} when the node is absent or empty (layer without motif,
     *         or a pre-17 export that baked the tile into an atlas image)
     */
    public static MotifInfo fromJson(JsonValue node) {
        if (node == null || !node.isObject()) return null;
        double[] xy = null;
        JsonValue vertices = node.get("vertices");
        if (vertices != null && vertices.isArray()) {
            xy = new double[vertices.size];
            int i = 0;
            for (JsonValue v = vertices.child; v != null; v = v.next) xy[i++] = v.asDouble();
        }
        int[] triangles = ints(node.get("triangles"));
        int[] colors = ints(node.get("colors"));
        MotifInfo motif = new MotifInfo(xy, triangles, colors);
        return motif.isEmpty() ? null : motif;
    }

    private static int[] ints(JsonValue node) {
        if (node == null || !node.isArray()) return new int[0];
        int[] out = new int[node.size];
        int i = 0;
        for (JsonValue v = node.child; v != null; v = v.next) out[i++] = v.asInt();
        return out;
    }
}
