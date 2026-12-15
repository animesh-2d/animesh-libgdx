package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

/**
 * Immutable runtime description of one surface-pattern layer.
 *
 * <p>The fields are exactly the per-layer values a renderer uploads as uniforms; the mask and flow
 * images are referenced by {@link #maskFile()} / {@link #flowIndex()}. The {@link #bit()} is the
 * stable per-instance toggle bit — a game enables the layer with {@code mask |= 1 << bit},
 * independent of draw order.</p>
 *
 * <p>{@link #stepU()} and {@link #stepV()} are independent repeat distances in mesh units
 * (across and along the flow); {@link #scale()} is the motif stamp size in cells, where values
 * above {@code 1} enlarge the stamp beyond its cell so neighbouring stamps overlap. Exports
 * before version 13 only carry the legacy single {@code step}, which fills both axes.</p>
 *
 * <p>{@link #flowStretch()} ({@code 0..1}, default {@code 0}) blends the lattice between the
 * rigid island-local world UV and the solved flow coordinates, so {@code 0} keeps every motif the
 * same size in mesh units; {@link #chevronAngle()} ({@code 0..45°}, default {@code 0}) tilts even
 * columns by {@code -angle} and odd columns by {@code +angle}. Both are additive version-14
 * fields, and both are rendered by exactly the same GLSL as the editor preview
 * ({@code vat.frag} / {@code GLPatternRenderer}).</p>
 */
