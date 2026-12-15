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

    private static final class Result {
        int glError;
        int pixel;
        Throwable failure;
    }
}
