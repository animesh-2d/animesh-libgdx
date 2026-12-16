package com.jb.rts.mesh.vat;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.Texture.TextureFilter;
import com.badlogic.gdx.graphics.Texture.TextureWrap;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import com.jb.rts.mesh.blend.ColorPalette;
import com.jb.rts.mesh.pattern.InkSetInfo;

/**
 * GPU resources of the version-16 <b>comic ink outline</b>: the baked distance/arc map
 * ({@code pattern_ink.png}) and a 256-wide palette texture with one row per palette variant.
 *
 * <p>Load once per export (or per faction, when the palette differs) and hand the object to every
 * {@link VatInstancedMesh} that draws that mesh — exactly like {@link VatPatternAssets}. The batch
 * binds both textures and uploads the ink uniforms; the per-instance 32-bit mask (the outline's
 * stable bit, {@link InkSetInfo#maskBit()}) and the palette row still select it per instance. This
 * class owns every texture it creates and must be disposed by the caller:</p>
 *
 * <pre>{@code
 * // JSON export or the "<mesh>.pattern.json" sidecar of a baked .vat
 * VatInkAssets ink = VatInkAssets.load(Gdx.files.internal("meshes/unit.pattern.json"));
 * batch.setInkAssets(ink);   // null (or a disabled document) switches the outline off
 * // ...
 * ink.dispose();
 * }</pre>
 *
 * <p><b>Why a separate asset set.</b> The map is sampled in the same {@code a_patternUv} space as
 * the surface patterns, but it is an independent pass with its own uniform block, its own palette
 * (a palette-indexed ink colour keeps working on a mesh without pattern layers) and its own
 * texture units (9 and 10, matching the editor's preview). An ink-only document therefore needs no
 * pattern atlas, mask array or flow maps.</p>
 *
 * <p><b>Filtering.</b> The map uses <b>linear</b> filtering: its channels are two continuous
 * 16-bit fields (distance and arc length), not indices, so interpolation is what makes a thin
 * outline smooth when the unit is only a few pixels wide. The palette uses nearest so rows never
 * blend.</p>
 */
public final class VatInkAssets implements Disposable {

    /** Texture unit of the distance/arc map (the editor's preview uses the same slot). */
    public static final int MAP_UNIT = 9;

    /** Texture unit of the ink palette (256 x rows, RGBA8). */
    public static final int PALETTE_UNIT = 10;

    /** Default number of 256-wide palette rows (0 = authored palette, 1..3 = variants). */
    public static final int DEFAULT_PALETTE_ROWS = 4;

    private final InkSetInfo info;
    private final Texture map;
    private final Texture palette;
    private final Pixmap palettePixmap;
    private final int paletteRows;
    /** Palette the rows were initialised from, or {@code null} when the export has none. */
    private final ColorPalette sourcePalette;

    private boolean disposed;

    private VatInkAssets(InkSetInfo info, Texture map, Texture palette, Pixmap palettePixmap,
                         int paletteRows, ColorPalette sourcePalette) {
        this.info = info;
        this.map = map;
        this.palette = palette;
        this.palettePixmap = palettePixmap;
        this.paletteRows = paletteRows;
        this.sourcePalette = sourcePalette;
    }

    /** Outline description this asset set was built from. */
    public InkSetInfo info() {
        return info;
    }

    /** The baked distance/arc map (RGBA8, sampled in pattern UV space). */
    public Texture map() {
        return map;
    }

    /** 256-wide x {@link #paletteRows()} palette texture of the ink colour. */
    public Texture palette() {
        return palette;
    }

    /** Number of 256-wide palette rows in {@link #palette()}. */
    public int paletteRows() {
        return paletteRows;
    }

    /** Palette the rows were built from, or {@code null} when the export has none. */
    public ColorPalette sourcePalette() {
        return sourcePalette;
    }

    /**
     * Rebuilds palette row 0 from {@code palette}. Call this after a live colour edit; the map
     * stores distances, so the outline never has to be re-baked or re-uploaded.
     */
    public void updatePalette(ColorPalette palette) {
        updatePalette(0, palette);
    }

    /**
     * Rebuilds one 256-wide palette row. Rows 1..N are runtime variants (team colour, …); they
     * share the same map, so switching a row recolours every instance without a re-bake.
     */
    public void updatePalette(int row, ColorPalette palette) {
        if (row < 0 || row >= paletteRows) {
            throw new IllegalArgumentException("Palette row " + row + " is outside 0.."
                + (paletteRows - 1) + ".");
        }
        palettePixmap.setBlending(Pixmap.Blending.None);
        for (int i = 0; i < 256; i++) {
            int r = 255;
            int g = 255;
            int b = 255;
            int a = 255;
            if (palette != null && i < palette.size()) {
                r = toByte(palette.red(i));
                g = toByte(palette.green(i));
                b = toByte(palette.blue(i));
                a = toByte(palette.alpha(i));
            }
            palettePixmap.drawPixel(i, row, (r << 24) | (g << 16) | (b << 8) | a);
        }
        this.palette.draw(palettePixmap, 0, 0);
        this.palette.setFilter(TextureFilter.Nearest, TextureFilter.Nearest);
    }