public record PatternLayerInfo(
    int bit,
    String name,
    String maskFile,
    int flowIndex,
    float stepU,
    float stepV,
    float scale,
    boolean planar,
    float offsetU,
    float offsetV,
    float stagger,
    float baseAngle,
    float fanAngle,
    float jitterAngle,
    float flowStretch,
    float chevronAngle,
    float opacity,
    PatternBlend blend,
    float atlasU0,
    float atlasV0,
    float atlasU1,
    float atlasV1,
    int dominantIndex,
    float averageCoverage) {

    /** Maximum layers representable by one 32-bit instance mask. */
    public static final int MAX_LAYERS = 32;

    /**
     * Maximum flow fields an export may address. Version 14 owns one field per connected object,
     * so this matches {@code PatternSurfaceLayout.MAX_FLOW_FIELDS}; the layer's
     * {@link #flowIndex()} is a pre-14 leftover and stays within this range.
     */
    public static final int MAX_FLOW_FIELDS = 64;

    /**
     * Smallest/largest motif scale. {@link #MAX_SCALE} must stay in sync with the shader's
     * neighbour kernel (radius {@code ceil(scale/2 - 0.5)} rings) and
     * {@code PatternLayer.MAX_SCALE} in the editor: one ring is exact up to {@code 3}, five rings
     * reach the {@code 10} maximum.
     */
    public static final float MIN_SCALE = 0.10f;
    public static final float MAX_SCALE = 10.0f;
    public static final float DEFAULT_SCALE = 1.0f;

    /** {@code 0} = rigid island-local world lattice, {@code 1} = solved flow coordinates. */
    public static final float MIN_FLOW_STRETCH = 0f;
    public static final float MAX_FLOW_STRETCH = 1f;
    public static final float DEFAULT_FLOW_STRETCH = 0f;

    /** Alternating per-column stamp tilt in degrees; {@code 0} is strictly flow aligned. */
    public static final float MIN_CHEVRON_ANGLE = 0f;
    public static final float MAX_CHEVRON_ANGLE = 45f;
    public static final float DEFAULT_CHEVRON_ANGLE = 0f;

    public PatternLayerInfo {
        if (bit < 0 || bit >= MAX_LAYERS) {
            throw new IllegalArgumentException("pattern layer bit must be 0..31, was " + bit);
        }
        if (!(stepU > 0f) || !Float.isFinite(stepU)) {
            throw new IllegalArgumentException(
                "pattern layer stepU must be finite and > 0, was " + stepU);
        }
        if (!(stepV > 0f) || !Float.isFinite(stepV)) {
            throw new IllegalArgumentException(
                "pattern layer stepV must be finite and > 0, was " + stepV);
        }
        if (flowIndex < 0 || flowIndex >= MAX_FLOW_FIELDS) {
            throw new IllegalArgumentException(
                "pattern layer flow index must be 0.." + (MAX_FLOW_FIELDS - 1)
                    + ", was " + flowIndex);
        }
        name = name != null ? name : "";
        maskFile = maskFile != null ? maskFile : "";
        blend = blend != null ? blend : PatternBlend.NORMAL;
        scale = clampScale(scale);
        offsetU = finite(offsetU);
        offsetV = finite(offsetV);
        stagger = clamp01(finite(stagger));
        baseAngle = finite(baseAngle);
        fanAngle = finite(fanAngle);
        jitterAngle = finite(jitterAngle);
        flowStretch = clamp(finite(flowStretch), MIN_FLOW_STRETCH, MAX_FLOW_STRETCH);
        chevronAngle = clamp(finite(chevronAngle), MIN_CHEVRON_ANGLE, MAX_CHEVRON_ANGLE);
        opacity = clamp01(finite(opacity));
        atlasU0 = finite(atlasU0);
        atlasV0 = finite(atlasV0);
        atlasU1 = finite(atlasU1);
        atlasV1 = finite(atlasV1);
        dominantIndex = Math.max(0, Math.min(255, dominantIndex));
        averageCoverage = clamp01(finite(averageCoverage));
    }

    /**
     * Source-compatible constructor for a version-13 layer (no shape controls): both
     * {@code flowStretch} and {@code chevronAngle} default to {@code 0}, which keeps the historic
     * flow-aligned, uniform lattice.
     */
    public PatternLayerInfo(int bit, String name, String maskFile, int flowIndex,
                            float stepU, float stepV, float scale, boolean planar,
                            float offsetU, float offsetV, float stagger, float baseAngle,
                            float fanAngle, float jitterAngle, float opacity,
                            PatternBlend blend, float atlasU0, float atlasV0,
                            float atlasU1, float atlasV1, int dominantIndex,
                            float averageCoverage) {
        this(bit, name, maskFile, flowIndex, stepU, stepV, scale, planar, offsetU, offsetV,
            stagger, baseAngle, fanAngle, jitterAngle, DEFAULT_FLOW_STRETCH,
            DEFAULT_CHEVRON_ANGLE, opacity, blend, atlasU0, atlasV0, atlasU1, atlasV1,
            dominantIndex, averageCoverage);
    }

    /**
     * Source-compatible constructor for the pre-13 single-step layer: both axes receive
     * {@code step}, the motif scale stays {@code 1} and the shape controls stay {@code 0}.
     *
     * @deprecated use the canonical constructor with independent {@code stepU}/{@code stepV},
     *             {@code scale}, {@code flowStretch} and {@code chevronAngle}
     */
    @Deprecated
    public PatternLayerInfo(int bit, String name, String maskFile, int flowIndex, float step,
                            boolean planar, float offsetU, float offsetV, float stagger,
                            float baseAngle, float fanAngle, float jitterAngle, float opacity,
                            PatternBlend blend, float atlasU0, float atlasV0, float atlasU1,
                            float atlasV1, int dominantIndex, float averageCoverage) {
        this(bit, name, maskFile, flowIndex, step, step, DEFAULT_SCALE, planar, offsetU, offsetV,
            stagger, baseAngle, fanAngle, jitterAngle, opacity, blend, atlasU0, atlasV0,
            atlasU1, atlasV1, dominantIndex, averageCoverage);
    }

    /**
     * Legacy single repeat distance.
     *
     * @deprecated the along-flow repeat is {@link #stepV()} (the across-flow one is
     *             {@link #stepU()})
     */
    @Deprecated
    public float step() {
        return stepV;
    }

    /** Parses one entry of the JSON {@code pattern.layers} array. */
    public static PatternLayerInfo fromJson(JsonValue node) {
        if (node == null) throw new IllegalArgumentException("pattern layer node is null");
        JsonValue rect = node.get("atlasRect");
        float u0 = rect != null && rect.size > 0 ? rect.get(0).asFloat() : 0f;
        float v0 = rect != null && rect.size > 1 ? rect.get(1).asFloat() : 0f;
        float u1 = rect != null && rect.size > 2 ? rect.get(2).asFloat() : 0f;
        float v1 = rect != null && rect.size > 3 ? rect.get(3).asFloat() : 0f;
        // Exports before version 13 only carry `step`; it fills both axes so an old layer
        // keeps its original spacing instead of falling back to the default.
        float legacyStep = positive(node.getFloat("step", 50f), 50f);
        return new PatternLayerInfo(
            node.getInt("bit", 0),
            node.getString("name", ""),
            node.getString("maskFile", ""),
            node.getInt("flow", 0),
            positive(node.getFloat("stepU", legacyStep), legacyStep),
            positive(node.getFloat("stepV", legacyStep), legacyStep),
            node.getFloat("scale", DEFAULT_SCALE),
            node.getBoolean("planar", false),
            node.getFloat("offsetU", 0f),
            node.getFloat("offsetV", 0f),
            node.getFloat("stagger", 0f),
            node.getFloat("baseAngle", 0f),
            node.getFloat("fanAngle", 0f),
            node.getFloat("jitterAngle", 0f),
            // Version-14 shape controls; absent fields keep the historic flow-aligned look.
            node.getFloat("flowStretch", DEFAULT_FLOW_STRETCH),
            node.getFloat("chevronAngle", DEFAULT_CHEVRON_ANGLE),
            node.getFloat("opacity", 1f),
            PatternBlend.fromJson(node.getString("blend", "normal")),
            u0, v0, u1, v1,
            node.getInt("dominantIndex", 0),
            node.getFloat("averageCoverage", 1f));
    }

    /** True when this layer has a drawable atlas rectangle. */
    public boolean hasMotif() {
        return atlasU1 > atlasU0 && atlasV1 > atlasV0;
    }

    /**
     * Mask for the first {@code layerCount} stable bits. Handles the 32-bit edge case explicitly:
     * {@code 1 << 32} evaluates to {@code 1}, so the naive formula would return {@code 0}.
     */
    public static int allLayersMask(int layerCount) {
        if (layerCount <= 0) return 0;
        return layerCount >= MAX_LAYERS ? -1 : (1 << layerCount) - 1;
    }

    /** Wraps a phase offset into {@code 0..step}; negative and oversized values are legal. */
    public static float wrapOffset(float offset, float step) {
        if (!Float.isFinite(offset)) return 0f;
        float s = step > 0f && Float.isFinite(step) ? step : 1f;
        float wrapped = offset % s;
        if (wrapped < 0f) wrapped += s;
        return wrapped >= s ? 0f : wrapped;
    }

    private static float positive(float value, float fallback) {
        return Float.isFinite(value) && value > 0f ? value : fallback;
    }

    private static float clampScale(float value) {
        if (!Float.isFinite(value) || value <= 0f) return DEFAULT_SCALE;
        return Math.max(MIN_SCALE, Math.min(MAX_SCALE, value));
    }

    private static float finite(float value) {
        return Float.isFinite(value) ? value : 0f;
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }

    private static float clamp01(float value) {
        return clamp(value, 0f, 1f);
    }
}
