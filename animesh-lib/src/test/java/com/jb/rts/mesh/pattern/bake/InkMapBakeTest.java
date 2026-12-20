package com.jb.rts.mesh.pattern.bake;

import com.jb.rts.mesh.pattern.InkEdgeKey;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InkMapBakeTest {

    /** Corners of a 5x5 square: bottom-left, bottom-right, top-right, top-left. */
    private static final double[] SQUARE = {0, 0, 5, 0, 5, 5, 0, 5};
    private static final double WORLD_SPAN = 10.0;
    private static final int MAP_SIZE = 64;

    /** Island (u0,v0)-(u0+0.5,v0+0.5): world 0..5 maps to texels 0..32. */
    private static InkMapBake.Island island(float u0, float v0) {
        return new InkMapBake.Island("a", u0, v0, u0 + 0.5f, v0 + 0.5f, 0, 0);
    }

    private static InkMapBake.Style style(boolean taperEnds, float taperLength) {
        return new InkMapBake.Style(1.0f, 0f, taperEnds, taperLength, 0f);
    }

    private static InkMapBake.EdgeSet topEdge(InkMapBake.Island island) {
        return new InkMapBake.EdgeSet(new long[]{InkEdgeKey.key(3, 2)}, island);
    }

    private static double decode16(byte[] rgba, int size, int x, int y) {
        int o = (y * size + x) * 4;
        return ((rgba[o] & 0xFF) * 256 + (rgba[o + 1] & 0xFF)) / 65535.0;
    }

    @Test
    void bakesTheDistanceAndArcChannelsFromTheTopEdge() {
        InkMapBake.Island a = island(0f, 0f);
        InkMapBake.Result result = InkMapBake.bake(SQUARE, new InkMapBake.EdgeSet[]{topEdge(a)},
            new InkMapBake.Island[]{a}, WORLD_SPAN, style(false, 0f), MAP_SIZE);

        assertNotNull(result);
        assertEquals(MAP_SIZE, result.size());
        assertEquals(MAP_SIZE * MAP_SIZE * 4, result.rgba().length);
        // distanceRange = halfWidth 1 + 2 texels (10 / 64) => 1.3125
        assertEquals(1.3125f, result.distanceRange(), 1e-6f);
        assertEquals(5.0f, result.arcRange(), 1e-4f, "the chain is 5 mesh units long");

        // The seeded row (v = 0.5 -> y = 32) decodes to distance 0 ...
        assertEquals(0.0, decode16(result.rgba(), MAP_SIZE, 16, 32), 1e-9);
        // ... one texel away it grows by one texel of world (0.15625 / 1.3125 = 0.119) ...
        double oneTexel = decode16(result.rgba(), MAP_SIZE, 16, 33);
        assertEquals(0.15625 / 1.3125, oneTexel, 0.002);
        // ... and a texel outside the island's baked region stays at the "far" value.
        assertEquals(1.0, decode16(result.rgba(), MAP_SIZE, 60, 5), 1e-9);
    }

    @Test
    void taperEndsPushesTheStrokeInwardAtAnOpenChainEnd() {
        InkMapBake.Island a = island(0f, 0f);
        InkMapBake.EdgeSet[] edges = {topEdge(a)};

        InkMapBake.Result straight = InkMapBake.bake(SQUARE, edges, new InkMapBake.Island[]{a},
            WORLD_SPAN, style(false, 0f), MAP_SIZE);
        InkMapBake.Result tapered = InkMapBake.bake(SQUARE, edges, new InkMapBake.Island[]{a},
            WORLD_SPAN, style(true, 2.0f), MAP_SIZE);

        assertNotNull(straight);
        assertNotNull(tapered);
        // At the chain start (x = 2, near x = 0) the taper removes the local half width, so the
        // encoded distance there is larger than the untapered one.
        double startStraight = decode16(straight.rgba(), MAP_SIZE, 2, 32);
        double startTapered = decode16(tapered.rgba(), MAP_SIZE, 2, 32);
        assertTrue(startTapered > startStraight + 0.1,
            "tapered end " + startTapered + " must sit inside the untapered " + startStraight);
        // Far from both ends the stroke keeps its full width.
        double middleTapered = decode16(tapered.rgba(), MAP_SIZE, 20, 32);
        assertTrue(middleTapered < 0.05, "mid-stroke must stay on the line, was " + middleTapered);
    }

    @Test
    void aNeighbouringIslandIsNeverPainted() {
        InkMapBake.Island a = island(0f, 0f);
        InkMapBake.Island b = island(0.5f, 0f);
        InkMapBake.Result result = InkMapBake.bake(SQUARE, new InkMapBake.EdgeSet[]{topEdge(a)},
            new InkMapBake.Island[]{a, b}, WORLD_SPAN, style(false, 0f), MAP_SIZE);

        assertNotNull(result);
        // The chamfer region of A reaches past x = 32 into island B's rectangle; B's cells must
        // stay untouched ("far"), otherwise A's outline would be painted on B's geometry.
        assertEquals(1.0, decode16(result.rgba(), MAP_SIZE, 36, 32), 1e-9);
    }

    @Test
    void returnsNullWithoutAUsableEdge() {
        InkMapBake.Island a = island(0f, 0f);
        assertNull(InkMapBake.bake(SQUARE, new InkMapBake.EdgeSet[0], new InkMapBake.Island[]{a},
            WORLD_SPAN, style(false, 0f), MAP_SIZE));
        assertNull(InkMapBake.bake(SQUARE,
            new InkMapBake.EdgeSet[]{new InkMapBake.EdgeSet(new long[0], a)},
            new InkMapBake.Island[]{a}, WORLD_SPAN, style(false, 0f), MAP_SIZE));
        assertNull(InkMapBake.bake(null, new InkMapBake.EdgeSet[]{topEdge(a)},
            new InkMapBake.Island[]{a}, WORLD_SPAN, style(false, 0f), MAP_SIZE));
    }

    @Test
    void aWashRimWidensTheEncodedRange() {
        InkMapBake.Island a = island(0f, 0f);
        InkMapBake.Style plain = style(false, 0f);
        InkMapBake.Style washed = new InkMapBake.Style(1.0f, 0f, false, 0f,
            (float) InkMapBake.Style.rimAllowanceFor(0.1f, true));
        InkMapBake.Result first = InkMapBake.bake(SQUARE, new InkMapBake.EdgeSet[]{topEdge(a)},
            new InkMapBake.Island[]{a}, WORLD_SPAN, plain, MAP_SIZE);
        InkMapBake.Result second = InkMapBake.bake(SQUARE, new InkMapBake.EdgeSet[]{topEdge(a)},
            new InkMapBake.Island[]{a}, WORLD_SPAN, washed, MAP_SIZE);

        assertNotNull(first);
        assertNotNull(second);
        assertTrue(second.distanceRange() > first.distanceRange(),
            "an active wash must reserve range for its drying rim");
    }

    /**
     * The parsed ink block ({@code pattern.ink}, version 17) is the runtime's entry point: it
     * pairs each edge set with its island, applies the wash allowance and must produce exactly the
     * map the low-level call produces from the same inputs.
     */
    @Test
    void theParsedInkBlockBakesTheSameMapAsTheExplicitCall() {
        String json = "{\"bit\":0,\"enabled\":true,\"width\":2.0,\"feather\":0.0,"
            + "\"taperEnds\":false,\"taperLength\":0.0,\"mapSize\":" + MAP_SIZE + ","
            + "\"vertices\":[0,0,5,0,5,5,0,5],"
            + "\"islands\":[{\"objectId\":\"a\",\"u0\":0,\"v0\":0,\"u1\":0.5,\"v1\":0.5,"
            + "\"worldMinX\":0,\"worldMinY\":0}],"
            + "\"objects\":[{\"objectId\":\"a\",\"edges\":[" + InkEdgeKey.key(3, 2) + "]}]}";
        com.jb.rts.mesh.pattern.InkSetInfo info = com.jb.rts.mesh.pattern.InkSetInfo.fromJson(
            new com.badlogic.gdx.utils.JsonReader().parse(json));

        InkMapBake.Island a = island(0f, 0f);
        InkMapBake.Result explicit = InkMapBake.bake(SQUARE, new InkMapBake.EdgeSet[]{topEdge(a)},
            new InkMapBake.Island[]{a}, WORLD_SPAN, style(false, 0f), MAP_SIZE);
        InkMapBake.Result parsed = InkMapBake.bake(info, (float) WORLD_SPAN, null);

        assertNotNull(parsed);
        assertEquals(explicit.distanceRange(), parsed.distanceRange(), 0f);
        assertEquals(explicit.arcRange(), parsed.arcRange(), 0f);
        for (int i = 0; i < explicit.rgba().length; i++) {
            assertEquals(explicit.rgba()[i], parsed.rgba()[i], "texel byte " + i);
        }
    }

    @Test
    void anActiveWashReservesRimRangeInTheParsedBakeToo() {
        InkMapBake.Island a = island(0f, 0f);
        String json = "{\"bit\":0,\"enabled\":true,\"width\":2.0,\"feather\":0.0,"
            + "\"taperEnds\":false,\"taperLength\":0.0,\"mapSize\":" + MAP_SIZE + ","
            + "\"vertices\":[0,0,5,0,5,5,0,5],"
            + "\"islands\":[{\"objectId\":\"a\",\"u0\":0,\"v0\":0,\"u1\":0.5,\"v1\":0.5,"
            + "\"worldMinX\":0,\"worldMinY\":0}],"
            + "\"objects\":[{\"objectId\":\"a\",\"edges\":[" + InkEdgeKey.key(3, 2) + "]}]}";
        com.jb.rts.mesh.pattern.InkSetInfo info = com.jb.rts.mesh.pattern.InkSetInfo.fromJson(
            new com.badlogic.gdx.utils.JsonReader().parse(json));
        com.jb.rts.mesh.pattern.WatercolorInfo wash = com.jb.rts.mesh.pattern.WatercolorInfo.fromJson(
            new com.badlogic.gdx.utils.JsonReader().parse(
                "{\"enabled\":true,\"strength\":0.55,\"edgeWidth\":0.1}"));

        InkMapBake.Result plain = InkMapBake.bake(info, (float) WORLD_SPAN, null);
        InkMapBake.Result washed = InkMapBake.bake(info, (float) WORLD_SPAN, wash);
        assertNotNull(plain);
        assertNotNull(washed);
        assertTrue(washed.distanceRange() > plain.distanceRange(),
            "an active wash must reserve range for its drying rim");
        assertNotNull(InkMapBake.bake(SQUARE, new InkMapBake.EdgeSet[]{topEdge(a)},
            new InkMapBake.Island[]{a}, WORLD_SPAN, style(false, 0f), MAP_SIZE));
    }
}
