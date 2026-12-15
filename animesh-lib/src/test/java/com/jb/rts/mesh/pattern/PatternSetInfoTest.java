package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Parses and validates the version-12 {@code pattern} block without a GL context. */
class PatternSetInfoTest {

    private static final String JSON = """
        {
          "pattern": {
            "maskSize": 1024,
            "worldSpan": 64.5,
            "atlasSize": 2048,
            "atlasFile": "patterns_atlas.png",
            "layers": [
              {
                "bit": 0, "name": "chip", "maskFile": "pattern_mask_0.png",
                "flow": 0, "step": 12.5, "planar": false,
                "offsetU": 1.25, "offsetV": 2.5, "stagger": 0.5,
                "baseAngle": -180, "fanAngle": -90, "jitterAngle": 4,
                "opacity": 0.8, "blend": "multiply",
                "atlasRect": [0.1, 0.2, 0.3, 0.4],
                "dominantIndex": 5, "averageCoverage": 0.75
              },
              {
                "bit": 1, "name": "badge", "maskFile": "pattern_mask_1.png",
                "flow": 0, "step": 0.1, "planar": true,
                "atlasRect": [0.0, 0.0, 0.1, 0.1]
              }
            ],
            "flowFields": [
              { "index": 0, "width": 128, "height": 64,
                "file": "pattern_flow_0.png", "coordFile": "pattern_flow_coord_0.png",
                "coordRange": [-860.5, 1514.8, -632.9, 862.5] }
            ]
          }
        }
        """;

    @Test
    void parsesTheVersion12LayerContract() {
        PatternSetInfo info = PatternSetInfo.fromJson(new JsonReader().parse(JSON).get("pattern"));

        assertNotNull(info);
        assertEquals(1024, info.maskSize());
        assertEquals(64.5f, info.worldSpan(), 1e-6f);
        assertEquals(2048, info.atlasSize());
        assertEquals("patterns_atlas.png", info.atlasFile());
        assertEquals(2, info.layerCount());

        PatternLayerInfo chip = info.layerForBit(0);
        assertNotNull(chip);
        assertEquals("chip", chip.name());
        assertEquals(12.5f, chip.stepU(), 1e-6f, "a v12 export fills both axes from step");
        assertEquals(12.5f, chip.stepV(), 1e-6f);
        assertEquals(1f, chip.scale(), 1e-6f, "a v12 export has no motif scale");
        assertFalse(chip.planar());
        assertEquals(1.25f, chip.offsetU(), 1e-6f);
        assertEquals(2.5f, chip.offsetV(), 1e-6f);
        assertEquals(PatternBlend.MULTIPLY, chip.blend());
        assertEquals(0.3f, chip.atlasU1(), 1e-6f);
        assertEquals(0.8f, chip.opacity(), 1e-6f);

        PatternLayerInfo badge = info.layerForBit(1);
        assertNotNull(badge);
        assertTrue(badge.planar(), "planar survives the JSON round trip");
        assertEquals(0.1f, badge.stepU(), 1e-6f);
        assertEquals(0.1f, badge.stepV(), 1e-6f);

        PatternFlowInfo flow = info.flow(0);
        assertNotNull(flow);
        assertEquals(128, flow.width());
        assertEquals(64, flow.height());
        assertEquals(-860.5f, flow.minU(), 1e-6f);
        assertEquals(862.5f, flow.maxV(), 1e-6f);
    }

    @Test
    void parsesIndependentSpacingAndMotifScale() {
        PatternLayerInfo layer = PatternLayerInfo.fromJson(new JsonReader().parse(
            "{\"bit\":4,\"step\":99,\"stepU\":8,\"stepV\":40,\"scale\":2.5,"
            + "\"atlasRect\":[0.1,0.2,0.3,0.4]}"));

        assertEquals(8f, layer.stepU(), 1e-6f);
        assertEquals(40f, layer.stepV(), 1e-6f);
        assertEquals(2.5f, layer.scale(), 1e-6f);
    }

    @Test
    void parsesVersion14ShapeControls() {
        PatternLayerInfo layer = PatternLayerInfo.fromJson(new JsonReader().parse(
            "{\"bit\":2,\"step\":10,\"flowStretch\":0.75,\"chevronAngle\":30,"
                + "\"atlasRect\":[0.0,0.0,1.0,1.0]}"));

        assertEquals(0.75f, layer.flowStretch(), 1e-6f);
        assertEquals(30f, layer.chevronAngle(), 1e-6f);
    }

