package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

import java.util.Arrays;

/**
 * The authored ink edges of one connected object ({@code pattern.ink.objects[]}, export version 17+).
 *
 * <p>Instead of a baked distance-map image the export lists the ink edges: each is a canonical
 * {@link InkEdgeKey} ({@code (min << 32) | max} of the two bind-pose vertex indices it spans).
 * {@link com.jb.rts.mesh.pattern.bake.InkMapBake} chains and rasterises them into the RGBA8 map the
 * shader samples, so the runtime renders an outline from the same authored data the editor shows.</p>
 *
 * @param objectId connected object the edges belong to (matches an
 *                 {@link com.jb.rts.mesh.pattern.bake.InkMapBake.Island#objectId()})
 * @param edges    canonical {@link InkEdgeKey}s
 */
public record InkEdgeSet(String objectId, long[] edges) {

    public InkEdgeSet {
        edges = edges != null ? edges : new long[0];
    }

    /** True when the object carries no edge (such an object is not written to the JSON). */
    public boolean isEmpty() {
        return edges.length == 0;
    }

    /** Parses one {@code {"objectId", "edges": [...]}} entry. */
    public static InkEdgeSet fromJson(JsonValue node) {
        if (node == null || !node.isObject()) return null;
        JsonValue array = node.get("edges");
        if (array == null || !array.isArray()) return null;
        long[] edges = new long[array.size];
        int count = 0;
        for (JsonValue child = array.child; child != null; child = child.next) {
            edges[count++] = child.asLong();
        }
        if (count == 0) return null;
        return new InkEdgeSet(node.getString("objectId", null),
            count == edges.length ? edges : Arrays.copyOf(edges, count));
    }

    /** Parses a {@code pattern.ink.objects} array; {@code null}/absent gives an empty array. */
    public static InkEdgeSet[] arrayFromJson(JsonValue array) {
        if (array == null || !array.isArray()) return new InkEdgeSet[0];
        InkEdgeSet[] out = new InkEdgeSet[array.size];
        int count = 0;
        for (JsonValue child = array.child; child != null; child = child.next) {
            InkEdgeSet set = fromJson(child);
            if (set != null && !set.isEmpty()) out[count++] = set;
        }
        return count == out.length ? out : Arrays.copyOf(out, count);
    }
}
