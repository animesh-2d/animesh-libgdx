package com.jb.rts.mesh.vat;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureArray;
import com.badlogic.gdx.graphics.TextureArrayData;
import com.badlogic.gdx.graphics.Texture.TextureFilter;
import com.badlogic.gdx.graphics.Texture.TextureWrap;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import com.jb.rts.mesh.blend.ColorPalette;
import com.jb.rts.mesh.pattern.MotifInfo;
import com.jb.rts.mesh.pattern.PatternData;
import com.jb.rts.mesh.pattern.PatternFlowAtlas;
import com.jb.rts.mesh.pattern.PatternFlowInfo;
import com.jb.rts.mesh.pattern.PatternLayerInfo;
import com.jb.rts.mesh.pattern.PatternSetInfo;
import com.jb.rts.mesh.pattern.bake.FlowSolve;
import com.jb.rts.mesh.pattern.bake.MotifAtlasPack;
import com.jb.rts.mesh.pattern.bake.MotifTileBake;

import java.nio.ByteBuffer;

/**
 * GPU resources of a surface pattern: the palette-index atlas, one coverage mask per layer, a flow
 * coordinate <b>texture array</b> and a flow <b>direction</b> texture array (both with one slice
 * per connected object, version 14) plus a 256-wide palette texture with one row per palette
 * variant (4 rows by default).
 *
 * <p><b>Version 17: no pattern images.</b> Up to version 16 the textures above were read from PNG
 * files beside the export ({@code patterns_atlas.png}, {@code pattern_mask_<bit>.png},
 * {@code pattern_flow.png}, {@code pattern_flow_coord.png}). Version 17 ships the <i>authored
 * data</i> in the JSON instead ({@link PatternData}, {@link PatternSetInfo#data()}) and this class
 * bakes the same textures from it at load time: the index atlas from each layer's motif geometry
 * ({@link MotifTileBake} + {@link MotifAtlasPack}), the masks from the authored coverage grids and
 * the flow pairs from the authored direction grids plus {@link FlowSolve}. Both generations load
 * through the same {@code load} entry points; {@code exportDir} is simply unused by version 17.
 *
 * <p>Load once per export (or per faction, when the palette differs) and hand the object to every
 * {@link VatInstancedMesh} that draws that mesh. The batch only binds the textures and uploads the
 * layer uniforms; the per-instance 32-bit mask selects which layers are visible and the per-vertex
 * {@code a_patternFlow} selects the object's flow slice. This class owns every texture it creates
 * and must be disposed by the caller:
 *
 * <pre>{@code
 * VatPatternAssets pattern = VatPatternAssets.load(exportFile); // reads "pattern" + sidecars
 * batch.setPatternAssets(pattern);
 * // ...
 * pattern.dispose();
 * }</pre>
 *
 * <p>The atlas is sampled at LOD 0 and uses nearest filtering: its RGB channels are palette
 * indices, so mip-mapping would average two unrelated colours. Coverage masks and flow-coordinate
 * maps use linear filtering (continuous fields); the flow <b>direction</b> map uses nearest
 * filtering because the angle wraps from 255 back to 0 (linear filtering would invent a 180° band
 * at that seam). The palette uses nearest so rows never blend.</p>
 *
 * <p>Coverage masks are normalised into the <b>red</b> channel on load: the mesheditor writes them
 * as 8-bit grayscale PNGs, which libGDX decodes as an alpha-only pixmap (RGB = 255). Sampling
 * {@code .r} therefore works for those and for RGBA masks alike - see
 * {@link #loadMasks(FileHandle[])}.</p>
 */
public final class VatPatternAssets implements Disposable {

    /** Maximum layers the fragment shader can draw; the instance mask still has 32 bits. */
    public static final int MAX_LAYERS = VatShaders.MAX_PATTERN_LAYERS;

    /** Default number of 256-wide palette rows (0 = default, 1..3 = runtime variants). */
    public static final int DEFAULT_PALETTE_ROWS = 4;

    private final PatternSetInfo info;
    private final Texture atlas;
    private final TextureArray masks;
    /** One coordinate-map slice per connected object (version 14), or {@code null} without fields. */
    private final TextureArray flows;
    /**
     * One direction-map slice per connected object (angle R, confidence G), or {@code null}
     * without fields. The shader rotates every skeleton stamp with it.
     */
    private final TextureArray flowDirections;
    private final Texture palette;
    private final Pixmap palettePixmap;
    private final int paletteRows;
    private final ColorPalette sourcePalette;
    /** Decode range shared by every per-object map, or {@code null} for a pre-14 export. */
    private final float[] sharedFlowRange;
    /** Atlas edge in texels, i.e. the size of the {@link #atlas} texture actually uploaded. */
    private final int atlasSize;
    /**
     * Where each layer's motif tile landed in the atlas ({@link MotifAtlasPack}, version 17), or
     * {@code null} when the rects are the ones the export JSON declares (version 16). The derived
     * rect replaces {@link PatternLayerInfo#atlasU0()}..{@link PatternLayerInfo#atlasV1()} and the
     * faded detail values replace its {@code dominantIndex}/{@code averageCoverage}.
     */
    private final MotifAtlasPack.LayerTile[] layerTiles;

    /**
     * Packed layer uniforms, uploaded once in {@link #applyUniforms(ShaderProgram)}.
     * {@code lattices} = {@code (stepU, stepV, stagger, scale)}, {@code offsets} =
     * {@code (offsetU, offsetV, baseAngle, fanAngle)}, {@code adapts} =
     * {@code (flowStretch 0..1, chevronAngle 0..45°, 0, 0)}.
     */
    private final float[] rects = new float[MAX_LAYERS * 4];
    private final float[] ranges = new float[MAX_LAYERS * 4];
    private final float[] lattices = new float[MAX_LAYERS * 4];
    private final float[] offsets = new float[MAX_LAYERS * 4];
    private final float[] details = new float[MAX_LAYERS * 4];
    private final float[] adapts = new float[MAX_LAYERS * 4];
    private final float[] bits = new float[MAX_LAYERS * 4];

    private boolean disposed;

