package com.jb.rts.mesh.vat;

import com.jb.rts.mesh.blend.BlendableMesh;
import com.jb.rts.mesh.blend.ColorPalette;

import java.util.List;
import java.util.Locale;

/**
 * Bakes mesheditor <em>export poses</em> into the GPU-skinned VAT representation used by
 * {@link VatInstancedMesh}: one {@link VatMeshData} (static bind pose + bone influences) and one
 * {@link VatAnimationData} (bone matrices of every frame, uploaded as a single {@code RGBA32F}
 * texture).
 *
 * <h3>Why this class exists</h3>
 * {@link com.jb.rts.mesh.blend.MeshExport} stores per-frame vertex <em>snapshots</em> (offsets from
 * the shared rest pose) but deliberately drops the bones — they are irrelevant to the CPU blend
 * renderer. VAT, however, skins with per-bone 2D affine matrices, so a snapshot has to be
 * expressed in bone space before the GPU can draw it.
 *
 * <p>The baker therefore assigns <b>one translation bone per expanded vertex</b>: bone {@code v}
 * of frame {@code f} is the matrix {@code T(pose_offset(v, f))}. Skinning the bind-pose vertex
 * {@code p} with weight 1 gives
 * <pre>
 *   M(v, f) · (p, 1) = p + pose_offset(v, f) = posed_vertex(v, f)
 * </pre>
 * so the shader reconstructs every exported frame exactly. Because the shader also {@code mix()}es
 * the two neighbouring frames' matrices, a fractional frame index reproduces the CPU blend
 * renderer's {@code defaultPositions + mix(offset0, offset1, t)} bit-for-bit (a translation is
 * linear, so mixing matrices and mixing offsets is the same operation).
 *
 * <h3>Cost</h3>
 * Bone rows = expanded vertex count (one triangle corner each, see {@link VatMeshData}) and the
 * matrix texture uses {@code vertexCount * frameCount * 64 bytes}. That is cheap for the editor's
 * meshes (hundreds of vertices) and is what makes an unmodified export file playable through the
 * VAT pipeline. For large meshes export a real bone skinning texture with the mesheditor's
 * {@code VatExporter} instead — one bone row per bone is orders of magnitude smaller.
 *
 * <p><b>Guard.</b> {@link #bake} checks {@link #checkFits} <em>before</em> it allocates the matrix
 * array: a pose bake that cannot fit {@code GL_MAX_TEXTURE_SIZE} (height = vertices, width =
 * frames × 4) or the {@link #DEFAULT_MAX_MATRIX_BYTES} CPU budget fails with an
 * {@link IllegalArgumentException} that names the exact cost instead of exhausting the heap. A
 * renderer that knows the real GL limit passes it as {@link Limits} (as {@code MeshClipLoader}
 * does).
 *
 * <h3>Limitations (inherited from the export format)</h3>
 * <ul>
 *   <li><b>Colours are per vertex.</b> VAT holds one colour per vertex in the static buffer, so
 *       the bind pose's colour indexes are baked there. Per-frame colour overrides of the export
 *       are baked into a separate {@code RGBA8} colour strip
 *       ({@link VatFrameColorTexture}) that the shader mixes between frames, which restores the
 *       CPU blend renderer's colour blending exactly.</li>
 *   <li><b>{@code z} is draw order.</b> The 2D shader passes {@code a_position.z} through
 *       unchanged, so a per-frame {@code z} offset is stored in the matrix but has no effect.</li>
 *   <li><b>Timing is passed through, not invented.</b> The authored {@code frameTimes} (when the
 *       caller has them) are copied verbatim, so the animation keeps the export's playback speed
 *       and its zero-length attachment switch pairs
 *       ({@link VatAnimationData#isSwitchSample(int)}). {@code fps} is metadata only: it is the
 *       grid the animation falls back to when no times exist and otherwise just mirrors the
 *       clip's nominal rate. Renderers that drive their own timing (like {@code MeshPlayer}) write
 *       the fractional frame index directly.</li>
 * </ul>
 */
