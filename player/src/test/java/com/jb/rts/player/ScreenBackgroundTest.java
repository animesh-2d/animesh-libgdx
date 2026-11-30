package com.jb.rts.player;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Rectangle;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the player's <b>background</b> ({@link ScreenBackground}): the placement maths of the
 * loaded picture and the fact that the colour is a <em>live</em>, per-instance value.
 *
 * <p>Everything here needs no OpenGL context: {@link ScreenBackground#destination} is the pure
 * mapping the screen draws with, and the colour API is a plain {@link Color}. Loading a texture is
 * not covered — that only a GL run can do ({@code VatPaletteGlTest} is the module's GL test).</p>
 */
class ScreenBackgroundTest {

    /** An image and a window of different aspect ratios, so every fit mode differs. */
    private static final float IMAGE_W = 200f;
    private static final float IMAGE_H = 100f;
    private static final float VIEW_W = 100f;
    private static final float VIEW_H = 100f;

    @Test
    void coverFillsTheViewAndKeepsTheAspectRatio() {
        Rectangle r = ScreenBackground.destination(
            ScreenBackground.Fit.COVER, IMAGE_W, IMAGE_H, VIEW_W, VIEW_H, null);

        // scale = max(100/200, 100/100) = 1 -> the image is drawn at its own size, centred
        assertEquals(200f, r.width, 1e-4f);
        assertEquals(100f, r.height, 1e-4f);
        assertEquals(-50f, r.x, 1e-4f, "the overhanging sides are cropped symmetrically");
        assertEquals(0f, r.y, 1e-4f);
        assertTrue(r.width >= VIEW_W && r.height >= VIEW_H, "cover must not leave a gap");
    }

    @Test
    void fitShowsTheWholeImageAndKeepsTheAspectRatio() {
        Rectangle r = ScreenBackground.destination(
            ScreenBackground.Fit.FIT, IMAGE_W, IMAGE_H, VIEW_W, VIEW_H, null);

        // scale = min(0.5, 1) = 0.5 -> the whole image, letterboxed above and below
        assertEquals(100f, r.width, 1e-4f);
        assertEquals(50f, r.height, 1e-4f);
        assertEquals(0f, r.x, 1e-4f);
        assertEquals(25f, r.y, 1e-4f, "the bars are symmetric");
        assertTrue(r.width <= VIEW_W && r.height <= VIEW_H, "fit must not crop the image");
    }

    @Test
    void stretchCoversTheViewAndIgnoresTheAspectRatio() {
        Rectangle r = ScreenBackground.destination(
            ScreenBackground.Fit.STRETCH, IMAGE_W, IMAGE_H, VIEW_W, VIEW_H, null);

        assertEquals(0f, r.x, 1e-4f);
        assertEquals(0f, r.y, 1e-4f);
        assertEquals(VIEW_W, r.width, 1e-4f);
        assertEquals(VIEW_H, r.height, 1e-4f);
    }

    @Test
    void aMissingFitModeFallsBackToCover() {
        Rectangle r = ScreenBackground.destination(null, IMAGE_W, IMAGE_H, VIEW_W, VIEW_H, null);

        assertEquals(ScreenBackground.destination(ScreenBackground.Fit.COVER,
            IMAGE_W, IMAGE_H, VIEW_W, VIEW_H, null), r);
    }

    @Test
    void degenerateSizesYieldTheWholeViewInsteadOfNaN() {
        Rectangle r = ScreenBackground.destination(
            ScreenBackground.Fit.COVER, 0f, 0f, VIEW_W, VIEW_H, null);

        assertEquals(VIEW_W, r.width, 1e-4f);
        assertEquals(VIEW_H, r.height, 1e-4f);
        assertEquals(0f, r.x, 1e-4f);
        assertEquals(0f, r.y, 1e-4f);
        assertFalse(Float.isNaN(r.x) || Float.isNaN(r.width), "a zero-sized image must not produce NaN");
    }

    @Test
    void theDestinationRectangleIsReused() {
        Rectangle buffer = new Rectangle();

        Rectangle result = ScreenBackground.destination(
            ScreenBackground.Fit.FIT, IMAGE_W, IMAGE_H, VIEW_W, VIEW_H, buffer);

        assertSame(buffer, result, "drawing a frame must not allocate a rectangle");
    }

    @Test
    void theDefaultBackgroundIsTheSlateColourAndCover() {
        ScreenBackground background = new ScreenBackground();

        assertColor(ScreenBackground.DEFAULT_COLOR, background.color());
        assertEquals(ScreenBackground.Fit.COVER, background.fit());
        assertFalse(background.hasImage(), "a fresh background has no image");
        assertNull(background.imagePath());
        assertNull(background.imageLabel());
    }

    @Test
    void thePickerEditsTheLiveColourWithoutTouchingTheSharedDefault() {
        ScreenBackground background = new ScreenBackground();
        Color live = background.color();

        live.r = 0.4f;
        live.g = 0.5f;
        live.b = 0.6f;

        assertSame(live, background.color(), "color() must hand out the same instance every frame");
        assertEquals(0.4f, background.color().r, 1e-6f);
        assertEquals(0.10f, ScreenBackground.DEFAULT_COLOR.r, 1e-6f,
            "editing the background must not mutate the shared DEFAULT_COLOR");

        background.resetColor();
        assertColor(ScreenBackground.DEFAULT_COLOR, background.color());
    }

    @Test
    void theFitModeLabelsAreTheSelectorTexts() {
        assertEquals("Cover", ScreenBackground.Fit.COVER.label());
        assertEquals("Fit", ScreenBackground.Fit.FIT.label());
        assertEquals("Stretch", ScreenBackground.Fit.STRETCH.label());
        // The panel builds its selector from values(), so that order is what the user sees.
        assertEquals(ScreenBackground.Fit.COVER, ScreenBackground.Fit.values()[0]);
    }

    @Test
    void aNullFitModeIsIgnored() {
        ScreenBackground background = new ScreenBackground();
        background.setFit(ScreenBackground.Fit.STRETCH);

        background.setFit(null);

        assertEquals(ScreenBackground.Fit.COVER, background.fit());
    }

    /** Compares the four components (libGDX's {@code Color} packs them, this names the failure). */
    private static void assertColor(Color expected, Color actual) {
        assertEquals(expected.r, actual.r, 1e-6f, "red");
        assertEquals(expected.g, actual.g, 1e-6f, "green");
        assertEquals(expected.b, actual.b, 1e-6f, "blue");
        assertEquals(expected.a, actual.a, 1e-6f, "alpha");
    }
}
