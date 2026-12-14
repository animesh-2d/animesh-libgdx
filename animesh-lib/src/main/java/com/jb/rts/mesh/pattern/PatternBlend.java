package com.jb.rts.mesh.pattern;

/**
 * Composite mode of one surface-pattern layer, matching the editor's
 * {@code PatternBlendMode} (exported as a lower-case string so no loader depends on an ordinal).
 *
 * <p>The numeric code is what {@code VatPatternAssets} uploads in the {@code u_patternBits}
 * uniform. The shader implements exactly these three operations:
 * <ul>
 *   <li>{@link #NORMAL} — {@code mix(surface, motif, coverage)}</li>
 *   <li>{@link #MULTIPLY} — {@code mix(surface, surface * motif, coverage)}</li>
 *   <li>{@link #ADD} — {@code surface + motif * coverage}</li>
 * </ul>
 */
public enum PatternBlend {

    /** Paint over the surface. */
    NORMAL(0),
    /** Multiply the surface by the motif (blood, dirt, shadows). */
    MULTIPLY(1),
    /** Add the motif (glow, energy, team emblems). */
    ADD(2);

    private final int code;

    PatternBlend(int code) {
        this.code = code;
    }

    /** Code uploaded to {@code u_patternBits.y}. */
    public int code() {
        return code;
    }

    /**
     * Parses the exporter's lower-case string. Unknown or blank values fall back to
     * {@link #NORMAL}, because an export from a newer editor must still render.
     */
    public static PatternBlend fromJson(String value) {
        if (value == null || value.isBlank()) return NORMAL;
        return switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "multiply" -> MULTIPLY;
            case "add" -> ADD;
            default -> NORMAL;
        };
    }
}
