package com.jb.rts.mesh.vat;

import com.jb.rts.mesh.blend.MeshExport;
import com.jb.rts.mesh.blend.MeshExportLoader;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Protects the VAT bakes against uploading a pattern <b>motif</b> as geometry.
 *
 * <p>The editor bakes a motif object's artwork into {@code patterns_atlas.png}; the pattern
 * shaders paint it on top of the mesh. {@link MeshExportLoader} therefore drops the motif's
 * triangles, and both VAT paths must inherit that: {@link VatPoseBaker} (bone-less exports) bakes
 * one row per <b>kept</b> corner, and {@link VatSkinBaker}'s strict
 * {@code skin.vertexCount() == bindPose.vertexCount()} check only passes because the loader also
 * compacts the skin tables. The motif triangle sits at {@code x/y >= 100}, so any leak is
 * immediately visible in {@link VatMeshData#positions()} — which is what
 * {@code MeshClipLoader} derives the camera bounds and hitboxes from.
 */
class VatMotifExclusionTest {

    /** Shared vertices: a body triangle near the origin, the motif triangle far away. */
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

    /** Motif object first, body second — the corner order the compaction has to survive. */
    private static final String OBJECTS = """
            "objects": [
              { "id": "feather", "motif": true, "triangles": [
                { "vertices": [3, 4, 5], "colors": [1, 1, 1] } ] },
              { "id": "body", "triangles": [
                { "vertices": [0, 1, 2], "colors": [0, 0, 0] } ] }
            ]
            """;

    /** Bone-less export: the pose fallback has to shape the VAT mesh itself. */
    private static final String BONE_LESS = "{\n  \"version\": 12,\n  \"name\": \"winged\",\n"
        + COLORS + VERTICES + OBJECTS + ",\n"
        + """
            "animations": [
              { "name": "idle", "frames": [ { "offsets": [{}, {}, {}, {}, {}, {}] } ] }
            ]
            """
        + "\n}\n";

    /** Skinned export: skin and colour tables are written over all six corners. */
    private static final String SKINNED = "{\n  \"version\": 12,\n  \"name\": \"winged\",\n"
        + COLORS + VERTICES + OBJECTS + ",\n"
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
    void poseBakeDropsTheMotifGeometry() {
        MeshExport export = MeshExportLoader.loadFromString(BONE_LESS);
        assertEquals(1, export.excludedMotifTriangles,
            "precondition: the loader dropped the motif");

        VatPoseBaker.Result baked = VatPoseBaker.bake("idle",
            List.of(export.meshes.get(0), export.meshes.get(1)), export.palette);

        assertEquals(3, baked.mesh().vertexCount(), "one body triangle = three rows");
        assertEquals(2, baked.animation().frameCount());
        assertInsideTheBody(baked.mesh().positions());
    }

    @Test
    void skinBakeDropsTheMotifGeometry() {
        MeshExport export = MeshExportLoader.loadFromString(SKINNED);
        assertNotNull(export.skin);
        assertEquals(1, export.skinClips.size(), "precondition: the clip was baked");

        VatSkinBaker.Result baked = VatSkinBaker.bake("flap", export.meshes.get(0),
            export.skin, export.skinClips.get(0), export.palette);

        assertEquals(3, baked.mesh().vertexCount(), "one body triangle = three rows");
        assertArrayEquals(new int[]{1, 0, 0, 1, 0, 0, 1, 0, 0}, baked.mesh().boneIds(),
            "the body keeps the 'torso' influence the exporter wrote for its corners");
        assertInsideTheBody(baked.mesh().positions());
    }

    /** Fails when a motif corner (x/y >= 100) reached the upload, i.e. the bounds would grow. */
    private static void assertInsideTheBody(float[] positions) {
        for (int i = 0; i + 2 < positions.length; i += 3) {
            assertTrue(positions[i] < 2f && positions[i + 1] < 2f,
                "motif corner leaked into the VAT geometry: "
                    + positions[i] + "/" + positions[i + 1]);
        }
    }
}
