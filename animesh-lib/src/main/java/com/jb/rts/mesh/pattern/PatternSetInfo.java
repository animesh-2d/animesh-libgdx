package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

import java.util.Arrays;

/**
 * Immutable version-12 pattern metadata: the ordered layer list, the shared flow fields and the
 * sidecar image names. The per-vertex {@code patternUv} table lives on
 * {@link com.jb.rts.mesh.vat.VatMeshData}; this class only describes how those UVs are rendered.
 *
 * <p>The class is deliberately free of GL types so a loader can parse it without a window.
 * {@code com.jb.rts.mesh.vat.VatPatternAssets} turns it into textures, uniforms and a disposable
 * runtime object.
 */
public final class PatternSetInfo {

    /** Default mask edge the editor uses. */
    public static final int DEFAULT_MASK_SIZE = 1024;

    private final int maskSize;
    private final float worldSpan;
    private final int atlasSize;
    private final String atlasFile;
    private final PatternLayerInfo[] layers;
    private final PatternFlowInfo[] flowFields;

    /**
     * Creates a validated set.
     *
     * @param maskSize   square coverage-mask edge, {@code 16..4096}
     * @param worldSpan  mesh units covered by the packed UV square, {@code > 0}
     * @param atlasSize  palette-index atlas edge in texels
     * @param atlasFile  atlas PNG beside the export
     * @param layers     draw order, bottom to top (at most 32)
     * @param flowFields at most four, each with a unique index
     */
    public PatternSetInfo(int maskSize, float worldSpan, int atlasSize, String atlasFile,
                          PatternLayerInfo[] layers, PatternFlowInfo[] flowFields) {
        if (maskSize < 16 || maskSize > 4096) {
            throw new IllegalArgumentException("maskSize must be 16..4096, was " + maskSize);
        }
        if (!(worldSpan > 0f) || !Float.isFinite(worldSpan)) {
            throw new IllegalArgumentException("worldSpan must be finite and > 0, was " + worldSpan);
        }
        if (atlasSize <= 0) {
            throw new IllegalArgumentException("atlasSize must be > 0, was " + atlasSize);
        }
        this.maskSize = maskSize;
        this.worldSpan = worldSpan;
        this.atlasSize = atlasSize;
        this.atlasFile = atlasFile != null && !atlasFile.isBlank()
            ? atlasFile.trim() : "patterns_atlas.png";

        PatternLayerInfo[] layerCopy = layers != null ? layers.clone() : new PatternLayerInfo[0];
        if (layerCopy.length > PatternLayerInfo.MAX_LAYERS) {
            throw new IllegalArgumentException("A pattern set holds at most "
                + PatternLayerInfo.MAX_LAYERS + " layers, was " + layerCopy.length);
        }
        int usedBits = 0;
        for (PatternLayerInfo layer : layerCopy) {
            if (layer == null) throw new IllegalArgumentException("pattern layer must not be null");
            int bit = 1 << layer.bit();
            if ((usedBits & bit) != 0) {
                throw new IllegalArgumentException("duplicate pattern layer bit " + layer.bit());
            }
            usedBits |= bit;
        }
        this.layers = layerCopy;

        PatternFlowInfo[] flowCopy = flowFields != null
            ? flowFields.clone() : new PatternFlowInfo[0];
        if (flowCopy.length > PatternLayerInfo.MAX_FLOW_FIELDS) {
            throw new IllegalArgumentException("A pattern set holds at most "
                + PatternLayerInfo.MAX_FLOW_FIELDS + " flow fields, was " + flowCopy.length);
        }
        int usedFlows = 0;
        for (PatternFlowInfo flow : flowCopy) {
            if (flow == null) throw new IllegalArgumentException("flow field must not be null");
            int bit = 1 << flow.index();
            if ((usedFlows & bit) != 0) {
                throw new IllegalArgumentException("duplicate flow field index " + flow.index());
            }
            usedFlows |= bit;
        }
        this.flowFields = flowCopy;

        // A skeleton layer samples its flow map; a missing field would otherwise sample the
        // neutral fallback and silently paint a different marking. Planar layers do not use the
        // field, so they may keep a dangling index for round-tripping.
        for (PatternLayerInfo layer : layers) {
            if (!layer.planar() && flow(layer.flowIndex()) == null) {
                throw new IllegalArgumentException("pattern layer bit " + layer.bit()
                    + " ('" + layer.name() + "') references missing flow field "
                    + layer.flowIndex());
            }
        }
    }

