package com.jb.rts.mesh.vat;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureArray;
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

/**
 * GPU resources of a version-12 surface pattern: the palette-index atlas, one coverage mask per
 * layer, up to four flow-coordinate maps and a 256-wide palette texture with one row per palette
 * variant (4 rows by default).
 *
 * <p>Load once per export (or per faction, when the palette differs) and hand the object to every
 * {@link VatInstancedMesh} that draws that mesh. The batch only binds the textures and uploads the
 * layer uniforms; the per-instance 32-bit mask selects which layers are visible. This class owns
 * every texture it creates and must be disposed by the caller:
 *
 * <pre>{@code
 * VatPatternAssets pattern = VatPatternAssets.load(exportFile); // reads "pattern" + sidecars
 * batch.setPatternAssets(pattern);
 * // ...
 * pattern.dispose();
 * }</pre>
 *
 * <p>The atlas is sampled at LOD 0 and uses nearest filtering: its RGB channels are palette
 * indices, so mip-mapping would average two unrelated colours. Coverage masks and flow maps use
 * linear filtering (continuous fields); the palette uses nearest so rows never blend.
 */
public final class VatPatternAssets implements Disposable {

    /** Maximum layers the fragment shader can draw; the instance mask still has 32 bits. */
    public static final int MAX_LAYERS = VatShaders.MAX_PATTERN_LAYERS;
    private static final int MAX_FLOWS = PatternLayerInfo.MAX_FLOW_FIELDS;

    /** Default number of 256-wide palette rows (0 = default, 1..3 = runtime variants). */
    public static final int DEFAULT_PALETTE_ROWS = 4;

    private final PatternSetInfo info;
    private final Texture atlas;
    private final TextureArray masks;
    private final Texture[] flows = new Texture[MAX_FLOWS];
    private final Texture palette;
    private final Pixmap palettePixmap;
    private final int paletteRows;
    private final ColorPalette sourcePalette;
    /** 1x1 transparent flow coordinate: decodes to (0,0), used for unused flow slots. */
    private final Texture neutralFlow;

    /**
     * Packed layer uniforms, uploaded once in {@link #applyUniforms(ShaderProgram)}.
     * {@code lattices} = {@code (stepU, stepV, stagger, scale)}, {@code offsets} =
     * {@code (offsetU, offsetV, baseAngle, fanAngle)}; the two arrays share the six existing
     * {@code vec4[16]} slots, so the pattern pass adds no uniforms.
     */
    private final float[] rects = new float[MAX_LAYERS * 4];
    private final float[] ranges = new float[MAX_LAYERS * 4];
    private final float[] lattices = new float[MAX_LAYERS * 4];
    private final float[] offsets = new float[MAX_LAYERS * 4];
    private final float[] details = new float[MAX_LAYERS * 4];
    private final float[] bits = new float[MAX_LAYERS * 4];

    private boolean disposed;

