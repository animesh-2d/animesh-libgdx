package com.jb.rts.mesh.vat;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;

/**
 * Immutable GPU animation: every bone pose of one mesheditor animation baked into a flat float
 * array that is uploaded as a single {@code RGBA32F} texture (see {@link VatFormat} for the
 * layout).
 *
 * <h3>No per-object work</h3>
 * The runtime never multiplies matrices on the CPU. Gameplay code only needs two numbers per
 * instance: a world position and a <b>fractional frame index</b>:
 * <pre>{@code
 * float baseFrame = animation.frameAt(stateTime);      // 0..frameCount-1, fractional
 * batch.begin();
 * for (Unit u : units) {
 *     batch.add(u.x, u.y, animation.wrapFrame(baseFrame + u.phaseFrames));
 * }
 * batch.render(camera.combined);                       // ONE glDrawArraysInstanced
 * }</pre>
 *
 * <h3>Keyframe timing</h3>
 * The mesheditor stores an explicit time (in milliseconds) per keyframe, so the baker records
 * those times ({@link #frameTimes()}, seconds) and {@link #frameAt(float)} converts seconds into
 * the fractional frame index by interpolating between keyframe times. When a file has no
 * per-frame times the animation is treated as a uniform {@code fps} grid.
 *
 * <h3>Zero-length pairs = an instant switch</h3>
 * Two neighbouring frames may share a timestamp ({@code frameTimes[i] == frameTimes[i + 1]}).
 * The mesheditor writes such a pair wherever a <b>gated attachment</b> (geometry that is either
 * placed on a slot or collapsed to size 0) appears or disappears: frame {@code i} is the last
 * frame of the old state, frame {@code i + 1} the first frame of the new one. No time passes
 * between the two, so {@link #frameAt(float)} never returns a value inside the pair, the
 * <em>later</em> sample wins on the exact timestamp, and {@link #isSwitchSample(int)} marks the
 * pair — {@link #isStepFrame(int)} reports it as a step so the shader snaps instead of
 * interpolating a zero-scale bone through a half-size state.
 *
 * <p>Pair contract: duplicates are always <b>interior</b> (never the first two or the last two
 * frames, because a clip must not start or end inside a state change), they never overlap, and
 * every other time is strictly non-decreasing.
 *
 * <p>The per-frame mask of the JSON export ({@code stepFrames}) is <b>not</b> part of the
 * {@code .vat} container, so {@link #isStepFrame(int)} also honours the pair rule: a file written
 * before the format knew about masks keeps snapping without a version bump.
 */
public final class VatAnimationData {

    private final String  name;
    private final int     boneCount;
    private final int     frameCount;
    private final float   fps;
    private final boolean looping;
    private final float[] frameTimes;   // seconds, non-decreasing, length == frameCount
                                        // (equal neighbours: an attachment switch pair)
    private final float[] boneMatrices; // boneCount * frameCount * 16, see VatFormat
    private final int[]   frameColors;  // vertexCount * frameCount packed RGBA, or null
    private final int[]   frameColorIndices; // vertexCount * frameCount palette indexes, or null
    private final int     colorVertexCount; // vertex rows of frameColors (0 = none)
    private final boolean[] stepFrames; // per frame: attachment snap, or empty

    /**
     * Creates animation data.
     *
     * @param name         animation name (for logs / tooling, may be empty)
     * @param boneCount    number of bone rows
     * @param frameCount   number of frame columns ({@code frameCount * 4} texels wide)
     * @param fps          nominal frames per second (used when {@code frameTimes} is null)
     * @param looping      whether playback wraps from the last frame back to frame 0
     * @param frameTimes   keyframe times in seconds (may be {@code null} for a uniform grid)
     * @param boneMatrices baked matrices, laid out as described in {@link VatFormat}
     */
    public VatAnimationData(String name, int boneCount, int frameCount, float fps,
                            boolean looping, float[] frameTimes, float[] boneMatrices) {
        this(name, boneCount, frameCount, fps, looping, frameTimes, boneMatrices,
            0, null, null);
    }

