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
import com.jb.rts.mesh.pattern.InkSetInfo;
import com.jb.rts.mesh.vat.VatAnimationData;
import com.jb.rts.mesh.vat.VatFormat;
import com.jb.rts.mesh.vat.VatInkAssets;
import com.jb.rts.mesh.vat.VatInstancedMesh;
import com.jb.rts.mesh.vat.VatMeshData;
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
 * End-to-end guard for the version-16 comic ink outline: the baked distance/arc map, its stable
 * instance-mask bit and the ink palette are wired through the real GL program.
 *
 * <p>Headless tests prove the metadata and the shader text; this one proves that a line actually
 * paints. A tiny synthetic map is written into a temporary directory, loaded through
 * {@link VatInkAssets}, and one fullscreen quad is drawn with the outline bit enabled — the frame
 * must show the ink colour instead of the mesh colour.</p>
 *
 * <p><b>Opt-in</b>: {@code ./gradlew :player:test -Panimesh.gl=true}.</p>
 */
@EnabledIfSystemProperty(named = "animesh.gl", matches = "true")
class VatInkGlTest {

    private static final int VIEWPORT = 64;
    private static final Matrix4 IDENTITY = new Matrix4();

    /** Base colour of the fixture quad, used to detect "no ink". */
    private static final int BASE_R = 0x66;
    private static final int BASE_G = 0x33;
    private static final int BASE_B = 0xCC;

    /**
     * A map texel whose distance decodes to {@code 0} (the authored stroke centre) and whose arc
     * length is {@code 0}. R:G = distance, B:A = arc length, both 16-bit big-endian.
     */
    private static final int STROKE_TEXEL = 0xFF000000;

    /** A map texel at the far end of the distance range: no line there. */
    private static final int FAR_TEXEL = 0xFFFFFFFF;

    @Test
    void inkMapPaintsTheAuthoredStroke(@TempDir File dir) throws Exception {
        writeInkPng(new File(dir, InkSetInfo.DEFAULT_MAP_FILE), STROKE_TEXEL);
        Result result = render(dir, solidInk(-1, 1f, 0f, 0f), null, 0);
        assertEquals(GL20.GL_NO_ERROR, result.glError, "the ink pass must leave no GL error");
        assertNear(0xFF, 0x00, 0x00, result.pixel, "the stroke must paint the authored colour");
    }

    @Test
    void inkBitGatesTheOutlinePerInstance(@TempDir File dir) throws Exception {
        writeInkPng(new File(dir, InkSetInfo.DEFAULT_MAP_FILE), STROKE_TEXEL);
        Result result = render(dir, solidInk(-1, 1f, 0f, 0f), null, 0, 0b0);
        assertNear(BASE_R, BASE_G, BASE_B, result.pixel,
            "an instance without the ink bit must keep the base colour");
    }

    @Test
    void farDistanceTexelsDrawNothing(@TempDir File dir) throws Exception {
        writeInkPng(new File(dir, InkSetInfo.DEFAULT_MAP_FILE), FAR_TEXEL);
        Result result = render(dir, solidInk(-1, 1f, 0f, 0f), null, 0);
        assertNear(BASE_R, BASE_G, BASE_B, result.pixel,
            "a texel at distanceRange is outside halfWidth and must not paint");
    }

    @Test
    void inkPaletteIndexRecoloursTheOutline(@TempDir File dir) throws Exception {
        writeInkPng(new File(dir, InkSetInfo.DEFAULT_MAP_FILE), STROKE_TEXEL);
        ColorPalette authored = new ColorPalette();
        authored.addColor("ink", 1f, 0f, 0f, 1f);
        authored.addColor("team", 0f, 1f, 0f, 1f);
        ColorPalette teamRow = new ColorPalette();
        teamRow.addColor("ink-red", 1f, 0f, 0f, 1f);
        teamRow.addColor("team-green", 0f, 1f, 0f, 1f);
        Result result = render(dir, solidInk(1, 0.1f, 0.1f, 0.1f), authored, 1, -1, teamRow);
        assertNear(0x00, 0xFF, 0x00, result.pixel,
            "palette row 1 must recolour the palette-indexed outline without a re-bake");
    }

