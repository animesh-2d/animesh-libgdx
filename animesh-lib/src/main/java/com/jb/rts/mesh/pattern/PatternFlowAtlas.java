package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.JsonValue;

/**
 * One version-15 <b>flow atlas</b>: every per-object flow map of one map type packed into a single
 * PNG laid out as a uniform grid. Cell {@code i} (row-major, {@code i = row * columns + column})
 * holds the map of flow index {@code i}, so one grid replaces the version-14
 * {@code pattern_flow_<i>.png} / {@code pattern_flow_coord_<i>.png} file per connected object.
 *
 * <p><b>Two grids are needed, never one:</b> direction maps have to be sampled with a
 * <b>nearest</b> filter (their angle byte wraps from 255 back to 0, so linear filtering would
 * invent a 180° band) while coordinate maps are continuous fields that use <b>linear</b>
 * filtering - and a texture has one filter pair. The runtime never samples a grid directly:
 * {@link com.jb.rts.mesh.vat.VatPatternAssets} cuts every cell into its own texture-array slice on
 * the CPU, which keeps both filters and the shader untouched and stops neighbouring cells from
 * bleeding across a cell edge.</p>
 *
 * <p>{@code count} may be smaller than {@code columns * rows} (the last row is then partially
 * empty). A mesh that references a flow index without a cell fails loudly at load time instead of
 * silently sampling a neighbouring object's map.</p>
 *
 * @param file    atlas PNG beside the export
 * @param width   cell width in texels
 * @param height  cell height in texels
 * @param columns grid columns, {@code >= 1}
 * @param rows    grid rows, {@code >= 1}
 * @param count   number of cells that carry a map, {@code <= columns * rows}
 */
public record PatternFlowAtlas(String file, int width, int height, int columns, int rows, int count) {

    /** Sanity bound for a parsed grid; the decoded PNG size is checked against it at load time. */
    public static final int MAX_GRID_EDGE = 1024;

    public PatternFlowAtlas {
        file = file != null ? file.trim() : "";
        if (file.isEmpty()) {
            throw new IllegalArgumentException("flow atlas file must not be blank");
        }
        width = Math.max(1, width);
        height = Math.max(1, height);
        if (columns < 1 || columns > MAX_GRID_EDGE) {
            throw new IllegalArgumentException("flow atlas '" + file + "' needs columns in 1.."
                + MAX_GRID_EDGE + ", was " + columns);
        }
        if (rows < 1 || rows > MAX_GRID_EDGE) {
            throw new IllegalArgumentException("flow atlas '" + file + "' needs rows in 1.."
                + MAX_GRID_EDGE + ", was " + rows);
        }
        count = Math.max(0, count);
        if (count > columns * rows) {
            throw new IllegalArgumentException("flow atlas '" + file + "' declares " + count
                + " cells, but its " + columns + "x" + rows + " grid only holds "
                + (columns * rows));
        }
    }

    /** Column of flow index {@code index} inside the grid. */
    public int cellX(int index) {
        return index % columns;
    }

    /** Row of flow index {@code index} inside the grid. */
    public int cellY(int index) {
        return index / columns;
    }

    /** True when the grid carries a map for {@code index}. */
    public boolean hasCell(int index) {
        return index >= 0 && index < count;
    }

    /**
     * Parses one JSON {@code pattern.flowAtlas} / {@code pattern.flowCoordAtlas} block.
     *
     * @return the grid, or {@code null} when the block is absent or names no file (version 14 and
     *         older exports keep one PNG per field)
     */
    public static PatternFlowAtlas fromJson(JsonValue node) {
        if (node == null) return null;
        String file = node.getString("file", "");
        if (file == null || file.isBlank()) return null;
        int columns = Math.max(1, node.getInt("columns", 1));
        int rows = Math.max(1, node.getInt("rows", 1));
        return new PatternFlowAtlas(file,
            Math.max(1, node.getInt("width", 128)),
            Math.max(1, node.getInt("height", 128)),
            columns,
            rows,
            node.getInt("count", columns * rows));
    }
}