    /**
     * Creates animation data with an optional <b>per-frame colour strip</b>.
     *
     * <p>Export formats can override the vertex colours per animation frame
     * ({@code animations[].frames[].colors} in the mesheditor JSON). The static vertex
     * buffer holds one colour per vertex, so those overrides live in a separate
     * {@code RGBA8} texture that the vertex shader samples for both neighbouring frames
     * and {@code mix()}es with the same weight it uses for the positions — this is the
     * GPU equivalent of the CPU blend renderer's colour blending.
     *
     * @param colorVertexCount number of expanded vertices in the colour strip (0 when
     *                         {@code frameColors} is {@code null})
     * @param frameColors      {@code colorVertexCount * frameCount} packed RGBA texels
     *                         ({@code 0xAABBGGRR}, see {@link VatFrameColorTexture}),
     *                         or {@code null} to keep the static {@code a_color}
     */
    public VatAnimationData(String name, int boneCount, int frameCount, float fps,
                            boolean looping, float[] frameTimes, float[] boneMatrices,
                            int colorVertexCount, int[] frameColors) {
        this(name, boneCount, frameCount, fps, looping, frameTimes, boneMatrices,
            colorVertexCount, frameColors, null);
    }

    /**
     * Creates animation data with optional per-frame colours and attachment step flags.
     *
     * @param stepFrames one flag per frame ({@code true} = attachment geometry snaps at that
     *                   frame instead of blending into it), or {@code null}
     */
    public VatAnimationData(String name, int boneCount, int frameCount, float fps,
                            boolean looping, float[] frameTimes, float[] boneMatrices,
                            int colorVertexCount, int[] frameColors, boolean[] stepFrames) {
        this(name, boneCount, frameCount, fps, looping, frameTimes, boneMatrices,
            colorVertexCount, frameColors, stepFrames, null);
    }

    /**
     * Creates animation data that additionally keeps the <b>palette indexes</b> its colour strip
     * was resolved from.
     *
     * <p>With this table the strip can be rebuilt after a palette edit without re-baking the
     * animation: {@link VatInstancedMesh#refreshPalette(com.jb.rts.mesh.blend.ColorPalette)}
     * resolves these indexes against the edited palette and re-uploads the strip — the same
     * colour ramps the bake produced (see {@code VatPalette.resolveFrameColors}).
     *
     * @param frameColorIndices {@code colorVertexCount * frameCount} palette indexes (frame-major),
     *                          or {@code null} when the strip's origin is unknown (legacy
     *                          {@code .vat} files, blended clips)
     */
    public VatAnimationData(String name, int boneCount, int frameCount, float fps,
                            boolean looping, float[] frameTimes, float[] boneMatrices,
                            int colorVertexCount, int[] frameColors, boolean[] stepFrames,
                            int[] frameColorIndices) {
        if (boneCount <= 0) {
            throw new IllegalArgumentException("boneCount must be > 0, was " + boneCount);
        }
        if (frameCount <= 0) {
            throw new IllegalArgumentException("frameCount must be > 0, was " + frameCount);
        }
        if (boneMatrices == null
                || boneMatrices.length != VatFormat.matrixFloatCount(boneCount, frameCount)) {
            throw new IllegalArgumentException(
                "boneMatrices must hold boneCount*frameCount*"
                    + VatFormat.FLOATS_PER_MATRIX + " = "
                    + VatFormat.matrixFloatCount(boneCount, frameCount) + " floats.");
        }
        if (frameTimes != null && frameTimes.length != frameCount) {
            throw new IllegalArgumentException(
                "frameTimes must hold frameCount = " + frameCount + " entries, was "
                    + frameTimes.length);
        }
        if (frameColors != null) {
            if (colorVertexCount <= 0) {
                throw new IllegalArgumentException(
                    "colorVertexCount must be > 0 when frameColors are given, was "
                        + colorVertexCount);
            }
            if (frameColors.length != VatFormat.colorTexelCount(colorVertexCount, frameCount)) {
                throw new IllegalArgumentException(
                    "frameColors must hold colorVertexCount*frameCount = "
                        + VatFormat.colorTexelCount(colorVertexCount, frameCount)
                        + " texels, was " + frameColors.length);
            }
        }
        if (stepFrames != null && stepFrames.length != 0 && stepFrames.length != frameCount) {
            throw new IllegalArgumentException(
                "stepFrames must hold frameCount = " + frameCount + " entries, was "
                    + stepFrames.length);
        }
        if (frameColorIndices != null) {
            if (frameColors == null) {
                throw new IllegalArgumentException(
                    "frameColorIndices need a frameColors strip to be resolved into.");
            }
            if (frameColorIndices.length != frameColors.length) {
                throw new IllegalArgumentException(
                    "frameColorIndices must hold " + frameColors.length
                        + " entries (colorVertexCount * frameCount), was "
                        + frameColorIndices.length);
            }
        }
        this.name = name != null ? name : "";
        this.boneCount = boneCount;
        this.frameCount = frameCount;
        this.fps = fps > 0f ? fps : 24f;
        this.looping = looping;
        this.frameTimes = frameTimes;
        this.boneMatrices = boneMatrices;
        this.frameColors = frameColors;
        this.frameColorIndices = frameColorIndices != null ? frameColorIndices.clone() : null;
        this.colorVertexCount = frameColors != null ? colorVertexCount : 0;
        this.stepFrames = stepFrames != null ? stepFrames : new boolean[0];
    }