    private VatPatternAssets(PatternSetInfo info, Texture atlas, TextureArray masks,
                             Texture[] flows, Texture palette, Pixmap palettePixmap,
                             int paletteRows, ColorPalette sourcePalette, Texture neutralFlow) {
        this.info = info;
        this.atlas = atlas;
        this.masks = masks;
        System.arraycopy(flows, 0, this.flows, 0, MAX_FLOWS);
        this.palette = palette;
        this.palettePixmap = palettePixmap;
        this.paletteRows = paletteRows;
        this.sourcePalette = sourcePalette;
        this.neutralFlow = neutralFlow;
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

    /** Flow-coordinate texture for a layer's {@link PatternLayerInfo#flowIndex()}. */
    public Texture flow(int index) {
        return index >= 0 && index < MAX_FLOWS ? flows[index] : null;
    }

    @Override
    public void dispose() {
        if (disposed) return;
        disposed = true;
        if (atlas != null) atlas.dispose();
        if (masks != null) masks.dispose();
        for (Texture flow : flows) {
            if (flow != null) flow.dispose();
        }
        if (palette != null) palette.dispose();
        if (palettePixmap != null) palettePixmap.dispose();
        if (neutralFlow != null) neutralFlow.dispose();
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
        Texture[] flows = new Texture[MAX_FLOWS];
        Pixmap palettePixmap = null;
        Texture paletteTexture = null;
        Texture neutralFlow = null;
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
            masks = new TextureArray(maskFiles);
            masks.setFilter(TextureFilter.Linear, TextureFilter.Linear);
            masks.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);

            for (PatternFlowInfo flow : info.flowFields()) {
                FileHandle coord = exportDir.child(flow.coordFile());
                checkFile(coord, "flow coordinates " + flow.index());
                Texture texture = new Texture(coord);
                configure(texture, TextureFilter.Linear);
                flows[flow.index()] = texture;
            }

            neutralFlow = createNeutralFlow();
            palettePixmap = new Pixmap(256, paletteRows, Pixmap.Format.RGBA8888);
            palettePixmap.setBlending(Pixmap.Blending.None);
            paletteTexture = new Texture(palettePixmap);
            configure(paletteTexture, TextureFilter.Nearest);

            VatPatternAssets assets = new VatPatternAssets(info, atlas, masks, flows,
                paletteTexture, palettePixmap, paletteRows, palette, neutralFlow);
            // Every row starts as the authored palette; a caller can replace rows 1..N with
            // faction variants without ever exposing an uninitialised (transparent) row.
            for (int row = 0; row < paletteRows; row++) {
                assets.updatePalette(row, palette);
            }
            return assets;
        } catch (RuntimeException e) {
            disposeQuietly(atlas);
            disposeQuietly(masks);
            for (Texture flow : flows) disposeQuietly(flow);
            disposeQuietly(paletteTexture);
            disposeQuietly(palettePixmap);
            disposeQuietly(neutralFlow);
            throw e;
        }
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
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_FLOW_0, 7);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_FLOW_1, 8);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_FLOW_2, 9);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_FLOW_3, 10);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_PALETTE, 11);
        shader.setUniformf(VatShaders.UNIFORM_HAS_PATTERN_DATA, 1f);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_LAYER_COUNT, info.layerCount());
        shader.setUniformf(VatShaders.UNIFORM_PATTERN_WORLD_SPAN, info.worldSpan());
        shader.setUniformf(VatShaders.UNIFORM_PATTERN_ATLAS_SIZE, info.atlasSize());
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_PALETTE_ROWS, paletteRows);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_RECT, rects, 0, MAX_LAYERS);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_RANGE, ranges, 0, MAX_LAYERS);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_LATTICE, lattices, 0, MAX_LAYERS);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_OFFSET, offsets, 0, MAX_LAYERS);
        shader.setUniform4fv(VatShaders.UNIFORM_PATTERN_DETAIL, details, 0, MAX_LAYERS);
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
        for (int i = 0; i < MAX_FLOWS; i++) {
            Texture flow = flows[i];
            if (flow != null) {
                flow.bind(7 + i);
            } else {
                // Decodes to (0,0); never feed palette indices to the flow decoder.
                neutralFlow.bind(7 + i);
            }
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
            ranges[r] = flow != null ? flow.minU() : 0f;
            ranges[r + 1] = flow != null ? flow.maxU() : 1f;
            ranges[r + 2] = flow != null ? flow.minV() : 0f;
            ranges[r + 3] = flow != null ? flow.maxV() : 1f;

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

    private static Texture createNeutralFlow() {
        Pixmap pixmap = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
        pixmap.setBlending(Pixmap.Blending.None);
        pixmap.drawPixel(0, 0, 0x00000000);
        Texture texture = new Texture(pixmap);
        pixmap.dispose();
        texture.setFilter(TextureFilter.Nearest, TextureFilter.Nearest);
        texture.setWrap(TextureWrap.ClampToEdge, TextureWrap.ClampToEdge);
        return texture;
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
