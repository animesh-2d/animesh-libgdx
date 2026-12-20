package com.jb.rts.mesh.pattern.bake;

/**
 * GL-free bake of one pattern <b>motif object</b> into a square palette-index tile.
 *
 * <p>Since export version 17 the editor ships no {@code patterns_atlas.png}: the JSON carries each
 * layer's motif geometry ({@code pattern.layers[].motif}: bind-pose vertices, triangles and their
 * palette-index colours) and {@link MotifAtlasPack} packs the tiles this class bakes into the
 * atlas texture the fragment shader samples. It is the same bake as the editor's
 * {@code MotifTileBaker}, so the runtime tiles are byte-identical to the editor preview.</p>
 *
 * <p><b>Texel layout</b> (palette indices, <b>not</b> colours): {@code R} = palette index A,
 * {@code G} = palette index B, {@code B} = blend A→B ({@code 0..255}), {@code A} = coverage
 * ({@code 0..255}). Two indices are kept so a triangle whose corners use two palette entries keeps
 * its gradient while still being recolourable at runtime ({@code mix(palette[A], palette[B],
 * B/255)}); a third distinct index in one texel is not representable — the two dominant corners
 * win. Overlapping triangles composite coverage source-over, the index pair coming from the
 * covering triangle with the larger coverage.</p>
 *
 * <p><b>Pixels</b> are packed {@code 0xAARRGGBB} integers ({@code A} = coverage), row-major from
 * row 0, exactly like the editor's {@code MotifTileBaker.Tile#pixels()}.
 * {@code VatPatternAssets} rotates each texel by one byte into libGDX's RGBA8888 order when it
 * fills the atlas pixmap, which is the same byte order a PNG of the atlas used to arrive in.</p>
 */
public final class MotifTileBake {

    public static final int DEFAULT_TILE_SIZE = 256;
    private static final double FILL = Math.sqrt(0.5);

    private MotifTileBake() {
    }

    /**
     * One baked tile plus the palette-independent detail-fade values.
     *
     * @param size            tile edge in texels
     * @param pixels          {@code size * size} packed {@code 0xAARRGGBB} index texels
     * @param dominantIndex   palette index that covers most texels (distance fade)
     * @param averageCoverage mean coverage of the covered texels (distance fade)
     */
    public record Tile(int size, int[] pixels, int dominantIndex, float averageCoverage) {
    }

    /**
     * Bakes one motif.
     *
     * @param tileSize     tile edge in texels, clamped to {@code 16..1024}
     * @param xy           bind-pose {@code x, y} pairs of the motif's vertices ({@code double[2n]})
     * @param triangles    {@code 3} local vertex indices per triangle
     * @param colors       {@code 3} palette indices per triangle (same order; missing = {@code 0})
     * @param paletteAlpha alpha of each palette entry ({@code 0..1}); entries past the array
     *                     default to opaque, a {@code null}/empty array means "opaque palette"
     * @return the tile, or {@code null} when nothing draws (no drawable triangle, zero extent or
     *         a fully transparent palette)
     */
    public static Tile bake(int tileSize, double[] xy, int[] triangles, int[] colors,
                            float[] paletteAlpha) {
        int size = Math.max(16, Math.min(1024, tileSize));
        if (xy == null || triangles == null || triangles.length < 3) return null;
        int vertexCount = xy.length / 2;
        double[] bounds = boundsOf(xy, vertexCount, triangles);
        if (bounds == null) return null;
        double width = bounds[2] - bounds[0];
        double height = bounds[3] - bounds[1];
        double extent = Math.max(width, height);
        if (!(extent > 1e-9)) return null;

        double scale = size * FILL / extent;
        double offsetX = (size - width * scale) * 0.5 - bounds[0] * scale;
        double offsetY = (size - height * scale) * 0.5 - bounds[1] * scale;

        int[] pixels = new int[size * size];
        int paletteSize = paletteAlpha != null && paletteAlpha.length > 0
            ? paletteAlpha.length : 1;
        double[] alpha = new double[paletteSize];
        for (int i = 0; i < paletteSize; i++) {
            alpha[i] = paletteAlpha != null && i < paletteAlpha.length
                ? Math.round(paletteAlpha[i] * 255f) / 255.0 : 1.0;
        }
        double[] barycentric = new double[3];
        boolean drawn = false;
        int triangleCount = triangles.length / 3;
        for (int t = 0; t < triangleCount; t++) {
            int i0 = triangles[t * 3];
            int i1 = triangles[t * 3 + 1];
            int i2 = triangles[t * 3 + 2];
            if (!isDrawable(i0, i1, i2, vertexCount)) continue;
            int c0 = colorAt(colors, t * 3, paletteSize);
            int c1 = colorAt(colors, t * 3 + 1, paletteSize);
            int c2 = colorAt(colors, t * 3 + 2, paletteSize);
            double a0 = alpha[c0], a1 = alpha[c1], a2 = alpha[c2];
            if (a0 <= 0 && a1 <= 0 && a2 <= 0) continue;
            if (rasterize(pixels, size, xy, i0, i1, i2, c0, c1, c2, a0, a1, a2, scale, offsetX,
                    offsetY, barycentric)) {
                drawn = true;
            }
        }
        if (!drawn) return null;
        return new Tile(size, pixels, dominantIndex(pixels), averageCoverage(pixels));
    }

