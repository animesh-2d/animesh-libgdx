package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonReader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Parses and clamps the optional {@code pattern.rim} block (the watercolor drying-rim edge set). */
class RimSetInfoTest {

    private static final String JSON = """
        {
          "pattern": {
            "layers": [],
            "watercolor": { "enabled": true, "strength": 0.6, "edgeWidth": 12.0 },
            "rim": {
              "enabled": true, "preset": "color_regions", "width": 4.0, "feather": 0.5,
              "mapFile": "pattern_rim.png", "mapSize": 512, "distanceRange": 21.5
            }
          }
        }
        """;

    @Test
    void parsesTheAuthoredRimEdgeSet() {
        RimSetInfo info = RimSetInfo.fromExport(new JsonReader().parse(JSON));

        assertNotNull(info);
        assertTrue(info.enabled());
        assertTrue(info.active());
        assertEquals("color_regions", info.preset());
        assertEquals(4.0f, info.width(), 1e-6f);
        assertEquals(2.0f, info.halfWidth(), 1e-6f, "the rim starts at width / 2");
        assertEquals(0.5f, info.feather(), 1e-6f);
        assertEquals("pattern_rim.png", info.mapFile());
        assertEquals(512, info.mapSize());
        assertEquals(21.5f, info.distanceRange(), 1e-6f);
    }

    @Test
    void aDocumentWithoutTheBlockLoadsWithoutARim() {
        assertNull(RimSetInfo.fromExport(new JsonReader().parse("{\"pattern\":{}}")));
        assertNull(RimSetInfo.fromExport(new JsonReader().parse("{}")));
        assertNull(RimSetInfo.fromExport(null));
        assertNull(RimSetInfo.fromJson(null));
        assertNull(RimSetInfo.fromJson(new JsonReader().parse("null")));
    }

    @Test
    void missingFieldsFallBackToTheDocumentedDefaults() {
        RimSetInfo info = RimSetInfo.fromJson(new JsonReader().parse("{\"distanceRange\":8}"));

        assertEquals(RimSetInfo.DEFAULT_WIDTH, info.width(), 1e-6f);
        assertEquals(RimSetInfo.DEFAULT_FEATHER, info.feather(), 1e-6f);
        assertEquals(RimSetInfo.DEFAULT_MAP_FILE, info.mapFile());
        assertEquals(RimSetInfo.DEFAULT_MAP_SIZE, info.mapSize());
        assertEquals("none", info.preset());
        assertTrue(info.active());
    }

    @Test
    void aRimWithoutAMapOrRangeIsInactive() {
        assertFalse(new RimSetInfo(false, "color_regions", 4f, 0.5f, "pattern_rim.png", 512, 8f)
            .active(), "a disabled rim set draws nothing");
        assertFalse(new RimSetInfo(true, "color_regions", 4f, 0.5f, "", 512, 8f).active(),
            "no map file, no rim");
        assertFalse(new RimSetInfo(true, "color_regions", 4f, 0.5f, "pattern_rim.png", 512, 0f)
            .active(), "a zero decode range cannot be sampled");
    }

    @Test
    void outOfRangeValuesAreClampedLikeTheEditor() {
        RimSetInfo info = new RimSetInfo(true, "  Color_Regions ", -5f, 99f, " pattern_rim.png ",
            1, -3f);

        assertEquals(RimSetInfo.MIN_WIDTH, info.width(), 1e-6f);
        assertEquals(info.width() * 2f + 1f, info.feather(), 1e-6f,
            "the feather is clamped like InkSetInfo's");
        assertEquals("color_regions", info.preset());
        assertEquals("pattern_rim.png", info.mapFile());
        assertEquals(RimSetInfo.MIN_MAP_SIZE, info.mapSize());
        assertEquals(0f, info.distanceRange(), 1e-6f);
        assertFalse(info.active());
    }

    @Test
    void nonFiniteValuesFallBackToTheDefaults() {
        RimSetInfo info = new RimSetInfo(true, null, Float.NaN, Float.POSITIVE_INFINITY, null, 0,
            Float.NaN);

        assertEquals(RimSetInfo.DEFAULT_WIDTH, info.width(), 1e-6f);
        assertEquals(RimSetInfo.DEFAULT_FEATHER, info.feather(), 1e-6f);
        assertEquals("", info.mapFile(), "a null map name means 'no map', like InkSetInfo");
        assertEquals(RimSetInfo.DEFAULT_MAP_SIZE, info.mapSize());
        assertEquals(0f, info.distanceRange(), 1e-6f);
        assertFalse(info.active());
    }

    @Test
    void patternSetInfoExposesTheSameRim() {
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
                "watercolor": { "enabled": true, "strength": 0.6 },
                "rim": { "enabled": true, "width": 4.0, "distanceRange": 20.0 }
            } }
            """;
        PatternSetInfo pattern = PatternSetInfo.fromJson(
            new JsonReader().parse(layered).get("pattern"));

        assertNotNull(pattern);
        assertNotNull(pattern.rim());
        assertEquals(4.0f, pattern.rim().width(), 1e-6f);
        assertNotNull(pattern.watercolor(), "the wash still parses next to the rim");
        assertNull(PatternSetInfo.fromJson(
            new JsonReader().parse("{\"maskSize\":1024,\"worldSpan\":8,\"atlasSize\":4,"
                + "\"layers\":[]}")));
    }
}
