package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests of the version-17 data blocks: the mask and flow-direction grids travel as {@link GridCodec}
 * blobs inside the {@code pattern} JSON, the motif geometry as plain arrays, and an older export
 * keeps working through its images ({@link PatternData#fromJson} returns {@code null}).
 */
class PatternDataTest {

    private static final int MASK_SIZE = 16;
    private static final int FLOW_SIZE = 4;

    private static byte[] maskBytes() {
        byte[] mask = new byte[MASK_SIZE * MASK_SIZE];
        for (int i = 0; i < mask.length; i++) mask[i] = (byte) (i % 251);
        return mask;
    }

    private static byte[] directionBytes() {
        byte[] dirs = new byte[FLOW_SIZE * FLOW_SIZE * 2];
        for (int i = 0; i < FLOW_SIZE * FLOW_SIZE; i++) {
            dirs[i * 2] = (byte) (i * 3);
            dirs[i * 2 + 1] = (byte) (i % 2 == 0 ? 200 : 0);
        }
        return dirs;
    }

    private static JsonValue patternJson(byte[] mask, byte[] directions, String codec) {
        String json = "{\"version\":17,\"maskSize\":" + MASK_SIZE + ",\"worldSpan\":10,"
            + "\"flowSize\":" + FLOW_SIZE + ","
            + "\"layers\":[{\"bit\":0,\"stepU\":5,\"stepV\":5,\"mask\":{\"size\":" + MASK_SIZE
            + ",\"codec\":\"" + codec + "\",\"data\":\"" + GridCodec.encode(mask) + "\"},"
            + "\"motif\":{\"vertices\":[0,0,1,0,1,1],\"triangles\":[0,1,2],\"colors\":[2,2,2]}}],"
            + "\"flowFields\":[{\"index\":0,\"width\":" + FLOW_SIZE + ",\"height\":" + FLOW_SIZE
            + ",\"directions\":{\"size\":" + FLOW_SIZE + ",\"codec\":\"" + codec + "\",\"data\":\""
            + GridCodec.encode(directions) + "\"}}]}";
        return new JsonReader().parse(json);
    }

    @Test
    void parsesMasksMotifsAndDirectionGrids() {
        byte[] mask = maskBytes();
        byte[] directions = directionBytes();
        PatternData data = PatternData.fromJson(patternJson(mask, directions, GridCodec.ZLIB));
        assertNotNull(data);
        assertTrue(data.hasMasks());
        assertTrue(data.hasMotifs());
        assertTrue(data.hasFlowDirections());
        assertArrayEquals(mask, data.mask(0), "the mask round-trips byte-exact");
        assertNull(data.mask(1), "no second layer");
        assertNull(data.flowDirections(1), "no second flow field");
        assertArrayEquals(directions, data.flowDirections(0));
        assertEquals(1, data.flowDepth());

        MotifInfo motif = data.motif(0);
        assertNotNull(motif);
        assertEquals(3, motif.vertexCount());
        assertEquals(1, motif.triangleCount());
        assertArrayEquals(new int[]{2, 2, 2}, motif.colors());
        assertFalse(motif.isEmpty());
    }

    @Test
    void thePatternSetCarriesTheDataBlocks() {
        PatternSetInfo info = PatternSetInfo.fromJson(
            patternJson(maskBytes(), directionBytes(), GridCodec.ZLIB));
        assertNotNull(info);
        assertTrue(info.hasData());
        assertEquals(17, info.version());
        assertArrayEquals(maskBytes(), info.data().mask(0));
        assertEquals(2048, info.atlasSize(), "the atlas edge is the bake target, not a file");
    }

    @Test
    void aPre17ExportHasNoDataBlocks() {
        assertNull(PatternData.fromJson(null));
        assertNull(PatternData.fromJson(new JsonReader().parse("{\"version\":16,\"layers\":[]}")));
        PatternSetInfo legacy = PatternSetInfo.fromJson(new JsonReader().parse(
            "{\"version\":16,\"maskSize\":16,\"worldSpan\":10,\"atlasSize\":256,"
                + "\"atlasFile\":\"patterns_atlas.png\","
                + "\"layers\":[{\"bit\":0,\"maskFile\":\"m0.png\",\"stepU\":5,\"stepV\":5,"
                + "\"planar\":true}],\"flowFields\":[]}"));
        assertNotNull(legacy);
        assertFalse(legacy.hasData(), "a version-16 export keeps loading from its images");
    }

    @Test
    void aShortOrCorruptGridFailsLoudly() {
        byte[] shortMask = new byte[MASK_SIZE * MASK_SIZE - 1];
        assertThrows(IllegalArgumentException.class,
            () -> PatternData.fromJson(patternJson(shortMask, directionBytes(), GridCodec.ZLIB)),
            "a mask of the wrong size must not render a different marking");
        assertThrows(IllegalArgumentException.class,
            () -> PatternData.fromJson(patternJson(maskBytes(), directionBytes(), "png")));
        assertThrows(IllegalArgumentException.class, () -> GridCodec.decode("not base64 !!", 4));
    }
}
