package com.jb.rts.mesh.vat;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.Texture.TextureFilter;
import com.badlogic.gdx.graphics.Texture.TextureWrap;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.JsonValue;
import com.jb.rts.mesh.blend.ColorPalette;
import com.jb.rts.mesh.pattern.RimSetInfo;

/**
 * GPU resources of the watercolor wash's <b>drying-rim edge set</b>: the baked distance map
 * ({@code pattern_rim.png}), a 256-wide palette (the colour-edge bleed looks the neighbouring
 * region's colour up there) and their uniforms.
 *
 * <p>Load once per export and hand the object to every {@link VatInstancedMesh} that draws that
 * mesh — exactly like {@link VatInkAssets}. The rim is <b>independent of the comic ink outline</b>:
 * its edge set can be the colour-region boundaries, the object outlines or a copy of the ink lines
 * (whatever the artist authored), so a document with no {@code pattern.ink} still shows a drying
 * rim. While no rim assets are bound the shader keeps using the ink map for the rim
 * ({@link VatInkAssets}), which is what pre-rim exports relied on.</p>
 *
 * <pre>{@code
 * // JSON export or the "<mesh>.pattern.json" sidecar of a baked .vat
 * VatRimAssets rim = VatRimAssets.load(Gdx.files.internal("meshes/unit.pattern.json"));
 * batch.setRimAssets(rim);          // null switches the rim back to the ink map
 * rim.updatePalette(teamPalette);   // recolours the bleed, no re-bake
 * // ...
 * rim.dispose();
 * }</pre>
 *
 * <p><b>Map channels.</b> {@code R:G} is the 16-bit rim distance; {@code B} holds the palette index
 * of the region across the nearest rim edge and {@code A} the bleed band strength (255 at the edge,
 * 0 outside the band). Filtering is linear, like the ink map: the distance is a continuous field,
 * so interpolation keeps a thin rim smooth when the unit is only a few pixels wide. The palette
 * uses nearest so rows never blend.</p>
 */
public final class VatRimAssets implements Disposable {

    /** Texture unit of the rim distance map (12 — the next free unit after the pattern/ink set). */
    public static final int MAP_UNIT = 12;

    /** Texture unit of the rim palette (256 x rows, RGBA8), used by the colour-edge bleed. */
    public static final int PALETTE_UNIT = 13;

    /** Default number of 256-wide palette rows (0 = authored palette, 1..3 = variants). */
    public static final int DEFAULT_PALETTE_ROWS = 4;

    private final RimSetInfo info;
    private final Texture map;
    private final Texture palette;
    private final Pixmap palettePixmap;
    private final int paletteRows;
    /** Palette the rows were initialised from, or {@code null} when the export has none. */
    private final ColorPalette sourcePalette;

    private boolean disposed;

    private VatRimAssets(RimSetInfo info, Texture map, Texture palette, Pixmap palettePixmap,
                         int paletteRows, ColorPalette sourcePalette) {
        this.info = info;
        this.map = map;
        this.palette = palette;
        this.palettePixmap = palettePixmap;
        this.paletteRows = paletteRows;
        this.sourcePalette = sourcePalette;
    }

    /** Rim description this asset set was built from. */
    public RimSetInfo info() {
        return info;
    }

    /** The baked rim distance map (RGBA8, sampled in pattern UV space). */
    public Texture map() {
        return map;
    }

    /** 256-wide x {@link #paletteRows()} palette texture of the colour-edge bleed. */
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
     * Rebuilds palette row 0 from {@code palette}. The map stores palette indices, so a colour edit
     * never has to re-bake or re-upload the rim map.
     */
    public void updatePalette(ColorPalette palette) {
        updatePalette(0, palette);
    }

    /**
     * Rebuilds one 256-wide palette row. Rows 1..N are runtime variants (team colour, …); switching
     * a row recolours every instance's bleed without touching the map.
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
     * Uploads the immutable rim uniforms and sampler-unit assignments. Call whenever this asset set
     * is handed to a batch (not every frame); nothing here allocates.
     */
    public void applyUniforms(ShaderProgram shader) {
        if (shader == null) return;
        shader.bind();
        shader.setUniformi(VatShaders.UNIFORM_RIM_MAP, MAP_UNIT);
        shader.setUniformi(VatShaders.UNIFORM_RIM_PALETTE, PALETTE_UNIT);
        shader.setUniformi(VatShaders.UNIFORM_RIM_PALETTE_ROWS, paletteRows);
        shader.setUniformf(VatShaders.UNIFORM_HAS_RIM, 1f);
        shader.setUniformf(VatShaders.UNIFORM_RIM_DISTANCE_RANGE, info.distanceRange());
        shader.setUniformf(VatShaders.UNIFORM_RIM_HALF_WIDTH, info.halfWidth());
        shader.setUniformf(VatShaders.UNIFORM_RIM_FEATHER, info.feather());
    }

    /**
     * Binds the map and the palette to their fixed units. Called by
     * {@link VatInstancedMesh#render(com.badlogic.gdx.math.Matrix4)} after the batch's own textures
     * and the pattern/ink assets. The caller restores texture unit 0.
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
     * Loads the {@code pattern.rim} block, the map it names and the palette of the bleed lookup
     * from a JSON export or a {@code <mesh>.pattern.json} sidecar.
     *
     * @param exportJson the export JSON (its directory holds {@code pattern_rim.png})
     * @return the assets, or {@code null} when the document has no (active) rim edge set
     * @throws IllegalStateException when the declared map is missing or GL is unavailable
     */
    public static VatRimAssets load(FileHandle exportJson) {
        return load(exportJson, DEFAULT_PALETTE_ROWS);
    }

    /** Loads an export with an explicit number of 256-wide palette rows. */
    public static VatRimAssets load(FileHandle exportJson, int paletteRows) {
        if (exportJson == null) return null;
        JsonValue root = new com.badlogic.gdx.utils.JsonReader().parse(exportJson);
        RimSetInfo info = RimSetInfo.fromExport(root);
        if (info == null || !info.active()) return null;
        ColorPalette palette = ColorPalette.fromJson(root.get("colors"));
        return load(info, exportJson.parent(), palette, paletteRows);
    }

    /**
     * Loads the map of an already parsed rim description.
     *
     * <p>{@code exportDir} is the directory that holds the JSON; {@link RimSetInfo#mapFile()} is
     * resolved relative to it. A missing file fails loudly instead of drawing nothing, because that
     * would hide an incomplete export.</p>
     *
     * @param info      parsed rim block (must be {@link RimSetInfo#active()})
     * @param exportDir directory of the export JSON
     * @param palette   palette used for every row initially (may be {@code null} = white)
     */
    public static VatRimAssets load(RimSetInfo info, FileHandle exportDir, ColorPalette palette) {
        return load(info, exportDir, palette, DEFAULT_PALETTE_ROWS);
    }

    /** Loads the map with an explicit number of 256-wide palette rows. */
    public static VatRimAssets load(RimSetInfo info, FileHandle exportDir, ColorPalette palette,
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
            throw new IllegalStateException("Rim map '" + info.mapFile() + "' is missing: "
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

            VatRimAssets assets = new VatRimAssets(info, map, paletteTexture, palettePixmap,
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
