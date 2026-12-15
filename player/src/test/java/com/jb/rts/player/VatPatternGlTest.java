package com.jb.rts.player;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration.GLEmulation;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.BufferUtils;
import com.jb.rts.mesh.blend.ColorPalette;
import com.jb.rts.mesh.pattern.PatternBlend;
import com.jb.rts.mesh.pattern.PatternFlowAtlas;
import com.jb.rts.mesh.pattern.PatternFlowInfo;
import com.jb.rts.mesh.pattern.PatternLayerInfo;
import com.jb.rts.mesh.pattern.PatternSetInfo;
import com.jb.rts.mesh.vat.VatAnimationData;
import com.jb.rts.mesh.vat.VatFormat;
import com.jb.rts.mesh.vat.VatInstancedMesh;
import com.jb.rts.mesh.vat.VatMeshData;
import com.jb.rts.mesh.vat.VatPatternAssets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end guard for the version-12 pattern pipeline: {@code a_patternUv}, the texture array and
 * the integer per-instance mask are wired through the real GL program.
 *
 * <p>Headless tests prove the metadata and shader text; this one proves that a layer actually
 * paints. It writes a tiny 2x2 index atlas and mask into a temporary directory, loads them through
 * {@link VatPatternAssets}, draws one fullscreen quad with layer bit 0 enabled and checks that the
 * frame is the palette colour instead of the base mesh colour.</p>
 *
 * <p><b>Opt-in</b>: {@code ./gradlew :player:test -Panimesh.gl=true}.</p>
 */
@EnabledIfSystemProperty(named = "animesh.gl", matches = "true")
class VatPatternGlTest {

    private static final int VIEWPORT = 64;
    private static final Matrix4 IDENTITY = new Matrix4();

