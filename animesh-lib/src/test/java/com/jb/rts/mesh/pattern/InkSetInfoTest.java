package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonReader;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Parses and validates the version-16 {@code pattern.ink} block without a GL context. */
class InkSetInfoTest {

    /** The exact block {@code JsonMeshExporter.inkJson()} writes (version 16). */
    private static final String JSON = """
        {
          "pattern": {
            "ink": {
              "bit": 3,
              "enabled": true,
              "preset": "object_outlines",
              "width": 4.5,
              "feather": 0.75,
              "taperEnds": true,
              "taperLength": 12.0,
              "opacity": 0.9,
              "color": [0.1, 0.2, 0.3, 1.0],
              "paletteIndex": 5,
              "motif": "dash",
              "motifRepeatLength": 24.0,
              "mapFile": "pattern_ink.png",
              "mapSize": 1024,
              "distanceRange": 3.5,
              "arcRange": 120.0
            }
          }
        }
        """;

    @Test
    void parsesTheExportedInkBlock() {
        InkSetInfo ink = parse();

        assertNotNull(ink);
        assertEquals(3, ink.bit());
        assertTrue(ink.enabled());
        assertEquals("object_outlines", ink.preset());
        assertEquals(4.5f, ink.width(), 1e-6f);
        assertEquals(2.25f, ink.halfWidth(), 1e-6f, "the shader compares against width / 2");
        assertEquals(0.75f, ink.feather(), 1e-6f);
        assertTrue(ink.taperEnds());
        assertEquals(12f, ink.taperLength(), 1e-6f);
        assertEquals(0.9f, ink.opacity(), 1e-6f);
        assertEquals(0.1f, ink.colorR(), 1e-6f);
        assertEquals(0.2f, ink.colorG(), 1e-6f);
        assertEquals(0.3f, ink.colorB(), 1e-6f);
        assertEquals(1f, ink.colorA(), 1e-6f);
        assertEquals(5, ink.paletteIndex());
        assertTrue(ink.hasPaletteColor());
        assertEquals(InkSetInfo.MOTIF_DASH, ink.motif());
        assertEquals(24f, ink.motifRepeatLength(), 1e-6f);
        assertEquals(InkSetInfo.DEFAULT_MAP_FILE, ink.mapFile());
        assertEquals(1024, ink.mapSize());
        assertEquals(3.5f, ink.distanceRange(), 1e-6f);
        assertEquals(120f, ink.arcRange(), 1e-6f);
        assertTrue(ink.active(), "a fully written block is drawable");
    }

    @Test
    void absentInkBlockMeansNoOutline() {
        assertNull(InkSetInfo.fromJson(null));
        assertNull(InkSetInfo.fromJson(
            new JsonReader().parse("{\"pattern\":{\"layers\":[]}}").get("pattern").get("ink")));
    }

    @Test
    void disabledOrIncompleteBlocksAreInactive() {
        // The editor writes the block for an eraser-cleared set but marks it disabled; the pass
        // must then cost neither a texture nor a uniform.
        InkSetInfo disabled = InkSetInfo.fromJson(new JsonReader().parse(
            "{\"bit\":2,\"enabled\":false,\"mapFile\":\"pattern_ink.png\","
                + "\"distanceRange\":2,\"arcRange\":10}"));
        assertNotNull(disabled);
        assertFalse(disabled.active());
        assertEquals(0, disabled.maskBit(), "an inactive outline never sets its mask bit");

        InkSetInfo noBit = InkSetInfo.fromJson(new JsonReader().parse(
            "{\"bit\":-1,\"enabled\":true,\"mapFile\":\"pattern_ink.png\","
                + "\"distanceRange\":2,\"arcRange\":10}"));
        assertFalse(noBit.active());

        InkSetInfo noRanges = InkSetInfo.fromJson(new JsonReader().parse(
            "{\"bit\":2,\"enabled\":true,\"mapFile\":\"pattern_ink.png\"}"));
        assertFalse(noRanges.active(), "without the decode ranges a map cannot be sampled");

        InkSetInfo noFile = InkSetInfo.fromJson(new JsonReader().parse(
            "{\"bit\":2,\"enabled\":true,\"mapFile\":\"\",\"distanceRange\":2,\"arcRange\":10}"));
        assertFalse(noFile.active());
    }

