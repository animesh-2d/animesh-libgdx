package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

/**
 * One baked flow/coordinate field of a version-12 pattern export.
 *
 * <p>{@link #file()} is the direction image (angle R, confidence G) the runtime rotates every
 * skeleton stamp with - the same bytes the editor preview uses, so base rotation {@code 0°}
 * follows the flow arrows. The runtime samples {@link #coordFile()} and decodes its
 * 16-bit-per-axis coordinates through
 * {@link #minU()}/{@link #maxU()}/{@link #minV()}/{@link #maxV()}. The field is identified by
 * {@link #index()} and referenced from a {@link PatternLayerInfo#flowIndex()} (a pre-14 leftover;
 * version-14 exports select the field per vertex with {@code a_patternFlow}).
 *
 * @param index      field index, {@code 0..}
 * @param width      coordinate-map width in texels
 * @param height     coordinate-map height in texels
 * @param file       direction PNG beside the export
 * @param coordFile  baked coordinate PNG beside the export
 * @param minU       lower end of the decoded U range
 * @param maxU       upper end of the decoded U range
 * @param minV       lower end of the decoded V range
 * @param maxV       upper end of the decoded V range
 */
public record PatternFlowInfo(
    int index,
    int width,
    int height,
    String file,
    String coordFile,
    float minU,
    float maxU,
    float minV,
    float maxV) {

    public PatternFlowInfo {
        if (index < 0 || index >= PatternLayerInfo.MAX_FLOW_FIELDS) {
            throw new IllegalArgumentException("flow field index must be 0.."
                + (PatternLayerInfo.MAX_FLOW_FIELDS - 1) + ", was " + index);
        }
        width = Math.max(1, width);
        height = Math.max(1, height);
        file = file != null ? file : "";
        coordFile = coordFile != null ? coordFile : "";
        minU = finite(minU);
        maxU = finite(maxU);
        minV = finite(minV);
        maxV = finite(maxV);
        if (minU > maxU) {
            float swap = minU;
            minU = maxU;
            maxU = swap;
        }
        if (minV > maxV) {
            float swap = minV;
            minV = maxV;
            maxV = swap;
        }
    }

    /** Parses one entry of the JSON {@code pattern.flowFields} array. */
    public static PatternFlowInfo fromJson(JsonValue node) {
        if (node == null) throw new IllegalArgumentException("flow field node is null");
        JsonValue range = node.get("coordRange");
        float minU = range != null && range.size > 0 ? range.get(0).asFloat() : 0f;
        float maxU = range != null && range.size > 1 ? range.get(1).asFloat() : 1f;
        float minV = range != null && range.size > 2 ? range.get(2).asFloat() : 0f;
        float maxV = range != null && range.size > 3 ? range.get(3).asFloat() : 1f;
        return new PatternFlowInfo(
            node.getInt("index", 0),
            Math.max(1, node.getInt("width", 128)),
            Math.max(1, node.getInt("height", 128)),
            node.getString("file", ""),
            node.getString("coordFile", ""),
            minU, maxU, minV, maxV);
    }

    /** Decodes one normalised 16-bit per-axis coordinate pair, matching the shader helper. */
    public static float decode16(float r, float g) {
        return (r * 255f * 256f + g * 255f) / 65535f;
    }

    private static float finite(float value) {
        return Float.isFinite(value) ? value : 0f;
    }
}
