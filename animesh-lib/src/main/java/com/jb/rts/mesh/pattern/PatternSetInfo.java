package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

import java.util.Arrays;

/**
 * Immutable pattern metadata: the ordered layer list, the shared flow fields and the sidecar image
 * names. The per-vertex {@code patternUv} table lives on
 * {@link com.jb.rts.mesh.vat.VatMeshData}; this class only describes how those UVs are rendered.
 *
 * <p>Version 15 may pack every object's flow maps into two grid PNGs ({@link PatternFlowAtlas});
 * version 14 and older keep one PNG per field, which this class still describes.</p>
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
    private final int version;
    private final int flowSize;
    /** Direction-map grid of a version-15 export, or {@code null} for per-field direction PNGs. */
    private final PatternFlowAtlas flowAtlas;
    /** Coordinate-map grid of a version-15 export, or {@code null} for per-field coordinate PNGs. */
    private final PatternFlowAtlas flowCoordAtlas;
    /**
     * Watercolor wash of the same {@code pattern} block (animesh-libgdx v0.19), or {@code null}
     * when the document has none. Kept here so a loader that already parses the pattern block sees
     * the wash too; a document without pattern layers returns {@code null} from
     * {@link #fromJson(JsonValue)} before this field is reached, so
     * {@link WatercolorInfo#fromExport(JsonValue)} is the entry point for a watercolor-only export.
     */
    private final WatercolorInfo watercolor;
    /**
     * Independent drying-rim edge set of the watercolor wash ({@code pattern.rim}), or {@code null}
     * while the document has none (the shader then keeps sampling the ink map for the rim). Kept
     * here for the same reason as {@link #watercolor}: a loader that already parses the pattern
     * block sees it; {@link RimSetInfo#fromExport(JsonValue)} is the entry point for a rim-only
     * export, and {@link com.jb.rts.mesh.vat.VatRimAssets} turns it into GL resources.
     */
    private final RimSetInfo rim;
    /**
     * Version-17 data blocks ({@code layers[].mask}, {@code layers[].motif},
     * {@code flowFields[].directions}) the runtime bakes the pattern textures from, or
     * {@code null} for a pre-17 export that still ships the images as files. See
     * {@link PatternData}.
     */
    private final PatternData data;

    /**
     * Creates a validated set.
     *
     * @param maskSize   square coverage-mask edge, {@code 16..4096}
     * @param worldSpan  mesh units covered by the packed UV square, {@code > 0}
     * @param atlasSize  palette-index atlas edge in texels
     * @param atlasFile  atlas PNG beside the export
     * @param layers     draw order, bottom to top (at most 32)
     * @param flowFields one per connected object in version 14 (pre-14: at most four)
     */
    public PatternSetInfo(int maskSize, float worldSpan, int atlasSize, String atlasFile,
                          PatternLayerInfo[] layers, PatternFlowInfo[] flowFields) {
        this(maskSize, worldSpan, atlasSize, atlasFile, layers, flowFields, 12, 0);
    }

    /**
     * Full form including the export version and the flow-map edge. Version 14 selects the flow
     * per vertex ({@code a_patternFlow}); older exports selected it per layer.
     */
    public PatternSetInfo(int maskSize, float worldSpan, int atlasSize, String atlasFile,
                          PatternLayerInfo[] layers, PatternFlowInfo[] flowFields,
                          int version, int flowSize) {
        this(maskSize, worldSpan, atlasSize, atlasFile, layers, flowFields, version, flowSize,
            null, null);
    }

    /**
     * Full form including the version-15 flow grids. A grid packs every object's map of one type
     * into a single PNG (see {@link PatternFlowAtlas}); when a grid is present the per-field
     * {@link PatternFlowInfo#file()}/{@link PatternFlowInfo#coordFile()} names are ignored.
     *
     * @param flowAtlas      direction-map grid, or {@code null}
     * @param flowCoordAtlas coordinate-map grid, or {@code null}
     */
    public PatternSetInfo(int maskSize, float worldSpan, int atlasSize, String atlasFile,
                          PatternLayerInfo[] layers, PatternFlowInfo[] flowFields,
                          int version, int flowSize,
                          PatternFlowAtlas flowAtlas, PatternFlowAtlas flowCoordAtlas) {
        this(maskSize, worldSpan, atlasSize, atlasFile, layers, flowFields, version, flowSize,
            flowAtlas, flowCoordAtlas, null);
    }

    /**
     * Full form including the optional watercolor wash ({@code pattern.watercolor}, v0.19).
     *
     * @param watercolor the wash of the same document, or {@code null}
     */
    public PatternSetInfo(int maskSize, float worldSpan, int atlasSize, String atlasFile,
                          PatternLayerInfo[] layers, PatternFlowInfo[] flowFields,
                          int version, int flowSize,
                          PatternFlowAtlas flowAtlas, PatternFlowAtlas flowCoordAtlas,
                          WatercolorInfo watercolor) {
        this(maskSize, worldSpan, atlasSize, atlasFile, layers, flowFields, version, flowSize,
            flowAtlas, flowCoordAtlas, watercolor, null);
    }

    /**
     * Full form including the optional watercolor wash and its independent drying-rim edge set
     * ({@code pattern.rim}, same release as the wash).
     *
     * @param watercolor the wash of the same document, or {@code null}
     * @param rim        the rim edge set of the wash, or {@code null}
     */
    public PatternSetInfo(int maskSize, float worldSpan, int atlasSize, String atlasFile,
                          PatternLayerInfo[] layers, PatternFlowInfo[] flowFields,
                          int version, int flowSize,
                          PatternFlowAtlas flowAtlas, PatternFlowAtlas flowCoordAtlas,
                          WatercolorInfo watercolor, RimSetInfo rim) {
        this(maskSize, worldSpan, atlasSize, atlasFile, layers, flowFields, version, flowSize,
            flowAtlas, flowCoordAtlas, watercolor, rim, null);
    }

    /**
     * Canonical form: everything above plus the version-17 data blocks ({@link PatternData}).
     *
     * @param data the mask / motif / flow-direction data of a version-17 export, or {@code null}
     *             for a pre-17 export whose pattern images still live beside the JSON
     */
    private PatternSetInfo(int maskSize, float worldSpan, int atlasSize, String atlasFile,
                           PatternLayerInfo[] layers, PatternFlowInfo[] flowFields,
                           int version, int flowSize,
                           PatternFlowAtlas flowAtlas, PatternFlowAtlas flowCoordAtlas,
                           WatercolorInfo watercolor, RimSetInfo rim, PatternData data) {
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
        boolean[] usedFlows = new boolean[Math.max(1, PatternLayerInfo.MAX_FLOW_FIELDS)];
        for (PatternFlowInfo flow : flowCopy) {
            if (flow == null) throw new IllegalArgumentException("flow field must not be null");
            if (usedFlows[flow.index()]) {
                throw new IllegalArgumentException("duplicate flow field index " + flow.index());
            }
            usedFlows[flow.index()] = true;
        }
        this.flowFields = flowCopy;
        this.version = Math.max(0, version);
        this.flowSize = flowSize > 0 ? flowSize : 128;
        this.flowAtlas = flowAtlas;
        this.flowCoordAtlas = flowCoordAtlas;
        this.watercolor = watercolor;
        this.rim = rim;
        this.data = data;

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
     * Parses the JSON {@code pattern} object of a version-12 export, including the optional
     * version-19 watercolor wash ({@link #watercolor()}). A document that has only the wash and
     * no layers returns {@code null} here — parse it with
     * {@link WatercolorInfo#fromExport(com.badlogic.gdx.utils.JsonValue)} instead.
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
            flows,
            node.getInt("version", 12),
            node.getInt("flowSize", 0),
            PatternFlowAtlas.fromJson(node.get("flowAtlas")),
            PatternFlowAtlas.fromJson(node.get("flowCoordAtlas")),
            WatercolorInfo.fromJson(node.get("watercolor")),
            RimSetInfo.fromJson(node.get("rim")),
            // Version 17: no pattern images, the block carries the masks, motif geometry and
            // flow directions itself. Older exports return null here and keep the file path.
            PatternData.fromJson(node));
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

    /** Export version that produced this block ({@code 12} when the field is absent). */
    public int version() {
        return version;
    }

    /**
     * True when the flow is selected per vertex ({@code a_patternFlow}, version 14+): one map per
     * connected object and one shared {@code coordRange}. Older exports select it per layer.
     */
    public boolean perObjectFlow() {
        // A pre-14 export addresses at most four shared fields; more than that can only be the
        // per-object list, even when a hand-written JSON omits "version".
        return version >= 14 || flowFields.length > 4;
    }

    /** Edge of the square flow-coordinate maps, or {@code 0} when the export does not say. */
    public int flowSize() {
        return flowSize > 0 ? flowSize : 128;
    }

    /**
     * Direction-map grid of a version-15 export ({@code pattern.flowAtlas}), or {@code null} when
     * every field carries its own {@code file}.
     */
    public PatternFlowAtlas flowAtlas() {
        return flowAtlas;
    }

    /**
     * Coordinate-map grid of a version-15 export ({@code pattern.flowCoordAtlas}), or {@code null}
     * when every field carries its own {@code coordFile}.
     */
    public PatternFlowAtlas flowCoordAtlas() {
        return flowCoordAtlas;
    }

    /** True when at least one flow map type is packed into a grid (version 15). */
    public boolean hasFlowAtlas() {
        return flowAtlas != null || flowCoordAtlas != null;
    }

    /**
     * Version-17 data blocks (masks, motif geometry, flow directions), or {@code null} when the
     * export predates version 17 and its pattern textures still come from image files. See
     * {@link PatternData}.
     */
    public PatternData data() {
        return data;
    }

    /**
     * True when the pattern textures must be baked from {@link #data()} instead of loaded from
     * image files beside the export.
     */
    public boolean hasData() {
        return data != null;
    }

    /**
     * Watercolor wash of this document ({@code pattern.watercolor}), or {@code null}. Hand it to
     * {@link com.jb.rts.mesh.vat.VatInstancedMesh#setWatercolor(WatercolorInfo)}.
     */
    public WatercolorInfo watercolor() {
        return watercolor;
    }

    /**
     * Independent drying-rim edge set of the wash ({@code pattern.rim}), or {@code null}. Hand it
     * to {@link com.jb.rts.mesh.vat.VatRimAssets} (the rim map is a separate texture, so the wash
     * does not need the ink outline to show a drying rim).
     */
    public RimSetInfo rim() {
        return rim;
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
