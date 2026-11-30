package com.jb.rts.player;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.utils.Disposable;

import java.util.Locale;

/**
 * The mesh player's <b>background</b>: the colour the window is cleared with, plus an optional
 * <b>image drawn behind the meshes</b>.
 *
 * <p>The panel's <b>Background</b> block edits this object directly:</p>
 * <ul>
 *   <li>{@link #color()} is the <em>live</em> {@link Color} the colour picker edits — the screen
 *       passes it to {@link #clear(GL20)} on every frame, so a dragged picker recolours the window
 *       immediately (no callback, no re-upload).</li>
 *   <li>{@link #loadImage(String)} replaces the image (and disposes the previous one);
 *       {@link #clearImage()} removes it again, so the colour alone is the background.</li>
 *   <li>{@link #fit()} decides how the image is mapped onto the window — see {@link Fit}.</li>
 * </ul>
 *
 * <p><b>Drawing order matters:</b> {@link #clear(GL20)} then {@link #draw(Batch, float, float)}
 * then the meshes. The image is drawn in <b>screen space</b> with the screen's own {@link Batch},
 * whose projection is the pixel window (libGDX's {@code SpriteBatch} convention: {@code (0,0)} is
 * the bottom-left corner, y points up).</p>
 *
 * <p><b>No allocation while drawing:</b> the destination rectangle is a reused field, and the
 * placement maths is the pure static {@link #destination(Fit, float, float, float, float,
 * Rectangle)} — the part of this class a test can cover without an OpenGL context
 * ({@code ScreenBackgroundTest}), while {@code ScreenBackgroundGlTest} checks that the picture
 * really reaches the framebuffer.</p>
 */
public final class ScreenBackground implements Disposable {

    /** How the loaded image is mapped onto the window. */
    public enum Fit {
        /** Fills the window and keeps the image's aspect ratio — the overhanging sides are cropped. */
        COVER("Cover"),
        /** Shows the whole image and keeps its aspect ratio — the clear colour shows as bars. */
        FIT("Fit"),
        /** Stretches the image over the whole window, whatever its aspect ratio (may distort). */
        STRETCH("Stretch");

        private final String label;

        Fit(String label) {
            this.label = label;
        }

        /** Label of this mode in the panel's selector. */
        public String label() {
            return label;
        }
    }

    /**
     * The clear colour the player used before the background became editable — a near-black slate
     * that leaves the meshes readable. <b>Never mutate</b> (it is shared); {@link #color()} is the
     * instance the picker edits.
     */
    public static final Color DEFAULT_COLOR = new Color(0.10f, 0.11f, 0.12f, 1f);

    /**
     * Extensions a background picture may have (lower case, without the dot) — what the file
     * chooser offers and what a dropped file must end in to become the background instead of being
     * parsed as a mesh export.
     */
    private static final String[] EXTENSIONS = {"png", "jpg", "jpeg", "bmp"};

    /** Live clear colour, edited in place by the panel's colour picker. */
    private final Color color = new Color(DEFAULT_COLOR);

    /** Reused destination of the image, so drawing a frame allocates nothing. */
    private final Rectangle destination = new Rectangle();

    /** The image behind the meshes, or {@code null} while the colour alone is the background. */
    private Texture image;

    /** Path the current image was loaded from ({@code null} while there is none). */
    private String imagePath;

    private Fit fit = Fit.COVER;

    /**
     * The extensions a background picture may have, for the file chooser's filter.
     *
     * @return a copy, so a caller cannot change the list the player works with
     */
    public static String[] extensions() {
        return EXTENSIONS.clone();
    }

    /**
     * True when {@code path} names a picture (by its extension, case-insensitively). The screen
     * uses it to route a file dropped onto the window: a picture becomes the background, anything
     * else is opened as a mesh export.
     *
     * @param path the path to test ({@code null}/blank is not a picture)
     */
    public static boolean isImagePath(String path) {
        if (path == null || path.isBlank()) return false;
        String name = MeshFileResolver.shortName(path).toLowerCase(Locale.ROOT);
        for (String extension : EXTENSIONS) {
            if (name.endsWith("." + extension)) return true;
        }
        return false;
    }

    /** The live clear colour (the instance the colour picker edits in place). */
    public Color color() {
        return color;
    }

    /** Restores {@link #DEFAULT_COLOR} in place — API for a screen, the panel has no button for it. */
    public void resetColor() {
        color.set(DEFAULT_COLOR);
    }

    /**
     * Clears the window with {@link #color()} — call it once per frame, before the meshes, so the
     * background image (drawn on top of the cleared frame) shows through its transparent texels and
     * letterbox bars.
     *
     * @param gl the GL interface of the running application (usually {@code Gdx.gl})
     */
    public void clear(GL20 gl) {
        if (gl == null) return;
        gl.glClearColor(color.r, color.g, color.b, color.a);
        gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
    }

    /** True while an image is loaded (and {@link #draw} paints it). */
    public boolean hasImage() {
        return image != null;
    }