    /** Creates a uniform-frame-rate animation ({@code frameTimes == null}). */
    public static VatAnimationData uniform(String name, int boneCount, int frameCount, float fps,
                                           boolean looping, float[] boneMatrices) {
        return new VatAnimationData(name, boneCount, frameCount, fps, looping, null, boneMatrices);
    }

    // -----------------------------------------------------------------------
    // Metadata
    // -----------------------------------------------------------------------

    /** Animation name (never {@code null}). */
    public String name() {
        return name;
    }

    /** Number of bone rows in the texture. */
    public int boneCount() {
        return boneCount;
    }

    /** Number of baked frames. */
    public int frameCount() {
        return frameCount;
    }

    /** Nominal frame rate (frames per second). */
    public float fps() {
        return fps;
    }

    /** True when playback should wrap from the last frame back to frame 0. */
    public boolean looping() {
        return looping;
    }

    /** Baked matrix texture width in texels ({@code frameCount * 4}). */
    public int textureWidth() {
        return VatFormat.textureWidth(frameCount);
    }

    /** Baked matrix texture height in texels ({@code boneCount}). */
    public int textureHeight() {
        return VatFormat.textureHeight(boneCount);
    }

    /** Raw baked matrices. Do not modify. */
    public float[] boneMatrices() {
        return boneMatrices;
    }

    /**
     * Keyframe times in seconds, or {@code null} for a uniform {@code 1/fps} grid.
     *
     * <p>Non-decreasing; equal neighbours mark an instant attachment switch
     * ({@link #isSwitchSample(int)}).
     */
    public float[] frameTimes() {
        return frameTimes;
    }

    // -----------------------------------------------------------------------
    // Per-frame colours
    // -----------------------------------------------------------------------

    /** True when this animation carries per-frame vertex colour overrides. */
    public boolean hasFrameColors() {
        return frameColors != null;
    }

    /** Number of expanded vertex rows in the colour strip (0 when {@link #hasFrameColors()} is false). */
    public int colorVertexCount() {
        return colorVertexCount;
    }

    /**
     * True when this animation must snap attachment geometry at least once — either because an
     * explicit {@code stepFrames} mask flags a frame or because the timeline contains a
     * zero-length switch pair (see the class comment).
     */
    public boolean hasStepFrames() {
        for (boolean step : stepFrames) {
            if (step) return true;
        }
        return hasSwitchSamples();
    }

    /** Per-frame step flags (empty when the animation has a mask). Do not modify. */
    public boolean[] stepFrames() {
        return stepFrames;
    }