    @Test
    void shapeControlsAreClampedAndDefaultToTheHistoricAlignment() {
        PatternLayerInfo high = PatternLayerInfo.fromJson(new JsonReader().parse(
            "{\"bit\":0,\"step\":10,\"flowStretch\":3,\"chevronAngle\":90}"));
        assertEquals(PatternLayerInfo.MAX_FLOW_STRETCH, high.flowStretch(), 1e-6f);
        assertEquals(PatternLayerInfo.MAX_CHEVRON_ANGLE, high.chevronAngle(), 1e-6f);

        PatternLayerInfo low = PatternLayerInfo.fromJson(new JsonReader().parse(
            "{\"bit\":0,\"step\":10,\"flowStretch\":-1,\"chevronAngle\":-20}"));
        assertEquals(0f, low.flowStretch(), 1e-6f);
        assertEquals(0f, low.chevronAngle(), 1e-6f);

        // A v13 export has neither field; both must keep the flow-aligned, uniform lattice.
        PatternLayerInfo legacy = PatternLayerInfo.fromJson(
            new JsonReader().parse("{\"bit\":0,\"step\":10}"));
        assertEquals(PatternLayerInfo.DEFAULT_FLOW_STRETCH, legacy.flowStretch(), 1e-6f);
        assertEquals(PatternLayerInfo.DEFAULT_CHEVRON_ANGLE, legacy.chevronAngle(), 1e-6f);
    }

    @Test
    void scaleIsClampedToTheShaderKernelRange() {
        assertEquals(PatternLayerInfo.MAX_SCALE, PatternLayerInfo.fromJson(
            new JsonReader().parse("{\"bit\":0,\"step\":10,\"scale\":99}")).scale(), 1e-6f);
        assertEquals(PatternLayerInfo.MIN_SCALE, PatternLayerInfo.fromJson(
            new JsonReader().parse("{\"bit\":0,\"step\":10,\"scale\":0.01}")).scale(), 1e-6f);
    }

    @Test
    void absentOrEmptyPatternBlockMeansNoPattern() {
        assertNull(PatternSetInfo.fromJson(null));
        assertNull(PatternSetInfo.fromJson(new JsonReader().parse("{}")));
        assertNull(PatternSetInfo.fromJson(
            new JsonReader().parse("{\"pattern\":{\"layers\":[]}}").get("pattern")));
    }

    @Test
    void duplicateInstanceBitsAreRejected() {
        String duplicate = JSON.replace("\"bit\": 1", "\"bit\": 0");
        JsonValue root = new JsonReader().parse(duplicate);
        assertThrows(IllegalArgumentException.class,
            () -> PatternSetInfo.fromJson(root.get("pattern")));
    }

    @Test
    void layerDefaultsMatchTheRuntimeNeutralState() {
        PatternLayerInfo layer = PatternLayerInfo.fromJson(
            new JsonReader().parse("{\"bit\":3,\"step\":10}"));

        assertFalse(layer.planar());
        assertEquals(0f, layer.offsetU());
        assertEquals(0f, layer.offsetV());
        assertEquals(PatternLayerInfo.DEFAULT_SCALE, layer.scale(), 1e-6f,
            "an export without a motif scale keeps the one-cell default");
        assertEquals(PatternBlend.NORMAL, layer.blend());
        assertEquals(1f, layer.opacity());
        assertFalse(layer.hasMotif());
    }

    @Test
    void allLayerMaskHandlesSparseAndTheThirtySecondBit() {
        assertEquals(0, PatternLayerInfo.allLayersMask(0));
        assertEquals(0b111, PatternLayerInfo.allLayersMask(3));
        assertEquals(-1, PatternLayerInfo.allLayersMask(32),
            "1 << 32 evaluates to 1 in Java; the 32nd bit must use the full mask");
        assertEquals(0x80000001, new PatternSetInfo(16, 1f, 2, "atlas.png",
            new PatternLayerInfo[]{layer(0), layer(31)}, new PatternFlowInfo[0]).allLayerMask(),
            "the mask is the OR of stable bits, not an assumed contiguous range");
    }

    @Test
    void skeletonLayerWithMissingFlowFieldIsRejected() {
        PatternLayerInfo skeleton = layer(0, false);
        assertThrows(IllegalArgumentException.class,
            () -> new PatternSetInfo(16, 1f, 2, "atlas.png",
                new PatternLayerInfo[]{skeleton}, new PatternFlowInfo[0]));
    }

    private static PatternLayerInfo layer(int bit) {
        return layer(bit, true);
    }

    private static PatternLayerInfo layer(int bit, boolean planar) {
        return new PatternLayerInfo(bit, "layer" + bit, "mask.png", 0, 10f, planar,
            0f, 0f, 0f, 0f, 0f, 0f, 1f, PatternBlend.NORMAL, 0f, 0f, 1f, 1f, 0, 1f);
    }