    private static int toByte(float value) {
        int i = Math.round(value * 255f);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    /**
     * Uploads the immutable ink uniforms and sampler-unit assignments. Call whenever this asset
     * set is handed to a batch (not every frame); nothing here allocates.
     */
    public void applyUniforms(ShaderProgram shader) {
        if (shader == null) return;
        shader.bind();
        shader.setUniformi(VatShaders.UNIFORM_INK_MAP, MAP_UNIT);
        shader.setUniformi(VatShaders.UNIFORM_INK_PALETTE, PALETTE_UNIT);
        shader.setUniformf(VatShaders.UNIFORM_HAS_INK, 1f);
        shader.setUniformi(VatShaders.UNIFORM_INK_BIT, info.bit());
        shader.setUniformf(VatShaders.UNIFORM_INK_DISTANCE_RANGE, info.distanceRange());
        shader.setUniformf(VatShaders.UNIFORM_INK_ARC_RANGE, info.arcRange());
        shader.setUniformf(VatShaders.UNIFORM_INK_HALF_WIDTH, info.halfWidth());
        shader.setUniformf(VatShaders.UNIFORM_INK_FEATHER, info.feather());
        shader.setUniformf(VatShaders.UNIFORM_INK_OPACITY, info.opacity());
        shader.setUniformf(VatShaders.UNIFORM_INK_COLOR,
            info.colorR(), info.colorG(), info.colorB(), info.colorA());
        shader.setUniformi(VatShaders.UNIFORM_INK_PALETTE_INDEX, info.paletteIndex());
        shader.setUniformi(VatShaders.UNIFORM_INK_PALETTE_ROWS, paletteRows);
        shader.setUniformi(VatShaders.UNIFORM_INK_MOTIF, info.motifCode());
        shader.setUniformf(VatShaders.UNIFORM_INK_REPEAT, info.motifRepeatLength());
    }

    /**
     * Binds the map and the palette to their fixed units. Called by
     * {@link VatInstancedMesh#render(com.badlogic.gdx.math.Matrix4)} after the batch's own
     * textures and the pattern assets. The caller restores texture unit 0.
     */
    public void bindTextures() {
        map.bind(MAP_UNIT);
        palette.bind(PALETTE_UNIT);
    }

    @Override
    public void dispose() {
        if (disposed) return;
        disposed = true;
        if (map != null) map.dispose();
        if (palette != null) palette.dispose();
        if (palettePixmap != null) palettePixmap.dispose();
    }

    /**
     * Loads the {@code pattern.ink} block and the map it names from a JSON export or a
     * {@code <mesh>.pattern.json} sidecar.
     *
     * @param exportJson the export JSON (its directory holds {@code pattern_ink.png})
     * @return the assets, or {@code null} when the document has no (active) ink outline
     * @throws IllegalStateException when the declared map is missing or GL is unavailable
     */
    public static VatInkAssets load(FileHandle exportJson) {
        return load(exportJson, DEFAULT_PALETTE_ROWS);
    }

    /** Loads an export with an explicit number of 256-wide palette rows. */
    public static VatInkAssets load(FileHandle exportJson, int paletteRows) {
        if (exportJson == null) return null;
        JsonValue root = new JsonReader().parse(exportJson);
        JsonValue pattern = root.get("pattern");
        InkSetInfo info = InkSetInfo.fromJson(pattern != null ? pattern.get("ink") : null);
        if (info == null || !info.active()) return null;
        ColorPalette palette = ColorPalette.fromJson(root.get("colors"));
        return load(info, exportJson.parent(), palette, paletteRows);
    }

    /**
     * Loads the map of an already parsed outline description.
     *
     * <p>{@code exportDir} is the directory that holds the JSON; {@link InkSetInfo#mapFile()} is
     * resolved relative to it. A missing file fails loudly instead of drawing nothing, because that
     * would hide an incomplete export.</p>
     *
     * @param info      parsed ink block (must be {@link InkSetInfo#active()})
     * @param exportDir directory of the export JSON
     * @param palette   palette used for every row initially (may be {@code null} = white)
     */
    public static VatInkAssets load(InkSetInfo info, FileHandle exportDir, ColorPalette palette) {
        return load(info, exportDir, palette, DEFAULT_PALETTE_ROWS);
    }

    /** Loads the map with an explicit number of 256-wide palette rows. */
    public static VatInkAssets load(InkSetInfo info, FileHandle exportDir, ColorPalette palette,
                                    int paletteRows) {
        if (info == null || !info.active()) return null;
        if (exportDir == null) {
            throw new IllegalArgumentException("exportDir must not be null");
        }
        if (paletteRows <= 0) {
            throw new IllegalArgumentException("paletteRows must be > 0, was " + paletteRows);
        }
        FileHandle file = exportDir.child(info.mapFile());
        if (!file.exists()) {
            throw new IllegalStateException("Ink map '" + info.mapFile() + "' is missing: "
                + file.path());
        }

        Texture map = null;
        Pixmap palettePixmap = null;
        Texture paletteTexture = null;
        try {
            map = new Texture(file);
            map.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            map.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);

            palettePixmap = new Pixmap(256, paletteRows, Pixmap.Format.RGBA8888);
            palettePixmap.setBlending(Pixmap.Blending.None);
            paletteTexture = new Texture(palettePixmap);
            paletteTexture.setFilter(TextureFilter.Nearest, TextureFilter.Nearest);
            paletteTexture.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);

            VatInkAssets assets = new VatInkAssets(info, map, paletteTexture, palettePixmap,
                paletteRows, palette);
            // Every row starts as the authored palette; a caller can replace rows 1..N with
            // faction variants without ever exposing an uninitialised (transparent) row.
            for (int row = 0; row < paletteRows; row++) {
                assets.updatePalette(row, palette);
            }
            return assets;
        } catch (RuntimeException e) {
            disposeQuietly(map);
            disposeQuietly(paletteTexture);
            disposeQuietly(palettePixmap);
            throw e;
        }
    }

    private static void disposeQuietly(Disposable resource) {
        if (resource == null) return;
        try {
            resource.dispose();
        } catch (RuntimeException ignored) {
            // A half-initialised GL resource must not mask the original load failure.
        }
    }
}