    /**
     * A solid outline whose map texel decodes to distance {@code 0} and arc {@code 0}: every
     * fragment of the fixture quad is inside {@code halfWidth} of the stroke.
     */
    private static InkSetInfo solidInk(int paletteIndex, float r, float g, float b) {
        // The last four components (mapRect, vertices, islands, objects) belong to the version-17
        // bake data; the fixture drives the outline from the map file alone, exactly like the
        // library's own InkSetInfoTest does.
        return new InkSetInfo(0, true, "manual", 1f, 0.02f, false, 0f, 1f,
            r, g, b, 1f, paletteIndex, InkSetInfo.MOTIF_SOLID, 24f,
            InkSetInfo.DEFAULT_MAP_FILE, 32, 1f, 1f, null, null, null, null);
    }

    /** Renders with the mask {@link VatInstancedMesh#setInkAssets} leaves behind (ink bit set). */
    private static Result render(File dir, InkSetInfo info, ColorPalette palette, int paletteRow) {
        return render(dir, info, palette, paletteRow, -1, null);
    }

    /** Renders with an explicit per-instance mask ({@code -1} = keep the batch default). */
    private static Result render(File dir, InkSetInfo info, ColorPalette palette, int paletteRow,
                                 int mask) {
        return render(dir, info, palette, paletteRow, mask, null);
    }

    /** Opens a hidden GL 3.3 window, draws the quad once and keeps the centre pixel. */
    private static Result render(File dir, InkSetInfo info, ColorPalette palette, int paletteRow,
                                 int mask, ColorPalette alternateRow) {
        Result result = new Result();
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setTitle("VAT ink test");
        config.setWindowedMode(VIEWPORT, VIEWPORT);
        config.setInitialVisible(false);
        config.setOpenGLEmulation(GLEmulation.GL30, 3, 3);
        config.useVsync(false);
        config.setForegroundFPS(0);

        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    measure(result, dir, info, palette, paletteRow, mask, alternateRow);
                } catch (Throwable t) {
                    result.failure = t;
                } finally {
                    Gdx.app.exit();
                }
            }
        }, config);

        if (result.failure != null) throw new AssertionError("GL run failed", result.failure);
        return result;
    }

    private static void measure(Result result, File dir, InkSetInfo info, ColorPalette palette,
                                int paletteRow, int mask, ColorPalette alternateRow) {
        VatInkAssets assets = VatInkAssets.load(info, new FileHandle(dir), palette);
        VatInstancedMesh batch = new VatInstancedMesh(quadMesh(), identityAnimation(), 1);
        try {
            while (Gdx.gl.glGetError() != GL20.GL_NO_ERROR) { /* drain */ }
            int width = Gdx.graphics.getBackBufferWidth();
            int height = Gdx.graphics.getBackBufferHeight();
            Gdx.gl.glViewport(0, 0, width, height);
            Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
            if (alternateRow != null) assets.updatePalette(1, alternateRow);
            batch.setInkAssets(assets);
            batch.setDefaultPaletteRow(paletteRow);
            if (mask >= 0) batch.setDefaultPatternMask(mask);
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
            colors[i] = BASE_R / 255f;
            colors[i + 1] = BASE_G / 255f;
            colors[i + 2] = BASE_B / 255f;
            colors[i + 3] = 1f;
        }
        int[] ids = new int[6 * VatFormat.INFLUENCES];
        float[] weights = new float[6 * VatFormat.INFLUENCES];
        for (int i = 0; i < 6; i++) weights[i * VatFormat.INFLUENCES] = 1f;
        // The ink map is sampled in pattern UV space, so the fixture needs that channel.
        float[] patternUvs = new float[6 * VatFormat.PATTERN_FLOATS_PER_VERTEX];
        for (int i = 0; i < patternUvs.length; i++) patternUvs[i] = 0.5f;
        return new VatMeshData(positions, colors, ids, weights, null,
            new String[]{"bone"}, null, null, null, patternUvs);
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

    private static void assertNear(int r, int g, int b, int texel, String message) {
        int dr = Math.abs(((texel >>> 24) & 0xFF) - r);
        int dg = Math.abs(((texel >>> 16) & 0xFF) - g);
        int db = Math.abs(((texel >>> 8) & 0xFF) - b);
        assertTrue(dr <= 3 && dg <= 3 && db <= 3, message + " (off by " + dr + "/" + dg + "/" + db
            + ", texel 0x" + Integer.toHexString(texel) + ")");
    }

    /** Writes a 2x2 RGBA map whose texels carry the packed 16-bit distance/arc values. */
    private static void writeInkPng(File file, int texel) throws Exception {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) image.setRGB(x, y, texel);
        }
        if (!ImageIO.write(image, "png", file)) {
            throw new IllegalStateException("PNG writer is unavailable");
        }
    }

    /** What the GL thread measured. */
    private static final class Result {
        int glError;
        int pixel;
        Throwable failure;
    }
}


