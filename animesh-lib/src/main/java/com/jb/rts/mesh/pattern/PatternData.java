package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

/**
 * The version-17 <b>data blocks</b> of a pattern set: the authored grids and motif geometry the
 * runtime bakes every pattern texture from.
 *
 * <p>Up to version 16 a pattern export shipped images ({@code patterns_atlas.png},
 * {@code pattern_mask_<bit>.png}, {@code pattern_flow.png}, {@code pattern_flow_coord.png}) and
 * referenced them by file name. Version 17 writes <b>no image at all</b>; the same {@code pattern}
 * block carries the data instead:</p>
 * <ul>
 *   <li>{@code layers[].mask} — the authored coverage mask, a {@link GridCodec} blob of
 *       {@code maskSize²} bytes (R of the mask texture);</li>
 *   <li>{@code layers[].motif} — the motif geometry ({@link MotifInfo}) the index atlas
 *       ({@link com.jb.rts.mesh.pattern.bake.MotifAtlasPack}) is baked from;</li>
 *   <li>{@code flowFields[].directions} — the authored flow comb, a {@link GridCodec} blob of
 *       {@code width * height * 2} bytes ([angle, confidence] interleaved); the flow
 *       <i>coordinates</i> are derived from it by
 *       {@link com.jb.rts.mesh.pattern.bake.FlowSolve}.</li>
 * </ul>
 *
 * <p>The ink edges and island rectangles are <i>not</i> here: they belong to the ink outline and
 * live in {@link InkSetInfo} ({@code pattern.ink.objects} / {@code pattern.ink.islands}).</p>
 *
 * <p>{@link PatternSetInfo#fromJson} parses this class once and hands it out via
 * {@link PatternSetInfo#data()}; the arrays are indexed exactly like the layer / flow arrays of
 * the set ({@code masks[i]} and {@code motifs[i]} belong to {@code layers()[i]},
 * {@code flowDirections[i]} to flow index {@code i}). A {@code null} entry means "not shipped"
 * (for example a layer whose motif object was deleted, or a flow index without a map).</p>
 */
public final class PatternData {

    /** First export version that carries these blocks instead of pattern images. */
    public static final int VERSION = 17;

    private final byte[][] masks;
    private final MotifInfo[] motifs;
    private final byte[][] flowDirections;

    private PatternData(byte[][] masks, MotifInfo[] motifs, byte[][] flowDirections) {
        this.masks = masks;
        this.motifs = motifs;
        this.flowDirections = flowDirections;
    }

    /**
     * Parses the version-17 data blocks of a {@code pattern} node.
     *
     * @return the data, or {@code null} when the node is absent or older than {@link #VERSION}
     *         (a pre-17 export keeps working through its image files)
     * @throws IllegalArgumentException when a grid blob is corrupt or has the wrong size — a
     *                                  silently short grid would draw a different marking than
     *                                  the artist authored
     */
    public static PatternData fromJson(JsonValue pattern) {
        if (pattern == null) return null;
        if (pattern.getInt("version", 0) < VERSION) return null;
        int maskSize = Math.max(1, pattern.getInt("maskSize", 1024));
        int flowSize = Math.max(1, pattern.getInt("flowSize", 128));

        JsonValue layers = pattern.get("layers");
        int layerCount = layers != null && layers.isArray() ? layers.size : 0;
        byte[][] masks = new byte[layerCount][];
        MotifInfo[] motifs = new MotifInfo[layerCount];
        int layerIndex = 0;
        for (JsonValue layer = layers != null ? layers.child : null; layer != null;
             layer = layer.next) {
            if (layerIndex >= layerCount) break;
            masks[layerIndex] = decodeGrid(layer.get("mask"), maskSize * maskSize);
            motifs[layerIndex] = MotifInfo.fromJson(layer.get("motif"));
            layerIndex++;
        }

        JsonValue flows = pattern.get("flowFields");
        int depth = 0;
        if (flows != null && flows.isArray()) {
            for (JsonValue field = flows.child; field != null; field = field.next) {
                depth = Math.max(depth, field.getInt("index", 0) + 1);
            }
        }
        byte[][] flowDirections = new byte[depth][];
        if (flows != null && flows.isArray()) {
            for (JsonValue field = flows.child; field != null; field = field.next) {
                int index = field.getInt("index", 0);
                int width = Math.max(1, field.getInt("width", flowSize));
                int height = Math.max(1, field.getInt("height", flowSize));
                flowDirections[index] = decodeGrid(field.get("directions"), width * height * 2);
            }
        }
        return new PatternData(masks, motifs, flowDirections);
    }

    /** Decodes one {@code {"codec", "data"}} grid node; {@code null} when the node is absent. */
    private static byte[] decodeGrid(JsonValue node, int expectedBytes) {
        if (node == null || !node.isObject()) return null;
        String codec = node.getString("codec", GridCodec.ZLIB);
        if (!GridCodec.ZLIB.equals(codec)) {
            throw new IllegalArgumentException(
                "Unsupported pattern grid codec '" + codec + "' (expected '" + GridCodec.ZLIB
                    + "').");
        }
        return GridCodec.decode(node.getString("data", ""), expectedBytes);
    }

    /** Decoded coverage mask of the layer at {@code layerIndex}, or {@code null}. */
    public byte[] mask(int layerIndex) {
        return layerIndex >= 0 && layerIndex < masks.length ? masks[layerIndex] : null;
    }

    /** Motif geometry of the layer at {@code layerIndex}, or {@code null}. */
    public MotifInfo motif(int layerIndex) {
        return layerIndex >= 0 && layerIndex < motifs.length ? motifs[layerIndex] : null;
    }

    /** Decoded direction grid ({@code [angle, confidence]} interleaved) of flow index {@code index}. */
    public byte[] flowDirections(int index) {
        return index >= 0 && index < flowDirections.length ? flowDirections[index] : null;
    }

    /** Number of flow direction slots (including gaps in the index range). */
    public int flowDepth() {
        return flowDirections.length;
    }

    /** True when at least one layer shipped a mask. */
    public boolean hasMasks() {
        for (byte[] mask : masks) {
            if (mask != null) return true;
        }
        return false;
    }

    /** True when at least one layer shipped motif geometry. */
    public boolean hasMotifs() {
        for (MotifInfo motif : motifs) {
            if (motif != null) return true;
        }
        return false;
    }

    /** True when at least one flow field shipped a direction grid. */
    public boolean hasFlowDirections() {
        for (byte[] directions : flowDirections) {
            if (directions != null) return true;
        }
        return false;
    }
}
