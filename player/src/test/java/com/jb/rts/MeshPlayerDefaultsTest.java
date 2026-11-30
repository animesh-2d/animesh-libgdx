package com.jb.rts;

import com.jb.rts.player.ScreenBackground;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the <b>startup defaults</b> of the mesh player and its <b>background image routing</b>:
 *
 * <ul>
 *   <li>the player opens with the <b>long-neck dinosaur</b> ({@link MeshPlayer#DEFAULT_EXAMPLE})
 *       and draws exactly <b>one</b> copy of it,</li>
 *   <li>a picture dropped onto the window becomes the background instead of being parsed as a mesh
 *       export ({@link ScreenBackground#isImagePath(String)}, which {@code openExport} uses).</li>
 * </ul>
 *
 * <p>No OpenGL context is needed: the defaults are constants and the path test is a pure name
 * check. The picture placement and the live clear colour are covered GL-free by
 * {@code com.jb.rts.player.ScreenBackgroundTest}; loading the texture itself needs a context
 * ({@code com.jb.rts.player.ScreenBackgroundGlTest}).</p>
 */
class MeshPlayerDefaultsTest {

    @Test
    void thePlayerStartsWithASingleCopy() {
        assertEquals(1, MeshPlayer.DEFAULT_INSTANCE_COUNT,
            "the player must start with one instance and not a crowd");
    }

    @Test
    void theDefaultExampleIsTheLongNeckDinosaurAndIsBundled() {
        assertTrue(MeshPlayer.DEFAULT_EXAMPLE.contains("dino_longneck"),
            "the default export must be the long-neck dinosaur, was '" + MeshPlayer.DEFAULT_EXAMPLE + "'");

        boolean bundled = false;
        for (String path : MeshPlayer.BUNDLED_EXAMPLES) {
            if (path.equals(MeshPlayer.DEFAULT_EXAMPLE)) bundled = true;
        }
        assertTrue(bundled, "'" + MeshPlayer.DEFAULT_EXAMPLE
            + "' must stay in BUNDLED_EXAMPLES, otherwise a downloaded player starts on something else");

        // The startup code looks the default up by file name in the known exports, so it must be
        // findable there as well (this is what ExportSelection.indexOf compares).
        assertNotNull(MeshPlayer.class.getResource("/" + MeshPlayer.DEFAULT_EXAMPLE),
            "'" + MeshPlayer.DEFAULT_EXAMPLE + "' must be on the runtime class path");
    }

    @Test
    void theDefaultExampleIsTheFirstBundledExample() {
        assertTrue(MeshPlayer.BUNDLED_EXAMPLES.length > 0, "the player bundles at least one example");
        assertEquals(MeshPlayer.DEFAULT_EXAMPLE, MeshPlayer.BUNDLED_EXAMPLES[0],
            "the export selector should offer the default example first");
    }

    @Test
    void droppedPicturesAreRecognisedAsBackgroundImages() {
        assertTrue(ScreenBackground.isImagePath("C:/pics/forest.png"));
        assertTrue(ScreenBackground.isImagePath("/home/me/backdrop.jpg"));
        assertTrue(ScreenBackground.isImagePath("/home/me/backdrop.jpeg"));
        assertTrue(ScreenBackground.isImagePath("/home/me/backdrop.bmp"));
        assertTrue(ScreenBackground.isImagePath("C:\\pics\\FOREST.PNG"), "the check is case-insensitive");
    }

    @Test
    void meshExportsAreNotMistakenForPictures() {
        assertFalse(ScreenBackground.isImagePath("meshes/dino_longneck-export.json"));
        assertFalse(ScreenBackground.isImagePath("meshes/baked.vat"));
        assertFalse(ScreenBackground.isImagePath("C:/pics/forest.png.json"), "the last extension wins");
        assertFalse(ScreenBackground.isImagePath("C:/pics/forest"), "without an extension it is no picture");
        assertFalse(ScreenBackground.isImagePath(null));
        assertFalse(ScreenBackground.isImagePath(""));
    }
}
