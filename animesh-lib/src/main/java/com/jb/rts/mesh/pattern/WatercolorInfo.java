package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

/**
 * Immutable runtime description of the <b>watercolor / aquarelle wash</b> of the VAT fragment
 * shader (animesh-libgdx v0.19, {@code vat.frag} {@code applyWatercolor}).
 *
 * <p>The mesheditor writes the optional {@code pattern.watercolor} object of a JSON export (and of
 * the {@code <mesh>.pattern.json} sidecar of a baked {@code .vat}):</p>
 *
 * <pre>
 * "watercolor": { "enabled": true, "strength": 0.55, "scale": 0.75,
 *                 "bleed": 0.4, "edgeDarken": 0.5, "edgeWidth": 0.1 }
 * </pre>
 *
 * <p>Hand the parsed value to
 * {@link com.jb.rts.mesh.vat.VatInstancedMesh#setWatercolor(WatercolorInfo)}, which uploads the
 * five {@code u_wc*} uniforms. Values are clamped exactly like the editor's {@code WatercolorSet},
 * so a hand-written or older document can never produce an undefined shader input. The pass
 * samples the bind-pose position, so it works on every mesh — pattern layers and a comic ink map
 * are <b>not</b> required (only the optional drying rim needs the ink map).</p>
 *
 * @param enabled    master switch; {@code false} leaves the wash off even with a strength set
 * @param strength   {@code u_wcStrength}: master blend, {@code 0} = off, {@code 0.45..0.65} a
 *                   natural wash, {@code 0.85+} heavy
 * @param scale      {@code u_wcScale}: cloud frequency in mesh units (lower = larger pools)
 * @param bleed      {@code u_wcBleed}: domain-warp strength of the wet-on-wet pigment bleeding
 * @param edgeDarken {@code u_wcEdgeDarken}: coffee-stain drying rim intensity ({@code 0} = off)
 * @param edgeWidth  {@code u_wcEdgeWidth}: width of that rim in mesh units, measured <b>outward
 *                   from the ink stroke edge</b> ({@code u_inkHalfWidth}) — it is drawn next to the
 *                   ink line, so it needs a distance map whose {@code distanceRange} covers
 *                   {@code halfWidth + edgeWidth} (the mesheditor bakes that range while the wash
 *                   is active). A rim is a visible band on screen only when it is a share of the
 *                   mesh: roughly 0.5–2 % of the model's size
 */
public record WatercolorInfo(boolean enabled, float strength, float scale, float bleed,
                             float edgeDarken, float edgeWidth) {

    /** Recommended master blend of a natural wash (the editor's default). */
    public static final float DEFAULT_STRENGTH = 0.55f;
    public static final float DEFAULT_SCALE = 0.75f;
    public static final float DEFAULT_BLEED = 0.40f;
    public static final float DEFAULT_EDGE_DARKEN = 0.50f;
    public static final float DEFAULT_EDGE_WIDTH = 0.10f;

    /** Same limits the editor's {@code WatercolorSet} clamps to. */
    public static final float MIN_STRENGTH = 0f;
    public static final float MAX_STRENGTH = 1f;
    public static final float MIN_SCALE = 0.05f;
    public static final float MAX_SCALE = 8f;
    public static final float MIN_BLEED = 0f;
    public static final float MAX_BLEED = 1f;
    public static final float MIN_EDGE_DARKEN = 0f;
    public static final float MAX_EDGE_DARKEN = 1f;
    public static final float MIN_EDGE_WIDTH = 0.01f;
    /** Mesh units: a 1500-unit model needs a rim of tens of units (same limit as the editor). */
    public static final float MAX_EDGE_WIDTH = 64f;

    /** Validates and clamps the authored values (NaN/infinite input falls back to the default). */
    public WatercolorInfo {
        strength = clamp(strength, MIN_STRENGTH, MAX_STRENGTH, DEFAULT_STRENGTH);
        scale = clamp(scale, MIN_SCALE, MAX_SCALE, DEFAULT_SCALE);
        bleed = clamp(bleed, MIN_BLEED, MAX_BLEED, DEFAULT_BLEED);
        edgeDarken = clamp(edgeDarken, MIN_EDGE_DARKEN, MAX_EDGE_DARKEN, DEFAULT_EDGE_DARKEN);
        edgeWidth = clamp(edgeWidth, MIN_EDGE_WIDTH, MAX_EDGE_WIDTH, DEFAULT_EDGE_WIDTH);
    }

    /** The recommended values, switched on. */
    public static WatercolorInfo recommended() {
        return new WatercolorInfo(true, DEFAULT_STRENGTH, DEFAULT_SCALE, DEFAULT_BLEED,
            DEFAULT_EDGE_DARKEN, DEFAULT_EDGE_WIDTH);
    }

    /**
     * Parses a {@code watercolor} object ({@code pattern.watercolor} of an export).
     *
     * @return the wash, or {@code null} when the block is absent (a document without watercolor)
     */
    public static WatercolorInfo fromJson(JsonValue node) {
        // An omitted block and an explicit "watercolor": null both mean "no wash" (JsonValue
        // wraps a JSON null in a value of type nullValue instead of returning Java null).
        if (node == null || node.isNull() || !node.isObject()) return null;
        return new WatercolorInfo(
            node.getBoolean("enabled", true),
            node.getFloat("strength", DEFAULT_STRENGTH),
            node.getFloat("scale", DEFAULT_SCALE),
            node.getFloat("bleed", DEFAULT_BLEED),
            node.getFloat("edgeDarken", DEFAULT_EDGE_DARKEN),
            node.getFloat("edgeWidth", DEFAULT_EDGE_WIDTH));
    }

    /**
     * Parses the {@code pattern.watercolor} block of a whole export document — the
     * {@code *.animesh.export.json} or the {@code <mesh>.pattern.json} sidecar of a baked
     * {@code .vat}. Both carry the same {@code pattern} object.
     *
     * @return the wash, or {@code null} when the document has no watercolor block
     */
    public static WatercolorInfo fromExport(JsonValue root) {
        if (root == null) return null;
        JsonValue pattern = root.get("pattern");
        if (pattern == null) return null;
        return fromJson(pattern.get("watercolor"));
    }

    /**
     * True when the pass must draw: switched on and a visible strength. A document whose block is
     * missing or disabled loads with {@code active() == false}, and the batch then needs no uniform
     * upload at all.
     */
    public boolean active() {
        return enabled && strength > 0f;
    }

    private static float clamp(float value, float min, float max, float fallback) {
        if (!Float.isFinite(value)) return fallback;
        return value < min ? min : (value > max ? max : value);
    }

    @Override
    public String toString() {
        return "WatercolorInfo{active=" + active() + ", strength " + strength + ", scale " + scale
            + ", bleed " + bleed + ", edge " + edgeDarken + "/" + edgeWidth + '}';
    }
}