    /** Rasterises one triangle into the index tile; returns true when a texel was covered. */
    private static boolean rasterize(int[] pixels, int size, double[] xy, int i0, int i1, int i2,
                                     int ca, int cb, int cc, double aa, double ab, double ac,
                                     double scale, double offsetX, double offsetY,
                                     double[] barycentric) {
        double ax = xy[i0 * 2] * scale + offsetX, ay = xy[i0 * 2 + 1] * scale + offsetY;
        double bx = xy[i1 * 2] * scale + offsetX, by = xy[i1 * 2 + 1] * scale + offsetY;
        double cx = xy[i2 * 2] * scale + offsetX, cy = xy[i2 * 2 + 1] * scale + offsetY;
        double area = edge(ax, ay, bx, by, cx, cy);
        if (Math.abs(area) < 1e-9) return false;

        int minX = (int) Math.floor(Math.min(ax, Math.min(bx, cx)));
        int maxX = (int) Math.ceil(Math.max(ax, Math.max(bx, cx)));
        int minY = (int) Math.floor(Math.min(ay, Math.min(by, cy)));
        int maxY = (int) Math.ceil(Math.max(ay, Math.max(by, cy)));
        double invArea = 1.0 / area;
        boolean covered = false;
        for (int py = minY; py < maxY; py++) {
            double sy = py + 0.5;
            int row = Math.floorMod(py, size) * size;
            for (int px = minX; px < maxX; px++) {
                double sx = px + 0.5;
                barycentric[0] = edge(bx, by, cx, cy, sx, sy) * invArea;
                barycentric[1] = edge(cx, cy, ax, ay, sx, sy) * invArea;
                barycentric[2] = 1.0 - barycentric[0] - barycentric[1];
                if (barycentric[0] < -1e-6 || barycentric[1] < -1e-6
                        || barycentric[2] < -1e-6) {
                    continue;
                }
                double alpha = barycentric[0] * aa + barycentric[1] * ab + barycentric[2] * ac;
                if (alpha <= 0.003) continue;

                int[] pair = indexPair(barycentric, ca, cb, cc);
                int index = row + Math.floorMod(px, size);
                pixels[index] = composite(pixels[index], pair[0], pair[1], pair[2],
                    (int) Math.round(Math.min(1.0, alpha) * 255.0));
                covered = true;
            }
        }
        return covered;
    }

