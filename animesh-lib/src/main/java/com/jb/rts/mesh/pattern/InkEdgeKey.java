package com.jb.rts.mesh.pattern;

/**
 * Canonical undirected edge keys of an ink edge set, shared by the editor and the runtime bake.
 *
 * <p>An edge is one {@code long}: the smaller vertex index in the high 32 bits, the larger one in
 * the low 32 bits. The canonical order makes {@code (a,b)} and {@code (b,a)} the same edge, so the
 * editor's brush and the exported {@code pattern.ink.objects[].edges} agree on identity no matter
 * which direction a triangle stored the edge in.</p>
 *
 * <p>Keys are <b>vertex indices into the document's vertex array</b> (the bind pose the ink map is
 * baked in). A re-export after a topology edit therefore has to re-key them; the runtime only
 * ever reads them.</p>
 */
public final class InkEdgeKey {

    private InkEdgeKey() {
    }

    /** Canonical key of the undirected edge {@code a - b}. */
    public static long key(int a, int b) {
        int min = Math.min(a, b);
        int max = Math.max(a, b);
        return ((long) min << 32) | (max & 0xFFFFFFFFL);
    }

    /** First (smaller) vertex index of a canonical key. */
    public static int a(long key) {
        return (int) (key >> 32);
    }

    /** Second (larger) vertex index of a canonical key. */
    public static int b(long key) {
        return (int) (key & 0xFFFFFFFFL);
    }

    /** True when the edge touches {@code vertex}. */
    public static boolean touches(long key, int vertex) {
        return a(key) == vertex || b(key) == vertex;
    }
}
