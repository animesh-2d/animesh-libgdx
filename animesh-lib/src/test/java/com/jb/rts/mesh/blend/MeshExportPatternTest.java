package com.jb.rts.mesh.blend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Expands the version-12 {@code patternUv} table and parses the layer metadata. */
class MeshExportPatternTest {

    private static final String JSON = """
        {
          "version": 12,
          "name": "pattern_triangle",
          "colors": [{"name":"base","red":255,"green":0,"blue":0,"alpha":1}],
          "vertices": [
            {"x":0,"y":0,"z":0},
            {"x":1,"y":0,"z":0},
            {"x":0,"y":1,"z":0}
          ],
          "patternUv": [
            {"u":0.1,"v":0.2},
            {"u":0.3,"v":0.4},
            {"u":0.5,"v":0.6}
          ],
          "patternLocalUv": [
            {"u":0.0,"v":0.0},
            {"u":0.25,"v":0.0},
            {"u":0.0,"v":0.5}
          ],
          "pattern": {
            "maskSize": 1024,
            "worldSpan": 32.0,
            "atlasSize": 2048,
            "atlasFile": "patterns_atlas.png",
            "layers": [{
              "bit": 0, "name": "badge", "maskFile": "pattern_mask_0.png",
              "flow": 0, "step": 8.0, "planar": true,
              "offsetU": 1.0, "offsetV": 2.0,
              "atlasRect": [0.0, 0.0, 0.25, 0.25]
            }],
            "flowFields": [{
              "index": 0, "width": 32, "height": 32,
              "file": "pattern_flow_0.png", "coordFile": "pattern_flow_coord_0.png",
              "coordRange": [0, 1, 0, 1]
            }]
          },
          "objects": [{
            "name": "tri",
            "triangles": [{"vertices": [0, 1, 2], "colors": [0, 0, 0]}]
          }]
        }
        """;

    @Test
    void loaderExpandsPatternUvsAndMetadata() {
        MeshExport export = MeshExportLoader.loadFromString(JSON);

        assertTrue(export.hasPatterns());
        assertEquals(6, export.patternUvs.length);
        assertEquals(0.1f, export.patternUvs[0], 1e-6f);
        assertEquals(0.2f, export.patternUvs[1], 1e-6f);
        assertEquals(0.5f, export.patternUvs[4], 1e-6f);
        assertEquals(0.6f, export.patternUvs[5], 1e-6f);

        assertTrue(export.hasPatternLocalUvs());
        assertEquals(6, export.patternLocalUvs.length);
        assertEquals(0f, export.patternLocalUvs[0], 1e-6f);
        assertEquals(0.25f, export.patternLocalUvs[2], 1e-6f);
        assertEquals(0.5f, export.patternLocalUvs[5], 1e-6f);

        assertNotNull(export.pattern);
        assertEquals(32f, export.pattern.worldSpan(), 1e-6f);
        assertTrue(export.pattern.layerForBit(0).planar());
    }
}
