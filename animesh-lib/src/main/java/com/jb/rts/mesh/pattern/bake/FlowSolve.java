package com.jb.rts.mesh.pattern.bake;

/**
 * GL-free Poisson integration of a flow direction grid into scalar flow coordinates.
 *
 * <p>A direction alone cannot drive a tiling pattern: the shader needs {@code u/v}. The editor used
 * to bake those coordinates into the version-15 {@code pattern_flow_coord.png} grid; since export
 * version 17 the JSON carries only the <b>authored direction grid</b> per connected object
 * ({@code pattern.flowFields[].directions}) and this class rebuilds the coordinate field at load.
 * It is the same solver as the editor's {@code FlowSolver}: the least-squares problem "find a
 * scalar {@code v} whose gradient follows the field and a scalar {@code u} whose gradient is
 * perpendicular to it" ({@code Δv = div(F)}, {@code Δu = div(R90(F))}) with Neumann boundaries and
 * a small Tikhonov term, solved by a matrix-free conjugate gradient, followed by a bounded
 * local-gradient relaxation that keeps the coordinate density stable at skeleton transitions.</p>
 *
 * <p>The inputs are exactly the two byte grids the mask/flow codec stores: {@code angles} (one
 * byte per texel, {@code 360/256} degrees) and {@code confidence} ({@code 0} = no direction).
 * Texels without confidence get coordinate {@code 0} and are excluded from every operator.</p>
 */
public final class FlowSolve {

    private static final int MAX_ITERATIONS = 180;
    private static final float TIKHONOV = 1e-4f;
    /** Local coordinate-gradient envelope after the global normalisation (mean gradient = 1). */
    public static final float MIN_LOCAL_GRADIENT = 0.25f;
    public static final float MAX_LOCAL_GRADIENT = 2.0f;
    private static final int DISTORTION_PASSES = 8;

    private FlowSolve() {
    }

    /**
     * Solved coordinates of one object's flow field.
     *
     * @param width   grid edge in texels
     * @param height  grid edge in texels
     * @param coordU  solved flow coordinate along the field, world units, one per texel
     * @param coordV  solved flow coordinate across the field
     * @param minU    smallest {@code coordU} over the covered texels (decode range)
     * @param maxU    largest {@code coordU}
     * @param minV    smallest {@code coordV}
     * @param maxV    largest {@code coordV}
     */
    public record Result(int width, int height, float[] coordU, float[] coordV,
                         float minU, float maxU, float minV, float maxV) {

        /** True when no texel carries a coordinate (empty field or all-zero confidence). */
        public boolean isFlat() {
            return !(maxU > minU) || !(maxV > minV);
        }
    }