public final class VatPoseBaker {

    /** Frame rate used by {@link #bake(String, List, ColorPalette)}. */
    public static final float DEFAULT_FPS = 30f;

    /**
     * Default cap for the CPU matrix array of one pose bake: <b>64 MiB</b>. It only catches bakes
     * that could not be played anyway; the real GPU limit is {@link Limits#maxTextureSize()}.
     */
    public static final long DEFAULT_MAX_MATRIX_BYTES = 64L * 1024 * 1024;

    private VatPoseBaker() {}

    /** A baked static bind-pose mesh plus the animation sampled by the VAT renderer. */
    public record Result(VatMeshData mesh, VatAnimationData animation) {}

    /**
     * Limits a pose bake is checked against before it allocates its matrix array.
     *
     * @param maxTextureSize {@code GL_MAX_TEXTURE_SIZE} of the target context (texture height =
     *                       vertex rows, width = {@code frameCount * 4})
     * @param maxMatrixBytes maximum CPU bytes the {@code vertexCount * frameCount * 16} float array
     *                       may occupy
     */
    public record Limits(int maxTextureSize, long maxMatrixBytes) {

        /** Limits of a desktop context: 16384 texels and a 64 MiB matrix budget. */
        public static final Limits DEFAULT =
            new Limits(16_384, DEFAULT_MAX_MATRIX_BYTES);

        public Limits {
            if (maxTextureSize <= 0) {
                throw new IllegalArgumentException(
                    "maxTextureSize must be > 0, was " + maxTextureSize);
            }
            if (maxMatrixBytes <= 0) {
                throw new IllegalArgumentException(
                    "maxMatrixBytes must be > 0, was " + maxMatrixBytes);
            }
        }
    }