    /**
     * True when {@code frame} must snap attachment geometry instead of blending into it.
     *
     * <p>Two sources are equivalent here: the JSON export's per-frame mask (kept by the bakers)
     * and a zero-length pair in {@link #frameTimes()} — the only switch marker a loaded
     * {@code .vat} file carries, because the container has no block for the mask.
     *
     * @param frame frame index; out-of-range values are simply "no step"
     */
    public boolean isStepFrame(int frame) {
        boolean masked = frame >= 0 && frame < stepFrames.length && stepFrames[frame];
        return masked || isSwitchSample(frame);
    }

    /**
     * True when {@code frame} is the <b>later half</b> of a zero-length pair, i.e. the first frame
     * of a new attachment state: {@code frameTimes[frame] == frameTimes[frame - 1]}.
     *
     * <p>Because both frames share one timestamp, {@link #frameAt(float)} never produces a value
     * between them — the GPU can only blend <em>into</em> this frame, which is exactly what the
     * step rule suppresses. Frame {@code 1} cannot be a switch sample by contract (a clip never
     * starts with a state change), so {@code frame 0} needs no special case: there is no
     * predecessor to share its time with.
     *
     * @param frame frame index; out-of-range values are never switch samples
     */
    public boolean isSwitchSample(int frame) {
        return frameTimes != null && frame > 0 && frame < frameCount
            && frameTimes[frame] == frameTimes[frame - 1];
    }

    /** True when this clip contains at least one zero-length (attachment switch) pair. */
    public boolean hasSwitchSamples() {
        if (frameTimes == null) return false;
        for (int frame = 1; frame < frameCount; frame++) {
            if (frameTimes[frame] == frameTimes[frame - 1]) return true;
        }
        return false;
    }

    /**
     * Packed colour strip ({@code colorVertexCount * frameCount} texels,
     * {@code 0xAABBGGRR} — the memory order is R,G,B,A), or {@code null}.
     *
     * <p>Texel index of vertex {@code v} at frame {@code f}:
     * {@link VatFormat#frameColorTexel(int, int, int)}. Do not modify.
     */
    public int[] frameColors() {
        return frameColors;
    }

    /**
     * Per-frame colour <b>palette indexes</b> the strip was resolved from
     * ({@code colorVertexCount * frameCount} entries, frame-major), or {@code null} when the strip
     * has no known palette origin (legacy {@code .vat} files, clips blended on the CPU).
     *
     * <p>{@link VatInstancedMesh#refreshPalette(com.jb.rts.mesh.blend.ColorPalette)} resolves this
     * table against an edited palette to refresh the strip. Do not modify.
     */
    public int[] frameColorIndices() {
        return frameColorIndices;
    }

    /** True when {@link #frameColorIndices()} can rebuild the strip after a palette edit. */
    public boolean hasFrameColorIndices() {
        return frameColorIndices != null;
    }

    /** Colour strip texture width in texels ({@code min(vertexCount, 2048)}). */
    public int colorTextureWidth() {
        return VatFormat.colorTextureWidth(colorVertexCount);
    }

    /** Colour strip texture height in texels ({@code ceil(vertexCount * frameCount / row)}). */
    public int colorTextureHeight() {
        return VatFormat.colorTextureHeight(colorVertexCount, frameCount);
    }

    /** Length of the clip in seconds (time of the last keyframe). */
    public float duration() {
        if (frameTimes != null) {
            return frameTimes[frameCount - 1];
        }
        return (frameCount - 1) / fps;
    }

    /** Time in seconds of frame {@code frame} (clamped to the clip range). */
    public float timeOfFrame(int frame) {
        if (frameTimes != null) {
            return frameTimes[MathUtils.clamp(frame, 0, frameCount - 1)];
        }
        return MathUtils.clamp(frame, 0, frameCount - 1) / fps;
    }

    // -----------------------------------------------------------------------
    // Time → frame
    // -----------------------------------------------------------------------