    /**
     * Solves coordinates from a direction grid; the direction grid is not modified.
     *
     * @param width         grid edge in texels
     * @param height        grid edge in texels
     * @param angles        one angle byte per texel ({@code 360/256} degrees)
     * @param confidence    one confidence byte per texel ({@code 0} = no direction)
     * @param unitsPerTexel world units covered by one grid texel; the normalised gradient is
     *                      multiplied by it so a coordinate grows by 1 per <b>world unit</b>
     *                      (which keeps the motif {@code step} in mesh units)
     * @throws IllegalArgumentException when the grid dimensions do not match the arrays
     */
    public static Result solve(int width, int height, byte[] angles, byte[] confidence,
                               double unitsPerTexel) {
        int w = Math.max(2, width);
        int h = Math.max(2, height);
        int n = w * h;
        if (angles == null || confidence == null || angles.length != n || confidence.length != n) {
            throw new IllegalArgumentException("flow direction grid must hold " + w + "x" + h
                + " = " + n + " angle and confidence bytes");
        }
        double texel = unitsPerTexel > 0 && Double.isFinite(unitsPerTexel) ? unitsPerTexel : 1.0;
        float[] fx = new float[n];
        float[] fy = new float[n];
        boolean[] valid = new boolean[n];
        for (int i = 0; i < n; i++) {
            if ((confidence[i] & 0xFF) == 0) continue;
            valid[i] = true;
            double angle = (angles[i] & 0xFF) * (2.0 * Math.PI / 256.0);
            fx[i] = (float) Math.cos(angle);
            fy[i] = (float) Math.sin(angle);
        }

        float[] rhsV = divergence(fx, fy, valid, w, h);
        float[] negFy = new float[n];
        for (int i = 0; i < n; i++) negFy[i] = -fy[i];
        float[] rhsU = divergence(negFy, fx, valid, w, h);   // div(R90(F)) = div(-Fy, Fx)
        float[] v = conjugateGradient(rhsV, valid, w, h);
        float[] u = conjugateGradient(rhsU, valid, w, h);

        subtractMean(v, valid);
        subtractMean(u, valid);
        normaliseGradient(v, valid, w, h);
        normaliseGradient(u, valid, w, h);
        limitDistortion(v, valid, w, h);
        limitDistortion(u, valid, w, h);
        // Restore the global mean gradient: the limiter changes local derivatives but must not
        // silently change the mesh-unit scale of `step`.
        normaliseGradient(v, valid, w, h);
        normaliseGradient(u, valid, w, h);

        float scale = (float) texel;
        float[] coordU = new float[n];
        float[] coordV = new float[n];
        float minU = Float.MAX_VALUE, maxU = -Float.MAX_VALUE;
        float minV = Float.MAX_VALUE, maxV = -Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            if (!valid[i]) continue;
            coordU[i] = u[i] * scale;
            coordV[i] = v[i] * scale;
            minU = Math.min(minU, coordU[i]);
            maxU = Math.max(maxU, coordU[i]);
            minV = Math.min(minV, coordV[i]);
            maxV = Math.max(maxV, coordV[i]);
        }
        if (minU > maxU) {
            minU = maxU = minV = maxV = 0f;
        }
        return new Result(w, h, coordU, coordV, minU, maxU, minV, maxV);
    }

    private static float[] divergence(float[] x, float[] y, boolean[] valid, int w, int h) {
        float[] out = new float[w * h];
        for (int py = 0; py < h; py++) {
            for (int px = 0; px < w; px++) {
                int i = py * w + px;
                if (!valid[i]) continue;
                int xm = px > 0 ? i - 1 : i;
                int xp = px < w - 1 ? i + 1 : i;
                int ym = py > 0 ? i - w : i;
                int yp = py < h - 1 ? i + w : i;
                float value = (x[xp] - x[xm]) * 0.5f + (y[yp] - y[ym]) * 0.5f;
                // Neumann boundary flux ∂u/∂n = F·n. Without it a constant field has zero
                // divergence and the Poisson solve would return a constant (no stripes).
                if (px == 0 || !valid[i - 1]) value -= x[i];
                if (px == w - 1 || !valid[i + 1]) value += x[i];
                if (py == 0 || !valid[i - w]) value -= y[i];
                if (py == h - 1 || !valid[i + w]) value += y[i];
                out[i] = value;
            }
        }
        return out;
    }

    /** Solves {@code A x = rhs} with the 5-point Laplacian (Neumann) using conjugate gradient. */
    private static float[] conjugateGradient(float[] rhs, boolean[] valid, int w, int h) {
        int n = w * h;
        float[] x = new float[n];
        float[] r = new float[n];
        float[] p = new float[n];
        float[] ap = new float[n];
        System.arraycopy(rhs, 0, r, 0, n);
        System.arraycopy(rhs, 0, p, 0, n);
        double rsOld = dot(r, r);
        if (rsOld <= 1e-12) return x;

        for (int iteration = 0; iteration < MAX_ITERATIONS; iteration++) {
            applyLaplacian(p, ap, valid, w, h);
            double pAp = dot(p, ap);
            if (Math.abs(pAp) <= 1e-20) break;
            double alpha = rsOld / pAp;
            for (int i = 0; i < n; i++) {
                if (!valid[i]) continue;
                x[i] += (float) (alpha * p[i]);
                r[i] -= (float) (alpha * ap[i]);
            }
            double rsNew = dot(r, r);
            if (rsNew < 1e-8 * (1 + rsOld)) break;
            double beta = rsNew / rsOld;
            for (int i = 0; i < n; i++) {
                p[i] = r[i] + (float) (beta * p[i]);
            }
            rsOld = rsNew;
        }
        return x;
    }

    private static void applyLaplacian(float[] src, float[] dst, boolean[] valid, int w, int h) {
        for (int py = 0; py < h; py++) {
            for (int px = 0; px < w; px++) {
                int i = py * w + px;
                if (!valid[i]) {
                    dst[i] = 0f;
                    continue;
                }
                float diagonal = TIKHONOV;
                float sum = 0f;
                if (px > 0 && valid[i - 1]) { diagonal += 1f; sum += src[i - 1]; }
                if (px < w - 1 && valid[i + 1]) { diagonal += 1f; sum += src[i + 1]; }
                if (py > 0 && valid[i - w]) { diagonal += 1f; sum += src[i - w]; }
                if (py < h - 1 && valid[i + w]) { diagonal += 1f; sum += src[i + w]; }
                dst[i] = diagonal * src[i] - sum;
            }
        }
    }

    /**
     * Limits the local gradient magnitude around the global mean. Poisson coordinates can
     * compress/stretch noticeably where the skeleton direction changes (spine to legs); this
     * relaxation only touches texels whose local gradient leaves the envelope and leaves a
     * uniform field untouched. It preserves the mean scale, so the motif step stays in mesh units.
     */
    static void limitDistortion(float[] values, boolean[] valid, int w, int h) {
        if (values == null || valid == null || values.length != w * h) return;
        for (int pass = 0; pass < DISTORTION_PASSES; pass++) {
            float[] copy = values.clone();
            for (int py = 1; py < h - 1; py++) {
                for (int px = 1; px < w - 1; px++) {
                    int i = py * w + px;
                    if (!valid[i] || !valid[i - 1] || !valid[i + 1]
                            || !valid[i - w] || !valid[i + w]) continue;
                    float gx = (copy[i + 1] - copy[i - 1]) * 0.5f;
                    float gy = (copy[i + w] - copy[i - w]) * 0.5f;
                    float gradient = (float) Math.hypot(gx, gy);
                    if (gradient >= MIN_LOCAL_GRADIENT && gradient <= MAX_LOCAL_GRADIENT) {
                        continue;
                    }
                    float average = (copy[i - 1] + copy[i + 1]
                            + copy[i - w] + copy[i + w]) * 0.25f;
                    values[i] = copy[i] + (average - copy[i]) * 0.5f;
                }
            }
        }
    }

    private static void subtractMean(float[] values, boolean[] valid) {
        double sum = 0;
        int count = 0;
        for (int i = 0; i < values.length; i++) {
            if (!valid[i]) continue;
            sum += values[i];
            count++;
        }
        if (count == 0) return;
        float mean = (float) (sum / count);
        for (int i = 0; i < values.length; i++) {
            if (valid[i]) values[i] -= mean;
        }
    }

    private static void normaliseGradient(float[] values, boolean[] valid, int w, int h) {
        double sum = 0;
        int count = 0;
        for (int py = 0; py < h - 1; py++) {
            for (int px = 0; px < w - 1; px++) {
                int i = py * w + px;
                if (!valid[i] || !valid[i + 1] || !valid[i + w]) continue;
                float dx = values[i + 1] - values[i];
                float dy = values[i + w] - values[i];
                sum += Math.hypot(dx, dy);
                count++;
            }
        }
        if (count == 0) return;
        double mean = sum / count;
        if (mean <= 1e-6) return;
        float scale = (float) (1.0 / mean);
        for (int i = 0; i < values.length; i++) {
            if (valid[i]) values[i] *= scale;
        }
    }

    private static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) sum += (double) a[i] * b[i];
        return sum;
    }
}
