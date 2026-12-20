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
import com.jb.rts.mesh.pattern.AtlasRect;
import com.jb.rts.mesh.pattern.InkSetInfo;
import com.jb.rts.mesh.pattern.WatercolorInfo;
import com.jb.rts.mesh.pattern.bake.InkMapBake;

/**
 * GPU resources of the <b>comic ink outline</b>: the baked distance/arc map and a 256-wide palette
 * texture with one row per palette variant.
 *
 * <p><b>Where the map comes from.</b> A version-17 export writes no image: {@code pattern.ink}
 * carries the authored edges, their bind-pose vertices and the island rectangles, and
 * {@link #load(FileHandle)} bakes the identical RGBA8 map with {@link InkMapBake} at load time
 * (25 ms for the 236-edge {@code plant_alpha} at 1024², once per loaded mesh). A version-16 (or
 * older) export still names a map image: the cell {@code mapFile} + {@code mapRect} declares —
 * the ink cell of the export's own {@code <name>.patterns/atlas.png}; a file holding the map
 * alone has no rect and loads whole.</p>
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
    /**
     * Mesh units encoded by the map's {@code R:G} / {@code B:A} channels. A version-16 export
     * declares them ({@link InkSetInfo#distanceRange()}); a version-17 export declares none and the
     * runtime bake produces them, so the uniforms read them from here.
     */
    private final float distanceRange;
    private final float arcRange;

    private boolean disposed;

    private VatInkAssets(InkSetInfo info, Texture map, Texture palette, Pixmap palettePixmap,
                         int paletteRows, ColorPalette sourcePalette,
                         float distanceRange, float arcRange) {
        this.info = info;
        this.map = map;
        this.palette = palette;
        this.palettePixmap = palettePixmap;
        this.paletteRows = paletteRows;
        this.sourcePalette = sourcePalette;
        this.distanceRange = distanceRange;
        this.arcRange = arcRange;
    }

    /** Outline description this asset set was built from. */
    public InkSetInfo info() {
        return info;
    }

    /** The baked distance/arc map (RGBA8, sampled in pattern UV space). */
    public Texture map() {
        return map;
    }

    /** Mesh units encoded by the map's {@code R:G} distance channel ({@code u_inkDistanceRange}). */
    public float distanceRange() {
        return distanceRange;
    }

    /** Mesh units encoded by the map's {@code B:A} arc channel ({@code u_inkArcRange}). */
    public float arcRange() {
        return arcRange;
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
        shader.setUniformf(VatShaders.UNIFORM_INK_DISTANCE_RANGE, distanceRange);
        shader.setUniformf(VatShaders.UNIFORM_INK_ARC_RANGE, arcRange);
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
        if (info.baked()) {
            // Version 17: no ink image at all. The block carries the edges, their bind-pose
            // vertices and the islands, so the map is baked here; the watercolor block of the
            // same JSON decides how far the map must encode for the drying rim.
            WatercolorInfo wash = WatercolorInfo.fromJson(pattern.get("watercolor"));
            return loadBaked(info, pattern.getFloat("worldSpan", 0f), wash, palette, paletteRows);
        }
        return load(info, exportJson.parent(), palette, paletteRows);
    }

    /**
     * Loads (and <b>bakes</b>) the map of a version-17 outline description. No directory and no
     * file are involved: {@link InkMapBake} rebuilds the RGBA8 distance/arc map from the authored
     * edges, so the result is byte-identical to the map a version-16 export used to ship.
     *
     * @param worldSpan   mesh units covered by the packed UV square (the pattern set's
     *                    {@code worldSpan}); the islands' {@code worldMin*} bounds map into it
     * @param info        parsed ink block (must be {@link InkSetInfo#active()}), carrying
     *                    {@link InkSetInfo#objects()}, {@link InkSetInfo#vertices()} and
     *                    {@link InkSetInfo#islands()}
     * @param watercolor  the wash of the same document, or {@code null}: while it is
     *                    {@link WatercolorInfo#active()} the map reserves range for the drying rim
     *                    (it is drawn outside the stroke)
     * @param palette     palette used for every row initially (may be {@code null} = white)
     * @param paletteRows number of 256-wide palette rows
     */
    public static VatInkAssets loadBaked(InkSetInfo info, float worldSpan, WatercolorInfo watercolor,
                                         ColorPalette palette, int paletteRows) {
        if (info == null || !info.baked()) return null;
        if (paletteRows <= 0) {
            throw new IllegalArgumentException("paletteRows must be > 0, was " + paletteRows);
        }
        if (!(worldSpan > 0f)) {
            throw new IllegalStateException("Ink block of bit " + info.bit() + " has no pattern "
                + "worldSpan, so the edges cannot be placed in pattern-UV space.");
        }
        // The bake pairs the edges with their islands, applies the drying-rim allowance of an
        // active wash and uses every island of the document as a blocker (see InkMapBake).
        InkMapBake.Result baked = InkMapBake.bake(info, worldSpan, watercolor);
        if (baked == null) return null;

        Texture map = null;
        try {
            map = mapTexture(baked.rgba(), baked.size());
            return build(info, map, palette, paletteRows, baked.distanceRange(), baked.arcRange());
        } catch (RuntimeException e) {
            disposeQuietly(map);
            throw e;
        }
    }

    /** Builds the RGBA8 map texture from baked bytes (one texel per pixel, no resampling). */
    private static Texture mapTexture(byte[] rgba, int size) {
        Pixmap pixmap = new Pixmap(size, size, Pixmap.Format.RGBA8888);
        try {
            pixmap.setBlending(Pixmap.Blending.None);
            java.nio.ByteBuffer bytes = pixmap.getPixels();
            bytes.clear();
            bytes.put(rgba, 0, Math.min(rgba.length, size * size * 4));
            bytes.flip();
            Texture texture = new Texture(pixmap);
            texture.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            texture.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);
            return texture;
        } finally {
            pixmap.dispose();
        }
    }

    /**
     * Loads the map of an already parsed outline description.
     *
     * <p>{@code exportDir} is the directory that holds the JSON; {@link InkSetInfo#mapFile()} is
     * resolved relative to it. A missing file fails loudly instead of drawing nothing, because that
     * would hide an incomplete export. A version-17 block has no map file: it is baked instead
     * ({@link #loadBaked(InkSetInfo, float, WatercolorInfo, ColorPalette, int)}), and without a
     * watercolor block there, so no drying-rim range is reserved; prefer
     * {@link #load(FileHandle)}, which reads both blocks of the document.</p>
     *
     * @param info      parsed ink block (must be {@link InkSetInfo#active()})
     * @param exportDir directory of the export JSON (unused by a baked block)
     * @param palette   palette used for every row initially (may be {@code null} = white)
     */
    public static VatInkAssets load(InkSetInfo info, FileHandle exportDir, ColorPalette palette) {
        return load(info, exportDir, palette, DEFAULT_PALETTE_ROWS);
    }

    /** Loads the map with an explicit number of 256-wide palette rows. */
    public static VatInkAssets load(InkSetInfo info, FileHandle exportDir, ColorPalette palette,
                                    int paletteRows) {
        if (info == null || !info.active()) return null;
        if (paletteRows <= 0) {
            throw new IllegalArgumentException("paletteRows must be > 0, was " + paletteRows);
        }
        if (info.baked()) {
            // A version-17 block has no map file and no worldSpan of its own: both live in the
            // surrounding document, which this overload does not see.
            throw new IllegalArgumentException("Ink block of bit " + info.bit() + " carries the "
                + "authored edges (version 17) instead of a map file: load it from the document "
                + "with VatInkAssets.load(FileHandle), or bake it with "
                + "loadBaked(info, worldSpan, watercolor, palette, paletteRows).");
        }
        if (exportDir == null) {
            throw new IllegalArgumentException("exportDir must not be null");
        }
        FileHandle file = exportDir.child(info.mapFile());
        if (!file.exists()) {
            throw new IllegalStateException("Ink map '" + info.mapFile() + "' is missing: "
                + file.path());
        }

        Texture map = null;
        try {
            map = loadMap(file, info);
            map.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            map.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);
            return build(info, map, palette, paletteRows, info.distanceRange(), info.arcRange());
        } catch (RuntimeException e) {
            disposeQuietly(map);
            throw e;
        }
    }

    /**
     * Uploads the palette texture next to an already created map texture and initialises every
     * palette row. Consumes nothing: on failure the caller disposes {@code map}.
     */
    private static VatInkAssets build(InkSetInfo info, Texture map, ColorPalette palette,
                                      int paletteRows, float distanceRange, float arcRange) {
        Pixmap palettePixmap = null;
        Texture paletteTexture = null;
        try {
            palettePixmap = new Pixmap(256, paletteRows, Pixmap.Format.RGBA8888);
            palettePixmap.setBlending(Pixmap.Blending.None);
            paletteTexture = new Texture(palettePixmap);
            paletteTexture.setFilter(TextureFilter.Nearest, TextureFilter.Nearest);
            paletteTexture.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);

            VatInkAssets assets = new VatInkAssets(info, map, paletteTexture, palettePixmap,
                paletteRows, palette, distanceRange, arcRange);
            // Every row starts as the authored palette; a caller can replace rows 1..N with
            // faction variants without ever exposing an uninitialised (transparent) row.
            for (int row = 0; row < paletteRows; row++) {
                assets.updatePalette(row, palette);
            }
            return assets;
        } catch (RuntimeException e) {
            disposeQuietly(paletteTexture);
            disposeQuietly(palettePixmap);
            throw e;
        }
    }

    /**
     * Uploads the distance/arc map: the whole file when it holds the map alone (pre-atlas exports,
     * no {@code mapRect}), or the cell the export's own atlas declares.
     *
     * <p>The cell is cut out on the <b>CPU</b> into a plain {@code mapSize}² texture, so the shader
     * keeps sampling {@code u_inkMap} with {@code v_patternUv} and knows nothing about the atlas:
     * neighbouring cells of the atlas can never bleed into the outline, and the decode ranges of
     * {@link InkSetInfo} stay the only thing the shader needs. The crop copies pixels 1:1 from the
     * atlas PNG ({@code Pixmap.drawPixmap} with the same source rectangle), so the RGBA bytes the
     * bake wrote arrive unchanged.</p>
     *
     * @throws IllegalStateException when the declared cell does not fit the atlas image
     */
    private static Texture loadMap(FileHandle file, InkSetInfo info) {
        AtlasRect rect = info.mapRect();
        if (rect == null) return new Texture(file);
        Pixmap atlas = new Pixmap(file);
        Pixmap cell = null;
        try {
            if (rect.maxX() > atlas.getWidth() || rect.maxY() > atlas.getHeight()) {
                throw new IllegalStateException("Ink map cell " + rect.width() + "x"
                    + rect.height() + " at (" + rect.x() + "," + rect.y() + ") does not fit the "
                    + "atlas '" + info.mapFile() + "' (" + atlas.getWidth() + "x"
                    + atlas.getHeight() + ")");
            }
            cell = new Pixmap(rect.width(), rect.height(), Pixmap.Format.RGBA8888);
            cell.setBlending(Pixmap.Blending.None);
            cell.drawPixmap(atlas, 0, 0, rect.x(), rect.y(), rect.width(), rect.height());
            return new Texture(cell);
        } finally {
            if (cell != null) cell.dispose();
            atlas.dispose();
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
