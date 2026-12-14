package com.jb.rts.mesh.blend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A pattern <b>motif</b> is a whole object whose artwork the editor bakes into
 * {@code patterns_atlas.png} (a feather, a badge, fur tufts). The pattern shaders paint it, so
 * {@link MeshExportLoader} must leave its triangles out of the render meshes — otherwise the
 * motif is drawn a second time as flat, untextured geometry and stretches the bounds/hitboxes a
 * game derives from {@link MeshExport#meshes}.
 *
 * <p>Both marking styles are covered: {@code "motif": true} on the object, and an object
 * {@code "id"} referenced by {@code pattern.layers[*].motif.objectId}. The motif object is
 * deliberately written <b>first</b> so the per-corner tables of the file (skin influences,
 * per-frame colour overrides) have to be compacted instead of just truncated.
 */
class MeshExportMotifTest {

    /**
     * Three shared vertices for the body (a small triangle) and three for the motif, which sits
     * far away — if its corners leaked into the geometry, the bounds would explode.
     */
    private static final String VERTICES = """
            "vertices": [
              { "x": 0, "y": 0 }, { "x": 1, "y": 0 }, { "x": 0, "y": 1 },
              { "x": 100, "y": 100 }, { "x": 101, "y": 100 }, { "x": 100, "y": 101 }
            ],
            """;

    private static final String COLORS = """
            "colors": [
              { "name": "body", "red": 200, "green": 120, "blue": 60, "alpha": 1 },
              { "name": "plume", "red": 250, "green": 250, "blue": 250, "alpha": 1 }
            ],
            """;

    private static final String MOTIF_OBJECTS = """
            "objects": [
              { "id": "feather", "motif": true, "triangles": [
                { "vertices": [3, 4, 5], "colors": [1, 1, 1] } ] },
              { "id": "body", "triangles": [
                { "vertices": [0, 1, 2], "colors": [0, 0, 0] } ] }
            ]
            """;

    /** The motif is marked by the object flag only — no pattern block needed. */
    private static final String MOTIF_FLAG = "{\n  \"version\": 12,\n  \"name\": \"winged\",\n"
        + COLORS + VERTICES + MOTIF_OBJECTS + "\n}\n";

    /**
     * Same geometry, but the motif object only carries an {@code id} that a version-12 layer
     * names in {@code motif.objectId} (the editor's other spelling). The layer is {@code planar}
     * so the pattern block is valid without a flow field.
     */
    private static final String MOTIF_BY_LAYER_ID =
        "{\n  \"version\": 12,\n  \"name\": \"winged\",\n"
        + COLORS + VERTICES + MOTIF_OBJECTS.replace("\"motif\": true, ", "")
        + ",\n  \"pattern\": { \"layers\": [\n"
        + "    { \"bit\": 0, \"name\": \"plume\", \"planar\": true, \"step\": 8.0,\n"
        + "      \"motif\": { \"objectId\": \"feather\" } }\n"
        + "  ] }\n}\n";

    /**
     * Skinned variant: the {@code skin} tables and the frame's colour overrides are written over
     * <b>all six</b> corners (motif first), exactly like the editor exports them.
     */
    private static final String SKINNED = "{\n  \"version\": 12,\n  \"name\": \"winged\",\n"
        + COLORS + VERTICES + MOTIF_OBJECTS + ",\n"
        + """
            "skin": {
              "influences": 3,
              "boneNames": ["wing", "torso"],
              "bind": [[0, 0, 1, 0], [1, 0, 1, 0]],
              "boneIds": [0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0],
              "weights": [1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0],
              "sourceVertex": [3, 4, 5, 0, 1, 2],
              "bindPoseRow": -1
            },
            "animations": [
              { "name": "flap", "frames": [
                { "offsets": [{}, {}, {}, {}, {}, {}],
                  "colors": [1, 1, 1, 0, 0, 0] }
              ] }
            ]
            """
        + "\n}\n";

    @Test
    void objectFlaggedAsMotifIsNotRenderGeometry() {
        MeshExport e = MeshExportLoader.loadFromString(MOTIF_FLAG);

        assertEquals(1, e.excludedMotifTriangles, "the motif triangle is left out");
        assertEquals(0, e.skippedTriangles, "nothing is damaged");
        for (BlendableMesh pose : e.meshes) {
            assertEquals(1, pose.triangleCount(), pose.name + ": only the body triangle remains");
            assertEquals(3, pose.vertexCount());
        }
        BlendableMesh rest = e.meshes.get(0);
        assertArrayEquals(new int[]{0, 0, 0}, rest.colorIndices,
            "the kept corners keep the body's colours");
        // The motif corners (x/y >= 100) must not reach the geometry the bounding box is
        // computed from.
        for (int i = 0; i < rest.defaultPositions.length; i += BlendableMesh.POSITION_FLOATS) {
            assertTrue(rest.defaultPositions[i] < 2f && rest.defaultPositions[i + 1] < 2f,
                "motif corner leaked into the bounds: " + rest.defaultPositions[i] + "/"
                    + rest.defaultPositions[i + 1]);
        }
    }

    @Test
    void objectNamedByALayerMotifIsNotRenderGeometry() {
        MeshExport e = MeshExportLoader.loadFromString(MOTIF_BY_LAYER_ID);

        assertEquals(1, e.excludedMotifTriangles);
        assertEquals(1, e.meshes.get(0).triangleCount());
        assertEquals(3, e.meshes.get(0).vertexCount());
        // The pattern metadata itself is still loaded — only its motif object is geometry-free.
        assertNotNull(e.pattern);
        assertEquals(1, e.pattern.layerCount());
    }

    @Test
    void skinTablesAreCompactedToTheKeptCorners() {
        MeshExport e = MeshExportLoader.loadFromString(SKINNED);

        assertNotNull(e.skin);
        assertEquals(3, e.skin.vertexCount(),
            "the skin must describe exactly the motif-free corners, or VatSkinBaker rejects it");
        assertArrayEquals(new int[]{1, 0, 0, 1, 0, 0, 1, 0, 0}, e.skin.boneIds,
            "the body is skinned by 'torso'; the motif's 'wing' entries are dropped");
        assertArrayEquals(new float[]{1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f}, e.skin.weights,
            1e-6f);
        assertArrayEquals(new int[]{0, 1, 2}, e.skin.sourceVertex,
            "the source vertices are shifted by the dropped motif corners");
        // The bone table itself stays intact: weights reference rows by index.
        assertEquals(2, e.skin.boneCount());
        assertEquals("torso", e.skin.boneNames[1]);
    }

    @Test
    void perFrameColourOverridesAreCompactedToTheKeptCorners() {
        MeshExport e = MeshExportLoader.loadFromString(SKINNED);

        BlendableMesh frame = e.meshes.get(1);
        assertArrayEquals(new int[]{0, 0, 0}, frame.colorIndices,
            "without compaction the body would take the motif's colour entries");
    }

    @Test
    void exportThatConsistsOnlyOfMotifsIsRejected() {
        String onlyMotif = """
                {
                  "name": "plume",
                  "colors": [ { "name": "a", "red": 255, "green": 255, "blue": 255, "alpha": 1 } ],
                  "vertices": [ { "x": 0, "y": 0 }, { "x": 1, "y": 0 }, { "x": 0, "y": 1 } ],
                  "objects": [ { "motif": true, "triangles": [
                    { "vertices": [0, 1, 2], "colors": [0, 0, 0] } ] } ]
                }
                """;

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> MeshExportLoader.loadFromString(onlyMotif));
        assertTrue(ex.getMessage().contains("pattern-motif"), ex.getMessage());
    }

    @Test
    void exportWithoutMotifObjectsKeepsEveryTriangle() {
        String plain = """
                {
                  "name": "plain",
                  "colors": [ { "name": "a", "red": 255, "green": 255, "blue": 255, "alpha": 1 } ],
                  "vertices": [ { "x": 0, "y": 0 }, { "x": 1, "y": 0 },
                                { "x": 0, "y": 1 }, { "x": 1, "y": 1 } ],
                  "objects": [ { "id": "panel", "triangles": [
                    { "vertices": [0, 1, 2], "colors": [0, 0, 0] },
                    { "vertices": [0, 2, 3], "colors": [0, 0, 0] } ] } ]
                }
                """;

        MeshExport e = MeshExportLoader.loadFromString(plain);

        assertEquals(0, e.excludedMotifTriangles, "no motif objects, nothing to exclude");
        assertEquals(2, e.meshes.get(0).triangleCount());
        assertEquals(6, e.meshes.get(0).vertexCount());
    }
}
