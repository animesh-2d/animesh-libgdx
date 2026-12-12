package com.jb.rts.player;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration.GLEmulation;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.BufferUtils;
import com.jb.rts.mesh.blend.BlendableMesh;
import com.jb.rts.mesh.blend.ColorPalette;
import com.jb.rts.mesh.vat.VatInstancedMesh;
import com.jb.rts.mesh.vat.VatPoseBaker;
import com.jb.rts.mesh.vat.VatShaders;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.IntPredicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end guard for the VAT shader's <b>diagnostic body mask</b>
 * ({@link VatInstancedMesh#setDebugPattern(int)}).
 *
 * <p>A headless test can only check the GLSL text; what it cannot see is the classic silent
 * failure of a uniform that is declared but never uploaded (or renamed), which leaves the mask
 * invisible without any error. So this test draws one quad that fills the viewport and reads the
 * frame buffer back in three modes:</p>
 *
 * <ul>
 *   <li>{@code PATTERN_OFF} — every pixel must still be the plain Gouraud colour (the mask must be
 *       a no-op, otherwise it would silently tint every mesh in the game).</li>
 *   <li>{@code PATTERN_NEUTRAL} — the veins must <b>darken</b> part of the body and never brighten
 *       anything.</li>
 *   <li>{@code PATTERN_OWNED} — the veins must be painted in the boosted solar gold, and they must
 *       cover no more area than the neutral mask did (same mask, different paint).</li>
 * </ul>
 *
 * <p><b>Opt-in</b>, because it opens a (hidden) window:
 * {@code ./gradlew :player:test -Panimesh.gl=true}. Plain {@code ./gradlew build} skips it.</p>
 */
@EnabledIfSystemProperty(named = "animesh.gl", matches = "true")
class VatDiagnosticPatternGlTest {

    /** Requested viewport; the back buffer size is used if the OS scales it. */
    private static final int VIEWPORT = 128;

    /** Projection used by every draw: the quad is authored directly in NDC. */
    private static final Matrix4 IDENTITY = new Matrix4();

    /** Bind-pose colour of the quad (violet 0.4 / 0.2 / 0.8) in 8-bit channels. */
    private static final int BASE_R = 102;
    private static final int BASE_G = 51;
    private static final int BASE_B = 204;

    /** One read-back frame, RGBA8888 packed per pixel. */
    private record Frame(int[] pixels) {}

    /** What the GL thread measured, so the assertions can run on the test thread. */
    private static final class Result {
        Frame off;
        Frame neutral;
        Frame owned;
        int glError;
        Throwable failure;
    }


    @Test
    void diagnosticMaskPaintsTheBindPoseAndOffIsANoOp() {
        Result result = new Result();

        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setTitle("VAT diagnostic mask test");
        config.setWindowedMode(VIEWPORT, VIEWPORT);
        config.setInitialVisible(false);   // offscreen: no window flashes up during a build
        config.setOpenGLEmulation(GLEmulation.GL30, 3, 3);
        config.useVsync(false);
        config.setForegroundFPS(0);

        // Blocks until the adapter calls Gdx.app.exit().
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    measure(result);
                } catch (Throwable t) {
                    result.failure = t;
                } finally {
                    Gdx.app.exit();
                }
            }
        }, config);

        if (result.failure != null) throw new AssertionError("GL run failed", result.failure);
        assertEquals(GL20.GL_NO_ERROR, result.glError,
            "the mask modes must not leave a GL error behind (0x"
                + Integer.toHexString(result.glError) + ")");

        int total = result.off.pixels().length;

        // 1. Off: the mesh keeps its exact Gouraud colour everywhere.
        assertEquals(0, count(result.off, p -> !near(p, BASE_R, BASE_G, BASE_B, 2)),
            "PATTERN_OFF must leave every pixel untouched");

        // 2. Neutral: the veins darken their part of the body, nothing gets brighter.
        int darkened = count(result.neutral, p -> channel(p, 24) < BASE_R - 8);
        assertTrue(darkened > total / 200,
            "the neutral preview must darken the vein mask (darkened " + darkened + " of "
                + total + ")");
        assertEquals(0, count(result.neutral, p -> channel(p, 24) > BASE_R + 2),
            "the neutral preview must never brighten a pixel");
        assertTrue(darkened < total / 2,
            "the marking must stay on part of the body, not cover the whole mesh");

        // 3. Owned: the same mask, painted in the boosted team colour.
        int gold = count(result.owned, VatDiagnosticPatternGlTest::isSolarGold);
        assertTrue(gold > total / 1000,
            "the owned preview must paint the veins in the team colour (gold " + gold + " of "
                + total + ")");
        assertTrue(gold <= darkened,
            "the owned mask must be the same (or a subset of the) region the neutral mask darkened"
                + " — gold " + gold + ", darkened " + darkened);
    }


    /** Draws the three modes on the GL thread. */
    private static void measure(Result result) {
        ColorPalette palette = new ColorPalette();
        palette.addColor("violet", 0.4f, 0.2f, 0.8f, 1f);

        // Two triangles covering the NDC square. The bind pose spans exactly -1..1 on both axes,
        // so the batch normalises it to uv 0..1 and the quad is the "body" of the mask test.
        float[] positions = {
            -1f, -1f, 0f,    1f, -1f, 0f,    1f, 1f, 0f,
            -1f, -1f, 0f,    1f,  1f, 0f,   -1f, 1f, 0f
        };
        BlendableMesh pose = new BlendableMesh("quad_pose_0", positions,
            new float[positions.length], new int[]{0, 0, 0, 0, 0, 0},
            new short[]{0, 1, 2, 3, 4, 5}, "quad", "pose", 0);

        VatPoseBaker.Result baked = VatPoseBaker.bake("quad_pose", List.of(pose), palette);
        VatInstancedMesh batch = new VatInstancedMesh(baked.mesh(), baked.animation(), 1);
        try {
            // Drop errors left behind by earlier GL work, so the final check is meaningful.
            while (Gdx.gl.glGetError() != GL20.GL_NO_ERROR) { /* drain */ }

            result.off = draw(batch, VatShaders.PATTERN_OFF);
            result.neutral = draw(batch, VatShaders.PATTERN_NEUTRAL);
            result.owned = draw(batch, VatShaders.PATTERN_OWNED);
            result.glError = Gdx.gl.glGetError();
        } finally {
            batch.dispose();
        }
    }

    /** Sets the mask mode, draws the single quad and reads the whole frame buffer back. */
    private static Frame draw(VatInstancedMesh batch, int mode) {
        int width = Gdx.graphics.getBackBufferWidth();
        int height = Gdx.graphics.getBackBufferHeight();
        Gdx.gl.glViewport(0, 0, width, height);
        Gdx.gl.glClearColor(0f, 0f, 0f, 1f);
        Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);

        batch.setDebugPattern(mode);
        batch.begin();
        batch.add(0f, 0f, 0f, 0f, 1f, 1f, 1f, 1f, 1f, 1f);
        batch.render(IDENTITY);

        ByteBuffer pixels = BufferUtils.newByteBuffer(width * height * 4);
        Gdx.gl.glReadPixels(0, 0, width, height,
            GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE, pixels);
        int[] packed = new int[width * height];
        for (int i = 0; i < packed.length; i++) {
            int o = i * 4;
            packed[i] = ((pixels.get(o) & 0xFF) << 24) | ((pixels.get(o + 1) & 0xFF) << 16)
                | ((pixels.get(o + 2) & 0xFF) << 8) | (pixels.get(o + 3) & 0xFF);
        }
        return new Frame(packed);
    }

    /** One 8-bit channel of a packed RGBA8888 pixel. */
    private static int channel(int texel, int shift) {
        return (texel >> shift) & 0xFF;
    }

    /** True when the RGB channels are within {@code tolerance} of the given colour. */
    private static boolean near(int texel, int r, int g, int b, int tolerance) {
        return Math.abs(channel(texel, 24) - r) <= tolerance
            && Math.abs(channel(texel, 16) - g) <= tolerance
            && Math.abs(channel(texel, 8) - b) <= tolerance;
    }

    /** Solar gold {@code #FFB830} boosted by 1.25 and clamped: (255, 229, 60). */
    private static boolean isSolarGold(int texel) {
        return channel(texel, 24) >= 230
            && channel(texel, 16) >= 190
            && channel(texel, 8) <= 120;
    }

    private static int count(Frame frame, IntPredicate predicate) {
        int n = 0;
        for (int texel : frame.pixels()) {
            if (predicate.test(texel)) n++;
        }
        return n;
    }
}