    /**
     * Parses the JSON {@code pattern} object of a version-12 export.
     *
     * @return the set, or {@code null} when the document has no pattern layers
     * @throws IllegalArgumentException when the block is present but corrupt (e.g. a duplicate
     *                                  instance bit), because silently dropping a layer would
     *                                  make a game render a different unit
     */
    public static PatternSetInfo fromJson(JsonValue node) {
        if (node == null) return null;
        JsonValue layerArray = node.get("layers");
        if (layerArray == null || layerArray.size == 0) return null;

        PatternLayerInfo[] layers = new PatternLayerInfo[layerArray.size];
        int count = 0;
        for (JsonValue child = layerArray.child; child != null; child = child.next) {
            layers[count++] = PatternLayerInfo.fromJson(child);
        }
        if (count != layers.length) layers = Arrays.copyOf(layers, count);

        JsonValue flowArray = node.get("flowFields");
        PatternFlowInfo[] flows = flowArray != null
            ? new PatternFlowInfo[flowArray.size] : new PatternFlowInfo[0];
        int flowCount = 0;
        if (flowArray != null) {
            for (JsonValue child = flowArray.child; child != null; child = child.next) {
                flows[flowCount++] = PatternFlowInfo.fromJson(child);
            }
        }
        if (flowCount != flows.length) flows = Arrays.copyOf(flows, flowCount);

        return new PatternSetInfo(
            node.getInt("maskSize", DEFAULT_MASK_SIZE),
            positive(node.getFloat("worldSpan", 1f), 1f),
            node.getInt("atlasSize", 2048),
            node.getString("atlasFile", "patterns_atlas.png"),
            layers,
            flows);
    }

    /** Square edge of every coverage mask. */
    public int maskSize() {
        return maskSize;
    }

    /** Mesh units covered by the packed UV square, used by planar layers. */
    public float worldSpan() {
        return worldSpan;
    }

    /** Palette-index atlas edge in texels. */
    public int atlasSize() {
        return atlasSize;
    }

    /** Palette-index atlas PNG beside the export. */
    public String atlasFile() {
        return atlasFile;
    }

    /** Ordered layers, bottom to top. Do not modify the returned array. */
    public PatternLayerInfo[] layers() {
        return layers;
    }

    /** Number of layers. */
    public int layerCount() {
        return layers.length;
    }

    /** Flow fields in document order. Do not modify the returned array. */
    public PatternFlowInfo[] flowFields() {
        return flowFields;
    }

    /** Layer with the stable instance bit, or {@code null}. */
    public PatternLayerInfo layerForBit(int bit) {
        for (PatternLayerInfo layer : layers) {
            if (layer.bit() == bit) return layer;
        }
        return null;
    }

    /** Flow field with the exported index, or {@code null}. */
    public PatternFlowInfo flow(int index) {
        for (PatternFlowInfo flow : flowFields) {
            if (flow.index() == index) return flow;
        }
        return null;
    }

    /** True when at least one layer is present. */
    public boolean hasLayers() {
        return layers.length > 0;
    }

    /**
     * Mask with every authored layer bit enabled. Built by OR-ing the stable bits, so it also
     * handles sparse bits and the 32nd bit (bit 31) without the {@code 1 << 32} overflow.
     */
    public int allLayerMask() {
        int mask = 0;
        for (PatternLayerInfo layer : layers) {
            mask |= 1 << layer.bit();
        }
        return mask;
    }

    private static float positive(float value, float fallback) {
        return Float.isFinite(value) && value > 0f ? value : fallback;
    }

    @Override
    public String toString() {
        return "PatternSetInfo{layers=" + layers.length + ", flows=" + flowFields.length
            + ", mask=" + maskSize + ", worldSpan=" + worldSpan + '}';
    }
}