    /** Bakes with {@link #DEFAULT_FPS} (clip timing is not used by the VAT shader). */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette) {
        return bake(animationName, poses, palette, DEFAULT_FPS);
    }

    /**
     * Bakes one animation's poses into VAT data.
     *
     * @param animationName name recorded in {@link VatAnimationData} (for logs / tooling)
     * @param poses         the animation's frames, in playback order; every frame must share the
     *                      topology and the {@code defaultPositions} of the first one
     * @param palette       colour palette the poses' colour indexes refer to (may be
     *                      {@code null}, vertices then become white)
     * @param fps           nominal frame rate for {@link VatAnimationData}, must be {@code > 0}
     * @return the static mesh data and the baked animation
     * @throws IllegalArgumentException when the poses are missing, empty or disagree on topology
     */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette, float fps) {
        return bake(animationName, poses, palette, fps, null);
    }

    /**
     * Bakes one animation's poses into VAT data, optionally marking attachment
     * vertices so the runtime snaps their frame index instead of blending them.
     *
     * @param stepVertices one flag per expanded vertex ({@code null} for none)
     */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette, float fps, boolean[] stepVertices) {
        return bake(animationName, poses, palette, fps, stepVertices, null);
    }

    /**
     * Same as {@link #bake(String, List, ColorPalette, float, boolean[])}, plus
     * per-frame attachment step flags (a flag marks a frame whose attachment
     * state differs from the previous one; the shader snaps there).
     */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette, float fps, boolean[] stepVertices,
                              boolean[] stepFrames) {
        return bake(animationName, poses, palette, fps, stepVertices, stepFrames, null);
    }

    /**
     * Same as {@link #bake(String, List, ColorPalette, float, boolean[], boolean[])}, plus
     * per-vertex texture coordinates for the static mesh data.
     */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette, float fps, boolean[] stepVertices,
                              boolean[] stepFrames, float[] uvs) {
        return bake(animationName, poses, palette, fps, null, stepVertices, stepFrames, uvs);
    }

    /**
     * Full form: carries per-vertex texture coordinates into the static mesh data
     * ({@code 2} floats per expanded vertex, see {@link VatMeshData#uvs()}) <b>and</b> keeps the
     * clip's authored keyframe times.
     *
     * <p>{@code uvs} may be {@code null} or empty for meshes drawn with their palette colours.
     * {@code frameTimes} may be {@code null} (then the animation is a uniform {@code 1/fps} grid),
     * but when it is given it must hold exactly one entry per pose. The array is stored verbatim,
     * so the editor's zero-length <b>switch pairs</b> survive the bake and
     * {@link VatAnimationData#isStepFrame(int)} keeps snapping there — a pose export has no
     * {@code stepFrames} mask to rely on.
     */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette, float fps, float[] frameTimes,
                              boolean[] stepVertices, boolean[] stepFrames, float[] uvs) {
        return bake(animationName, poses, palette, fps, false, frameTimes, stepVertices,
            stepFrames, uvs);
    }

    /**
     * Full form that also carries the clip's <b>looping</b> flag into
     * {@link VatAnimationData}. A bone-less export stores the flag per animation in
     * {@link com.jb.rts.mesh.blend.MeshExport#animationLooping}; the player passes it here so a
     * pose-baked clip loops exactly when the file declares it — a skinned clip gets the same value
     * through {@link VatSkinBaker}. It is never inferred from the animation's name.
     *
     * @param looping {@code true} when the animation should wrap last → first frame
     */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette, float fps, boolean looping,
                              float[] frameTimes, boolean[] stepVertices, boolean[] stepFrames,
                              float[] uvs) {
        return bake(animationName, poses, palette, fps, looping, frameTimes, stepVertices,
            stepFrames, uvs, Limits.DEFAULT);
    }

    /**
     * Full form with explicit {@link Limits}: the matrix-texture size and the CPU matrix budget
     * are checked <b>before</b> the {@code vertexCount * frameCount * 16} float array is
     * allocated, so an oversized pose fallback fails for that clip instead of exhausting the
     * heap.
     *
     * @throws IllegalArgumentException when the poses are missing/empty/disagree on topology, or
     *                                  when the bake does not fit {@code limits}
     */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette, float fps, boolean looping,
                              float[] frameTimes, boolean[] stepVertices, boolean[] stepFrames,
                              float[] uvs, Limits limits) {
        return bake(animationName, poses, palette, fps, looping, frameTimes, stepVertices,
            stepFrames, uvs, null, limits);
    }

    /**
     * Full form with explicit {@link Limits} and the dedicated version-12 pattern UV stream.
     *
     * @param patternUvs {@code a_patternUv} pairs (2 floats per expanded vertex), or {@code null}
     */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette, float fps, boolean looping,
                              float[] frameTimes, boolean[] stepVertices, boolean[] stepFrames,
                              float[] uvs, float[] patternUvs, Limits limits) {
        return bake(animationName, poses, palette, fps, looping, frameTimes, stepVertices,
            stepFrames, uvs, patternUvs, null, limits);
    }

    /**
     * Full form with an explicit island-local planar UV table.
     *
     * @param patternLocalUvs island-local planar UVs (2 floats per expanded vertex), or
     *                        {@code null}
     */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette, float fps, boolean looping,
                              float[] frameTimes, boolean[] stepVertices, boolean[] stepFrames,
                              float[] uvs, float[] patternUvs, float[] patternLocalUvs,
                              Limits limits) {
        return bake(animationName, poses, palette, fps, looping, frameTimes, stepVertices,
            stepFrames, uvs, patternUvs, patternLocalUvs, null, limits);
    }

    /**
     * Full form with the version-14 per-object flow index table.
     *
     * @param patternFlow {@code a_patternFlow} indices (1 float per expanded vertex), or
     *                    {@code null} for a v12/v13 export
     */
    public static Result bake(String animationName, List<BlendableMesh> poses,
                              ColorPalette palette, float fps, boolean looping,
                              float[] frameTimes, boolean[] stepVertices, boolean[] stepFrames,
                              float[] uvs, float[] patternUvs, float[] patternLocalUvs,
                              float[] patternFlow, Limits limits) {
        if (limits == null) {
            throw new IllegalArgumentException("limits cannot be null.");
        }
        if (poses == null || poses.isEmpty()) {
            throw new IllegalArgumentException(
                "At least one pose is required to bake a VAT animation.");
        }
        if (frameTimes != null && frameTimes.length != poses.size()) {
            throw new IllegalArgumentException("frameTimes must hold one entry per pose ("
                + poses.size() + "), was " + frameTimes.length + ".");
        }

        BlendableMesh bind = poses.get(0);
        int vertexCount = bind.vertexCount();
        if (vertexCount == 0) {
            throw new IllegalArgumentException("Cannot bake an empty pose into VAT data.");
        }
        // VatMeshData expects an implicit triangle list: 3t, 3t+1, 3t+2.
        if (vertexCount % 3 != 0) {
            throw new IllegalArgumentException(
                "VAT needs an expanded triangle list (vertexCount % 3 == 0), but the poses have "
                    + vertexCount + " vertices.");
        }
        for (int i = 1; i < poses.size(); i++) {
            BlendableMesh pose = poses.get(i);
            if (pose == null || !bind.sameTopology(pose)) {
                throw new IllegalArgumentException(
                    "Pose " + i + " does not share the bind pose's topology ("
                        + vertexCount + " vertices / " + bind.triangleCount() + " triangles).");
            }
        }

        int frameCount = poses.size();
        // Before *any* allocation: an oversized bake must fail with its exact cost, not with an
        // OutOfMemoryError halfway through the matrix array.
        checkFits(animationName, vertexCount, frameCount, limits);

        float[] positions = new float[vertexCount * BlendableMesh.POSITION_FLOATS];
        System.arraycopy(bind.defaultPositions, 0, positions, 0,
            Math.min(bind.defaultPositions.length, positions.length));

        float[] colors = VatPalette.resolve(bind, palette);

        // One translation bone per expanded vertex, weight 1 (the other two influences stay at 0
        // and are skipped by the shader).
        final int influences = VatFormat.INFLUENCES;
        int[] boneIds = new int[vertexCount * influences];
        float[] weights = new float[vertexCount * influences];
        String[] boneNames = new String[vertexCount];
        for (int v = 0; v < vertexCount; v++) {
            int base = v * influences;
            for (int k = 0; k < influences; k++) {
                boneIds[base + k] = v;
            }
            weights[base] = 1f;
            boneNames[v] = "vertex" + v;
        }

        float[] matrices = bakeMatrices(poses, vertexCount, frameCount);

        // Per-frame colour overrides (fire flicker, flashes, …). Null when every frame uses the
        // bind pose's colours, which keeps the GPU cost at zero for ordinary meshes. The indexes
        // themselves are kept as well, so a palette edit can rebuild the strip without a rebake
        // (see VatInstancedMesh#refreshPalette).
        int[] frameColorIndices = VatPalette.frameColorIndices(poses);
        int[] frameColors = frameColorIndices != null
            ? VatPalette.resolveFrameColors(frameColorIndices, vertexCount, frameCount, palette)
            : null;

        VatMeshData meshData = new VatMeshData(positions, colors, boneIds, weights, null, boneNames,
            stepVertices, uvs != null && uvs.length > 0 ? uvs : null, bind.colorIndices,
            patternUvs, patternLocalUvs, patternFlow);
        VatAnimationData animationData = new VatAnimationData(
            animationName, vertexCount, frameCount, fps, looping, frameTimes, matrices,
            vertexCount, frameColors, stepFrames, frameColorIndices);
        return new Result(meshData, animationData);
    }

    // -----------------------------------------------------------------------
    // Size guard
    // -----------------------------------------------------------------------

    /**
     * CPU bytes one pose bake needs for its matrix array:
     * {@code vertexCount * frameCount * VatFormat.FLOATS_PER_MATRIX * Float.BYTES}
     * ({@code vertexCount * frameCount * 64}).
     *
     * @param vertexCount expanded vertices (= matrix rows)
     * @param frameCount  frames of the clip (= 4 texels each)
     */
    public static long matrixBytes(int vertexCount, int frameCount) {
        return (long) vertexCount * frameCount * VatFormat.FLOATS_PER_MATRIX * Float.BYTES;
    }

    /** Human-readable byte count for logs/messages, e.g. {@code "768 B"}, {@code "4.25 MiB"}. */
    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kib = bytes / 1024.0;
        if (kib < 1024) return String.format(Locale.ROOT, "%.1f KiB", kib);
        double mib = kib / 1024.0;
        if (mib < 1024) return String.format(Locale.ROOT, "%.2f MiB", mib);
        double gib = mib / 1024.0;
        if (gib < 1024) return String.format(Locale.ROOT, "%.2f GiB", gib);
        return String.format(Locale.ROOT, "%.2f TiB", gib / 1024.0);
    }

    /**
     * Throws when a pose bake of {@code vertexCount} rows × {@code frameCount} frames cannot fit
     * {@code limits}, <b>without allocating anything</b>.
     *
     * <p>The matrix texture has one row per expanded vertex and {@code frameCount * 4} texels of
     * width, so both axes must fit {@code GL_MAX_TEXTURE_SIZE}; the CPU matrix array
     * ({@link #matrixBytes}) must fit the byte budget. The message names the exact cost and the
     * limit so a failing clip can be reported instead of silently exhausting the heap.</p>
     *
     * @throws IllegalArgumentException when the bake exceeds the texture size or matrix budget
     */
    public static void checkFits(String animationName, int vertexCount, int frameCount,
                                 Limits limits) {
        if (limits == null) {
            throw new IllegalArgumentException("limits cannot be null.");
        }
        int width = VatFormat.textureWidth(frameCount);
        long bytes = matrixBytes(vertexCount, frameCount);
        if (width <= limits.maxTextureSize() && vertexCount <= limits.maxTextureSize()
                && bytes <= limits.maxMatrixBytes()) {
            return;
        }
        throw new IllegalArgumentException(String.format(Locale.ROOT,
            "Pose bake '%s' needs %d rows x %d frames = %s of matrices (texture %dx%d), which "
                + "exceeds the pose-bake limits (GL_MAX_TEXTURE_SIZE %d, matrix budget %s). "
                + "Shorten the clip, reduce the mesh, or export a bone skin with VatExporter.",
            animationName, vertexCount, frameCount, formatBytes(bytes), width, vertexCount,
            limits.maxTextureSize(), formatBytes(limits.maxMatrixBytes())));
    }

    // -----------------------------------------------------------------------
    // Baking helpers
    // -----------------------------------------------------------------------

    /**
     * Builds the bone-matrix array: for every vertex row and frame a 2D translation matrix
     * {@code T(dx, dy, dz)} in column-major order (see {@link VatFormat}).
     */
    private static float[] bakeMatrices(List<BlendableMesh> poses, int vertexCount,
                                        int frameCount) {
        float[] matrices = new float[VatFormat.matrixFloatCount(vertexCount, frameCount)];
        for (int frame = 0; frame < frameCount; frame++) {
            float[] offsets = poses.get(frame).positions;
            for (int v = 0; v < vertexCount; v++) {
                int o = VatFormat.matrixFloatOffset(v, frame, frameCount);
                int i3 = v * BlendableMesh.POSITION_FLOATS;
                // Column-major identity: m00 (0), m11 (5), m22 (10), m33 (15).
                matrices[o]      = 1f;
                matrices[o + 5]  = 1f;
                matrices[o + 10] = 1f;
                matrices[o + 15] = 1f;
                // Column 3 holds the translation (m03, m13, m23).
                matrices[o + 12] = offsets[i3];
                matrices[o + 13] = offsets[i3 + 1];
                matrices[o + 14] = offsets[i3 + 2];
            }
        }
        return matrices;
    }
}
