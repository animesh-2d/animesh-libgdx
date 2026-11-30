package com.jb.rts.player;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration.GLEmulation;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.utils.BufferUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.File;
import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end guard for the player's <b>background</b>: the loaded picture must land on the screen
 * behind the meshes, and the clear colour must fill whatever the picture does not cover.
 *
 * <p>This is the one place the background needs a real OpenGL context — the failure it guards is a
 * <b>missing or misplaced draw</b> (a texture that never reaches the framebuffer, or a clear colour
 * that is no longer applied). The test writes a picture with a {@link Pixmap}, loads it through
 * {@link ScreenBackground#loadImage(String)}, draws it the way the screen does
 * ({@link ScreenBackground#clear} + {@link ScreenBackground#draw}) and reads texels back.</p>
 *
 * <p><b>Opt-in</b>, because it opens a (hidden) window:
 * {@code ./gradlew :player:test -Panimesh.gl=true}. Plain {@code ./gradlew build} skips it, so a
 * headless CI never needs a display.</p>
 */
@EnabledIfSystemProperty(named = "animesh.gl", matches = "true")
class ScreenBackgroundGlTest {

    /** Window for the draw: any landscape shape leaves side bars around the portrait picture. */
    private static final int VIEWPORT = 64;

    /**
     * Size of the picture written for the test — <b>taller than wide</b>, so {@link
     * ScreenBackground.Fit#FIT} leaves bars at the left and right of any normal (landscape) window,
     * independent of the exact window size the backend grants.
     */
    private static final int IMAGE_W = 16;
    private static final int IMAGE_H = 32;

    /** Colour of the picture file: unmistakable green. */
    private static final Color IMAGE_COLOR = new Color(0f, 1f, 0f, 1f);

    /** Colour of the clear (the background's live colour): unmistakable red. */
    private static final Color CLEAR_COLOR = new Color(1f, 0f, 0f, 1f);

    /** What the GL thread measured, so the assertions can run on the test thread. */
    private static final class Result {
        String loadError;
        boolean hasImage;
        String label;
        int coverCentre;
        int fitCentre;
        int fitLeft;
        int fitRight;
        boolean survivedFailedLoad;
        String diagnostics = "";
        Throwable failure;
    }

    @Test
    void aLoadedPictureIsDrawnBehindTheSceneAndFallsBackToTheClearColour() throws Exception {
        File picture = File.createTempFile("animesh-background", ".png");
        Result result = new Result();
        try {
            runOnGlThread(picture, result);
        } finally {
            if (!picture.delete()) picture.deleteOnExit();
        }

        if (result.failure != null) throw new AssertionError("GL run failed", result.failure);
        assertNull(result.loadError, "loadImage() must load the picture: " + result.loadError);
        assertTrue(result.hasImage, "the background must report the loaded picture");
        assertNotNull(result.label, "the panel's note line needs a file name");
        assertTrue(result.label.startsWith("animesh-background"),
            "the note line must show the file name, was '" + result.label + "'");
        assertTrue(result.survivedFailedLoad,
            "a failed Load image… must keep the picture the user already had");

        assertRgb(0, 255, 0, result.coverCentre,
            "Cover must paint the picture in the middle of the window", result.diagnostics);
        assertRgb(0, 255, 0, result.fitCentre,
            "Fit must paint the picture in the middle of the window as well", result.diagnostics);
        assertRgb(255, 0, 0, result.fitLeft,
            "the bar left of a Fit picture must show the clear colour", result.diagnostics);
        assertRgb(255, 0, 0, result.fitRight,
            "the bar right of a Fit picture must show the clear colour", result.diagnostics);
    }

    /**
     * Writes a small picture in {@link #IMAGE_COLOR}.
     *
     * <p>Runs on the GL thread: {@link Pixmap} needs libGDX's natives, which the running
     * application loads.</p>
     */
    private static void writePicture(File file) {
        Pixmap pixmap = new Pixmap(IMAGE_W, IMAGE_H, Pixmap.Format.RGBA8888);
        try {
            pixmap.setColor(IMAGE_COLOR);
            pixmap.fill();
            PixmapIO.writePNG(new FileHandle(file), pixmap);
        } finally {
            pixmap.dispose();
        }
    }

    /** Opens the hidden window, measures on its GL thread and blocks until it closed. */
    private static void runOnGlThread(File picture, Result result) {
        String path = picture.getAbsolutePath();
        Lwjgl3ApplicationConfiguration config = new Lwjgl3ApplicationConfiguration();
        config.setTitle("Screen background test");
        config.setWindowedMode(VIEWPORT, VIEWPORT);
        config.setInitialVisible(false);
        config.setOpenGLEmulation(GLEmulation.GL30, 3, 3);
        config.useVsync(false);
        config.setForegroundFPS(0);

        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    writePicture(picture);
                    measure(path, result);
                } catch (Throwable t) {
                    result.failure = t;
                } finally {
                    Gdx.app.exit();
                }
            }
        }, config);
    }

    /** Loads, draws and reads back — all on the GL thread. */
    private static void measure(String path, Result result) {
        ScreenBackground background = new ScreenBackground();
        background.color().set(CLEAR_COLOR);
        SpriteBatch batch = new SpriteBatch();
        try {
            result.loadError = background.loadImage(path);
            result.hasImage = background.hasImage();
            result.label = background.imageLabel();
            result.diagnostics = "window=" + Gdx.graphics.getBackBufferWidth() + "x"
                + Gdx.graphics.getBackBufferHeight();

            // The picture is portrait and the window is landscape/square, so Fit leaves bars on the
            // left and right; the samples are edge columns, which are a bar whatever the exact size.
            int width = Gdx.graphics.getBackBufferWidth();
            int height = Gdx.graphics.getBackBufferHeight();
            int midY = height / 2;
            result.coverCentre = drawAndRead(background, batch, ScreenBackground.Fit.COVER,
                width / 2, midY);
            result.fitCentre = drawAndRead(background, batch, ScreenBackground.Fit.FIT,
                width / 2, midY);
            result.fitLeft = drawAndRead(background, batch, ScreenBackground.Fit.FIT, 0, midY);
            result.fitRight = drawAndRead(background, batch, ScreenBackground.Fit.FIT,
                width - 1, midY);

            // A second, failing load must not throw the working picture away.
            background.loadImage(path + ".does-not-exist.png");
            result.survivedFailedLoad = background.hasImage();
        } finally {
            batch.dispose();
            background.dispose();
        }
    }

    /** Clears + draws the background in {@code fit} mode and reads one texel at ({@code x}, {@code y}). */
    private static int drawAndRead(ScreenBackground background, SpriteBatch batch,
                                   ScreenBackground.Fit fit, int x, int y) {
        background.setFit(fit);
        int width = Gdx.graphics.getBackBufferWidth();
        int height = Gdx.graphics.getBackBufferHeight();
        Gdx.gl.glViewport(0, 0, width, height);
        // The screen's convention: the batch's projection is the pixel window, y up.
        batch.getProjectionMatrix().setToOrtho2D(0, 0, width, height);

        background.clear(Gdx.gl);
        background.draw(batch, width, height);

        ByteBuffer texel = BufferUtils.newByteBuffer(4);
        Gdx.gl.glReadPixels(x, y, 1, 1, GL20.GL_RGBA, GL20.GL_UNSIGNED_BYTE, texel);
        return rgba(texel.get(0) & 0xFF, texel.get(1) & 0xFF,
            texel.get(2) & 0xFF, texel.get(3) & 0xFF);
    }

    /** Packs a read-back texel into one comparable int (RGBA8888 order). */
    private static int rgba(int r, int g, int b, int a) {
        return (r << 24) | (g << 16) | (b << 8) | a;
    }

    /**
     * Asserts the RGB channels of a read-back texel.
     *
     * <p>The alpha channel is ignored on purpose (the window's framebuffer alpha is not part of this
     * feature) and a one-step tolerance covers GL dithering.</p>
     */
    private static void assertRgb(int r, int g, int b, int texel, String message, String diagnostics) {
        assertEquals(r, (texel >> 24) & 0xFF, 1, message + " (red) — " + diagnostics);
        assertEquals(g, (texel >> 16) & 0xFF, 1, message + " (green) — " + diagnostics);
        assertEquals(b, (texel >> 8) & 0xFF, 1, message + " (blue) — " + diagnostics);
    }
}