    /** Chooses the two palette indices and their blend; returns {@code [A, B, blend 0..255]}. */
    private static int[] indexPair(double[] barycentric, int ca, int cb, int cc) {
        int[] indices = {ca, cb, cc};
        int[] unique = new int[3];
        double[] weights = new double[3];
        int distinct = 0;
        for (int k = 0; k < 3; k++) {
            int found = -1;
            for (int u = 0; u < distinct; u++) {
                if (unique[u] == indices[k]) {
                    found = u;
                    break;
                }
            }
            if (found < 0) {
                unique[distinct] = indices[k];
                weights[distinct] = barycentric[k];
                distinct++;
            } else {
                weights[found] += barycentric[k];
            }
        }
        if (distinct == 1) return new int[]{unique[0], unique[0], 0};
        int best = 0, second = -1;
        for (int u = 1; u < distinct; u++) {
            if (weights[u] > weights[best]) {
                second = best;
                best = u;
            } else if (second < 0 || weights[u] > weights[second]) {
                second = u;
            }
        }
        if (second < 0) second = best == 0 ? 1 : 0;
        double total = weights[best] + weights[second];
        int blend = total > 1e-9
            ? (int) Math.round(255.0 * weights[second] / total) : 0;
        return new int[]{unique[best], unique[second], Math.max(0, Math.min(255, blend))};
    }

    /** Source-over coverage; the index pair comes from the stronger coverage. */
    private static int composite(int dst, int indexA, int indexB, int blend, int coverage) {
        int oldA = (dst >>> 24) & 0xFF;
        int combined = coverage + (oldA * (255 - coverage) + 127) / 255;
        if (coverage >= oldA) {
            return (Math.min(255, combined) << 24) | ((indexA & 0xFF) << 16)
                | ((indexB & 0xFF) << 8) | (blend & 0xFF);
        }
        return (Math.min(255, combined) << 24) | (dst & 0x00FFFFFF);
    }

    private static double edge(double ax, double ay, double bx, double by, double px, double py) {
        return (px - ax) * (by - ay) - (py - ay) * (bx - ax);
    }

    private static int dominantIndex(int[] pixels) {
        int[] counts = new int[256];
        for (int pixel : pixels) {
            int a = (pixel >>> 24) & 0xFF;
            if (a == 0) continue;
            counts[(pixel >> 16) & 0xFF]++;
        }
        int best = 0;
        for (int i = 1; i < counts.length; i++) {
            if (counts[i] > counts[best]) best = i;
        }
        return best;
    }

    private static float averageCoverage(int[] pixels) {
        long sum = 0;
        int count = 0;
        for (int pixel : pixels) {
            int a = (pixel >>> 24) & 0xFF;
            if (a == 0) continue;
            sum += a;
            count++;
        }
        return count == 0 ? 0f : (float) (sum / (count * 255.0));
    }

    private static int colorAt(int[] colors, int corner, int paletteSize) {
        int index = 0;
        if (colors != null && corner >= 0 && corner < colors.length) index = colors[corner];
        if (index < 0) index = 0;
        if (index >= paletteSize) index = paletteSize - 1;
        return index;
    }

    private static boolean isDrawable(int i0, int i1, int i2, int vertexCount) {
        return i0 >= 0 && i0 < vertexCount && i1 >= 0 && i1 < vertexCount
            && i2 >= 0 && i2 < vertexCount;
    }

    /** Bind-pose bounds of the drawable triangles as {@code {minX, minY, maxX, maxY}}, or null. */
    private static double[] boundsOf(double[] xy, int vertexCount, int[] triangles) {
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        int triangleCount = triangles.length / 3;
        for (int t = 0; t < triangleCount; t++) {
            int i0 = triangles[t * 3], i1 = triangles[t * 3 + 1], i2 = triangles[t * 3 + 2];
            if (!isDrawable(i0, i1, i2, vertexCount)) continue;
            for (int corner = 0; corner < 3; corner++) {
                int index = triangles[t * 3 + corner];
                double x = xy[index * 2], y = xy[index * 2 + 1];
                if (!Double.isFinite(x) || !Double.isFinite(y)) continue;
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
            }
        }
        return minX <= maxX && minY <= maxY ? new double[]{minX, minY, maxX, maxY} : null;
    }
}