    @Test
    void perObjectFlowDetectionSeparatesTheVersion14Contract() {
        PatternSetInfo legacy = PatternSetInfo.fromJson(
            new JsonReader().parse(JSON).get("pattern"));
        assertFalse(legacy.perObjectFlow(), "a block without version/flowCount is pre-14");
        assertEquals(12, legacy.version());

        String v14 = """
            {
              "pattern": {
                "version": 14,
                "maskSize": 1024,
                "worldSpan": 64.5,
                "atlasSize": 2048,
                "flowCount": 2,
                "flowSize": 128,
                "coordRange": [-10, 10, -20, 20],
                "layers": [
                  { "bit": 0, "name": "stripes", "maskFile": "pattern_mask_0.png",
                    "flow": 0, "step": 10, "atlasRect": [0.0, 0.0, 0.5, 0.5] }
                ],
                "flowFields": [
                  { "index": 0, "objectId": "head", "width": 128, "height": 128,
                    "coordFile": "pattern_flow_coord_0.png",
                    "coordRange": [-10, 10, -20, 20] },
                  { "index": 7, "objectId": "ear", "width": 128, "height": 128,
                    "coordFile": "pattern_flow_coord_7.png",
                    "coordRange": [-10, 10, -20, 20] }
                ]
              }
            }
            """;
        PatternSetInfo info = PatternSetInfo.fromJson(
            new JsonReader().parse(v14).get("pattern"));
        assertNotNull(info);
        assertTrue(info.perObjectFlow(), "version 14 selects the flow per vertex");
        assertEquals(14, info.version());
        assertEquals(128, info.flowSize());
        assertEquals(2, info.flowFields().length);
        assertNotNull(info.flow(7), "a per-object export may use sparse flow indices");
    }

    @Test
    void parsesTheVersion15FlowGrids() {
        String v15 = """
            {
              "pattern": {
                "version": 15,
                "maskSize": 1024,
                "worldSpan": 64.5,
                "atlasSize": 2048,
                "flowCount": 10,
                "flowSize": 128,
                "flowAtlas": { "file": "pattern_flow.png", "width": 128, "height": 128,
                               "columns": 4, "rows": 3, "count": 10 },
                "flowCoordAtlas": { "file": "pattern_flow_coord.png", "width": 128, "height": 128,
                                    "columns": 4, "rows": 3 },
                "layers": [
                  { "bit": 0, "name": "stripes", "maskFile": "pattern_mask_0.png",
                    "flow": 0, "step": 10, "atlasRect": [0.0, 0.0, 0.5, 0.5] }
                ],
                "flowFields": [
                  { "index": 0, "objectId": "head", "width": 128, "height": 128,
                    "coordRange": [-10, 10, -20, 20] },
                  { "index": 1, "objectId": "ear", "width": 128, "height": 128,
                    "coordRange": [-10, 10, -20, 20] }
                ]
              }
            }
            """;
        PatternSetInfo info = PatternSetInfo.fromJson(new JsonReader().parse(v15).get("pattern"));

        assertNotNull(info);
        assertTrue(info.hasFlowAtlas());
        PatternFlowAtlas directions = info.flowAtlas();
        assertNotNull(directions);
        assertEquals("pattern_flow.png", directions.file());
        assertEquals(128, directions.width());
        assertEquals(128, directions.height());
        assertEquals(4, directions.columns());
        assertEquals(3, directions.rows());
        assertEquals(10, directions.count());
        assertEquals(1, directions.cellX(9), "index 9 sits in column 1 of a 4-wide grid");
        assertEquals(2, directions.cellY(9), "index 9 sits in row 2 of a 4-wide grid");
        assertTrue(directions.hasCell(9));
        assertFalse(directions.hasCell(10));

        PatternFlowAtlas coords = info.flowCoordAtlas();
        assertNotNull(coords);
        assertEquals("pattern_flow_coord.png", coords.file());
        assertEquals(12, coords.count(), "an omitted count fills the whole grid");

        // Version 14 keeps per-field PNGs and no grids.
        PatternSetInfo legacy = PatternSetInfo.fromJson(
            new JsonReader().parse(JSON).get("pattern"));
        assertFalse(legacy.hasFlowAtlas());
        assertNull(legacy.flowAtlas());
        assertNull(legacy.flowCoordAtlas());
    }

    @Test
    void flowGridRejectsACountThatDoesNotFit() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
            () -> new PatternFlowAtlas("pattern_flow.png", 128, 128, 2, 2, 5));
        assertTrue(error.getMessage().contains("only holds 4"));

        assertThrows(IllegalArgumentException.class,
            () -> new PatternFlowAtlas("  ", 128, 128, 1, 1, 1),
            "an atlas without a file name is not a grid");
    }

    @Test
    void decode16MatchesTheShaderFormula() {
        assertEquals(0f, PatternFlowInfo.decode16(0f, 0f));
        assertEquals(1f, PatternFlowInfo.decode16(1f, 1f), 1e-6f);
        assertEquals(0.5f, PatternFlowInfo.decode16(0.5f, 0f), 0.002f);
    }
}
