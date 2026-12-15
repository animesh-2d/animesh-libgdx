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
import com.jb.rts.mesh.pattern.PatternFlowInfo;
import com.jb.rts.mesh.pattern.PatternLayerInfo;
import com.jb.rts.mesh.pattern.PatternSetInfo;

import java.nio.ByteBuffer;

/**
 * GPU resources of a surface pattern: the palette-index atlas, one coverage mask per layer, a flow
 * coordinate <b>texture array</b> and a flow <b>direction</b> texture array (both with one slice
 * per connected object, version 14) plus a 256-wide palette texture with one row per palette
 * variant (4 rows by default).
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
                             float[] sharedFlowRange) {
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

    /** Loads the sidecar images with an explicit number of 256-wide palette rows. */
    public static VatPatternAssets load(PatternSetInfo info, FileHandle exportDir,
                                        ColorPalette palette, int paletteRows) {
        if (info == null || !info.hasLayers()) return null;
        if (exportDir == null) {
            throw new IllegalArgumentException("exportDir must not be null");
        }
        if (info.layerCount() > MAX_LAYERS) {
            throw new IllegalArgumentException("Pattern has " + info.layerCount()
                + " layers, but this renderer supports at most " + MAX_LAYERS
                + " drawn layers (the instance mask still has 32 bits).");
        }
        if (paletteRows <= 0) {
            throw new IllegalArgumentException("paletteRows must be > 0, was " + paletteRows);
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
                flowDirections, paletteTexture, palettePixmap, paletteRows, palette, sharedRange);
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

    /** Both per-object flow texture arrays a version-14 pattern needs. */
    private record FlowArrays(TextureArray coordinates, TextureArray directions) {}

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
            return new TextureArray(new CoverageArrayData(coverage, width, height));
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

    /** Uploads the normalised coverage pixmaps as one 2D texture array, slice by slice. */
    private static final class CoverageArrayData implements TextureArrayData {
        private final Pixmap[] pixmaps;
        private final int width;
        private final int height;

        CoverageArrayData(Pixmap[] pixmaps, int width, int height) {
            this.pixmaps = pixmaps;
            this.width = width;
            this.height = height;
        }

        @Override public boolean isPrepared() { return true; }
        @Override public void prepare() { }
        @Override public boolean isManaged() { return false; }
        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public int getDepth() { return pixmaps.length; }
        @Override public int getInternalFormat() { return GL20.GL_RGBA; }
        @Override public int getGLType() { return GL20.GL_UNSIGNED_BYTE; }

        @Override
        public void consumeTextureArrayData() {
            for (int i = 0; i < pixmaps.length; i++) {
                Gdx.gl30.glTexSubImage3D(GL30.GL_TEXTURE_2D_ARRAY, 0, 0, 0, i, width, height, 1,
                    GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE, pixmaps[i].getPixels());
            }
        }
    }

    /**
     * Loads the two per-object flow texture arrays: the baked <b>coordinates</b> the lattice
     * samples and the <b>directions</b> (angle R, confidence G) the stamps rotate with - the same
     * bytes the editor preview uses, so a skeleton layer with base rotation {@code 0°} follows the
     * flow arrows in game. A texture array needs equal dimensions, so a pre-14 export whose fields
     * were sized differently is resampled onto the first coordinate grid (nearest, which keeps the
     * 16-bit texel values and the direction bytes exact).
     */
    private static FlowArrays createFlowArrays(PatternSetInfo info, FileHandle dir) {
        PatternFlowInfo[] fields = info.flowFields();
        if (fields.length == 0) return new FlowArrays(null, null);
        int depth = 0;
        for (PatternFlowInfo field : fields) depth = Math.max(depth, field.index() + 1);
        FileHandle[] coordFiles = new FileHandle[depth];
        FileHandle[] directionFiles = new FileHandle[depth];
        for (PatternFlowInfo field : fields) {
            FileHandle coord = dir.child(field.coordFile());
            checkFile(coord, "flow coordinates " + field.index());
            coordFiles[field.index()] = coord;
            String directionName = field.file();
            if (directionName != null && !directionName.isBlank()) {
                // A declared direction map must exist: silently dropping it would rotate no
                // motif and make the game look different from the editor without any error.
                FileHandle direction = dir.child(directionName);
                checkFile(direction, "flow directions " + field.index());
                directionFiles[field.index()] = direction;
            }
        }
        int width = -1;
        int height = -1;
        for (FileHandle file : coordFiles) {
            if (file == null) continue;
            Pixmap probe = new Pixmap(file);
            width = probe.getWidth();
            height = probe.getHeight();
            probe.dispose();
            break;
        }
        TextureArray coordinates = createFlowTextureArray(coordFiles, width, height, false);
        TextureArray directions = null;
        try {
            coordinates.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            coordinates.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);
            directions = createFlowTextureArray(directionFiles, width, height, true);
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
        }
    }

    /**
     * Uploads one flow texture array, one slice per connected object.
     *
     * @param files           one file per slice; a {@code null} slot is filled with the first file
     *                        (coordinates, like the pre-version-14 single field) or with a zero
     *                        slice (a missing direction means "no rotation")
     * @param zeroWhenMissing {@code true} fills {@code null} slots with zeros instead of a fallback
     */
    private static TextureArray createFlowTextureArray(FileHandle[] files, int width, int height,
                                                       boolean zeroWhenMissing) {
        FileHandle fallback = null;
        if (!zeroWhenMissing) {
            for (FileHandle file : files) {
                if (file != null) {
                    fallback = file;
                    break;
                }
            }
        }
        Pixmap[] pixmaps = new Pixmap[files.length];
        try {
            for (int i = 0; i < files.length; i++) {
                if (files[i] != null) {
                    pixmaps[i] = loadPixmap(files[i], width, height);
                } else if (zeroWhenMissing) {
                    pixmaps[i] = zeroPixmap(width, height);
                } else {
                    pixmaps[i] = loadPixmap(fallback, width, height);
                }
            }
            return new TextureArray(new PixmapArrayData(pixmaps));
        } finally {
            // The TextureArray constructor uploads every slice; the native pixmaps are not needed
            // afterwards (and keeping them alive would leak one Pixmap per object and array).
            for (Pixmap pixmap : pixmaps) disposeQuietly(pixmap);
        }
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
        shader.setUniformf(VatShaders.UNIFORM_PATTERN_ATLAS_SIZE, info.atlasSize());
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
            rects[r] = layer.atlasU0();
            rects[r + 1] = layer.atlasV0();
            rects[r + 2] = layer.atlasU1();
            rects[r + 3] = layer.atlasV1();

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
            bits[r + 2] = layer.dominantIndex();
            bits[r + 3] = layer.averageCoverage();
        }
    }

    private static void checkFile(FileHandle file, String what) {
        if (file == null || !file.exists()) {
            throw new IllegalStateException("Pattern " + what + " is missing: "
                + (file != null ? file.path() : "<null>"));
        }
    }

    /**
     * Minimal {@link TextureArrayData} over in-memory flow maps. LibGDX's file-backed array
     * data cannot be used here because a pre-14 export may mix field sizes and needs resampling
     * first.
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
