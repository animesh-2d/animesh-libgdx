package com.jb.rts.mesh.pattern.bake;

import com.badlogic.gdx.utils.JsonValue;
import com.jb.rts.mesh.pattern.InkEdgeKey;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * GL-free bake of the version-16/17 <b>ink distance map</b> from the authored edge set.
 *
 * <p>Since export version 17 the editor no longer writes the map as an image: the JSON carries the
 * <b>edges</b> ({@code pattern.ink.objects[].edges}, canonical {@link InkEdgeKey}s per connected
 * object) and the <b>island rectangles</b> ({@code pattern.islands}), and this class rebuilds the
 * RGBA8 map the fragment shader samples with {@code v_patternUv}. It is the same algorithm as the
 * editor's {@code InkMapBaker} — chain building, a 3x3 chamfer distance transform per island plus
 * gutter, the tapered-outline encoding — kept here so the editor and the runtime cannot drift.</p>
 *
 * <p><b>Encoding.</b> One RGBA8 map, two 16-bit logical channels: {@code R:G} is the distance in
 * mesh units to the <b>tapered ribbon outline</b>, normalised by {@link Result#distanceRange()}
 * (the baker subtracts the local tapered half width and adds the authored half width, so the
 * shader compares the value against {@code inkWidth / 2}); {@code B:A} is the along-stroke arc
 * length, normalised by {@link Result#arcRange()}, from which the shader derives the motif phase.
 * {@code R:G = 65535} is the "far" value and holds everywhere without a stroke, gutter included.</p>
 *
 * <p><b>Inputs.</b> {@code bindPositions} are the mesh's <b>bind-pose</b> vertex coordinates
 * ({@code x, y} pairs, {@code double} so the result is bit-identical to the editor's bake of the
 * same document); {@code edgeSets} lists the objects that carry edges, each with its own island;
 * {@code islands} must list <b>every</b> island of the pattern set — pixels of a foreign island
 * are never written, so one object's field can never bleed onto its neighbour.</p>
 *
 * <p>Cost: one rasterisation plus one chamfer pass per object island (measured: 25.7 ms for the
 * 236-edge {@code plant_alpha} at 1024² on a desktop JVM). The runtime bakes once per loaded
 * mesh, never per frame.</p>
 */
public final class InkMapBake {

    /** Smallest map edge the editor bakes ({@code InkSet.MIN_MAP_SIZE}). */
    public static final int MIN_MAP_SIZE = 32;
    /** Largest map edge the editor bakes ({@code InkSet.MAX_MAP_SIZE}). */
    public static final int MAX_MAP_SIZE = 2048;

    /** Widest allowed stroke in mesh units ({@code InkSet.MAX_WIDTH}). */
    public static final double MAX_WIDTH = 100.0;
    /** Widest allowed drying rim in mesh units ({@code WatercolorSet.MAX_EDGE_WIDTH}). */
    public static final double MAX_WASH_EDGE_WIDTH = 64.0;
    /**
     * Worst case of the wash's noise factor in {@code noisyWidth = edgeWidth * (0.55 + 0.9 * wash)}
     * (see the watercolor block of {@code vat.frag}): the rim can grow to 1.45x the authored
     * {@code edgeWidth}, so the map has to encode at least that far.
     */
    public static final double RIM_NOISE_MAX = 1.45;
    /** Gutter texels around an island rectangle that are still baked ({@code PatternSpace}). */
    public static final int GUTTER_TEXELS = 4;

    private InkMapBake() {
    }

    /**
     * Ink style inputs of the bake.
     *
     * @param halfWidth    authored stroke width / 2 in mesh units
     * @param feather      anti-alias band in mesh units (widens the encoded range, not the stroke)
     * @param taperEnds    whether open chains taper to zero at their ends
     * @param taperLength  taper length in mesh units at each open end
     * @param rimAllowance extra range in mesh units for the watercolor drying rim
     *                     ({@link #rimAllowanceFor(double, boolean)})
     */
    public record Style(double halfWidth, double feather, boolean taperEnds, double taperLength,
                        double rimAllowance) {

        /**
         * Range the map must keep free for the drying rim: while the watercolor wash is active its
         * coffee-stain rim is drawn <b>outside</b> the stroke, so without its own range the rim
         * would clamp to the map's "far" value and never show.
         */
        public static double rimAllowanceFor(double washEdgeWidth, boolean washActive) {
            return washActive ? washEdgeWidth * RIM_NOISE_MAX : 0.0;
        }
    }

    /**
     * Bakes the map of a parsed version-17 ink block ({@code pattern.ink}) — the entry point the
     * runtime loader and the tests share.
     *
     * <p>Pairs every {@link InkSetInfo#objects()} entry with the island of the same object, builds
     * the {@link Style} (including the drying-rim allowance of an active watercolor wash, whose
     * rim is drawn outside the stroke) and runs {@link #bake(double[], EdgeSet[], Island[], double,
     * Style, int)}. The result is byte-identical to the map a version-16 export baked and shipped
     * as an image: both call the same code with the same inputs.</p>
     *
     * @param ink       parsed ink block carrying edges ({@link InkSetInfo#baked()})
     * @param worldSpan mesh units covered by the packed UV square (the pattern set's worldSpan)
     * @param wash      the watercolor block of the same document, or {@code null}
     * @return the baked map, or {@code null} when the block has no usable edge or the span is
     *         not positive
     */
    public static Result bake(com.jb.rts.mesh.pattern.InkSetInfo ink, float worldSpan,
                              com.jb.rts.mesh.pattern.WatercolorInfo wash) {
        if (ink == null || !ink.baked() || !(worldSpan > 0f)) return null;
        boolean washActive = wash != null && wash.active();
        double rimAllowance = Style.rimAllowanceFor(washActive ? wash.edgeWidth() : 0.0,
            washActive);
        Style style = new Style(ink.halfWidth(), ink.feather(), ink.taperEnds(),
            ink.taperLength(), rimAllowance);
        List<EdgeSet> edgeSets = new ArrayList<>();
        for (com.jb.rts.mesh.pattern.InkEdgeSet object : ink.objects()) {
            Island island = ink.islandFor(object.objectId());
            if (island != null) edgeSets.add(new EdgeSet(object.edges(), island));
        }
        if (edgeSets.isEmpty()) return null;
        return bake(ink.vertices(), edgeSets.toArray(new EdgeSet[0]), ink.islands(), worldSpan,
            style, ink.mapSize());
    }

    /**
     * One island rectangle in pattern-UV space (the export's {@code pattern.ink.islands[]}).
     *
     * @param objectId  connected object the island belongs to (the bake ignores it; it pairs an
     *                  island with its {@link EdgeSet} when an export lists them separately)
     * @param u0        left edge of the object's island ({@code 0..1})
     * @param v0        bottom edge
     * @param u1        right edge
     * @param v1        top edge
     * @param worldMinX bind-pose left bound the island's {@code u0} maps to
     * @param worldMinY bind-pose bottom bound the island's {@code v0} maps to
     */
    public record Island(String objectId, float u0, float v0, float u1, float v1,
                         double worldMinX, double worldMinY) {

        /** World x to atlas u ({@code u0 + (x - worldMinX) / worldSpan}). */
        public double uFor(double x, double worldSpan) {
            return u0 + (x - worldMinX) / worldSpan;
        }

        /** World y to atlas v ({@code v0 + (y - worldMinY) / worldSpan}). */
        public double vFor(double y, double worldSpan) {
            return v0 + (y - worldMinY) / worldSpan;
        }

        /** Parses one {@code {"objectId", "u0", "v0", "u1", "v1", "worldMinX", "worldMinY"}} entry. */
        public static Island fromJson(JsonValue node) {
            if (node == null) return null;
            return new Island(node.getString("objectId", null),
                node.getFloat("u0", 0f), node.getFloat("v0", 0f),
                node.getFloat("u1", 0f), node.getFloat("v1", 0f),
                node.getDouble("worldMinX", 0.0), node.getDouble("worldMinY", 0.0));
        }

        /** Parses a {@code pattern.ink.islands} array; {@code null}/absent gives an empty array. */
        public static Island[] arrayFromJson(JsonValue array) {
            if (array == null || !array.isArray()) return new Island[0];
            Island[] out = new Island[array.size];
            int count = 0;
            for (JsonValue child = array.child; child != null;
                 child = child.next) {
                Island island = fromJson(child);
                if (island != null && island.u1 > island.u0 && island.v1 > island.v0) {
                    out[count++] = island;
                }
            }
            return count == out.length ? out : java.util.Arrays.copyOf(out, count);
        }

        /** This island's geometry as the bake input (drops the object id). */
        public EdgeSet withEdges(long[] edges) {
            return new EdgeSet(edges, this);
        }
    }

    /**
     * The active edges of one connected object plus its own island.
     *
     * @param edges  canonical keys (see {@link InkEdgeKey}), vertex indices into the bind pose
     * @param island the object's island in pattern-UV space (its {@code worldMin*} bounds are the
     *               ones the island was laid out with)
     */
    public record EdgeSet(long[] edges, Island island) {

        public boolean isEmpty() {
            return edges == null || edges.length == 0 || island == null;
        }
    }

    /**
     * Baked map.
     *
     * @param size          map edge in texels
     * @param rgba          {@code size * size * 4} bytes, row-major: {@code R:G} distance,
     *                      {@code B:A} arc length
     * @param distanceRange mesh units encoded by {@code R:G}
     * @param arcRange      mesh units encoded by {@code B:A}
     */
    public record Result(int size, byte[] rgba, float distanceRange, float arcRange) {
    }

    /**
     * Mesh units the {@code R:G} distance channel spans for the given style and wash.
     *
     * @param halfWidth    authored stroke width / 2
     * @param feather      anti-alias band
     * @param rimAllowance range reserved for the drying rim
     * @param worldSpan    mesh units covered by the packed UV square
     * @param mapSize      edge of the distance map in texels
     */
    public static float distanceRange(double halfWidth, double feather, double rimAllowance,
                                      double worldSpan, int mapSize) {
        double texelWorld = Math.max(1e-9, worldSpan) / Math.max(1, mapSize);
        double reach = Math.max(feather * 2.0, rimAllowance);
        return (float) Math.max(1e-3, Math.max(halfWidth + reach + texelWorld * 2.0,
            texelWorld * 4.0));
    }

    /**
     * Bakes the ink map.
     *
     * @param bindPositions bind-pose vertex {@code x, y} pairs ({@code double[2 * vertexCount]})
     * @param edgeSets      active edges per connected object, each with its own island
     * @param islands       every island of the pattern set (foreign islands are never written)
     * @param worldSpan     mesh units covered by the packed UV square
     * @param style         stroke style and rim allowance
     * @param requestedSize map edge in texels, clamped to {@link #MIN_MAP_SIZE}..
     *                      {@link #MAX_MAP_SIZE}
     * @return the map, or {@code null} when no object has a usable edge
     */
    public static Result bake(double[] bindPositions, EdgeSet[] edgeSets, Island[] islands,
                              double worldSpan, Style style, int requestedSize) {
        if (bindPositions == null || edgeSets == null || islands == null || style == null) {
            return null;
        }
        int mapSize = Math.max(MIN_MAP_SIZE, Math.min(MAX_MAP_SIZE, requestedSize));
        double texelWorld = Math.max(1e-9, worldSpan) / mapSize;
        double halfWidth = style.halfWidth();
        double taperLength = Math.max(0.0, style.taperLength());
        float distanceRange = distanceRange(style.halfWidth(), style.feather(),
            style.rimAllowance(), worldSpan, mapSize);

        double arcMax = 1.0;
        List<ObjectSamples> objects = new ArrayList<>();
        for (EdgeSet entry : edgeSets) {
            if (entry == null || entry.isEmpty()) continue;
            List<Chain> chains = buildChains(bindPositions, entry.edges());
            if (chains.isEmpty()) continue;
            for (Chain chain : chains) arcMax = Math.max(arcMax, chain.total);
            ObjectSamples samples = buildObjectSamples(islands, entry.island(), chains,
                worldSpan, mapSize);
            if (samples != null) objects.add(samples);
        }
        if (objects.isEmpty()) return null;
        float arcRange = Math.max(1e-3f, (float) arcMax);

        byte[] rgba = new byte[mapSize * mapSize * 4];
        // "Far": distance 65535 (R=G=255), along 0. Gutter pixels keep this value.
        for (int i = 0; i < mapSize * mapSize; i++) {
            int o = i * 4;
            rgba[o] = (byte) 0xFF;
            rgba[o + 1] = (byte) 0xFF;
        }
        for (ObjectSamples object : objects) {
            encodeObject(style, object, mapSize, texelWorld, halfWidth, taperLength,
                distanceRange, arcRange, rgba);
        }
        return new Result(mapSize, rgba, distanceRange, arcRange);
    }

    /** One ordered stroke chain; {@code closed} loops are never tapered. */
    private record Chain(List<Segment> segments, double total, boolean closed) {
    }

    /** One segment with its world positions, start arc length and length. */
    private record Segment(double ax, double ay, double bx, double by, double along,
                           double length) {
    }

    /**
     * Builds ordered ink chains from an object's active edges. Branch-safe: a vertex with three or
     * more edges ends a chain, so a junction produces one chain per spoke instead of a broken
     * single polyline. Cycle-safe: whatever is left after the open chains is a closed loop and is
     * walked back to its start (closed loops are never tapered).
     */
    private static List<Chain> buildChains(double[] pos, long[] edges) {
        int vertexCount = pos.length / 2;
        Map<Integer, Set<Integer>> adjacency = new HashMap<>();
        Set<Long> unvisited = new TreeSet<>();
        for (long key : edges) {
            int a = InkEdgeKey.a(key);
            int b = InkEdgeKey.b(key);
            if (a == b || a < 0 || b < 0 || a >= vertexCount || b >= vertexCount) continue;
            if (!hasVertex(pos, a) || !hasVertex(pos, b)) continue;
            adjacency.computeIfAbsent(a, k -> new TreeSet<>()).add(b);
            adjacency.computeIfAbsent(b, k -> new TreeSet<>()).add(a);
            unvisited.add(key);
        }
        List<Chain> chains = new ArrayList<>();
        List<Integer> starts = new ArrayList<>();
        for (Map.Entry<Integer, Set<Integer>> e : adjacency.entrySet()) {
            if (e.getValue().size() != 2) starts.add(e.getKey());
        }
        starts.sort(Integer::compareTo);
        for (int start : starts) {
            for (int next : new ArrayList<>(adjacency.get(start))) {
                if (unvisited.contains(InkEdgeKey.key(start, next))) {
                    chains.add(walk(pos, start, next, adjacency, unvisited));
                }
            }
        }
        while (!unvisited.isEmpty()) {
            long key = unvisited.iterator().next();
            chains.add(walk(pos, InkEdgeKey.a(key), InkEdgeKey.b(key), adjacency, unvisited));
        }
        return chains;
    }

    /** Walks one chain from {@code start -> first}, consuming edges from {@code unvisited}. */
    private static Chain walk(double[] pos, int start, int first,
                              Map<Integer, Set<Integer>> adjacency, Set<Long> unvisited) {
        List<Segment> segments = new ArrayList<>();
        unvisited.remove(InkEdgeKey.key(start, first));
        if (!hasVertex(pos, start) || !hasVertex(pos, first)) {
            return new Chain(segments, 0, false);
        }
        double ax = pos[start * 2], ay = pos[start * 2 + 1];
        double bx = pos[first * 2], by = pos[first * 2 + 1];
        double length = Math.hypot(bx - ax, by - ay);
        segments.add(new Segment(ax, ay, bx, by, 0, length));
        double along = length;
        int prev = start;
        int cur = first;
        boolean closed = cur == start;
        while (!closed) {
            Set<Integer> neighbors = adjacency.get(cur);
            // A branch (or an isolated end) terminates the chain; the remaining spokes start
            // their own chains from the same junction.
            if (neighbors == null || neighbors.size() != 2) break;
            int next = -1;
            for (int candidate : neighbors) {
                if (candidate == prev) continue;
                if (unvisited.contains(InkEdgeKey.key(cur, candidate))) {
                    next = candidate;
                    break;
                }
            }
            if (next < 0) break;
            unvisited.remove(InkEdgeKey.key(cur, next));
            if (!hasVertex(pos, cur) || !hasVertex(pos, next)) break;
            double px = pos[cur * 2], py = pos[cur * 2 + 1];
            double qx = pos[next * 2], qy = pos[next * 2 + 1];
            double l = Math.hypot(qx - px, qy - py);
            segments.add(new Segment(px, py, qx, qy, along, l));
            along += l;
            prev = cur;
            cur = next;
            if (cur == start) closed = true;
        }
        return new Chain(segments, along, closed);
    }

    private static boolean hasVertex(double[] pos, int index) {
        return index >= 0 && index * 2 + 1 < pos.length
            && Double.isFinite(pos[index * 2]) && Double.isFinite(pos[index * 2 + 1]);
    }

    /** Taper factor for an open chain end; 1 in the middle, 0 at the very end. */
    private static double taper(double along, double total, double taperLength) {
        if (taperLength <= 1e-9) return 1.0;
        double start = smoothstep(along / taperLength);
        double end = smoothstep((total - along) / taperLength);
        return start * end;
    }

    private static double smoothstep(double t) {
        double c = Math.max(0.0, Math.min(1.0, t));
        return c * c * (3.0 - 2.0 * c);
    }

    /** One object's sampled region: distance in texels plus the nearest seed's along/taper data. */
    private record ObjectSamples(int x0, int y0, int w, int h, int[] blocked, float[] distance,
                                 float[] along, float[] total, byte[] closed) {
    }

    /**
     * Rasterises one object's chains into its island (plus gutter) and runs the chamfer distance
     * transform, keeping the raw per-texel distance and along/taper samples for the encode.
     */
    private static ObjectSamples buildObjectSamples(Island[] islands, Island island,
                                                    List<Chain> chains, double worldSpan,
                                                    int mapSize) {
        int ix0 = clamp((int) Math.floor(island.u0 * mapSize) - 1, 0, mapSize);
        int iy0 = clamp((int) Math.floor(island.v0 * mapSize) - 1, 0, mapSize);
        int ix1 = clamp((int) Math.ceil(island.u1 * mapSize) + 1, 0, mapSize);
        int iy1 = clamp((int) Math.ceil(island.v1 * mapSize) + 1, 0, mapSize);
        // The region must cover the widest allowed stroke and the widest possible drying rim, so
        // the gutter distance is real data rather than a hard clamp at the island border.
        double texelWorld = worldSpan / mapSize;
        double maxHalfWidth = MAX_WIDTH * 0.5 + MAX_WIDTH * 0.25;
        double reservedWorld = maxHalfWidth + MAX_WASH_EDGE_WIDTH * RIM_NOISE_MAX;
        int margin = (int) Math.ceil(Math.max(GUTTER_TEXELS,
            Math.min(mapSize * 0.25, reservedWorld / Math.max(1e-9, texelWorld) + 2.0)));
        margin = Math.max(1, Math.min(mapSize, margin));
        int x0 = clamp(ix0 - margin, 0, mapSize);
        int y0 = clamp(iy0 - margin, 0, mapSize);
        int x1 = clamp(ix1 + margin, 0, mapSize);
        int y1 = clamp(iy1 + margin, 0, mapSize);
        int w = x1 - x0;
        int h = y1 - y0;
        if (w <= 0 || h <= 0) return null;

        int[] blocked = otherIslandRects(islands, island, mapSize);
        int count = w * h;
        float[] dist = new float[count];
        Arrays.fill(dist, Float.POSITIVE_INFINITY);
        int[] site = new int[count];
        Arrays.fill(site, -1);
        float[] seedAlong = new float[count];
        float[] seedTotal = new float[count];
        byte[] seedClosed = new byte[count];

        for (Chain chain : chains) {
            for (Segment segment : chain.segments) {
                double ax = island.uFor(segment.ax, worldSpan) * mapSize;
                double ay = island.vFor(segment.ay, worldSpan) * mapSize;
                double bx = island.uFor(segment.bx, worldSpan) * mapSize;
                double by = island.vFor(segment.by, worldSpan) * mapSize;
                double dx = bx - ax;
                double dy = by - ay;
                double lengthPx = Math.hypot(dx, dy);
                int steps = Math.max(1, (int) Math.ceil(lengthPx * 2.0));
                for (int s = 0; s <= steps; s++) {
                    double t = (double) s / steps;
                    int px = (int) Math.floor(ax + dx * t);
                    int py = (int) Math.floor(ay + dy * t);
                    if (px < x0 || px >= x1 || py < y0 || py >= y1) continue;
                    int index = (py - y0) * w + (px - x0);
                    if (site[index] >= 0) continue;
                    site[index] = index;
                    dist[index] = 0f;
                    seedAlong[index] = (float) (segment.along + segment.length * t);
                    seedTotal[index] = (float) chain.total;
                    seedClosed[index] = (byte) (chain.closed ? 1 : 0);
                }
            }
        }
        boolean anySeed = false;
        for (int i = 0; i < count; i++) {
            if (site[i] >= 0) {
                anySeed = true;
                break;
            }
        }
        if (!anySeed) return null;

        chamfer(dist, site, w, h);

        float[] distance = new float[count];
        Arrays.fill(distance, Float.POSITIVE_INFINITY);
        float[] along = new float[count];
        float[] total = new float[count];
        byte[] closed = new byte[count];
        for (int i = 0; i < count; i++) {
            int nearest = site[i];
            if (nearest < 0) continue;
            distance[i] = dist[i];
            along[i] = seedAlong[nearest];
            total[i] = seedTotal[nearest];
            closed[i] = seedClosed[nearest];
        }
        return new ObjectSamples(x0, y0, w, h, blocked, distance, along, total, closed);
    }

    /** Encodes one object's samples with the current style into the RGBA8 map. */
    private static void encodeObject(Style style, ObjectSamples object, int mapSize,
                                     double texelWorld, double halfWidth, double taperLength,
                                     float distanceRange, float arcRange, byte[] rgba) {
        int w = object.w;
        int h = object.h;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int index = y * w + x;
                float texels = object.distance[index];
                if (!Float.isFinite(texels)) continue;
                int gx = object.x0 + x;
                int gy = object.y0 + y;
                // A pixel of a neighbouring island must never receive this object's field.
                if (isBlocked(gx, gy, object.blocked)) continue;

                double d = texels * texelWorld;
                float along = object.along[index];
                boolean closed = object.closed[index] != 0;
                double localHalf = halfWidth;
                if (style.taperEnds() && !closed) {
                    localHalf *= taper(along, object.total[index], taperLength);
                }
                // The shader compares against the authored half width: bake the tapered ribbon
                // outline, not the raw centre-line distance.
                double baked = d - localHalf + halfWidth;
                if (baked < 0) baked = 0;
                if (baked > distanceRange) baked = distanceRange;

                int distance16 = (int) Math.round(baked / distanceRange * 65535.0);
                double alongRatio = Math.max(0.0, Math.min(1.0, along / arcRange));
                int arc16 = (int) Math.round(alongRatio * 65535.0);
                int o = (gy * mapSize + gx) * 4;
                rgba[o] = (byte) (distance16 >> 8);
                rgba[o + 1] = (byte) distance16;
                rgba[o + 2] = (byte) (arc16 >> 8);
                rgba[o + 3] = (byte) arc16;
            }
        }
    }

    /** 3x3 chamfer distance transform; keeps the nearest seed index for the along/taper fields. */
    private static void chamfer(float[] dist, int[] site, int w, int h) {
        final float diagonal = (float) Math.sqrt(2.0);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = y * w + x;
                if (x > 0) relax(dist, site, i, i - 1, 1f);
                if (y > 0) relax(dist, site, i, i - w, 1f);
                if (x > 0 && y > 0) relax(dist, site, i, i - w - 1, diagonal);
                if (x < w - 1 && y > 0) relax(dist, site, i, i - w + 1, diagonal);
            }
        }
        for (int y = h - 1; y >= 0; y--) {
            for (int x = w - 1; x >= 0; x--) {
                int i = y * w + x;
                if (x < w - 1) relax(dist, site, i, i + 1, 1f);
                if (y < h - 1) relax(dist, site, i, i + w, 1f);
                if (x < w - 1 && y < h - 1) relax(dist, site, i, i + w + 1, diagonal);
                if (x > 0 && y < h - 1) relax(dist, site, i, i + w - 1, diagonal);
            }
        }
    }

    private static void relax(float[] dist, int[] site, int target, int neighbour, float cost) {
        int source = site[neighbour];
        if (source < 0) return;
        float candidate = dist[neighbour] + cost;
        if (candidate < dist[target]) {
            dist[target] = candidate;
            site[target] = source;
        }
    }

    /**
     * Pixel rectangles of every other island, so one object's field cannot bleed onto them.
     *
     * <p>Compared by <b>value</b>, not identity: the caller may build the {@link EdgeSet}'s island
     * and the {@code islands} array as separate instances of the same rectangle. Islands of a
     * valid packing never share a rectangle, so value equality is exact.</p>
     */
    private static int[] otherIslandRects(Island[] islands, Island island, int mapSize) {
        if (islands == null) return new int[0];
        int count = 0;
        for (Island other : islands) {
            if (other != null && !other.equals(island)) count++;
        }
        int[] rects = new int[count * 4];
        int cursor = 0;
        for (Island other : islands) {
            if (other == null || other.equals(island)) continue;
            rects[cursor++] = clamp((int) Math.floor(other.u0 * mapSize) - 1, 0, mapSize);
            rects[cursor++] = clamp((int) Math.floor(other.v0 * mapSize) - 1, 0, mapSize);
            rects[cursor++] = clamp((int) Math.ceil(other.u1 * mapSize) + 1, 0, mapSize);
            rects[cursor++] = clamp((int) Math.ceil(other.v1 * mapSize) + 1, 0, mapSize);
        }
        return rects;
    }

    private static boolean isBlocked(int x, int y, int[] rects) {
        for (int i = 0; i < rects.length; i += 4) {
            if (x >= rects[i] && x < rects[i + 2] && y >= rects[i + 1] && y < rects[i + 3]) {
                return true;
            }
        }
        return false;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
