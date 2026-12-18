package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

import java.util.Locale;

/**
 * Immutable runtime description of the watercolor wash's <b>drying-rim edge set</b>
 * ({@code pattern.rim} of a JSON export or of the {@code <mesh>.pattern.json} sidecar).
 *
 * <p>The rim is <b>independent of the comic ink outline</b>: the mesheditor bakes the authored rim
 * edges (colour-region boundaries, object outlines, a copy of the ink lines — whatever the artist
 * chose) into one RGBA8 map ({@code pattern_rim.png}) in pattern UV space and writes this block
 * next to it.</p>
 *
 * <pre>
 * "rim": { "enabled": true, "preset": "color_regions", "width": 3.0, "feather": 0.75,
 *          "mapFile": "pattern_rim.png", "mapSize": 1024, "distanceRange": 5.8 }
 * </pre>
 *
 * <p>The map has the layout of {@link InkSetInfo}'s ink map for its distance channel:
 * {@code R:G} is a 16-bit distance in mesh units, normalised by {@link #distanceRange()}, measured
 * to the (optionally tapered) rim edge set. The rim is drawn <b>outward from {@link #halfWidth()}</b>
 * — that is where the bake puts the edge of an offset stroke — and {@link #feather()} softens that
 * inner boundary. {@code B:A} is not a motif arc; the rim map has no motif and those channels carry
 * the wet-bleed fields.</p>
 *
 * <p>Hand it to {@link com.jb.rts.mesh.vat.VatRimAssets}, which turns it into a texture and the
 * {@code u_rim*} uniforms. While a document has no {@code pattern.rim} block the shader keeps using
 * the ink map for the rim (see {@link InkSetInfo}), so pre-rim exports render unchanged. This class
 * is free of GL types so a loader can parse it without a window; values are clamped exactly like
 * the editor's {@code InkSet#effectiveWidth()} family.</p>
 */
public record RimSetInfo(
    boolean enabled,
    String preset,
    float width,
    float feather,
    String mapFile,
    int mapSize,
    float distanceRange) {

    /** Rim offset from its edges in mesh units (same limits the editor's {@code InkSet} clamps to). */
    public static final float MIN_WIDTH = 0.25f;
    public static final float MAX_WIDTH = 100f;
    public static final float DEFAULT_WIDTH = 3f;
    public static final float DEFAULT_FEATHER = 0.75f;

    /** Baked map edge (the editor bakes 1024² unless the document says otherwise). */
    public static final int MIN_MAP_SIZE = 32;
    public static final int DEFAULT_MAP_SIZE = 1024;
    public static final int MAX_MAP_SIZE = 2048;

    /** Sidecar written next to a JSON / {@code .vat} export. */
    public static final String DEFAULT_MAP_FILE = "pattern_rim.png";

    /** Validates and clamps the authored values (NaN/infinite input falls back to the default). */
    public RimSetInfo {
        preset = preset != null && !preset.isBlank()
            ? preset.trim().toLowerCase(Locale.ROOT) : "none";
        width = clamp(finite(width, DEFAULT_WIDTH), MIN_WIDTH, MAX_WIDTH);
        feather = clamp(finite(feather, DEFAULT_FEATHER), 0f, width * 2f + 1f);
        mapFile = mapFile != null ? mapFile.trim() : "";
        mapSize = mapSize <= 0 ? DEFAULT_MAP_SIZE
            : Math.max(MIN_MAP_SIZE, Math.min(MAX_MAP_SIZE, mapSize));
        distanceRange = Math.max(0f, finite(distanceRange, 0f));
    }

    /**
     * Parses a {@code rim} object ({@code pattern.rim} of an export).
     *
     * @return the rim description, or {@code null} when the block is absent or JSON null
     */
    public static RimSetInfo fromJson(JsonValue node) {
        if (node == null || node.isNull() || !node.isObject()) return null;
        return new RimSetInfo(
            node.getBoolean("enabled", true),
            node.getString("preset", "none"),
            node.getFloat("width", DEFAULT_WIDTH),
            node.getFloat("feather", DEFAULT_FEATHER),
            node.getString("mapFile", DEFAULT_MAP_FILE),
            node.getInt("mapSize", DEFAULT_MAP_SIZE),
            node.getFloat("distanceRange", 0f));
    }

    /**
     * Parses the {@code pattern.rim} block of a whole export document.
     *
     * @return the rim description, or {@code null} when the document has no rim block
     */
    public static RimSetInfo fromExport(JsonValue root) {
        if (root == null) return null;
        JsonValue pattern = root.get("pattern");
        return pattern != null ? fromJson(pattern.get("rim")) : null;
    }

    /**
     * True when the pass can draw a rim from this block: switched on, a map file named and a usable
     * decode range. A disabled (or never baked) rim loads with {@code active() == false} and the
     * runtime then needs neither a texture nor a uniform upload.
     */
    public boolean active() {
        return enabled && !mapFile.isBlank() && distanceRange > 0f;
    }

    /** Rim offset / 2 in mesh units — where the rim starts, measured from the edge set. */
    public float halfWidth() {
        return width * 0.5f;
    }

    private static float finite(float value, float fallback) {
        return Float.isFinite(value) ? value : fallback;
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }

    @Override
    public String toString() {
        return "RimSetInfo{enabled=" + enabled + ", " + preset + ", width " + width
            + ", feather " + feather + ", map " + mapSize + ", range " + distanceRange + '}';
    }
}
