package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonReader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Parses and clamps the optional version-19 {@code pattern.watercolor} block without GL. */
class WatercolorInfoTest {

    private static final String JSON = """
        {
          "pattern": {
            "layers": [],
            "watercolor": {
              "enabled": true, "strength": 0.6, "scale": 1.25,
              "bleed": 0.3, "edgeDarken": 0.45, "edgeWidth": 0.12
            }
          }
        }
        """;

    @Test
    void parsesTheAuthoredWash() {
        WatercolorInfo info = WatercolorInfo.fromExport(new JsonReader().parse(JSON));

        assertNotNull(info);
        assertTrue(info.enabled());
        assertTrue(info.active());
        assertEquals(0.6f, info.strength(), 1e-6f);
        assertEquals(1.25f, info.scale(), 1e-6f);
        assertEquals(0.3f, info.bleed(), 1e-6f);
        assertEquals(0.45f, info.edgeDarken(), 1e-6f);
        assertEquals(0.12f, info.edgeWidth(), 1e-6f);
        assertTrue(info.bleedEdges(),
            "an older document without the key keeps the colour-edge bleed on");
    }

    @Test
    void theColourEdgeBleedToggleIsParsed() {
        WatercolorInfo off = WatercolorInfo.fromExport(new JsonReader().parse(
            "{\"pattern\":{\"watercolor\":{\"enabled\":true,\"bleedEdges\":false}}}"));
        assertFalse(off.bleedEdges());
        assertTrue(off.active(), "the toggle does not switch the wash off");

        assertFalse(new WatercolorInfo(true, 0.6f, 0.75f, 0.4f, 0.5f, 0.1f, false).bleedEdges());
        assertTrue(new WatercolorInfo(true, 0.6f, 0.75f, 0.4f, 0.5f, 0.1f).bleedEdges(),
            "the six-value form means the bleed is on, like the editor default");
        assertTrue(WatercolorInfo.recommended().bleedEdges());
    }

    @Test
    void aDocumentWithoutTheBlockLoadsWithoutThePass() {
        assertNull(WatercolorInfo.fromExport(new JsonReader().parse("{\"pattern\":{}}")));
        assertNull(WatercolorInfo.fromExport(new JsonReader().parse("{}")));
        assertNull(WatercolorInfo.fromExport(null));
        assertNull(WatercolorInfo.fromJson(null));
    }

    @Test
    void missingFieldsFallBackToTheRecommendedValues() {
        WatercolorInfo info = WatercolorInfo.fromJson(
            new JsonReader().parse("{\"enabled\":true}"));

        assertEquals(WatercolorInfo.DEFAULT_STRENGTH, info.strength(), 1e-6f);
        assertEquals(WatercolorInfo.DEFAULT_SCALE, info.scale(), 1e-6f);
        assertEquals(WatercolorInfo.DEFAULT_BLEED, info.bleed(), 1e-6f);
        assertEquals(WatercolorInfo.DEFAULT_EDGE_DARKEN, info.edgeDarken(), 1e-6f);
        assertEquals(WatercolorInfo.DEFAULT_EDGE_WIDTH, info.edgeWidth(), 1e-6f);
        assertTrue(info.active());
    }

    @Test
    void aDisabledOrZeroStrengthWashIsInactive() {
        assertFalse(new WatercolorInfo(false, 0.6f, 0.75f, 0.4f, 0.5f, 0.1f).active());
        assertFalse(new WatercolorInfo(true, 0f, 0.75f, 0.4f, 0.5f, 0.1f).active());
        // The JSON default for "enabled" is true, so a block with only values still draws.
        assertTrue(WatercolorInfo.fromJson(new JsonReader().parse("{\"strength\":0.5}")).active());
    }

    @Test
    void outOfRangeValuesAreClampedLikeTheEditor() {
        WatercolorInfo info = new WatercolorInfo(true, 4f, -3f, 9f, -1f, 0f);

        assertEquals(WatercolorInfo.MAX_STRENGTH, info.strength(), 1e-6f);
        assertEquals(WatercolorInfo.MIN_SCALE, info.scale(), 1e-6f);
        assertEquals(WatercolorInfo.MAX_BLEED, info.bleed(), 1e-6f);
        assertEquals(WatercolorInfo.MIN_EDGE_DARKEN, info.edgeDarken(), 1e-6f);
        assertEquals(WatercolorInfo.MIN_EDGE_WIDTH, info.edgeWidth(), 1e-6f);
    }

    @Test
    void nonFiniteValuesFallBackToTheDefaults() {
        WatercolorInfo info = new WatercolorInfo(true, Float.NaN, Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY, Float.NaN, Float.NaN);

        assertEquals(WatercolorInfo.DEFAULT_STRENGTH, info.strength(), 1e-6f);
        assertEquals(WatercolorInfo.DEFAULT_SCALE, info.scale(), 1e-6f);
        assertEquals(WatercolorInfo.DEFAULT_BLEED, info.bleed(), 1e-6f);
        assertEquals(WatercolorInfo.DEFAULT_EDGE_DARKEN, info.edgeDarken(), 1e-6f);
        assertEquals(WatercolorInfo.DEFAULT_EDGE_WIDTH, info.edgeWidth(), 1e-6f);
    }

    @Test
    void patternSetInfoExposesTheSameWash() {
        String layered = """
            { "pattern": {
                "worldSpan": 64.5,
                "layers": [
                  { "bit": 0, "name": "chip", "maskFile": "pattern_mask_0.png",
                    "flow": 0, "step": 0.1,
                    "atlasRect": [0.0, 0.0, 0.1, 0.1] }
                ],
                "flowFields": [
                  { "index": 0, "width": 128, "height": 64, "file": "pattern_flow_0.png" }
                ],
                "watercolor": { "enabled": true, "strength": 0.6 }
            } }
            """;
        PatternSetInfo pattern = PatternSetInfo.fromJson(
            new JsonReader().parse(layered).get("pattern"));

        assertNotNull(pattern);
        assertNotNull(pattern.watercolor());
        assertEquals(0.6f, pattern.watercolor().strength(), 1e-6f);

        // A pattern block without the wash exposes null, and a block without layers is skipped
        // entirely - WatercolorInfo.fromExport() is the entry point for a watercolor-only export.
        String layeredNoWash = layered.replace(
            "\"watercolor\": { \"enabled\": true, \"strength\": 0.6 }", "\"watercolor\": null");
        assertNull(PatternSetInfo.fromJson(
            new JsonReader().parse(layeredNoWash).get("pattern")).watercolor());
        assertNull(PatternSetInfo.fromJson(
            new JsonReader().parse("{\"worldSpan\":64}").get("pattern")));
    }
}