    /** Path of the loaded image, or {@code null} while there is none. */
    public String imagePath() {
        return imagePath;
    }

    /** File name of the image for the panel's note line, or {@code null} while there is none. */
    public String imageLabel() {
        return imagePath == null ? null : MeshFileResolver.shortName(imagePath);
    }

    /** The current image-fit mode (never {@code null}). */
    public Fit fit() {
        return fit;
    }

    /** Selects the image-fit mode; {@code null} falls back to {@link Fit#COVER}. */
    public void setFit(Fit fit) {
        this.fit = fit != null ? fit : Fit.COVER;
    }

    /**
     * Loads a background image and replaces the current one. The previous image is disposed only
     * after the new one decoded successfully, so a failed {@code Load image…} keeps the background
     * the user already had.
     *
     * @param path absolute path of the image (a path relative to the working directory or the class
     *             path is accepted too, see {@link MeshFileResolver#handleFor(String)})
     * @return {@code null} on success, otherwise a message for the panel's status line
     */
    public String loadImage(String path) {
        if (path == null || path.isBlank()) return "No file selected.";
        FileHandle file;
        Texture loaded;
        try {
            file = MeshFileResolver.handleFor(path);
            if (!file.exists()) {
                return "File not found: " + MeshFileResolver.shortName(path);
            }
            loaded = new Texture(file);
            // Linear filtering: the image is scaled to the window on every resize.
            loaded.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        } catch (RuntimeException e) {
            return fail(path, e);
        }
        clearImage();
        image = loaded;
        imagePath = path;
        return null;
    }

    /** Removes (and disposes) the background image; the clear colour remains. */
    public void clearImage() {
        if (image != null) {
            image.dispose();
            image = null;
        }
        imagePath = null;
    }

    /**
     * Draws the background image over the whole window in screen space, honouring {@link #fit()}.
     * A no-op while no image is loaded; does its own {@code begin()}/{@code end()}.
     *
     * @param batch the screen's batch (must not be inside a begin/end block)
     * @param viewW window width in pixels
     * @param viewH window height in pixels
     */
    public void draw(Batch batch, float viewW, float viewH) {
        if (batch == null || image == null) return;
        destination(fit, image.getWidth(), image.getHeight(), viewW, viewH, destination);
        batch.begin();
        try {
            batch.draw(image, destination.x, destination.y, destination.width, destination.height);
        } finally {
            // Even a throw must leave the batch closed, otherwise the next frame's begin() fails.
            batch.end();
        }
    }

    /**
     * Computes where an image of {@code imageW}×{@code imageH} lands in a {@code viewW}×{@code
     * viewH} window — the <b>pure</b> part of the background (test-covered without a window).
     *
     * <p>{@link Fit#COVER} scales so the view is completely covered (the scaled image may be
     * larger than the view and is centred, so it overhangs on two sides), {@link Fit#FIT} scales so
     * the whole image is visible (the rectangle is centred and may be smaller than the view) and
     * {@link Fit#STRETCH} ignores the aspect ratio. A degenerate size (image or view of zero)
     * yields the full view instead of {@code NaN}.</p>
     *
     * @param fit    the fit mode ({@code null} is treated as {@link Fit#COVER})
     * @param imageW image width, in pixels
     * @param imageH image height, in pixels
     * @param viewW  window width, in pixels
     * @param viewH  window height, in pixels
     * @param out    rectangle to fill (a new one is allocated only when {@code null})
     * @return {@code out} (or the new rectangle), holding the image's screen rectangle
     */
    public static Rectangle destination(Fit fit, float imageW, float imageH, float viewW,
                                        float viewH, Rectangle out) {
        Rectangle rect = out != null ? out : new Rectangle();
        if (!(imageW > 0f) || !(imageH > 0f) || !(viewW > 0f) || !(viewH > 0f)) {
            rect.set(0f, 0f, Math.max(viewW, 0f), Math.max(viewH, 0f));
            return rect;
        }
        Fit mode = fit != null ? fit : Fit.COVER;
        if (mode == Fit.STRETCH) {
            rect.set(0f, 0f, viewW, viewH);
            return rect;
        }
        float scaleX = viewW / imageW;
        float scaleY = viewH / imageH;
        float scale = mode == Fit.FIT ? Math.min(scaleX, scaleY) : Math.max(scaleX, scaleY);
        float width = imageW * scale;
        float height = imageH * scale;
        // Centred, so the overhang (COVER) or the bars (FIT) are symmetric.
        rect.set((viewW - width) * 0.5f, (viewH - height) * 0.5f, width, height);
        return rect;
    }

    /** Frees the image texture (the clear colour needs no native resource). */
    @Override
    public void dispose() {
        clearImage();
    }

    /** Logs the failure and turns it into a one-line status message. */
    private static String fail(String path, RuntimeException e) {
        if (Gdx.app != null) {
            Gdx.app.error("ScreenBackground", "Failed to load background image: " + path, e);
        }
        String name = MeshFileResolver.shortName(path);
        String reason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        return "Could not read '" + name + "': " + reason;
    }
}