    @Test
    void patternLayerPaintsWithTheInstanceMask(@TempDir File dir) throws Exception {
        writePng(new File(dir, "patterns_atlas.png"), (x, y) -> 0xFF000100);
        writePng(new File(dir, "pattern_mask_0.png"), (x, y) -> 0xFFFFFFFF);
        // direction map: confidence 0 = keep the stamp on the world lattice (no rotation).
        writePng(new File(dir, "pattern_flow_0.png"), (x, y) -> 0xFF000000);
        writePng(new File(dir, "pattern_flow_coord_0.png"), (x, y) -> 0xFF000000);

        ColorPalette palette = new ColorPalette();
        palette.addColor("red", 1f, 0f, 0f, 1f);
        palette.addColor("blue", 0f, 0f, 1f, 1f);

        PatternLayerInfo layer = new PatternLayerInfo(0, "test", "pattern_mask_0.png",
            0, 10f, true, 0f, 0f, 0f, 0f, 0f, 0f, 1f, PatternBlend.NORMAL,
            0f, 0f, 1f, 1f, 0, 1f);
        PatternFlowInfo flow = new PatternFlowInfo(0, 2, 2, "pattern_flow_0.png",
            "pattern_flow_coord_0.png", 0f, 1f, 0f, 1f);
        PatternSetInfo info = new PatternSetInfo(16, 1f, 2, "patterns_atlas.png",
            new PatternLayerInfo[]{layer}, new PatternFlowInfo[]{flow});

        Result result = new Result();
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setTitle("VAT pattern test");
        config.setWindowedMode(VIEWPORT, VIEWPORT);
        config.setInitialVisible(false);
        config.setOpenGLEmulation(GLEmulation.GL30, 3, 3);
        config.useVsync(false);
        config.setForegroundFPS(0);

        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    measure(result, dir, info, palette);
                } catch (Throwable t) {
                    result.failure = t;
                } finally {
                    Gdx.app.exit();
                }
            }
        }, config);

        if (result.failure != null) throw new AssertionError("GL run failed", result.failure);
        assertEquals(GL20.GL_NO_ERROR, result.glError, "pattern assets must leave no GL error");
        assertEquals(0x00FF0000, result.pixel >>> 8,
            "the enabled layer must paint the atlas's palette index 0 (red)");
    }

    @Test
    void patternPaletteRowTintsEveryInstance(@TempDir File dir) throws Exception {
        writePng(new File(dir, "patterns_atlas.png"), (x, y) -> 0xFF000100);
        writePng(new File(dir, "pattern_mask_0.png"), (x, y) -> 0xFFFFFFFF);
        writePng(new File(dir, "pattern_flow_0.png"), (x, y) -> 0xFF000000);
        writePng(new File(dir, "pattern_flow_coord_0.png"), (x, y) -> 0xFF000000);

        ColorPalette palette = new ColorPalette();
        palette.addColor("red", 1f, 0f, 0f, 1f);
        ColorPalette greenRow = new ColorPalette();
        greenRow.addColor("green", 0f, 1f, 0f, 1f);

        PatternLayerInfo layer = new PatternLayerInfo(0, "test", "pattern_mask_0.png",
            0, 10f, true, 0f, 0f, 0f, 0f, 0f, 0f, 1f, PatternBlend.NORMAL,
            0f, 0f, 1f, 1f, 0, 1f);
        PatternFlowInfo flow = new PatternFlowInfo(0, 2, 2, "pattern_flow_0.png",
            "pattern_flow_coord_0.png", 0f, 1f, 0f, 1f);
        PatternSetInfo info = new PatternSetInfo(16, 1f, 2, "patterns_atlas.png",
            new PatternLayerInfo[]{layer}, new PatternFlowInfo[]{flow});

        Result result = new Result();
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setTitle("VAT pattern palette row test");
        config.setWindowedMode(VIEWPORT, VIEWPORT);
        config.setInitialVisible(false);
        config.setOpenGLEmulation(GLEmulation.GL30, 3, 3);
        config.useVsync(false);
        config.setForegroundFPS(0);

        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    measure(result, dir, info, palette, greenRow, 1);
                } catch (Throwable t) {
                    result.failure = t;
                } finally {
                    Gdx.app.exit();
                }
            }
        }, config);

        if (result.failure != null) throw new AssertionError("GL run failed", result.failure);
        assertEquals(GL20.GL_NO_ERROR, result.glError, "pattern assets must leave no GL error");
        assertEquals(0x0000FF00, result.pixel >>> 8,
            "palette row 1 must recolour the same index atlas (green)");
    }

    private static void measure(Result result, File dir, PatternSetInfo info, ColorPalette palette) {
        measure(result, dir, info, palette, null, 0);
    }

    private static void measure(Result result, File dir, PatternSetInfo info, ColorPalette palette,
                                ColorPalette alternateRow, int paletteRow) {
        VatPatternAssets assets = VatPatternAssets.load(info, new FileHandle(dir), palette);
        VatInstancedMesh batch = new VatInstancedMesh(quadMesh(), identityAnimation(), 1);
        try {
            while (Gdx.gl.glGetError() != GL20.GL_NO_ERROR) { /* drain */ }
            if (alternateRow != null) assets.updatePalette(1, alternateRow);
            batch.setPatternAssets(assets);
            batch.setDefaultPatternMask(1);
            batch.setDefaultPaletteRow(paletteRow);
            batch.begin();
            batch.add(0f, 0f, 0f);
            batch.render(IDENTITY);
            result.glError = Gdx.gl.glGetError();
            result.pixel = readCenterPixel();
        } finally {
            batch.dispose();
            assets.dispose();
        }
    }

    /** Two triangles in NDC; every vertex is weighted to one identity bone. */
    private static VatMeshData quadMesh() {
        float[] positions = {
            -1f, -1f, 0f,  1f, -1f, 0f,  1f, 1f, 0f,
            -1f, -1f, 0f,  1f,  1f, 0f, -1f, 1f, 0f
        };
        float[] colors = new float[positions.length / 3 * 4];
        for (int i = 0; i < colors.length; i += 4) {
            colors[i] = 0.4f;
            colors[i + 1] = 0.2f;
            colors[i + 2] = 0.8f;
            colors[i + 3] = 1f;
        }
        int[] ids = new int[6 * VatFormat.INFLUENCES];
        float[] weights = new float[6 * VatFormat.INFLUENCES];
        for (int i = 0; i < 6; i++) weights[i * VatFormat.INFLUENCES] = 1f;
        float[] patternUvs = new float[6 * VatFormat.PATTERN_FLOATS_PER_VERTEX];
        for (int i = 0; i < patternUvs.length; i++) patternUvs[i] = 0.5f;
        // Varying local UVs exercise the optional a_patternLocalUv VBO/attribute path; the planar
        // layer still samples the same centre texel as the packed UV.
        float[] patternLocalUvs = new float[6 * VatFormat.PATTERN_LOCAL_FLOATS_PER_VERTEX];
        for (int i = 0; i < patternLocalUvs.length; i++) patternLocalUvs[i] = 0.5f;
        return new VatMeshData(positions, colors, ids, weights, null,
            new String[]{"bone"}, null, null, null, patternUvs, patternLocalUvs);
    }

    private static VatAnimationData identityAnimation() {
        float[] matrices = new float[VatFormat.FLOATS_PER_MATRIX];
        matrices[0] = 1f;
        matrices[5] = 1f;
        matrices[10] = 1f;
        matrices[15] = 1f;
        return new VatAnimationData("rest", 1, 1, 1f, false, new float[]{0f}, matrices);
    }

    private static int readCenterPixel() {
        int width = Gdx.graphics.getBackBufferWidth();
        int height = Gdx.graphics.getBackBufferHeight();
        ByteBuffer pixel = BufferUtils.newByteBuffer(4);
        Gdx.gl.glReadPixels(width / 2, height / 2, 1, 1,
            GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE, pixel);
        return ((pixel.get(0) & 0xFF) << 24) | ((pixel.get(1) & 0xFF) << 16)
            | ((pixel.get(2) & 0xFF) << 8) | (pixel.get(3) & 0xFF);
    }

    private interface Pixel {
        int argb(int x, int y);
    }

    private static void writePng(File file, Pixel pixel) throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) image.setRGB(x, y, pixel.argb(x, y));
        }
        if (!ImageIO.write(image, "png", file)) {
            throw new IllegalStateException("PNG writer is unavailable");
        }
    }

    /**
     * The coverage mask must limit the lattice: a layer paints only where the mask is painted.
     * The earlier tests all used a fully white mask, so a regression that bound the wrong texture
     * (or sampled no coverage at all) still made every motif appear over the whole mesh.
     */
    @Test
    void patternMaskRestrictsWhereTheLatticePaints(@TempDir File dir) throws Exception {
        assertHalfPaintedLayer(dir, false);
    }

    /**
     * Same check with the <b>8-bit grayscale</b> PNG the mesheditor writes. libGDX decodes
     * grayscale into an alpha-only pixmap (RGB = 255), so an unnormalised upload made the shader's
     * {@code .r} coverage sample 1 everywhere and painted the whole mesh - the reported bug.
     */
    @Test
    void grayscaleMaskRestrictsWhereTheLatticePaints(@TempDir File dir) throws Exception {
        assertHalfPaintedLayer(dir, true);
    }

    /** Builds a half-painted mask and asserts that the motif appears on that half only. */
    private static void assertHalfPaintedLayer(File dir, boolean grayscale) throws Exception {
        writePng(new File(dir, "patterns_atlas.png"), (x, y) -> 0xFF000100);
        // Left half painted, right half unpainted: the runtime must show the motif only on the left.
        if (grayscale) {
            writeGrayPng(new File(dir, "pattern_mask_0.png"), 2, (x, y) -> x == 0 ? 255 : 0);
        } else {
            writePng(new File(dir, "pattern_mask_0.png"),
                (x, y) -> x == 0 ? 0xFFFFFFFF : 0xFF000000);
        }
        writePng(new File(dir, "pattern_flow_0.png"), (x, y) -> 0xFF000000);
        writePng(new File(dir, "pattern_flow_coord_0.png"), (x, y) -> 0xFF000000);

        ColorPalette palette = new ColorPalette();
        palette.addColor("red", 1f, 0f, 0f, 1f);
        palette.addColor("blue", 0f, 0f, 1f, 1f);

        // Planar layer with a one-unit step: the UV square is exactly one lattice cell.
        PatternLayerInfo layer = new PatternLayerInfo(0, "mask", "pattern_mask_0.png",
            0, 1f, true, 0f, 0f, 0f, 0f, 0f, 0f, 1f, PatternBlend.NORMAL,
            0f, 0f, 1f, 1f, 0, 1f);
        PatternFlowInfo flow = new PatternFlowInfo(0, 2, 2, "pattern_flow_0.png",
            "pattern_flow_coord_0.png", 0f, 1f, 0f, 1f);
        PatternSetInfo info = new PatternSetInfo(16, 1f, 2, "patterns_atlas.png",
            new PatternLayerInfo[]{layer}, new PatternFlowInfo[]{flow});

        MaskResult result = new MaskResult();
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setTitle("VAT pattern mask test");
        config.setWindowedMode(VIEWPORT, VIEWPORT);
        config.setInitialVisible(false);
        config.setOpenGLEmulation(GLEmulation.GL30, 3, 3);
        config.useVsync(false);
        config.setForegroundFPS(0);

        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    measureMask(result, dir, info, palette);
                } catch (Throwable t) {
                    result.failure = t;
                } finally {
                    Gdx.app.exit();
                }
            }
        }, config);

        if (result.failure != null) throw new AssertionError("GL run failed", result.failure);
        assertEquals(GL20.GL_NO_ERROR, result.glError, "pattern assets must leave no GL error");
        assertNear(0xFF, 0x00, 0x00, result.painted, "the painted mask half must show the motif");
        assertNear(0x66, 0x33, 0xCC, result.unpainted,
            "the unpainted mask half must keep the base colour (no motif)");
    }

    /**
     * Version 15 packs each map type into one grid PNG; cutting a cell on the CPU has to be
     * texel-exact, so a grid and the equivalent per-field PNGs must render the <b>same frame</b>.
     * The two cells hold deliberately different directions and coordinates, so sampling the wrong
     * cell (or the whole grid as one map) shows up immediately.
     */
    @Test
    void flowGridSlicesMatchThePerFieldMaps(@TempDir File dir) throws Exception {
        writePng(new File(dir, "patterns_atlas.png"), (x, y) -> 0xFF000100);
        writePng(new File(dir, "pattern_mask_0.png"), (x, y) -> 0xFFFFFFFF);
        int direction0 = 0xFF400000;   // angle 64 (~90Â°), confidence 64
        int direction1 = 0xFFFFFF00;   // angle 0, confidence 255
        int coord0 = coordTexel(0.25f, 0.75f);
        int coord1 = coordTexel(0.75f, 0.25f);
        // Version 14: one PNG per field.
        writePng(new File(dir, "pattern_flow_0.png"), (x, y) -> direction0);
        writePng(new File(dir, "pattern_flow_1.png"), (x, y) -> direction1);
        writePng(new File(dir, "pattern_flow_coord_0.png"), (x, y) -> coord0);
        writePng(new File(dir, "pattern_flow_coord_1.png"), (x, y) -> coord1);
        // Version 15: one 2x1 grid per map type, cell 0 = field 0, cell 1 = field 1.
        writeCellGrid(new File(dir, "pattern_flow.png"), direction0, direction1);
        writeCellGrid(new File(dir, "pattern_flow_coord.png"), coord0, coord1);

        ColorPalette palette = new ColorPalette();
        palette.addColor("red", 1f, 0f, 0f, 1f);
        palette.addColor("blue", 0f, 0f, 1f, 1f);

        // flowStretch = 1 takes the lattice from the baked coordinates, so the coordinate cell
        // matters; base angle 0 turns the stamp with the direction map.
        PatternLayerInfo layer = new PatternLayerInfo(0, "flow", "pattern_mask_0.png",
            0, 1f, 1f, 1f, false, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0.9f,
            PatternBlend.NORMAL, 0f, 0f, 1f, 1f, 0, 1f);
        PatternFlowInfo field0 = new PatternFlowInfo(0, 2, 2, "pattern_flow_0.png",
            "pattern_flow_coord_0.png", 0f, 1f, 0f, 1f);
        PatternFlowInfo field1 = new PatternFlowInfo(1, 2, 2, "pattern_flow_1.png",
            "pattern_flow_coord_1.png", 0f, 1f, 0f, 1f);
        PatternFlowInfo plain0 = new PatternFlowInfo(0, 2, 2, "", "", 0f, 1f, 0f, 1f);
        PatternFlowInfo plain1 = new PatternFlowInfo(1, 2, 2, "", "", 0f, 1f, 0f, 1f);

        PatternSetInfo perField = new PatternSetInfo(16, 1f, 2, "patterns_atlas.png",
            new PatternLayerInfo[]{layer}, new PatternFlowInfo[]{field0, field1}, 14, 2);
        PatternSetInfo grid = new PatternSetInfo(16, 1f, 2, "patterns_atlas.png",
            new PatternLayerInfo[]{layer}, new PatternFlowInfo[]{plain0, plain1}, 15, 2,
            new PatternFlowAtlas("pattern_flow.png", 2, 2, 2, 1, 2),
            new PatternFlowAtlas("pattern_flow_coord.png", 2, 2, 2, 1, 2));

        GridResult result = new GridResult();
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setTitle("VAT flow grid test");
        config.setWindowedMode(VIEWPORT, VIEWPORT);
        config.setInitialVisible(false);
        config.setOpenGLEmulation(GLEmulation.GL30, 3, 3);
        config.useVsync(false);
        config.setForegroundFPS(0);

        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    measureGrid(result, dir, perField, grid, palette);
                } catch (Throwable t) {
                    result.failure = t;
                } finally {
                    Gdx.app.exit();
                }
            }
        }, config);

        if (result.failure != null) throw new AssertionError("GL run failed", result.failure);
        assertEquals(GL20.GL_NO_ERROR, result.glError, "flow grids must leave no GL error");
        assertTrue(result.patterned > 0, "the fixture must actually paint a motif");
        assertTrue(result.framesMatch,
            "a version-15 flow grid must render exactly like the equivalent per-field maps");
    }

    /** Renders the flow-quad fixture twice (per-field vs grid) and compares the frames. */
    private static void measureGrid(GridResult result, File dir, PatternSetInfo perField,
                                    PatternSetInfo grid, ColorPalette palette) {
        int width = Gdx.graphics.getBackBufferWidth();
        int height = Gdx.graphics.getBackBufferHeight();
        ByteBuffer perFieldFrame = renderFlowFrame(dir, perField, palette, width, height);
        ByteBuffer gridFrame = renderFlowFrame(dir, grid, palette, width, height);
        result.framesMatch = perFieldFrame.equals(gridFrame);
        int patterned = 0;
        for (int i = 0; i < width * height; i++) {
            int r = gridFrame.get(i * 4) & 0xFF;
            int g = gridFrame.get(i * 4 + 1) & 0xFF;
            int b = gridFrame.get(i * 4 + 2) & 0xFF;
            if (r > g + 20 && r > b + 20) patterned++;
        }
        result.patterned = patterned;
        result.glError = Gdx.gl.glGetError();
    }

    /** Draws one flow-quad frame and returns its RGBA bytes. */
    private static ByteBuffer renderFlowFrame(File dir, PatternSetInfo info, ColorPalette palette,
                                              int width, int height) {
        VatPatternAssets assets = VatPatternAssets.load(info, new FileHandle(dir), palette);
        VatInstancedMesh batch = new VatInstancedMesh(flowQuadMesh(), identityAnimation(), 1);
        try {
            Gdx.gl.glViewport(0, 0, width, height);
            Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
            batch.setPatternAssets(assets);
            batch.setDefaultPatternMask(1);
            batch.begin();
            batch.add(0f, 0f, 0f);
            batch.render(IDENTITY);
            ByteBuffer pixels = BufferUtils.newByteBuffer(width * height * 4);
            Gdx.gl.glReadPixels(0, 0, width, height, GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE, pixels);
            return pixels;
        } finally {
            batch.dispose();
            assets.dispose();
        }
    }

    /** Two triangles in NDC, pattern UVs 0..1, every vertex selecting flow index 1. */
    private static VatMeshData flowQuadMesh() {
        float[] positions = {
            -1f, -1f, 0f,  1f, -1f, 0f,  1f, 1f, 0f,
            -1f, -1f, 0f,  1f,  1f, 0f, -1f, 1f, 0f
        };
        float[] colors = new float[positions.length / 3 * 4];
        for (int i = 0; i < colors.length; i += 4) {
            colors[i] = 0.4f;
            colors[i + 1] = 0.2f;
            colors[i + 2] = 0.8f;
            colors[i + 3] = 1f;
        }
        int[] ids = new int[6 * VatFormat.INFLUENCES];
        float[] weights = new float[6 * VatFormat.INFLUENCES];
        for (int i = 0; i < 6; i++) weights[i * VatFormat.INFLUENCES] = 1f;
        float[] patternUvs = {0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f, 1f, 0f, 1f};
        float[] patternFlow = {1f, 1f, 1f, 1f, 1f, 1f};
        return new VatMeshData(positions, colors, ids, weights, null,
            new String[]{"bone"}, null, null, null, patternUvs, patternUvs.clone(), patternFlow);
    }

    /** Writes a 2x1 grid of 2x2 cells: {@code cell0} on the left, {@code cell1} on the right. */
    private static void writeCellGrid(File file, int cell0, int cell1) throws Exception {
        BufferedImage image = new BufferedImage(4, 2, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                image.setRGB(x, y, cell0);
                image.setRGB(x + 2, y, cell1);
            }
        }
        if (!ImageIO.write(image, "png", file)) {
            throw new IllegalStateException("PNG writer is unavailable");
        }
    }

    /** Packs one flow coordinate pair the way the editor does ({@code R:G = u}, {@code B:A = v}). */
    private static int coordTexel(float u, float v) {
        int u16 = Math.round(Math.max(0f, Math.min(1f, u)) * 65535f);
        int v16 = Math.round(Math.max(0f, Math.min(1f, v)) * 65535f);
        return ((v16 & 0xFF) << 24) | ((u16 >> 8) << 16) | ((u16 & 0xFF) << 8) | (v16 >> 8);
    }

    /** What the GL thread measured for the per-field vs grid comparison. */
    private static final class GridResult {
        int glError;
        int patterned;
        boolean framesMatch;
        Throwable failure;
    }

    /** Writes an 8-bit grayscale PNG the way the mesheditor does (coverage in the gray value). */
    private static void writeGrayPng(File file, int size, GrayPixel pixel) throws Exception {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                image.getRaster().setSample(x, y, 0, pixel.gray(x, y));
            }
        }
        if (!ImageIO.write(image, "png", file)) {
            throw new IllegalStateException("PNG writer is unavailable");
        }
    }

    /** Gray value of a synthetic mask texel. */
    private interface GrayPixel {
        int gray(int x, int y);
    }

    private static void measureMask(MaskResult result, File dir, PatternSetInfo info,
                                    ColorPalette palette) {
        VatPatternAssets assets = VatPatternAssets.load(info, new FileHandle(dir), palette);
        VatInstancedMesh batch = new VatInstancedMesh(uvSpanQuadMesh(), identityAnimation(), 1);
        try {
            while (Gdx.gl.glGetError() != GL20.GL_NO_ERROR) { /* drain */ }
            int width = Gdx.graphics.getBackBufferWidth();
            int height = Gdx.graphics.getBackBufferHeight();
            Gdx.gl.glViewport(0, 0, width, height);
            Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
            batch.setPatternAssets(assets);
            batch.setDefaultPatternMask(1);
            batch.begin();
            batch.add(0f, 0f, 0f);
            batch.render(IDENTITY);
            result.glError = Gdx.gl.glGetError();
            result.painted = readPixel(width / 4, height / 2);
            result.unpainted = readPixel(width * 3 / 4, height / 2);
        } finally {
            batch.dispose();
            assets.dispose();
        }
    }

    private static void assertNear(int r, int g, int b, int texel, String message) {
        int dr = Math.abs(((texel >>> 24) & 0xFF) - r);
        int dg = Math.abs(((texel >>> 16) & 0xFF) - g);
        int db = Math.abs(((texel >>> 8) & 0xFF) - b);
        assertTrue(dr <= 3 && dg <= 3 && db <= 3, message + " (off by " + dr + "/" + dg + "/" + db
            + ", texel 0x" + Integer.toHexString(texel) + ")");
    }

    /** Two triangles in NDC whose pattern UVs span the whole 0..1 square. */
    private static VatMeshData uvSpanQuadMesh() {
        float[] positions = {
            -1f, -1f, 0f,  1f, -1f, 0f,  1f, 1f, 0f,
            -1f, -1f, 0f,  1f,  1f, 0f, -1f, 1f, 0f
        };
        float[] colors = new float[positions.length / 3 * 4];
        for (int i = 0; i < colors.length; i += 4) {
            colors[i] = 0.4f;
            colors[i + 1] = 0.2f;
            colors[i + 2] = 0.8f;
            colors[i + 3] = 1f;
        }
        int[] ids = new int[6 * VatFormat.INFLUENCES];
        float[] weights = new float[6 * VatFormat.INFLUENCES];
        for (int i = 0; i < 6; i++) weights[i * VatFormat.INFLUENCES] = 1f;
        float[] patternUvs = {0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f, 1f, 0f, 1f};
        float[] patternLocalUvs = {0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f, 1f, 0f, 1f};
        return new VatMeshData(positions, colors, ids, weights, null,
            new String[]{"bone"}, null, null, null, patternUvs, patternLocalUvs);
    }

    /** Reads one pixel as RGBA8888 packed into an int (R in bits 24..31). */
    private static int readPixel(int x, int y) {
        ByteBuffer pixel = BufferUtils.newByteBuffer(4);
        Gdx.gl.glReadPixels(x, y, 1, 1, GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE, pixel);
        return ((pixel.get(0) & 0xFF) << 24) | ((pixel.get(1) & 0xFF) << 16)
            | ((pixel.get(2) & 0xFF) << 8) | (pixel.get(3) & 0xFF);
    }

    /** What the GL thread measured for the half-painted mask. */
    private static final class MaskResult {
        int glError;
        int painted;
        int unpainted;
        Throwable failure;
    }

    private static final class Result {
        int glError;
        int pixel;
        Throwable failure;
    }
}