    /**
     * Converts a playback time into a <b>fractional frame index</b> for {@code a_instanceFrame}.
     * The result is clamped to {@code [0, frameCount-1]}; the GPU interpolates between the two
     * neighbouring frames. Call this once per animation and frame, then add each instance's phase
     * offset in frames (see {@link #wrapFrame(float)}).
     *
     * <p>On a zero-length switch pair ({@code frameTimes[i] == frameTimes[i + 1]}) two rules keep
     * the result outside the pair: the search picks the <b>later</b> index on an exact hit
     * ({@code <=}, not {@code <}) and a span shorter than {@code 1e-6 s} yields {@code t = 0}.
     * So an attachment never renders in a state between "placed" and "collapsed". An instance
     * phase offset can still land inside the pair; {@link #wrapFrame(float)} moves such an index
     * onto the pair's earlier frame, so the old state is held for an instant of zero length.
     *
     * @param seconds playback time in seconds
     */
    public float frameAt(float seconds) {
        if (frameTimes == null) {
            return MathUtils.clamp(seconds * fps, 0f, frameCount - 1f);
        }
        if (seconds <= frameTimes[0]) return 0f;
        int last = frameCount - 1;
        if (seconds >= frameTimes[last]) return last;

        int lo = 0;
        int hi = last;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (frameTimes[mid] <= seconds) lo = mid;
            else hi = mid;
        }
        float span = frameTimes[hi] - frameTimes[lo];
        float t = span > 1e-6f ? (seconds - frameTimes[lo]) / span : 0f;
        return lo + t;
    }

    /**
     * Wraps a fractional frame index into the animation's range: modulo for looping clips,
     * clamping otherwise. Use it after adding an instance's phase offset.
     *
     * <p>An instance phase can move the index <em>into</em> a zero-length switch pair, where the
     * two neighbouring frames hold the same instant but different attachment states. Such an index
     * is moved onto the pair's earlier frame, i.e. the old state is held for an instant of zero
     * length. Without this the GPU would blend "placed" and "collapsed" and draw the attachment at
     * half size — also on the {@code .vat} path, which carries no step mask that could snap it.
     */
    public float wrapFrame(float frame) {
        if (looping) {
            float f = frame % frameCount;
            return snapOutOfSwitchPair(f < 0f ? f + frameCount : f);
        }
        return snapOutOfSwitchPair(MathUtils.clamp(frame, 0f, frameCount - 1f));
    }

    /** Moves an index that fell strictly inside a zero-length pair onto its earlier frame. */
    private float snapOutOfSwitchPair(float frame) {
        if (frameTimes == null) return frame;
        int lo = (int) frame;                       // frame >= 0, so this is floor()
        if (lo + 1 >= frameCount) return frame;
        return frameTimes[lo] == frameTimes[lo + 1] ? lo : frame;
    }

    // -----------------------------------------------------------------------
    // Tooling (CPU access, never called per instance / per frame)
    // -----------------------------------------------------------------------

    /**
     * Reads one baked matrix into {@code out} (column-major, exactly like the GPU sees it).
     * Intended for tools, debugging and tests — not for runtime skinning.
     */
    public Matrix4 boneMatrix(int boneIndex, int frameIndex, Matrix4 out) {
        if (boneIndex < 0 || boneIndex >= boneCount) {
            throw new IndexOutOfBoundsException("boneIndex " + boneIndex + " / " + boneCount);
        }
        if (frameIndex < 0 || frameIndex >= frameCount) {
            throw new IndexOutOfBoundsException("frameIndex " + frameIndex + " / " + frameCount);
        }
        int o = VatFormat.matrixFloatOffset(boneIndex, frameIndex, frameCount);
        System.arraycopy(boneMatrices, o, out.val, 0, VatFormat.FLOATS_PER_MATRIX);
        return out;
    }

    @Override
    public String toString() {
        return "VatAnimationData{name='" + name + "', bones=" + boneCount + ", frames=" + frameCount
            + ", fps=" + fps + ", looping=" + looping + ", texture=" + textureWidth() + "x"
            + textureHeight()
            + (frameColors != null ? ", colors=" + colorTextureWidth() + "x"
                + colorTextureHeight() : "")
            + "}";
    }
}