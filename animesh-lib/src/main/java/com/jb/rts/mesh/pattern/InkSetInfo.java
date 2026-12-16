package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

import java.util.Locale;

/**
 * Immutable runtime description of the version-16 <b>comic ink outline</b>.
 *
 * <p>The mesheditor bakes the authored edge set of every connected object into one RGBA8
 * <b>distance/arc map</b> in pattern UV space ({@code pattern_ink.png}) and writes this block as
 * {@code pattern.ink} next to it. The map has two 16-bit logical channels:</p>
 * <ul>
 *   <li>{@code R:G} — distance to the <b>tapered ribbon outline</b> in mesh units, normalised by
 *       {@link #distanceRange()}. The editor subtracts the local (tapered) half width and adds the
 *       authored half width, so the shader compares the decoded value against
 *       {@link #halfWidth()} and a stroke tapers to zero at open chain ends.</li>
 *   <li>{@code B:A} — along-stroke arc length in mesh units, normalised by {@link #arcRange()}.
 *       The dash/stitch motifs are pure functions of {@code fract(along / motifRepeatLength)}, so
 *       changing the repeat never rebakes the map.</li>
 * </ul>
 *
 * <p>The line is drawn where {@code distance <= width / 2}; {@link #feather()} is the
 * anti-aliased band around that edge. {@link #bit()} is a stable bit of the same 32-bit
 * per-instance mask the pattern layers use ({@link PatternLayerInfo#bit()}), so a game can switch
 * the outline per instance with {@link #maskBit()} — independent of any layer's draw order.</p>
 *
 * <p>This class is deliberately free of GL types so a loader can parse it without a window.
 * {@code com.jb.rts.mesh.vat.VatInkAssets} turns it into a texture, uniforms and a disposable
 * runtime object. Values are clamped exactly like the editor's {@code InkSet#effectiveWidth()}
 * family, so a hand-written or older document can never produce an undefined shader input.</p>
 */