    @Test
    void styleValuesAreClampedToTheEditorRange() {
        InkSetInfo wide = InkSetInfo.fromJson(new JsonReader().parse(
            "{\"bit\":0,\"width\":1000,\"feather\":999,\"opacity\":4,\"motifRepeatLength\":0.1,"
                + "\"paletteIndex\":900,\"mapSize\":99999,\"color\":[2,-1,0.5,2],"
                + "\"distanceRange\":1,\"arcRange\":1,\"mapFile\":\"m.png\"}"));
        assertEquals(InkSetInfo.MAX_WIDTH, wide.width(), 1e-6f);
        assertEquals(wide.width() * 2f + 1f, wide.feather(), 1e-6f,
            "the feather is capped against the authored width");
        assertEquals(1f, wide.opacity(), 1e-6f);
        assertEquals(InkSetInfo.MIN_REPEAT, wide.motifRepeatLength(), 1e-6f);
        assertEquals(255, wide.paletteIndex(), "a palette index is clamped to 0..255");
        assertEquals(InkSetInfo.MAX_MAP_SIZE, wide.mapSize());
        assertEquals(1f, wide.colorR(), 1e-6f, "colours are clamped into 0..1");
        assertEquals(0f, wide.colorG(), 1e-6f);
        assertEquals(1f, wide.colorA(), 1e-6f);

        InkSetInfo narrow = InkSetInfo.fromJson(new JsonReader().parse(
            "{\"bit\":0,\"width\":0.001,\"feather\":-4,\"opacity\":-1,\"paletteIndex\":-9,"
                + "\"mapSize\":1,\"distanceRange\":1,\"arcRange\":1,\"mapFile\":\"m.png\"}"));
        assertEquals(InkSetInfo.MIN_WIDTH, narrow.width(), 1e-6f);
        assertEquals(0f, narrow.feather(), 1e-6f);
        assertEquals(0f, narrow.opacity(), 1e-6f);
        assertEquals(-1, narrow.paletteIndex());
        assertEquals(InkSetInfo.MIN_MAP_SIZE, narrow.mapSize());
        assertFalse(narrow.hasPaletteColor());
    }

    @Test
    void motifCodesMatchTheShaderContract() {
        assertEquals(InkSetInfo.MOTIF_CODE_SOLID, motif("solid"));
        assertEquals(InkSetInfo.MOTIF_CODE_DASH, motif("dash"));
        assertEquals(InkSetInfo.MOTIF_CODE_STITCH, motif("stitch"));
        assertEquals(InkSetInfo.MOTIF_CODE_SOLID, motif(" SOLID "),
            "motif ids are normalised before the code is derived");
    }

    @Test
    void maskBitTracksTheStableInstanceBit() {
        assertEquals(1 << 3, parse().maskBit());
        assertEquals(0x80000000, new InkSetInfo(31, true, null, 3f, 0.75f, true, 12f, 1f,
            0f, 0f, 0f, 1f, -1, "solid", 24f, "pattern_ink.png", 1024, 2f, 10f).maskBit(),
            "bit 31 must use the sign bit, not 1 << 32");
        assertTrue(parse().active());
    }

    private static int motif(String id) {
        return new InkSetInfo(0, true, null, 3f, 0.75f, true, 12f, 1f, 0f, 0f, 0f, 1f,
            -1, id, 24f, "pattern_ink.png", 1024, 2f, 10f).motifCode();
    }

    private static InkSetInfo parse() {
        return InkSetInfo.fromJson(
            new JsonReader().parse(JSON).get("pattern").get("ink"));
    }
}