    private VatPatternAssets(PatternSetInfo info, Texture atlas, TextureArray masks,
                             TextureArray flows, TextureArray flowDirections, Texture palette,
                             Pixmap palettePixmap, int paletteRows, ColorPalette sourcePalette,
                             float[] sharedFlowRange, MotifAtlasPack.LayerTile[] layerTiles) {
        this.info = info;
        this.atlas = atlas;
        this.masks = masks;
        this.flows = flows;
        this.flowDirections = flowDirections;
        this.palette = palette;
        this.palettePixmap = palettePixmap;
        this.paletteRows = paletteRows;
        this.sourcePalette = sourcePalette;
        this.sharedFlowRange = sharedFlowRange;
        this.layerTiles = layerTiles;
        this.atlasSize = atlas != null ? atlas.getWidth() : info.atlasSize();
        packLayers();
    }

    /** Pattern metadata this asset set was built from. */
    public PatternSetInfo info() {
        return info;
    }

    public int layerCount() {
        return info.layerCount();
    }

    /** Number of 256-wide palette rows in the pattern palette texture. */
    public int paletteRows() {
        return paletteRows;
    }

    /** Palette the palette rows were built from, or {@code null} when the export has none. */
    public ColorPalette sourcePalette() {
        return sourcePalette;
    }

    public Texture atlas() {
        return atlas;
    }

    public TextureArray masks() {
        return masks;
    }

    public Texture palette() {
        return palette;
    }

    /** Flow-coordinate texture array (one slice per object), or {@code null} without fields. */
    public TextureArray flows() {
        return flows;
    }

    /**
     * Flow-direction texture array (angle R, confidence G; one slice per object), or
     * {@code null} without fields. Sampled with a nearest filter so the 255→0 angle wrap cannot
     * produce a 180° band.
     */
    public TextureArray flowDirections() {
        return flowDirections;
    }

    @Override
    public void dispose() {
        if (disposed) return;
        disposed = true;
        if (atlas != null) atlas.dispose();
        if (masks != null) masks.dispose();
        if (flows != null) flows.dispose();
        if (flowDirections != null) flowDirections.dispose();
        if (palette != null) palette.dispose();
        if (palettePixmap != null) palettePixmap.dispose();
    }

    /**
     * Loads the pattern block and all sidecar images named by a version-12 export JSON.
     *
     * @param exportJson the {@code *.animesh.export.json} file
     * @return the assets, or {@code null} when the document has no pattern layers
     * @throws IllegalStateException when a declared image is missing or GL is unavailable
     */
    public static VatPatternAssets load(FileHandle exportJson) {
        return load(exportJson, DEFAULT_PALETTE_ROWS);
    }

    /** Loads an export with an explicit number of palette rows. */
    public static VatPatternAssets load(FileHandle exportJson, int paletteRows) {
        if (exportJson == null) return null;
        JsonValue root = new JsonReader().parse(exportJson);
        PatternSetInfo info = PatternSetInfo.fromJson(root.get("pattern"));
        if (info == null) return null;
        FileHandle dir = exportJson.parent();
        ColorPalette palette = ColorPalette.fromJson(root.get("colors"));
        return load(info, dir, palette, paletteRows);
    }

    /**
     * Loads the sidecar images of an already parsed pattern set.
     *
     * <p>{@code exportDir} is the directory that holds the JSON; every image name is resolved
     * relative to it. A missing file fails loudly instead of rendering an empty marking, because
     * that would hide an incomplete export.
     *
     * @param info      parsed layer/flow metadata (must have at least one layer)
     * @param exportDir directory of the export JSON
     * @param palette   palette used for palette row 0 (may be {@code null} = white)
     */
    public static VatPatternAssets load(PatternSetInfo info, FileHandle exportDir,
                                        ColorPalette palette) {
        return load(info, exportDir, palette, DEFAULT_PALETTE_ROWS);
    }