public record InkSetInfo(
    int bit,
    boolean enabled,
    String preset,
    float width,
    float feather,
    boolean taperEnds,
    float taperLength,
    float opacity,
    float colorR,
    float colorG,
    float colorB,
    float colorA,
    int paletteIndex,
    String motif,
    float motifRepeatLength,
    String mapFile,
    int mapSize,
    float distanceRange,
    float arcRange) {

    /** Bits the per-instance pattern mask can address (the ink pass uses one of them). */
    public static final int MAX_MASK_BITS = 32;

    /** Authored stroke width in mesh units (the editor's {@code InkSet} limits). */
    public static final float MIN_WIDTH = 0.25f;
    public static final float MAX_WIDTH = 100f;
    public static final float DEFAULT_WIDTH = 3f;
    public static final float DEFAULT_FEATHER = 0.75f;
    public static final float DEFAULT_TAPER_LENGTH = 12f;

    /** One motif repeat per this many mesh units along the stroke. */
    public static final float MIN_REPEAT = 0.5f;
    public static final float MAX_REPEAT = 10000f;
    public static final float DEFAULT_REPEAT = 24f;

    /** Baked map edge (the editor bakes 1024² unless the document says otherwise). */
    public static final int MIN_MAP_SIZE = 32;
    public static final int DEFAULT_MAP_SIZE = 1024;
    public static final int MAX_MAP_SIZE = 2048;

    /** Sidecar written next to a JSON / {@code .vat} export. */
    public static final String DEFAULT_MAP_FILE = "pattern_ink.png";

    /** {@link #motif()} ids of the editor; the shader receives {@link #motifCode()}. */
    public static final String MOTIF_SOLID = "solid";
    public static final String MOTIF_DASH = "dash";
    public static final String MOTIF_STITCH = "stitch";

    /** Shader motif codes: solid, dash (50 % duty) and stitch (sine thread). */
    public static final int MOTIF_CODE_SOLID = 0;
    public static final int MOTIF_CODE_DASH = 1;
    public static final int MOTIF_CODE_STITCH = 2;

    /**
     * Validates and clamps the authored values.
     *
     * @throws IllegalArgumentException when {@code bit} is neither {@code -1} (unassigned) nor a
     *                                  valid instance-mask bit
     */
    public InkSetInfo {
        if (bit < -1 || bit >= MAX_MASK_BITS) {
            throw new IllegalArgumentException("ink instance bit must be -1 or 0.."
                + (MAX_MASK_BITS - 1) + ", was " + bit);
        }
        preset = preset != null && !preset.isBlank()
            ? preset.trim().toLowerCase(Locale.ROOT) : "none";
        width = clamp(finite(width, DEFAULT_WIDTH), MIN_WIDTH, MAX_WIDTH);
        feather = clamp(finite(feather, DEFAULT_FEATHER), 0f, width * 2f + 1f);
        taperLength = Math.max(0f, finite(taperLength, DEFAULT_TAPER_LENGTH));
        opacity = clamp01(finite(opacity, 1f));
        colorR = clamp01(finite(colorR, 0f));
        colorG = clamp01(finite(colorG, 0f));
        colorB = clamp01(finite(colorB, 0f));
        colorA = clamp01(finite(colorA, 1f));
        paletteIndex = paletteIndex < -1 ? -1 : Math.min(255, paletteIndex);
        motif = motif != null && !motif.isBlank()
            ? motif.trim().toLowerCase(Locale.ROOT) : MOTIF_SOLID;
        motifRepeatLength = clamp(finite(motifRepeatLength, DEFAULT_REPEAT),
            MIN_REPEAT, MAX_REPEAT);
        mapFile = mapFile != null ? mapFile.trim() : "";
        mapSize = mapSize <= 0 ? DEFAULT_MAP_SIZE
            : Math.max(MIN_MAP_SIZE, Math.min(MAX_MAP_SIZE, mapSize));
        distanceRange = Math.max(0f, finite(distanceRange, 0f));
        arcRange = Math.max(0f, finite(arcRange, 0f));
    }

    /**
     * Parses the {@code pattern.ink} block of a version-16 export (or the {@code ink} object of a
     * {@code <mesh>.pattern.json} sidecar).
     *
     * @return the outline description, or {@code null} when the document has no ink block
     */
    public static InkSetInfo fromJson(JsonValue node) {
        if (node == null) return null;
        JsonValue color = node.get("color");
        float r = color != null && color.size > 0 ? color.get(0).asFloat() : 0f;
        float g = color != null && color.size > 1 ? color.get(1).asFloat() : 0f;
        float b = color != null && color.size > 2 ? color.get(2).asFloat() : 0f;
        float a = color != null && color.size > 3 ? color.get(3).asFloat() : 1f;
        return new InkSetInfo(
            node.getInt("bit", -1),
            node.getBoolean("enabled", true),
            node.getString("preset", "none"),
            node.getFloat("width", DEFAULT_WIDTH),
            node.getFloat("feather", DEFAULT_FEATHER),
            node.getBoolean("taperEnds", true),
            node.getFloat("taperLength", DEFAULT_TAPER_LENGTH),
            node.getFloat("opacity", 1f),
            r, g, b, a,
            node.getInt("paletteIndex", -1),
            node.getString("motif", MOTIF_SOLID),
            node.getFloat("motifRepeatLength", DEFAULT_REPEAT),
            node.getString("mapFile", DEFAULT_MAP_FILE),
            node.getInt("mapSize", DEFAULT_MAP_SIZE),
            node.getFloat("distanceRange", 0f),
            node.getFloat("arcRange", 0f));
    }

    /**
     * True when the pass can actually draw something: the master switch is on, the bit is a valid
     * instance-mask bit, the map file is named and both decode ranges are usable. A document whose
     * ink was disabled (or whose map was never baked) loads with {@code active() == false}, and the
     * runtime then needs neither a texture nor a uniform upload.
     */
    public boolean active() {
        return enabled && bit >= 0 && !mapFile.isBlank()
            && distanceRange > 0f && arcRange > 0f;
    }

    /** Authored stroke width / 2 in mesh units — the value the shader compares the distance to. */
    public float halfWidth() {
        return width * 0.5f;
    }

    /**
     * Mask with this outline's stable bit set, or {@code 0} when it is not {@link #active()}.
     * OR it into the per-instance mask the same way a pattern layer bit is set.
     */
    public int maskBit() {
        return active() && bit >= 0 ? (1 << bit) : 0;
    }

    /** Shader motif code ({@code 0} solid, {@code 1} dash, {@code 2} stitch). */
    public int motifCode() {
        if (MOTIF_DASH.equals(motif)) return MOTIF_CODE_DASH;
        if (MOTIF_STITCH.equals(motif)) return MOTIF_CODE_STITCH;
        return MOTIF_CODE_SOLID;
    }

    /** True when {@link #paletteIndex()} selects a palette colour instead of {@link #colorR()}. */
    public boolean hasPaletteColor() {
        return paletteIndex >= 0;
    }

    private static float finite(float value, float fallback) {
        return Float.isFinite(value) ? value : fallback;
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }

    private static float clamp01(float value) {
        return clamp(value, 0f, 1f);
    }

    @Override
    public String toString() {
        return "InkSetInfo{bit=" + bit + ", active=" + active() + ", " + motif + ", width "
            + width + ", map " + mapSize + ", range " + distanceRange + "/" + arcRange + '}';
    }
}