    /** Loads the sidecar images (or, from version 17 on, bakes the textures) with an explicit row count. */
    public static VatPatternAssets load(PatternSetInfo info, FileHandle exportDir,
                                        ColorPalette palette, int paletteRows) {
        if (info == null || !info.hasLayers()) return null;
        if (info.layerCount() > MAX_LAYERS) {
            throw new IllegalArgumentException("Pattern has " + info.layerCount()
                + " layers, but this renderer supports at most " + MAX_LAYERS
                + " drawn layers (the instance mask still has 32 bits).");
        }
        if (paletteRows <= 0) {
            throw new IllegalArgumentException("paletteRows must be > 0, was " + paletteRows);
        }
        if (info.hasData()) {
            // Version 17: nothing to read from disk. exportDir may be null (a .vat sidecar or a
            // parsed MeshExport carries the whole data block already).
            return loadBaked(info, palette, paletteRows);
        }
        if (exportDir == null) {
            throw new IllegalArgumentException("exportDir must not be null");
        }

        Texture atlas = null;
        TextureArray masks = null;
        TextureArray flows = null;
        TextureArray flowDirections = null;
        Pixmap palettePixmap = null;
        Texture paletteTexture = null;
        try {
            FileHandle atlasFile = exportDir.child(info.atlasFile());
            checkFile(atlasFile, "atlas");
            atlas = new Texture(atlasFile);
            configure(atlas, TextureFilter.Nearest);

            PatternLayerInfo[] layers = info.layers();
            FileHandle[] maskFiles = new FileHandle[layers.length];
            for (int i = 0; i < layers.length; i++) {
                maskFiles[i] = exportDir.child(layers[i].maskFile());
                checkFile(maskFiles[i], "mask for layer bit " + layers[i].bit());
            }
            masks = loadMasks(maskFiles);
            masks.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            masks.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);

            FlowArrays flowArrays = createFlowArrays(info, exportDir);
            flows = flowArrays.coordinates();
            flowDirections = flowArrays.directions();

            palettePixmap = new Pixmap(256, paletteRows, Pixmap.Format.RGBA8888);
            palettePixmap.setBlending(Pixmap.Blending.None);
            paletteTexture = new Texture(palettePixmap);
            configure(paletteTexture, TextureFilter.Nearest);

            float[] sharedRange = info.perObjectFlow() ? sharedRange(info) : null;
            VatPatternAssets assets = new VatPatternAssets(info, atlas, masks, flows,
                flowDirections, paletteTexture, palettePixmap, paletteRows, palette, sharedRange,
                null);
            // Every row starts as the authored palette; a caller can replace rows 1..N with
            // faction variants without ever exposing an uninitialised (transparent) row.
            for (int row = 0; row < paletteRows; row++) {
                assets.updatePalette(row, palette);
            }
            return assets;
        } catch (RuntimeException e) {
            disposeQuietly(atlas);
            disposeQuietly(masks);
            disposeQuietly(flows);
            disposeQuietly(flowDirections);
            disposeQuietly(paletteTexture);
            disposeQuietly(palettePixmap);
            throw e;
        }
    }

    /**
     * Bakes every pattern texture of a version-17 set from its data blocks
     * ({@link PatternSetInfo#data()}):
     * <ul>
     *   <li><b>atlas</b> — each layer's motif geometry is rasterised into a palette-index tile
     *       ({@link MotifTileBake}) and the tiles are packed with {@link MotifAtlasPack}, which
     *       also yields the per-layer {@code atlasRect} and the faded detail values;</li>
     *   <li><b>masks</b> — the authored coverage grids, normalised into the red channel exactly
     *       like the grayscale PNGs of older exports;</li>
     *   <li><b>flow</b> — the direction grids come straight from the JSON; the coordinates are
     *       solved here ({@link FlowSolve}) with the same units per texel the editor used, then
     *       encoded as 16-bit per axis against one shared range.</li>
     * </ul>
     */
    private static VatPatternAssets loadBaked(PatternSetInfo info, ColorPalette palette,
                                              int paletteRows) {
        PatternData data = info.data();
        PatternLayerInfo[] layers = info.layers();
        Texture atlas = null;
        TextureArray masks = null;
        TextureArray flows = null;
        TextureArray flowDirections = null;
        Pixmap palettePixmap = null;
        Texture paletteTexture = null;
        try {
            float[] paletteAlpha = paletteAlpha(palette);
            MotifTileBake.Tile[] tiles = new MotifTileBake.Tile[layers.length];
            for (int i = 0; i < layers.length; i++) {
                MotifInfo motif = data.motif(i);
                if (motif == null) continue;   // layer without motif: unbound, never drawn
                tiles[i] = MotifTileBake.bake(MotifAtlasPack.DEFAULT_TILE_SIZE, motif.xy(),
                    motif.triangles(), motif.colors(), paletteAlpha);
            }
            MotifAtlasPack.Atlas packed = MotifAtlasPack.pack(tiles, info.atlasSize());
            atlas = indexAtlasTexture(packed.pixels(), packed.size());
            configure(atlas, TextureFilter.Nearest);

            masks = maskArrayFromData(data, layers.length, info.maskSize());
            masks.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            masks.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);

            BakedFlow bakedFlow = createDataFlowArrays(info, data);
            flows = bakedFlow.coordinates();
            flowDirections = bakedFlow.directions();

            palettePixmap = new Pixmap(256, paletteRows, Pixmap.Format.RGBA8888);
            palettePixmap.setBlending(Pixmap.Blending.None);
            paletteTexture = new Texture(palettePixmap);
            configure(paletteTexture, TextureFilter.Nearest);

            VatPatternAssets assets = new VatPatternAssets(info, atlas, masks, flows,
                flowDirections, paletteTexture, palettePixmap, paletteRows, palette,
                bakedFlow.sharedRange(), packed.layers());
            for (int row = 0; row < paletteRows; row++) {
                assets.updatePalette(row, palette);
            }
            return assets;
        } catch (RuntimeException e) {
            disposeQuietly(atlas);
            disposeQuietly(masks);
            disposeQuietly(flows);
            disposeQuietly(flowDirections);
            disposeQuietly(paletteTexture);
            disposeQuietly(palettePixmap);
            throw e;
        }
    }

    /** Both per-object flow texture arrays a version-14 pattern needs. */
    private record FlowArrays(TextureArray coordinates, TextureArray directions) {}

    /** The flow arrays of a version-17 set plus the shared coordinate range they were encoded with. */
    private record BakedFlow(TextureArray coordinates, TextureArray directions,
                             float[] sharedRange) {
    }

    /** Palette alpha per index for the motif bake; an absent palette means "all opaque". */
    private static float[] paletteAlpha(ColorPalette palette) {
        if (palette == null || palette.size() <= 0) return new float[0];
        float[] alpha = new float[palette.size()];
        for (int i = 0; i < alpha.length; i++) alpha[i] = palette.alpha(i);
        return alpha;
    }

    /**
     * Uploads the packed index atlas. The pixels are packed {@code 0xAARRGGBB} with {@code A} =
     * coverage (the editor's layout, see {@link MotifTileBake}); a PNG of the atlas used to arrive
     * as the bytes {@code R, G, B, A}, which is exactly this conversion per texel.
     */
    private static Texture indexAtlasTexture(int[] pixels, int size) {
        Pixmap pixmap = new Pixmap(size, size, Pixmap.Format.RGBA8888);
        try {
            pixmap.setBlending(Pixmap.Blending.None);
            ByteBuffer bytes = pixmap.getPixels();
            int count = Math.min(pixels.length, size * size);
            for (int i = 0; i < count; i++) {
                int p = pixels[i];
                int o = i * 4;
                bytes.put(o, (byte) ((p >> 16) & 0xFF));       // R = palette index A
                bytes.put(o + 1, (byte) ((p >> 8) & 0xFF));    // G = palette index B
                bytes.put(o + 2, (byte) (p & 0xFF));           // B = blend A->B
                bytes.put(o + 3, (byte) ((p >>> 24) & 0xFF));  // A = coverage
            }
            return new Texture(pixmap);
        } finally {
            pixmap.dispose();
        }
    }

    /**
     * Builds the mask array from the authored coverage grids: one slice per layer, coverage in R
     * (G/B = 0, A = 255) — the same layout {@link #toCoveragePixmap(Pixmap)} produces for a
     * grayscale mask PNG, so the shader's {@code .r} sample reads the painted coverage either way.
     */
    private static TextureArray maskArrayFromData(PatternData data, int layerCount, int maskSize) {
        Pixmap[] coverage = new Pixmap[layerCount];
        try {
            for (int i = 0; i < layerCount; i++) {
                byte[] mask = data.mask(i);
                if (mask == null) {
                    throw new IllegalStateException("Pattern layer " + i + " has no coverage mask "
                        + "in the version-17 data block (pattern.layers[" + i + "].mask).");
                }
                Pixmap pixmap = new Pixmap(maskSize, maskSize, Pixmap.Format.RGBA8888);
                coverage[i] = pixmap;
                pixmap.setBlending(Pixmap.Blending.None);
                ByteBuffer bytes = pixmap.getPixels();
                int texels = Math.min(mask.length, maskSize * maskSize);
                for (int t = 0; t < texels; t++) {
                    int o = t * 4;
                    bytes.put(o, mask[t]);
                    bytes.put(o + 1, (byte) 0);
                    bytes.put(o + 2, (byte) 0);
                    bytes.put(o + 3, (byte) 0xFF);
                }
            }
            return new TextureArray(new PixmapArrayData(coverage));
        } finally {
            // The array constructor uploaded the bytes above; the pixmaps are dead afterwards.
            for (Pixmap pixmap : coverage) disposeQuietly(pixmap);
        }
    }

    /**
     * Loads the per-layer coverage masks into one texture array with the <b>coverage in the red
     * channel</b>.
     *
     * <p>The mesheditor writes masks as <b>8-bit grayscale</b> PNGs (color type 0). libGDX's PNG
     * reader decodes those into an alpha-only {@link Pixmap}: RGB reads 255 and the gray value
     * lands in A. Uploaded as-is, the shader's {@code .r} sample would be 1 for every texel and the
     * pattern would cover the whole mesh instead of the painted islands - which is exactly the bug
     * this normalisation fixes. Any other color model (RGBA masks written by hand, palette or
     * gray+alpha PNGs) keeps its coverage in R and is copied as-is.</p>
     *
     * @param maskFiles one PNG per drawn layer, in layer order (= array slice index)
     * @return the mask array; equal dimensions are required by OpenGL and checked here
     * @throws IllegalStateException when the masks differ in size
     */
    private static TextureArray loadMasks(FileHandle[] maskFiles) {
        Pixmap[] coverage = new Pixmap[maskFiles.length];
        int width = -1;
        int height = -1;
        try {
            for (int i = 0; i < maskFiles.length; i++) {
                Pixmap decoded = new Pixmap(maskFiles[i]);
                try {
                    if (width < 0) {
                        width = decoded.getWidth();
                        height = decoded.getHeight();
                    } else if (decoded.getWidth() != width || decoded.getHeight() != height) {
                        throw new IllegalStateException("mask '" + maskFiles[i].name() + "' is "
                            + decoded.getWidth() + "x" + decoded.getHeight()
                            + " but the first mask is " + width + "x" + height
                            + " (a texture array needs equal sizes)");
                    }
                    coverage[i] = toCoveragePixmap(decoded);
                } finally {
                    decoded.dispose();
                }
            }
            return new TextureArray(new PixmapArrayData(coverage));
        } finally {
            // The array consumed the bytes above; the pixmaps are no longer needed.
            for (Pixmap pixmap : coverage) disposeQuietly(pixmap);
        }
    }

    /**
     * Rewrites one decoded mask so the coverage sits in R (G/B = 0, A = 255). Alpha-only pixmaps -
     * what grayscale PNGs decode to - contribute their A channel, everything else its R channel.
     */
    private static Pixmap toCoveragePixmap(Pixmap source) {
        Pixmap converted = null;
        int stride = coverageStride(source.getFormat());
        if (stride == 0) {
            // Packed 16-bit formats are not a PNG color model; convert them instead of guessing.
            converted = new Pixmap(source.getWidth(), source.getHeight(), Pixmap.Format.RGBA8888);
            converted.setBlending(Pixmap.Blending.None);
            converted.drawPixmap(source, 0, 0);
            source = converted;
            stride = 4;
        }
        Pixmap rgba = null;
        try {
            boolean alphaOnly = source.getFormat() == Pixmap.Format.Alpha;
            ByteBuffer bytes = source.getPixels();
            rgba = new Pixmap(source.getWidth(), source.getHeight(), Pixmap.Format.RGBA8888);
            ByteBuffer target = rgba.getPixels();
            int texels = source.getWidth() * source.getHeight();
            for (int i = 0; i < texels; i++) {
                int coverage = alphaOnly ? bytes.get(i) & 0xFF : bytes.get(i * stride) & 0xFF;
                target.put(i * 4, (byte) coverage);
                target.put(i * 4 + 1, (byte) 0);
                target.put(i * 4 + 2, (byte) 0);
                target.put(i * 4 + 3, (byte) 0xFF);
            }
            return rgba;
        } catch (RuntimeException e) {
            if (rgba != null) rgba.dispose();
            throw e;
        } finally {
            if (converted != null) converted.dispose();
        }
    }

    /**
     * Bytes per texel of a decoded mask, used to walk {@link Pixmap#getPixels()}: the coverage of
     * every format PNG decoding can produce is byte 0. {@code 0} marks the packed 16-bit formats,
     * which {@link #toCoveragePixmap(Pixmap)} converts instead.
     */
    private static int coverageStride(Pixmap.Format format) {
        switch (format) {
            case Alpha:
            case Intensity:
                return 1;
            case LuminanceAlpha:
                return 2;
            case RGB888:
                return 3;
            case RGB565:
            case RGBA4444:
                return 0;
            case RGBA8888:
            default:
                return 4;
        }
    }

    /**
     * Loads the two per-object flow texture arrays: the baked <b>coordinates</b> the lattice
     * samples and the <b>directions</b> (angle R, confidence G) the stamps rotate with - the same
     * bytes the editor preview uses, so a skeleton layer with base rotation {@code 0°} follows the
     * flow arrows in game.
     *
     * <p>Version 15 packs every object's map of one type into a single grid PNG
     * ({@link PatternFlowAtlas}); version 14 and older keep one PNG per field. Both generations are
     * cut into one texture-array slice per object here, so the shader, the sampler units and the
     * per-type filters (nearest for directions, linear for coordinates) are identical either way.
     * A texture array needs equal dimensions, so a map whose size differs is resampled onto the
     * first coordinate grid (nearest, which keeps the 16-bit texel values and the direction bytes
     * exact).</p>
     */
    private static FlowArrays createFlowArrays(PatternSetInfo info, FileHandle dir) {
        PatternFlowInfo[] fields = info.flowFields();
        if (fields.length == 0) return new FlowArrays(null, null);
        int depth = 0;
        for (PatternFlowInfo field : fields) depth = Math.max(depth, field.index() + 1);

        Pixmap[] coordPixmaps = null;
        Pixmap[] dirPixmaps = null;
        TextureArray coordinates = null;
        TextureArray directions = null;
        int[] size = new int[2];
        try {
            PatternFlowAtlas coordAtlas = info.flowCoordAtlas();
            coordPixmaps = coordAtlas != null
                ? loadAtlasSlices(coordAtlas, dir, depth, -1, -1, size, false)
                : loadFileSlices(flowFileNames(fields, true, depth), dir, depth, -1, -1, size,
                    false);
            PatternFlowAtlas dirAtlas = info.flowAtlas();
            dirPixmaps = dirAtlas != null
                ? loadAtlasSlices(dirAtlas, dir, depth, size[0], size[1], size, true)
                : loadFileSlices(flowFileNames(fields, false, depth), dir, depth, size[0], size[1],
                    size, true);
            coordinates = new TextureArray(new PixmapArrayData(coordPixmaps));
            coordinates.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            coordinates.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);
            directions = new TextureArray(new PixmapArrayData(dirPixmaps));
            // A flow angle wraps from 255 back to 0. Linear filtering would blend the two texels
            // on either side of that seam into an invented 180° band across the object.
            directions.setFilter(TextureFilter.Nearest, TextureFilter.Nearest);
            directions.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);
            return new FlowArrays(coordinates, directions);
        } catch (RuntimeException e) {
            // Neither array is published to the caller on failure, so free the uploaded one.
            disposeQuietly(coordinates);
            disposeQuietly(directions);
            throw e;
        } finally {
            // Both array constructors upload synchronously; the native pixmaps are dead afterwards.
            disposePixmaps(coordPixmaps);
            disposePixmaps(dirPixmaps);
        }
    }

    /** File names per flow index; {@code ""} when the export does not declare one. */
    private static String[] flowFileNames(PatternFlowInfo[] fields, boolean coordinates, int depth) {
        String[] names = new String[depth];
        for (int i = 0; i < depth; i++) names[i] = "";
        for (PatternFlowInfo field : fields) {
            String name = coordinates ? field.coordFile() : field.file();
            names[field.index()] = name != null ? name : "";
        }
        return names;
    }

    /**
     * Loads one version-15 flow grid and cuts every cell into its own slice pixmap.
     *
     * <p>Cutting on the CPU is deliberate: a shader sampling the grid directly would need half-texel
     * insets per cell, and the two map types need different filters. Slicing here keeps the texture
     * array, the sampler units and the filters identical to a per-field export.</p>
     *
     * @param atlas           the declared grid (cell {@code i} = flow index {@code i})
     * @param depth           number of slices the mesh addresses
     * @param width           cell width to produce, {@code <= 0} = the declared cell size
     * @param height          cell height to produce, {@code <= 0} = the declared cell size
     * @param sizeOut         receives the produced {@code {width, height}}
     * @param zeroWhenMissing {@code true}: indices without a cell become zero slices (directions,
     *                        "no rotation"); {@code false}: they repeat the first cell
     *                        (coordinates, like the pre-14 single field)
     */
    private static Pixmap[] loadAtlasSlices(PatternFlowAtlas atlas, FileHandle dir, int depth,
                                            int width, int height, int[] sizeOut,
                                            boolean zeroWhenMissing) {
        FileHandle file = dir.child(atlas.file());
        checkFile(file, "flow atlas " + atlas.file());
        int cellWidth = width > 0 ? width : atlas.width();
        int cellHeight = height > 0 ? height : atlas.height();
        int expectedWidth = atlas.columns() * atlas.width();
        int expectedHeight = atlas.rows() * atlas.height();
        Pixmap grid = new Pixmap(file);
        Pixmap[] slices = new Pixmap[depth];
        try {
            if (grid.getWidth() < expectedWidth || grid.getHeight() < expectedHeight) {
                throw new IllegalStateException("Flow atlas '" + atlas.file() + "' is "
                    + grid.getWidth() + "x" + grid.getHeight() + " but declares "
                    + atlas.columns() + "x" + atlas.rows() + " cells of "
                    + atlas.width() + "x" + atlas.height() + " (needs at least "
                    + expectedWidth + "x" + expectedHeight + ")");
            }
            Pixmap reference = null;
            for (int i = 0; i < depth; i++) {
                if (!atlas.hasCell(i)) continue;
                slices[i] = cutCell(grid, atlas, i, cellWidth, cellHeight);
                if (reference == null) reference = slices[i];
            }
            if (reference == null) {
                throw new IllegalStateException("Flow atlas '" + atlas.file()
                    + "' declares no cell, so no object can sample a map");
            }
            for (int i = 0; i < depth; i++) {
                if (slices[i] != null) continue;
                slices[i] = zeroWhenMissing
                    ? zeroPixmap(cellWidth, cellHeight)
                    : copyPixmap(reference);
            }
            sizeOut[0] = cellWidth;
            sizeOut[1] = cellHeight;
            return slices;
        } catch (RuntimeException e) {
            disposePixmaps(slices);
            throw e;
        } finally {
            grid.dispose();
        }
    }

    /** Copies one grid cell, resampling nearest when the target cell size differs. */
    private static Pixmap cutCell(Pixmap grid, PatternFlowAtlas atlas, int index,
                                  int width, int height) {
        Pixmap cell = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        cell.setBlending(Pixmap.Blending.None);
        // Nearest: the texels hold packed 16-bit coordinates / angle bytes, not colours to blend.
        cell.setFilter(Pixmap.Filter.NearestNeighbour);
        cell.drawPixmap(grid,
            atlas.cellX(index) * atlas.width(), atlas.cellY(index) * atlas.height(),
            atlas.width(), atlas.height(), 0, 0, width, height);
        return cell;
    }

    /** Exact copy of one sliced map (same size, no filtering, so the texels stay identical). */
    private static Pixmap copyPixmap(Pixmap source) {
        Pixmap copy = new Pixmap(source.getWidth(), source.getHeight(), Pixmap.Format.RGBA8888);
        copy.setBlending(Pixmap.Blending.None);
        copy.drawPixmap(source, 0, 0);
        return copy;
    }

    /**
     * Loads one version-14 (or older) flow map type: one PNG per field. Missing indices follow the
     * same policy as {@link #loadAtlasSlices}.
     *
     * @param names           file name per flow index ({@code ""} = not declared)
     * @param width           slice width to produce, {@code <= 0} = the first file's width
     * @param height          slice height to produce, {@code <= 0} = the first file's height
     * @param sizeOut         receives the produced {@code {width, height}}
     * @param zeroWhenMissing {@code true} for directions, {@code false} for coordinates
     */
    private static Pixmap[] loadFileSlices(String[] names, FileHandle dir, int depth,
                                           int width, int height, int[] sizeOut,
                                           boolean zeroWhenMissing) {
        FileHandle[] files = new FileHandle[depth];
        FileHandle reference = null;
        for (int i = 0; i < depth; i++) {
            String name = names[i];
            if (name == null || name.isBlank()) continue;
            FileHandle file = dir.child(name);
            // A declared map must exist: silently dropping it would rotate no motif (or decode no
            // coordinates) and make the game look different from the editor without any error.
            checkFile(file, zeroWhenMissing ? "flow directions " + i : "flow coordinates " + i);
            files[i] = file;
            if (reference == null) reference = file;
        }
        int cellWidth = width;
        int cellHeight = height;
        if (reference != null && (cellWidth <= 0 || cellHeight <= 0)) {
            Pixmap probe = new Pixmap(reference);
            try {
                cellWidth = probe.getWidth();
                cellHeight = probe.getHeight();
            } finally {
                probe.dispose();
            }
        }
        if (cellWidth <= 0 || cellHeight <= 0) {
            throw new IllegalStateException("Pattern declares " + depth + " flow field(s) but no "
                + (zeroWhenMissing ? "direction" : "coordinate") + " map: version 15 exports write "
                + "pattern_flow.png/pattern_flow_coord.png, older ones one PNG per field.");
        }
        Pixmap[] slices = new Pixmap[depth];
        try {
            for (int i = 0; i < depth; i++) {
                if (files[i] != null) {
                    slices[i] = loadPixmap(files[i], cellWidth, cellHeight);
                } else if (!zeroWhenMissing && reference != null) {
                    slices[i] = loadPixmap(reference, cellWidth, cellHeight);
                } else if (zeroWhenMissing) {
                    slices[i] = zeroPixmap(cellWidth, cellHeight);
                }
            }
            if (!zeroWhenMissing && reference == null) {
                throw new IllegalStateException("Pattern declares no flow coordinate map, so no "
                    + "object can sample a map: version 15 exports write pattern_flow_coord.png.");
            }
            sizeOut[0] = cellWidth;
            sizeOut[1] = cellHeight;
            return slices;
        } catch (RuntimeException e) {
            disposePixmaps(slices);
            throw e;
        }
    }

    /** Disposes every non-null pixmap of a slice array. */
    private static void disposePixmaps(Pixmap[] pixmaps) {
        if (pixmaps == null) return;
        for (Pixmap pixmap : pixmaps) disposeQuietly(pixmap);
    }

    /** Loads a pixmap and resamples it onto the flow grid when its size differs. */
    private static Pixmap loadPixmap(FileHandle file, int width, int height) {
        Pixmap pixmap = new Pixmap(file);
        if (pixmap.getWidth() == width && pixmap.getHeight() == height) return pixmap;
        Pixmap scaled = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        scaled.setBlending(Pixmap.Blending.None);
        scaled.drawPixmap(pixmap, 0, 0, pixmap.getWidth(), pixmap.getHeight(),
            0, 0, width, height);
        pixmap.dispose();
        return scaled;
    }

    /** Transparent black slice: angle 0, confidence 0 = keep the stamp on the world lattice. */
    private static Pixmap zeroPixmap(int width, int height) {
        Pixmap pixmap = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        pixmap.setBlending(Pixmap.Blending.None);
        pixmap.setColor(0f, 0f, 0f, 0f);
        pixmap.fill();
        return pixmap;
    }

    /**
     * Builds the two flow texture arrays of a version-17 set: the authored direction grids (angle
     * R, confidence G) and the <b>coordinates solved here</b>.
     *
     * <p>The editor solved each object's field with {@code unitsPerTexel = worldSpan / max(w, h)}
     * and encoded the result as 16-bit per axis against the pattern-wide range; both are repeated
     * here, so the runtime samples the same coordinates with the same range uniform it uploads for
     * a version-14 export. Uncovered texels (confidence {@code 0}) stay transparent — the shader
     * falls back to the rigid world lattice there, exactly like the editor's coordinate grid.</p>
     *
     * @throws IllegalStateException when the fields differ in size, or no field carries directions
     */
    private static BakedFlow createDataFlowArrays(PatternSetInfo info, PatternData data) {
        PatternFlowInfo[] fields = info.flowFields();
        if (fields.length == 0) return new BakedFlow(null, null, null);
        int depth = 0;
        int size = 0;
        for (PatternFlowInfo field : fields) {
            depth = Math.max(depth, field.index() + 1);
            if (field.width() != field.height()) {
                throw new IllegalStateException("Flow field " + field.index() + " is "
                    + field.width() + "x" + field.height() + "; a flow texture array needs square"
                    + " slices.");
            }
            if (size == 0) {
                size = field.width();
            } else if (field.width() != size) {
                throw new IllegalStateException("Flow field " + field.index() + " is "
                    + field.width() + "x" + field.height() + " but the first field is " + size
                    + "x" + size + " (a texture array needs equal sizes).");
            }
        }

        FlowSolve.Result[] solved = new FlowSolve.Result[depth];
        byte[][] confidenceGrid = new byte[depth][];
        float minU = Float.MAX_VALUE, maxU = -Float.MAX_VALUE;
        float minV = Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
        boolean any = false;
        for (PatternFlowInfo field : fields) {
            byte[] dirs = data.flowDirections(field.index());
            if (dirs == null) continue;
            int n = field.width() * field.height();
            byte[] angles = new byte[n];
            byte[] confidence = new byte[n];
            boolean hasData = false;
            for (int i = 0; i < n; i++) {
                angles[i] = dirs[i * 2];
                confidence[i] = dirs[i * 2 + 1];
                if (confidence[i] != 0) hasData = true;
            }
            if (!hasData) continue;
            FlowSolve.Result result = FlowSolve.solve(field.width(), field.height(), angles,
                confidence, info.worldSpan() / (double) Math.max(field.width(), field.height()));
            solved[field.index()] = result;
            confidenceGrid[field.index()] = confidence;
            minU = Math.min(minU, result.minU());
            maxU = Math.max(maxU, result.maxU());
            minV = Math.min(minV, result.minV());
            maxV = Math.max(maxV, result.maxV());
            any = true;
        }
        if (!any) {
            throw new IllegalStateException("Pattern declares " + fields.length + " flow field(s) "
                + "but no flow direction grid (pattern.flowFields[].directions).");
        }
        float rangeU = maxU - minU;
        float rangeV = maxV - minV;
        if (rangeU <= 1e-9f) rangeU = 1f;
        if (rangeV <= 1e-9f) rangeV = 1f;
        float[] shared = new float[]{minU, maxU, minV, maxV};

        Pixmap[] coordPixmaps = new Pixmap[depth];
        Pixmap[] dirPixmaps = new Pixmap[depth];
        TextureArray coordinates = null;
        TextureArray directions = null;
        try {
            for (int i = 0; i < depth; i++) {
                dirPixmaps[i] = directionPixmap(data.flowDirections(i), size);
            }
            Pixmap reference = null;
            for (int i = 0; i < depth; i++) {
                if (solved[i] == null) continue;
                coordPixmaps[i] = coordinatePixmap(solved[i], confidenceGrid[i], minU, minV,
                    rangeU, rangeV, size);
                if (reference == null) reference = coordPixmaps[i];
            }
            // An index without a solved field repeats the first map (like the single field of a
            // pre-14 export), so no object ever samples an uninitialised slice.
            for (int i = 0; i < depth; i++) {
                if (coordPixmaps[i] == null) coordPixmaps[i] = copyPixmap(reference);
            }

            coordinates = new TextureArray(new PixmapArrayData(coordPixmaps));
            coordinates.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            coordinates.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);
            directions = new TextureArray(new PixmapArrayData(dirPixmaps));
            // Same reason as the file path: the angle wraps from 255 back to 0.
            directions.setFilter(TextureFilter.Nearest, TextureFilter.Nearest);
            directions.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);
            return new BakedFlow(coordinates, directions, shared);
        } catch (RuntimeException e) {
            disposeQuietly(coordinates);
            disposeQuietly(directions);
            throw e;
        } finally {
            disposePixmaps(coordPixmaps);
            disposePixmaps(dirPixmaps);
        }
    }

    /** Pattern-wide decode range of a version-14 export (all maps share it). */
    private static float[] sharedRange(PatternSetInfo info) {
        float minU = Float.MAX_VALUE, maxU = -Float.MAX_VALUE;
        float minV = Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
        for (PatternFlowInfo flow : info.flowFields()) {
            minU = Math.min(minU, flow.minU());
            maxU = Math.max(maxU, flow.maxU());
            minV = Math.min(minV, flow.minV());
            maxV = Math.max(maxV, flow.maxV());
        }
        if (minU > maxU || minV > maxV) return new float[]{0f, 1f, 0f, 1f};
        return new float[]{minU, maxU, minV, maxV};
    }

    /** One direction slice from the authored grid (angle R, confidence G), or a zero slice. */
    private static Pixmap directionPixmap(byte[] dirs, int size) {
        Pixmap pixmap = new Pixmap(size, size, Pixmap.Format.RGBA8888);
        pixmap.setBlending(Pixmap.Blending.None);
        if (dirs == null) return pixmap;   // transparent: angle 0, confidence 0 = world lattice
        ByteBuffer bytes = pixmap.getPixels();
        int texels = Math.min(size * size, dirs.length / 2);
        for (int i = 0; i < texels; i++) {
            int o = i * 4;
            bytes.put(o, dirs[i * 2]);            // R = angle
            bytes.put(o + 1, dirs[i * 2 + 1]);    // G = confidence
            bytes.put(o + 2, (byte) 0);
            bytes.put(o + 3, (byte) 0xFF);
        }
        return pixmap;
    }

    /**
     * One coordinate slice: {@code R:G = u}, {@code B:A = v}, both 16-bit against the shared range,
     * covered texels only — the same encoding the editor's coordinate grid used.
     */
    private static Pixmap coordinatePixmap(FlowSolve.Result result, byte[] confidence,
                                           float minU, float minV, float rangeU, float rangeV,
                                           int size) {
        Pixmap pixmap = new Pixmap(size, size, Pixmap.Format.RGBA8888);
        pixmap.setBlending(Pixmap.Blending.None);
        ByteBuffer bytes = pixmap.getPixels();
        int w = result.width();
        int h = result.height();
        for (int y = 0; y < h && y < size; y++) {
            for (int x = 0; x < w && x < size; x++) {
                int index = y * w + x;
                if ((confidence[index] & 0xFF) == 0) continue;
                int u = Math.max(0, Math.min(65535,
                    Math.round((result.coordU()[index] - minU) / rangeU * 65535f)));
                int v = Math.max(0, Math.min(65535,
                    Math.round((result.coordV()[index] - minV) / rangeV * 65535f)));
                int o = (y * size + x) * 4;
                bytes.put(o, (byte) (u >> 8));
                bytes.put(o + 1, (byte) u);
                bytes.put(o + 2, (byte) (v >> 8));
                bytes.put(o + 3, (byte) v);
            }
        }
        return pixmap;
    }

    /**
     * Rebuilds palette row 0 from {@code palette}. Call this after a live colour edit; the atlas
     * stores indices, so the mesh never has to be re-baked.
     */
    public void updatePalette(ColorPalette palette) {
        updatePalette(0, palette);
    }

    /**
     * Rebuilds one 256-wide palette row. Rows 1..N are runtime variants (team colour, oil, …);
     * they share the same index atlas, so switching a row recolours every instance without a
     * re-bake.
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
     * Uploads the immutable layer uniforms and sampler-unit assignments. Call whenever this asset
     * set is handed to a batch (not every frame); arrays are preallocated, so the call allocates
     * nothing.
     */
    public void applyUniforms(ShaderProgram shader) {
        if (shader == null) return;
        shader.bind();
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_ATLAS, 5);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_MASKS, 6);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_FLOW, 7);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_FLOW_DIR, 8);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_PALETTE, 11);
        shader.setUniformf(VatShaders.UNIFORM_HAS_PATTERN_DATA, 1f);
        shader.setUniformf(VatShaders.UNIFORM_HAS_PATTERN_FLOW,
            info.perObjectFlow() ? 1f : 0f);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_LAYER_COUNT, info.layerCount());
        shader.setUniformf(VatShaders.UNIFORM_PATTERN_WORLD_SPAN, info.worldSpan());
        shader.setUniformf(VatShaders.UNIFORM_PATTERN_ATLAS_SIZE, atlasSize);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_PALETTE_ROWS, paletteRows);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_RECT, rects, 0, MAX_LAYERS);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_RANGE, ranges, 0, MAX_LAYERS);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_LATTICE, lattices, 0, MAX_LAYERS);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_OFFSET, offsets, 0, MAX_LAYERS);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_DETAIL, details, 0, MAX_LAYERS);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_ADAPT, adapts, 0, MAX_LAYERS);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_BITS, bits, 0, MAX_LAYERS);
    }

    /**
     * Binds every pattern texture to its fixed unit. Called by
     * {@link VatInstancedMesh#render(com.badlogic.gdx.math.Matrix4)} after the batch's own
     * bone/colour/step textures. The caller restores texture unit 0.
     */
    public void bindTextures() {
        atlas.bind(5);
        masks.bind(6);
        // One array slice per connected object; a fragment's a_patternFlow picks its own. A
        // planar-only pattern has no flow fields, so the mask array keeps both units defined
        // (the shader's skeleton branch is never taken then).
        if (flows != null) {
            flows.bind(7);
        } else {
            masks.bind(7);
        }
        if (flowDirections != null) {
            flowDirections.bind(8);
        } else {
            masks.bind(8);
        }
        palette.bind(11);
    }

    private void packLayers() {

        PatternLayerInfo[] layers = info.layers();
        for (int i = 0; i < layers.length; i++) {
            PatternLayerInfo layer = layers[i];
            int r = i * 4;
            // Version 17 derives the rect (and the distance-fade detail) from the packed atlas; a
            // version-16 export declares it in the JSON.
            MotifAtlasPack.LayerTile tile = layerTiles != null && i < layerTiles.length
                ? layerTiles[i] : null;
            rects[r] = tile != null ? tile.u0() : layer.atlasU0();
            rects[r + 1] = tile != null ? tile.v0() : layer.atlasV0();
            rects[r + 2] = tile != null ? tile.u1() : layer.atlasU1();
            rects[r + 3] = tile != null ? tile.v1() : layer.atlasV1();

            PatternFlowInfo flow = info.flow(layer.flowIndex());
            if (sharedFlowRange != null) {
                // Version 14: every object map shares one range, so the layer uniform is valid
                // for whichever slice the fragments select.
                ranges[r] = sharedFlowRange[0];
                ranges[r + 1] = sharedFlowRange[1];
                ranges[r + 2] = sharedFlowRange[2];
                ranges[r + 3] = sharedFlowRange[3];
            } else {
                ranges[r] = flow != null ? flow.minU() : 0f;
                ranges[r + 1] = flow != null ? flow.maxU() : 1f;
                ranges[r + 2] = flow != null ? flow.minV() : 0f;
                ranges[r + 3] = flow != null ? flow.maxV() : 1f;
            }

            lattices[r] = layer.stepU();
            lattices[r + 1] = layer.stepV();
            lattices[r + 2] = layer.stagger();
            lattices[r + 3] = layer.scale();

            // Per-axis phase wrap: U uses the across-flow repeat, V the along-flow one.
            offsets[r] = PatternLayerInfo.wrapOffset(layer.offsetU(), layer.stepU());
            offsets[r + 1] = PatternLayerInfo.wrapOffset(layer.offsetV(), layer.stepV());
            offsets[r + 2] = layer.baseAngle();
            offsets[r + 3] = layer.fanAngle();

            details[r] = layer.jitterAngle();
            details[r + 1] = layer.opacity();
            details[r + 2] = layer.planar() ? 1f : 0f;
            details[r + 3] = layer.flowIndex();

            adapts[r] = layer.flowStretch();
            adapts[r + 1] = layer.chevronAngle();

            bits[r] = layer.bit();
            bits[r + 1] = layer.blend().code();
            bits[r + 2] = tile != null ? tile.dominantIndex() : layer.dominantIndex();
            bits[r + 3] = tile != null ? tile.averageCoverage() : layer.averageCoverage();
        }
    }

    private static void checkFile(FileHandle file, String what) {
        if (file == null || !file.exists()) {
            throw new IllegalStateException("Pattern " + what + " is missing: "
                + (file != null ? file.path() : "<null>"));
        }
    }

    /**
     * Minimal {@link TextureArrayData} over in-memory pattern maps.
     *
     * <p>LibGDX's file-backed array data cannot be used for the masks (a grayscale PNG decodes into
     * an alpha-only pixmap and has to be normalised into R first) nor for the flow maps (a
     * version-15 grid has to be cut into slices, and a pre-14 export may mix field sizes and needs
     * resampling first).</p>
     */
    private static final class PixmapArrayData implements TextureArrayData {
        private final Pixmap[] pixmaps;
        private final int width;
        private final int height;

        PixmapArrayData(Pixmap[] pixmaps) {
            this.pixmaps = pixmaps;
            this.width = pixmaps.length > 0 ? pixmaps[0].getWidth() : 1;
            this.height = pixmaps.length > 0 ? pixmaps[0].getHeight() : 1;
        }

        @Override
        public boolean isPrepared() {
            return true;
        }

        @Override
        public void prepare() {
        }

        @Override
        public void consumeTextureArrayData() {
            for (int i = 0; i < pixmaps.length; i++) {
                Gdx.gl30.glTexSubImage3D(GL30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, i,
                    width, height, 1, GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE,
                    pixmaps[i].getPixels());
            }
        }

        @Override
        public int getWidth() {
            return width;
        }

        @Override
        public int getHeight() {
            return height;
        }

        @Override
        public int getDepth() {
            return Math.max(1, pixmaps.length);
        }

        @Override
        public boolean isManaged() {
            return false;
        }

        @Override
        public int getInternalFormat() {
            return GL20.GL_RGBA;
        }

        @Override
        public int getGLType() {
            return GL20.GL_UNSIGNED_BYTE;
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

    private static void configure(Texture texture, TextureFilter filter) {
        texture.setFilter(filter, filter);
        texture.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);
    }
}
