package com.jb.rts.mesh.vat;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes.Usage;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.Disposable;
import com.jb.rts.mesh.blend.ColorPalette;
import com.jb.rts.mesh.pattern.PatternSetInfo;
import com.jb.rts.mesh.pattern.WatercolorInfo;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Draws an unbounded number of copies of one GPU-skinned mesh in a <b>single instanced draw
 * call</b> — 100k+ instances per call on any GL 3.x / GL ES 3.0 device.
 *
 * <h3>What lives on the GPU</h3>
 * <ul>
 *   <li><b>Static bind-pose VBO</b> — uploaded by the constructor
 *       ({@link VatMeshData#toInterleavedVertices()}) and re-uploaded by
 *       {@link #refreshPalette(ColorPalette)} when a palette colour is edited:
 *       {@code a_position} (vec3), {@code a_color} (ColorPacked),
 *       {@code a_boneIds} (vec3, Usage.Generic unit 0),
 *       {@code a_weights} (vec3, Usage.Generic unit 1).</li>
 *   <li><b>Optional pattern buffer</b> — {@code a_patternUv} (vec2) per expanded vertex, uploaded
 *       only when the mesh carries a version-12 pattern UV channel
 *       ({@link VatMeshData#hasPatternUvs()}). The layer textures (atlas, coverage masks, flow
 *       coordinates and flow <b>directions</b>) and the 32-bit per-instance
 *       mask ({@code a_instancePatternMask}) select and paint the layers; both are optional, so an
 *       unpainted mesh is byte-identical to before.</li>
 *   <li><b>Optional UV VBO</b> — {@code a_texcoord0} (vec2) per expanded vertex, uploaded only
 *       when the mesh has texture coordinates ({@link VatMeshData#hasUvs()}).</li>
 *   <li><b>Comic ink map</b> — optional {@code pattern_ink.png} on texture unit 9 plus a
 *       256-wide palette on unit 10, handed in by {@link #setInkAssets(VatInkAssets)}. It is
 *       sampled in the same {@code a_patternUv} space and gated by its own stable bit of the
 *       per-instance mask, so an outline costs one texture fetch and no extra attribute.</li>
 *   <li><b>Watercolor drying-rim map</b> — optional {@code pattern_rim.png} on texture unit 12,
 *       handed in by {@link #setRimAssets(VatRimAssets)}. The wash's coffee-stain rim samples it
 *       instead of the ink map, so a rim needs no ink outline; without it the rim falls back to
 *       the ink map (pre-rim documents render unchanged).</li>
 *   <li><b>Model texture</b> — optional {@link Texture} on texture unit 4, passed to the
 *       constructor and <b>owned by the caller</b> (one picture serves all animations of an
 *       export). The fragment shader samples it instead of the per-vertex Gouraud colours and
 *       discards transparent texels.</li>
 *   <li><b>Bone matrix texture</b> — one {@code RGBA32F} texture per animation
 *       ({@link VatBoneTexture}), never updated at runtime.</li>
 *   <li><b>Colour strip</b> — optional {@code RGBA8} texture with one texel per expanded vertex
 *       and frame ({@link VatFrameColorTexture}, texture unit 1). Present only when the export
 *       overrides vertex colours per frame; the shader then mixes the two neighbouring frames so
 *       colour blending matches the CPU blend renderer.</li>
 *   <li><b>Step mask</b> — optional {@code RGBA8} texture with one texel per expanded vertex
 *       ({@link VatStepTexture}, texture unit 2). Present only when the mesh has attachment
 *       geometry; it identifies the vertices whose state must switch instantly.</li>
 *   <li><b>Per-frame step flags</b> — optional {@code RGBA8} texture with one texel per baked frame
 *       ({@link VatFrameStepTexture}, texture unit 3). Present only when the clip changes the
 *       attachment state; the shader snaps the interval that ends at such a frame, so a placement
 *       or removal never grows/shrinks while every other interval interpolates normally.</li>
 *   <li><b>Instance VBO</b> — {@value #FLOATS_PER_INSTANCE} floats per instance
 *       ({@value #BYTES_PER_INSTANCE} bytes), streamed with {@code glBufferSubData} once per
 *       frame:
 *       <pre>
 *  offset  field               attribute
 *  ------  ------------------  ------------------
 *     0    x, y                a_instancePos   (vec2)
 *     8    frame               a_instanceFrame (float, fractional, e.g. 4.5)
 *    12    rotation (radians)  a_instanceRot   (float)
 *    16    scaleX, scaleY      a_instanceScale (vec2)
 *    24    r, g, b, a          a_instanceTint  (vec4)
 *    40    palette row         a_instancePaletteRow (float)
 *       </pre>
 *       A separate integer VBO holds one 32-bit {@code a_instancePatternMask} per instance, so
 *       the float record stays exactly 44 bytes and all 32 layer bits remain exact.</li>
 * </ul>
 *
 * <h3>Per-object CPU cost</h3>
 * Writing 11 floats and one pattern-mask int into preallocated buffers. No matrix maths, no
 * per-object upload, no material changes — the entire crowd is one
 * {@code glDrawArraysInstanced} call.
 *
 * <h3>Usage</h3>
 * <pre>{@code
 * VatFile.Content content = VatFile.load(Gdx.files.internal("meshes/unit_idle.vat"));
 * VatInstancedMesh batch = new VatInstancedMesh(content.mesh(), content.animation(), 200_000);
 *
 * public void render() {
 *     float baseFrame = content.animation().frameAt(stateTime);
 *
 *     batch.begin();
 *     for (Unit unit : units) {
 *         batch.add(unit.x, unit.y, content.animation().wrapFrame(baseFrame + unit.phase),
 *                   unit.facing, unit.scale);          // rotation + uniform scale
 *     }
 *     batch.render(camera.combined);                   // 1 draw call for all units
 * }
 * }</pre>
 *
 * <h3>Requirements</h3>
 * OpenGL ES 3.0 / OpenGL 3.2 core ({@code Gdx.gl30 != null}) for instancing, vertex texture fetch
 * and {@code RGBA32F} textures.
 *
 * <p>{@link VatMeshData} / {@link VatAnimationData} are immutable and may be shared, but every
 * {@code VatInstancedMesh} owns its own static VBO, instance buffer and bone texture (one renderer
 * per mesh + animation pair).
 */
public final class VatInstancedMesh implements Disposable {

    /** Floats per instance (pos 2 + frame 1 + rot 1 + scale 2 + tint 4 + palette row 1). */
    public static final int FLOATS_PER_INSTANCE = 11;

    /** Bytes per instance. */
    public static final int BYTES_PER_INSTANCE = FLOATS_PER_INSTANCE * Float.BYTES;

    // Instance attribute byte offsets inside one instance record.
    private static final int OFFSET_POS   = 0;
    private static final int OFFSET_FRAME = 8;
    private static final int OFFSET_ROT   = 12;
    private static final int OFFSET_SCALE = 16;
    private static final int OFFSET_TINT  = 24;
    private static final int OFFSET_PALETTE_ROW = 40;

    // -----------------------------------------------------------------------

    private final VatMeshData meshData;
    private VatAnimationData animation;
    private final int maxInstances;

    private final Mesh gpuMesh;
    private final ShaderProgram shader;
    private final VatBoneTexture boneTexture;
    /** Per-frame colour strip, or {@code null} when the animation uses one colour per vertex. */
    private final VatFrameColorTexture frameColorTexture;
    /** Per-vertex attachment step mask, or {@code null} when the mesh has no attachments. */
    private final VatStepTexture stepTexture;
    /** Per-frame attachment step flags, or {@code null} when the clip has no switches. */
    private final VatFrameStepTexture stepFrameTexture;

    private final int vaoHandle;
    private final int instanceVboHandle;
    /** Static per-vertex UV buffer ({@code 2} floats each); {@code 0} when the mesh has no UVs. */
    private final int uvVboHandle;
    /**
     * Static per-vertex <b>pattern UV</b> buffer ({@link VatFormat#PATTERN_FLOATS_PER_VERTEX}
     * floats each); {@code 0} when the mesh paints no pattern.
     */
    private final int patternUvVboHandle;
    /**
     * Optional static per-vertex island-local planar UV buffer
     * ({@link VatFormat#PATTERN_LOCAL_FLOATS_PER_VERTEX} floats each); {@code 0} when absent.
     */
    private final int patternLocalUvVboHandle;
    /**
     * Optional static per-vertex flow-array index buffer ({@code a_patternFlow}, version 14);
     * {@code 0} for a v12/v13 bake.
     */
    private final int patternFlowVboHandle;
    /**
     * Streaming per-instance 32-bit layer mask ({@code GL_UNSIGNED_INT}, one value per instance);
     * always allocated, because every instance needs a defined mask (0 = no layers).
     */
    private final int patternMaskVboHandle;
    private final IntBuffer patternMaskBuffer;
    private final FloatBuffer instanceBuffer;

    /** Model texture (texture unit 4), or {@code null}. Owned by the caller — never disposed here. */
    private final Texture texture;

    /**
     * Atlas, masks, flow maps and palette of the version-12 pattern, or {@code null}. Owned by the
     * caller (one set serves every batch of an export) — never disposed here.
     */
    private VatPatternAssets patternAssets;
    /**
     * Distance/arc map and palette of the version-16 comic ink outline, or {@code null}. Owned by
     * the caller (one set serves every batch of an export) — never disposed here.
     */
    private VatInkAssets inkAssets;
    /**
     * Distance map of the watercolor drying-rim edge set (texture unit 12), or {@code null}. Owned
     * by the caller (one set serves every batch of an export) — never disposed here. While it is
     * {@code null} the drying rim keeps sampling the ink map, so pre-rim exports render unchanged.
     */
    private VatRimAssets rimAssets;
    /**
     * Watercolor / aquarelle wash of this batch (animesh-libgdx v0.19), or {@code null} while the
     * pass is off. Pure uniform state — no texture, no asset to own, and it works on every mesh
     * (the shader samples the bind-pose position).
     */
    private WatercolorInfo watercolor;
    /**
     * Mask used by the convenience {@code add(...)} overloads. Explicit mask overloads ignore it.
     * Default {@code 0}: a game opts into layers per instance.
     */
    private int defaultPatternMask;
    /** Palette row used by the convenience {@code add(...)} overloads. */
    private int defaultPaletteRow;

    private int currentInstanceCount;

    /** Bind-pose bounds {@code [minX, minY, width, height]}, used to normalise the mask pattern. */
    private final float[] localBounds = new float[4];
    /** Mask mode currently uploaded to {@link VatShaders#UNIFORM_DEBUG_PATTERN}. */
    private int debugPattern = VatShaders.PATTERN_OFF;

    private final int locPos;
    private final int locFrame;
    private final int locRot;
    private final int locScale;
    private final int locTint;
    private final int locUv;
    /** Location of the per-vertex pattern-UV attribute, or {@code -1} when the shader dropped it. */
    private final int locPatternUv;
    /** Location of the optional island-local planar UV attribute. */
    private final int locPatternLocalUv;
    /** Location of the optional per-object flow index attribute (version 14). */
    private final int locPatternFlow;
    /** Location of the integer per-instance mask attribute. */
    private final int locPatternMask;
    /** Location of the per-instance palette-row attribute. */
    private final int locPaletteRow;

    // -----------------------------------------------------------------------
    // Construction
    // -----------------------------------------------------------------------

    /**
     * Uploads the static mesh and the animation and prepares the instanced pipeline.
     *
     * @param meshData     static bind-pose geometry + bone influences
     * @param animation    baked bone matrices (one texture)
     * @param maxInstances capacity of the per-frame instance stream
     */
    public VatInstancedMesh(VatMeshData meshData, VatAnimationData animation, int maxInstances) {
        this(meshData, animation, maxInstances, null);
    }

    /**
     * Same as {@link #VatInstancedMesh(VatMeshData, VatAnimationData, int)}, plus an optional
     * <b>model texture</b>.
     *
     * <p>When {@code texture} is not {@code null}, the mesh's UVs
     * ({@link VatMeshData#uvs()}) are uploaded as a second static VBO and the fragment shader
     * samples the texture instead of the per-vertex (Gouraud) colours; the per-instance tint
     * still multiplies the texel and transparent texels are discarded. This is the runtime
     * counterpart of the mesheditor's texture-mapped preview, so a textured mesh exported with
     * {@code JsonMeshExporter} (version 6) looks the same in the player.
     *
     * <p>The texture is <b>not</b> owned by this batch: every animation of one export shares a
     * single instance, so the caller keeps and disposes it ({@link #texture()}).
     *
     * @throws IllegalArgumentException when a texture is given for a mesh without UVs
     */
    public VatInstancedMesh(VatMeshData meshData, VatAnimationData animation, int maxInstances,
                            Texture texture) {
        if (meshData == null || animation == null) {
            throw new IllegalArgumentException("meshData and animation must not be null.");
        }
        if (Gdx.gl30 == null) {
            throw new IllegalStateException(
                "VatInstancedMesh requires OpenGL ES 3.0 / OpenGL 3.x (Gdx.gl30 is null).");
        }
        if (maxInstances <= 0) {
            throw new IllegalArgumentException("maxInstances must be > 0, was " + maxInstances);
        }
        if ((long) maxInstances * BYTES_PER_INSTANCE > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                "maxInstances " + maxInstances + " exceeds the 2 GiB instance-buffer limit.");
        }
        if (texture != null && !meshData.hasUvs()) {
            throw new IllegalArgumentException(
                "A model texture needs per-vertex UVs, but the mesh has none.");
        }
        this.meshData = meshData;
        this.animation = animation;
        this.maxInstances = maxInstances;
        this.texture = texture;
        // The diagnostic mask pattern is derived from the bind-pose position, so it needs the
        // bounds to normalise a mesh authored in mm the same way as one authored in metres.
        bindPoseBounds(meshData.positions(), localBounds);

        // ---- static geometry: ONE upload, never touched again --------------------
        VertexAttribute[] attributes = {
            new VertexAttribute(Usage.Position, 3, VatShaders.ATTR_POSITION),
            new VertexAttribute(Usage.ColorPacked, 4, VatShaders.ATTR_COLOR),
            new VertexAttribute(Usage.Generic, VatFormat.INFLUENCES, VatShaders.ATTR_BONE_IDS, 0),
            new VertexAttribute(Usage.Generic, VatFormat.INFLUENCES, VatShaders.ATTR_WEIGHTS, 1)
        };
        // VertexBufferObject (not the default VAO-backed buffer on GL3): this class owns its own
        // VAO so that the static attributes and the per-instance attributes share one state block.
        gpuMesh = new Mesh(Mesh.VertexDataType.VertexBufferObject, true,
            meshData.vertexCount(), 0, attributes);
        gpuMesh.setVertices(meshData.toInterleavedVertices());

        shader = VatShaders.createProgram();

        locPos   = requiredAttribute(VatShaders.ATTR_INSTANCE_POS);
        locFrame = requiredAttribute(VatShaders.ATTR_INSTANCE_FRAME);
        locRot   = requiredAttribute(VatShaders.ATTR_INSTANCE_ROT);
        locScale = requiredAttribute(VatShaders.ATTR_INSTANCE_SCALE);
        locTint  = requiredAttribute(VatShaders.ATTR_INSTANCE_TINT);
        // The UV attribute is part of the shared shader body; a texture without it cannot work.
        locUv    = shader.getAttributeLocation(VatShaders.ATTR_TEXCOORD);
        if (texture != null && locUv < 0) {
            throw new IllegalStateException("VAT shader does not declare attribute '"
                + VatShaders.ATTR_TEXCOORD + "'. Log:\n" + shader.getLog());
        }
        // The pattern UV is optional: only a v12-painted mesh binds it. The instance mask is
        // mandatory because the shader declares and reads it; it defaults to 0 (no layers).
        locPatternUv = shader.getAttributeLocation(VatShaders.ATTR_PATTERN_UV);
        if (meshData.hasPatternUvs() && locPatternUv < 0) {
            throw new IllegalStateException("VAT shader does not declare attribute '"
                + VatShaders.ATTR_PATTERN_UV + "'. Log:\n" + shader.getLog());
        }
        locPatternLocalUv = shader.getAttributeLocation(VatShaders.ATTR_PATTERN_LOCAL_UV);
        if (meshData.hasPatternLocalUvs() && locPatternLocalUv < 0) {
            throw new IllegalStateException("VAT shader does not declare attribute '"
                + VatShaders.ATTR_PATTERN_LOCAL_UV + "'. Log:\n" + shader.getLog());
        }
        locPatternFlow = shader.getAttributeLocation(VatShaders.ATTR_PATTERN_FLOW);
        if (meshData.hasPatternFlow() && locPatternFlow < 0) {
            throw new IllegalStateException("VAT shader does not declare attribute '"
                + VatShaders.ATTR_PATTERN_FLOW + "'. Log:\n" + shader.getLog());
        }
        locPatternMask = requiredAttribute(VatShaders.ATTR_INSTANCE_PATTERN_MASK);
        locPaletteRow = requiredAttribute(VatShaders.ATTR_INSTANCE_PALETTE_ROW);

        boneTexture = new VatBoneTexture(animation);

        // ---- optional per-frame colour strip (restores frame-to-frame colour blending) ----
        if (animation.hasFrameColors() && animation.colorVertexCount() != meshData.vertexCount()) {
            throw new IllegalArgumentException("Animation colour strip describes "
                + animation.colorVertexCount() + " vertices but the mesh has "
                + meshData.vertexCount() + ".");
        }
        frameColorTexture = animation.hasFrameColors() ? new VatFrameColorTexture(animation) : null;
        stepTexture = meshData.hasStepVertices() ? new VatStepTexture(meshData) : null;
        stepFrameTexture = animation.hasStepFrames()
            ? new VatFrameStepTexture(animation) : null;

        // ---- streaming instance buffer ------------------------------------------
        IntBuffer handles = BufferUtils.newIntBuffer(1);
        Gdx.gl.glGenBuffers(1, handles);
        instanceVboHandle = handles.get(0);
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, instanceVboHandle);
        Gdx.gl.glBufferData(GL20.GL_ARRAY_BUFFER,
            maxInstances * BYTES_PER_INSTANCE, null, GL20.GL_DYNAMIC_DRAW);
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, 0);

        instanceBuffer = BufferUtils.newFloatBuffer(maxInstances * FLOATS_PER_INSTANCE);

        // Per-instance 32-bit pattern mask, streamed beside the float instance record. A separate
        // integer buffer (not a float field) keeps all 32 bits exact on every GL 3 / ES 3 device.
        IntBuffer maskHandle = BufferUtils.newIntBuffer(1);
        Gdx.gl.glGenBuffers(1, maskHandle);
        patternMaskVboHandle = maskHandle.get(0);
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, patternMaskVboHandle);
        Gdx.gl.glBufferData(GL20.GL_ARRAY_BUFFER, maxInstances * Integer.BYTES, null,
            GL20.GL_DYNAMIC_DRAW);
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, 0);
        patternMaskBuffer = BufferUtils.newIntBuffer(maxInstances);

        // ---- optional static UV buffer (only for textured meshes) ----------------
        uvVboHandle = locUv >= 0 && meshData.hasUvs() ? createStaticBuffer(meshData.uvs()) : 0;

        // ---- optional static pattern-UV buffer (only for v12-painted meshes) ------
        patternUvVboHandle = locPatternUv >= 0 && meshData.hasPatternUvs()
            ? createStaticBuffer(meshData.patternUvs()) : 0;
        patternLocalUvVboHandle = locPatternLocalUv >= 0 && meshData.hasPatternLocalUvs()
            ? createStaticBuffer(meshData.patternLocalUvs()) : 0;
        patternFlowVboHandle = locPatternFlow >= 0 && meshData.hasPatternFlow()
            ? createStaticBuffer(meshData.patternFlow()) : 0;

        // ---- VAO: static attributes + per-instance attributes -------------------
        IntBuffer vaoHandleBuffer = BufferUtils.newIntBuffer(1);
        Gdx.gl30.glGenVertexArrays(1, vaoHandleBuffer);
        vaoHandle = vaoHandleBuffer.get(0);
        setupVao();

        // ---- immutable uniforms --------------------------------------------------
        shader.bind();
        shader.setUniformi(VatShaders.UNIFORM_BONES, 0);
        shader.setUniformf("u_frameCount", animation.frameCount());
        shader.setUniformf("u_loop", animation.looping() ? 1f : 0f);
        shader.setUniformf("u_overrideColor", 1f, 0f, 1f, 1f);
        shader.setUniformf("u_useOverride", 0f);
        // Colour strip lives on texture unit 1; the geometry uniforms are valid either way.
        shader.setUniformi(VatShaders.UNIFORM_FRAME_COLORS, 1);
        shader.setUniformf(VatShaders.UNIFORM_HAS_FRAME_COLORS, frameColorTexture != null ? 1f : 0f);
        shader.setUniformf(VatShaders.UNIFORM_COLOR_ROW_LENGTH,
            VatFormat.colorRowLength(meshData.vertexCount()));
        shader.setUniformf(VatShaders.UNIFORM_COLOR_VERTEX_COUNT, meshData.vertexCount());
        shader.setUniformf(VatShaders.UNIFORM_HAS_STEP, stepTexture != null ? 1f : 0f);
        shader.setUniformi(VatShaders.UNIFORM_STEP, 2);
        shader.setUniformf(VatShaders.UNIFORM_STEP_ROW_LENGTH,
            VatFormat.colorRowLength(meshData.vertexCount()));
        shader.setUniformf(VatShaders.UNIFORM_HAS_STEP_FRAMES,
            stepFrameTexture != null ? 1f : 0f);
        shader.setUniformi(VatShaders.UNIFORM_STEP_FRAMES, 3);
        shader.setUniformf(VatShaders.UNIFORM_STEP_FRAME_ROW_LENGTH,
            stepFrameTexture != null ? stepFrameTexture.rowLength() : 1f);
        // Model texture lives on texture unit 4; the switch disables the sampler when absent.
        shader.setUniformi(VatShaders.UNIFORM_TEXTURE, 4);
        shader.setUniformf(VatShaders.UNIFORM_HAS_TEXTURE, texture != null ? 1f : 0f);
        // Version-12 pattern is off until setPatternAssets() supplies the atlas/masks/flow/palette;
        // a patterned mesh nobody configured then looks exactly like an unpainted one.
        shader.setUniformf(VatShaders.UNIFORM_HAS_PATTERN_DATA, 0f);
        shader.setUniformi(VatShaders.UNIFORM_PATTERN_LAYER_COUNT, 0);
        shader.setUniformf(VatShaders.UNIFORM_HAS_PATTERN_FLOW,
            meshData.hasPatternFlow() ? 1f : 0f);
        shader.setUniformf(VatShaders.UNIFORM_HAS_PATTERN_LOCAL_UV,
            meshData.hasPatternLocalUvs() ? 1f : 0f);
        // Version-16 comic ink is off until setInkAssets() supplies the distance/arc map; the
        // sampler units are fixed here so a later setInkAssets() only uploads values.
        shader.setUniformi(VatShaders.UNIFORM_INK_MAP, VatInkAssets.MAP_UNIT);
        shader.setUniformi(VatShaders.UNIFORM_INK_PALETTE, VatInkAssets.PALETTE_UNIT);
        shader.setUniformf(VatShaders.UNIFORM_HAS_INK, 0f);
        shader.setUniformi(VatShaders.UNIFORM_INK_BIT, -1);
        shader.setUniformi(VatShaders.UNIFORM_INK_PALETTE_ROWS, 0);
        // The drying-rim edge set is off until setRimAssets() supplies its map; without assets the
        // shader falls back to the ink map (u_hasRim = 0).
        shader.setUniformi(VatShaders.UNIFORM_RIM_MAP, VatRimAssets.MAP_UNIT);
        shader.setUniformi(VatShaders.UNIFORM_RIM_PALETTE, VatRimAssets.PALETTE_UNIT);
        shader.setUniformi(VatShaders.UNIFORM_RIM_PALETTE_ROWS, 0);
        shader.setUniformf(VatShaders.UNIFORM_HAS_RIM, 0f);
        shader.setUniformf(VatShaders.UNIFORM_RIM_DISTANCE_RANGE, 0f);
        shader.setUniformf(VatShaders.UNIFORM_RIM_HALF_WIDTH, 0f);
        shader.setUniformf(VatShaders.UNIFORM_RIM_FEATHER, 0f);
        // Diagnostic body mask: bind-pose bounds for the normalisation plus the default state
        // (off, solar gold #FFB830 as the team colour). See setDebugPattern(int).
        shader.setUniformf(VatShaders.UNIFORM_LOCAL_MIN, localBounds[0], localBounds[1]);
        shader.setUniformf(VatShaders.UNIFORM_LOCAL_SIZE, localBounds[2], localBounds[3]);
        shader.setUniformf(VatShaders.UNIFORM_DEBUG_COLOR, 1f, 0.72f, 0.19f);
        shader.setUniformf(VatShaders.UNIFORM_DEBUG_PATTERN, (float) debugPattern);
        // Watercolor wash (v0.19): the shader treats an unset strength as 0, but writing the block
        // explicitly documents the state and keeps a caller's manual uniform edits predictable.
        uploadWatercolor(null);

        if (Gdx.app != null) {
            Gdx.app.log("VatInstancedMesh", String.format(
                "VAT '%s': %d vertices, %d triangles, %d bones x %d frames (%dx%d RGBA32F), "
                    + "max %d instances%s%s.",
                animation.name(), meshData.vertexCount(), meshData.triangleCount(),
                animation.boneCount(), animation.frameCount(),
                animation.textureWidth(), animation.textureHeight(), maxInstances,
                frameColorTexture != null
                    ? String.format(", per-frame colours %dx%d RGBA8",
                        frameColorTexture.width(), frameColorTexture.height())
                    : "",
                texture != null
                    ? String.format(", model texture %dx%d", texture.getWidth(), texture.getHeight())
                    : ""));
        }
    }

    /** Looks up a required vertex attribute and fails loudly when the shader dropped it. */
    private int requiredAttribute(String alias) {
        int location = shader.getAttributeLocation(alias);
        if (location < 0) {
            throw new IllegalStateException("VAT shader does not declare attribute '" + alias
                + "'. Log:\n" + shader.getLog());
        }
        return location;
    }

    /**
     * Computes the bind-pose bounds of the mesh as {@code [minX, minY, width, height]} — the
     * normalisation basis of the diagnostic mask pattern. Degenerate (empty) geometry falls back
     * to a unit square so the shader never divides by zero.
     */
    private static void bindPoseBounds(float[] positions, float[] out) {
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            minX = Math.min(minX, positions[i]);
            maxX = Math.max(maxX, positions[i]);
            minY = Math.min(minY, positions[i + 1]);
            maxY = Math.max(maxY, positions[i + 1]);
        }
        if (minX > maxX || minY > maxY) {
            out[0] = -0.5f;
            out[1] = -0.5f;
            out[2] = 1f;
            out[3] = 1f;
            return;
        }
        out[0] = minX;
        out[1] = minY;
        out[2] = Math.max(maxX - minX, 1e-6f);
        out[3] = Math.max(maxY - minY, 1e-6f);
    }

    /**
     * Uploads a per-vertex float table (model UVs, pattern UVs) into a dedicated static VBO. A
     * separate buffer instead of widening the interleaved layout keeps an untextured, unpainted
     * mesh at exactly {@code 40} bytes per vertex: the attribute only exists when the mesh
     * actually carries the channel.
     *
     * @param data the floats to upload (one VBO entry per expanded vertex per component)
     * @return the GL buffer handle
     */
    private static int createStaticBuffer(float[] data) {
        FloatBuffer buffer = BufferUtils.newFloatBuffer(data.length);
        buffer.put(data).flip();

        IntBuffer handle = BufferUtils.newIntBuffer(1);
        Gdx.gl.glGenBuffers(1, handle);
        int vbo = handle.get(0);
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, vbo);
        Gdx.gl.glBufferData(GL20.GL_ARRAY_BUFFER, data.length * 4, buffer, GL20.GL_STATIC_DRAW);
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, 0);
        return vbo;
    }

    /**
     * Builds the VAO. The static attributes come from {@link Mesh#bind(ShaderProgram)}; the five
     * float instance attributes and the integer pattern mask are bound with a divisor of 1 (one
     * value per instance instead of per vertex).
     */
    private void setupVao() {
        Gdx.gl30.glBindVertexArray(vaoHandle);

        gpuMesh.bind(shader);

        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, instanceVboHandle);
        int stride = BYTES_PER_INSTANCE;
        bindInstanceAttribute(locPos,   2, OFFSET_POS,   stride);
        bindInstanceAttribute(locFrame, 1, OFFSET_FRAME, stride);
        bindInstanceAttribute(locRot,   1, OFFSET_ROT,   stride);
        bindInstanceAttribute(locScale, 2, OFFSET_SCALE, stride);
        bindInstanceAttribute(locTint,  4, OFFSET_TINT,  stride);
        bindInstanceAttribute(locPaletteRow, 1, OFFSET_PALETTE_ROW, stride);

        // Per-vertex UV attribute (divisor 0 = one value per vertex, not per instance).
        if (uvVboHandle != 0) {
            Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, uvVboHandle);
            Gdx.gl.glEnableVertexAttribArray(locUv);
            Gdx.gl.glVertexAttribPointer(locUv, 2, GL20.GL_FLOAT, false, 0, 0);
            Gdx.gl30.glVertexAttribDivisor(locUv, 0);
        }

        // Dedicated version-12 pattern UV, same contract (divisor 0, two floats per vertex).
        if (patternUvVboHandle != 0) {
            Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, patternUvVboHandle);
            Gdx.gl.glEnableVertexAttribArray(locPatternUv);
            Gdx.gl.glVertexAttribPointer(locPatternUv,
                VatFormat.PATTERN_FLOATS_PER_VERTEX, GL20.GL_FLOAT, false, 0, 0);
            Gdx.gl30.glVertexAttribDivisor(locPatternUv, 0);
        }

        // Optional island-local planar UV, same divisor-0 contract.
        if (patternLocalUvVboHandle != 0) {
            Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, patternLocalUvVboHandle);
            Gdx.gl.glEnableVertexAttribArray(locPatternLocalUv);
            Gdx.gl.glVertexAttribPointer(locPatternLocalUv,
                VatFormat.PATTERN_LOCAL_FLOATS_PER_VERTEX, GL20.GL_FLOAT, false, 0, 0);
            Gdx.gl30.glVertexAttribDivisor(locPatternLocalUv, 0);
        }

        // Version-14 per-object flow index, one float per vertex (divisor 0).
        if (patternFlowVboHandle != 0) {
            Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, patternFlowVboHandle);
            Gdx.gl.glEnableVertexAttribArray(locPatternFlow);
            Gdx.gl.glVertexAttribPointer(locPatternFlow,
                VatFormat.PATTERN_FLOW_FLOATS_PER_VERTEX, GL20.GL_FLOAT, false, 0, 0);
            Gdx.gl30.glVertexAttribDivisor(locPatternFlow, 0);
        }

        // Integer per-instance mask: glVertexAttribIPointer (not Pointer) keeps all 32 bits.
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, patternMaskVboHandle);
        Gdx.gl.glEnableVertexAttribArray(locPatternMask);
        Gdx.gl30.glVertexAttribIPointer(locPatternMask, 1, GL20.GL_UNSIGNED_INT, 0, 0);
        Gdx.gl30.glVertexAttribDivisor(locPatternMask, 1);

        Gdx.gl30.glBindVertexArray(0);
        gpuMesh.unbind(shader);
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, 0);
    }

    private static void bindInstanceAttribute(int location, int size, int byteOffset, int stride) {
        Gdx.gl.glEnableVertexAttribArray(location);
        Gdx.gl.glVertexAttribPointer(location, size, GL20.GL_FLOAT, false, stride, byteOffset);
        Gdx.gl30.glVertexAttribDivisor(location, 1);
    }

    // -----------------------------------------------------------------------
    // Per-frame instance stream
    // -----------------------------------------------------------------------

    /** Clears the instance list. Call once per frame before any {@link #add} call. */
    public void begin() {
        instanceBuffer.clear();
        patternMaskBuffer.clear();
        currentInstanceCount = 0;
    }

    /**
     * Adds an instance at {@code (x, y)} playing {@code frame} at default rotation, scale and tint.
     *
     * @param frame fractional frame index, e.g. {@code 4.5} (see {@link VatAnimationData#frameAt})
     */
    public void add(float x, float y, float frame) {
        add(x, y, frame, 0f, 1f, 1f, 1f, 1f, 1f, 1f,
            defaultPatternMask, defaultPaletteRow);
    }

    /** Adds an instance with a rotation (radians) and a uniform scale. */
    public void add(float x, float y, float frame, float rotationRad, float scale) {
        add(x, y, frame, rotationRad, scale, scale, 1f, 1f, 1f, 1f,
            defaultPatternMask, defaultPaletteRow);
    }

    /**
     * Adds an instance with a version-12 pattern layer mask and default rotation/scale/tint.
     *
     * @param patternMask bit {@code n} enables the layer whose stable bit is {@code n}
     */
    public void add(float x, float y, float frame, int patternMask) {
        add(x, y, frame, 0f, 1f, 1f, 1f, 1f, 1f, 1f,
            patternMask, defaultPaletteRow);
    }

    /** Adds an instance with an explicit pattern mask and palette row. */
    public void add(float x, float y, float frame, int patternMask, int paletteRow) {
        add(x, y, frame, 0f, 1f, 1f, 1f, 1f, 1f, 1f, patternMask, paletteRow);
    }

    /**
     * Adds a fully specified instance without a pattern mask (equivalent to mask {@code 0}).
     * Kept as a convenience overload for callers that predate version-12 patterns.
     */
    public void add(float x, float y, float frame, float rotationRad,
                    float scaleX, float scaleY, float r, float g, float b, float a) {
        add(x, y, frame, rotationRad, scaleX, scaleY, r, g, b, a,
            defaultPatternMask, defaultPaletteRow);
    }

    /**
     * Adds a fully specified instance including the version-12 pattern layer mask.
     * Uses the default palette row.
     */
    public void add(float x, float y, float frame, float rotationRad,
                    float scaleX, float scaleY, float r, float g, float b, float a,
                    int patternMask) {
        add(x, y, frame, rotationRad, scaleX, scaleY, r, g, b, a,
            patternMask, defaultPaletteRow);
    }

    /**
     * Adds a fully specified instance including the version-12 pattern mask and palette row.
     *
     * @param x           world X
     * @param y           world Y
     * @param frame       fractional frame index (frame N + fraction)
     * @param rotationRad rotation around the mesh origin, in radians
     * @param scaleX      horizontal scale
     * @param scaleY      vertical scale (negative flips the sprite)
     * @param r           tint red   (0..1)
     * @param g           tint green (0..1)
     * @param b           tint blue  (0..1)
     * @param a           tint alpha (0..1)
     * @param patternMask bit {@code n} enables the version-12 layer whose stable bit is {@code n}
     * @param paletteRow  palette row in {@link VatPatternAssets#paletteRows()} (0 = default)
     */
    public void add(float x, float y, float frame, float rotationRad,
                    float scaleX, float scaleY, float r, float g, float b, float a,
                    int patternMask, int paletteRow) {
        if (currentInstanceCount >= maxInstances) {
            throw new IllegalStateException(
                "VAT instance capacity (" + maxInstances + ") exceeded for '" + animation.name()
                    + "'. Increase maxInstances when constructing VatInstancedMesh.");
        }
        instanceBuffer.put(x).put(y);
        instanceBuffer.put(frame);
        instanceBuffer.put(rotationRad);
        instanceBuffer.put(scaleX).put(scaleY);
        instanceBuffer.put(r).put(g).put(b).put(a);
        instanceBuffer.put(paletteRow);
        patternMaskBuffer.put(patternMask);
        currentInstanceCount++;
    }

    /**
     * Uploads the instance stream and issues the single instanced draw call.
     *
     * @param projTrans combined projection + view matrix (e.g. {@code camera.combined})
     */
    public void render(Matrix4 projTrans) {
        if (currentInstanceCount == 0) return;

        instanceBuffer.flip();

        shader.bind();
        shader.setUniformMatrix("u_projTrans", projTrans);
        boneTexture.bind(0);
        // Unit 1 holds the per-frame colour strip; without one bind the bone texture so the
        // sampler is never left pointing at a deleted/unknown texture.
        if (frameColorTexture != null) {
            frameColorTexture.bind(1);
        } else {
            boneTexture.bind(1);
        }
        // Unit 2 holds the attachment step mask; without one bind the bone texture so
        // the sampler is never left pointing at a deleted/unknown texture.
        if (stepTexture != null) {
            stepTexture.bind(2);
        } else {
            boneTexture.bind(2);
        }
        // Unit 3 holds the per-frame attachment step flags.
        if (stepFrameTexture != null) {
            stepFrameTexture.bind(3);
        } else {
            boneTexture.bind(3);
        }
        // Unit 4 holds the optional model texture; without one bind the bone texture so the
        // sampler never points at a deleted/unknown texture (the switch keeps it unused).
        if (texture != null) {
            texture.bind(4);
        } else {
            boneTexture.bind(4);
        }
        // Units 5..11 hold the version-12 pattern atlas/masks/flows/palette. Without assets bind
        // the bone texture so no sampler points at an unknown texture (the switch keeps them
        // unused); a painted batch binds its shared asset set instead.
        if (patternAssets != null) {
            patternAssets.bindTextures();
        } else {
            for (int unit = 5; unit <= 8; unit++) boneTexture.bind(unit);
            boneTexture.bind(11);
        }
        // Units 9/10 belong to the version-16 ink pass (map + palette); same rule: without assets
        // bind the bone texture, u_hasInk = 0 keeps both samplers unused.
        if (inkAssets != null) {
            inkAssets.bindTextures();
        } else {
            boneTexture.bind(VatInkAssets.MAP_UNIT);
            boneTexture.bind(VatInkAssets.PALETTE_UNIT);
        }
        // Units 12/13 hold the watercolor drying-rim map and the palette of its colour-edge bleed;
        // without rim assets the bone texture keeps the samplers valid, u_hasRim = 0 makes the rim
        // fall back to the ink map.
        if (rimAssets != null) {
            rimAssets.bindTextures();
        } else {
            boneTexture.bind(VatRimAssets.MAP_UNIT);
            boneTexture.bind(VatRimAssets.PALETTE_UNIT);
        }

        patternMaskBuffer.flip();
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, patternMaskVboHandle);
        Gdx.gl.glBufferSubData(GL20.GL_ARRAY_BUFFER, 0,
            currentInstanceCount * Integer.BYTES, patternMaskBuffer);
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, 0);

        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, instanceVboHandle);
        Gdx.gl.glBufferSubData(GL20.GL_ARRAY_BUFFER, 0,
            currentInstanceCount * BYTES_PER_INSTANCE, instanceBuffer);
        Gdx.gl.glBindBuffer(GL20.GL_ARRAY_BUFFER, 0);

        // Texture atlases carry an alpha channel: blend so the transparent background between
        // the triangles disappears instead of painting the clear colour.
        boolean textured = texture != null;
        if (textured) {
            Gdx.gl.glEnable(GL20.GL_BLEND);
            Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        }
        Gdx.gl30.glBindVertexArray(vaoHandle);
        Gdx.gl30.glDrawArraysInstanced(GL20.GL_TRIANGLES, 0,
            meshData.vertexCount(), currentInstanceCount);
        Gdx.gl30.glBindVertexArray(0);
        if (textured) {
            Gdx.gl.glDisable(GL20.GL_BLEND);
        }

        // Restore the conventional active texture unit 0. Texture.bind(int) leaves the given unit
        // active, and SpriteBatch.flush() later calls Texture.bind() (no unit), which binds to the
        // *currently active* unit. Leaving unit 1 active here made the overlay font and the Scene2D
        // skin sample the bone matrix / colour strip instead of their own atlas — the navigation
        // buttons then rendered black/invisible.
        Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
    }

    // -----------------------------------------------------------------------
    // Debug helpers / accessors
    // -----------------------------------------------------------------------

    /**
     * Forces the fragment colour (useful to verify the draw call independently of the vertex
     * colours — e.g. a bright magenta).
     */
    public void setOverrideColor(float r, float g, float b, float a, boolean on) {
        shader.bind();
        shader.setUniformf("u_overrideColor", r, g, b, a);
        shader.setUniformf("u_useOverride", on ? 1f : 0f);
    }

    /**
     * Turns the fragment shader's <b>rest-pose body mask</b> on — a diagnostic overlay for judging
     * team markings before any of them exist.
     *
     * <p>The mask is derived from the bind-pose position ({@code v_localPos}, captured before
     * skinning), so the veins <b>bend with the limbs</b> instead of sliding. They are
     * anti-aliased with {@code fwidth}, which makes them merge into a glowing core when an
     * instance is only a few pixels wide — that is the RTS zoom-out case, where thin lines would
     * otherwise shimmer.</p>
     *
     * <p>The geometry is normalised with the mesh's bind-pose bounds, so the same pattern fits a
     * mesh authored in metres and one authored in millimetres. Calling this every frame is fine:
     * an unchanged mode only compares an int.</p>
     *
     * @param mode {@link VatShaders#PATTERN_OFF} (default), {@link VatShaders#PATTERN_NEUTRAL}
     *             (dormant preview, base colour × 0.55) or {@link VatShaders#PATTERN_OWNED}
     *             (mask painted in the team colour)
     * @throws IllegalArgumentException when {@code mode} is not one of the three values
     */
    public void setDebugPattern(int mode) {
        if (mode != VatShaders.PATTERN_OFF && mode != VatShaders.PATTERN_NEUTRAL
                && mode != VatShaders.PATTERN_OWNED) {
            throw new IllegalArgumentException("debug pattern mode must be "
                + VatShaders.PATTERN_OFF + ", " + VatShaders.PATTERN_NEUTRAL + " or "
                + VatShaders.PATTERN_OWNED + ", was " + mode);
        }
        if (mode == debugPattern) return;
        debugPattern = mode;
        shader.bind();
        shader.setUniformf(VatShaders.UNIFORM_DEBUG_PATTERN, (float) mode);
    }

    /** The mask mode last passed to {@link #setDebugPattern(int)}. */
    public int debugPattern() {
        return debugPattern;
    }

    /** Number of instances added since the last {@link #begin()}. */
    public int instanceCount() {
        return currentInstanceCount;
    }

    /** Capacity of the instance stream. */
    public int maxInstances() {
        return maxInstances;
    }

    /** Static bind-pose geometry uploaded by this batch. */
    public VatMeshData meshData() {
        return meshData;
    }

    /**
     * Swaps the clip this batch plays <b>without</b> rebuilding anything else — the instance
     * stream, the static VBO, the VAO and the shader program stay untouched; only the bone-matrix
     * texture (and, when present, the per-frame colour strip) is re-uploaded.
     *
     * <p>This is the cheap path for an <b>interactive animation blend</b>: bake the blended clip
     * with {@link VatAnimationBlender} and hand it to this method whenever the weight changes
     * (kilo­bytes per update instead of a shader compile).</p>
     *
     * <p>The new clip must have the <b>same bone count and frame count</b> as the one this batch
     * was built with, and must either carry per-frame colours for the same vertex count as before
     * or none at all — those values define the texture dimensions. A clip with other dimensions
     * needs a new {@link VatInstancedMesh}.</p>
     *
     * @param next the clip to play from the next {@link #render(Matrix4)} on
     * @throws IllegalArgumentException when the texture dimensions would change
     */
    public void updateAnimation(VatAnimationData next) {
        if (next == null) {
            throw new IllegalArgumentException("next animation cannot be null.");
        }
        if (next.boneCount() != animation.boneCount()) {
            throw new IllegalArgumentException("Bone count " + next.boneCount()
                + " does not match the batch's " + animation.boneCount()
                + "; create a new VatInstancedMesh instead.");
        }
        if (next.frameCount() != animation.frameCount()) {
            throw new IllegalArgumentException("Frame count " + next.frameCount()
                + " does not match the batch's " + animation.frameCount()
                + "; create a new VatInstancedMesh instead.");
        }
        if (next.hasFrameColors() != (frameColorTexture != null)) {
            throw new IllegalArgumentException("Per-frame colours "
                + (next.hasFrameColors() ? "were added" : "were dropped")
                + "; the colour texture exists for the batch's life, create a new VatInstancedMesh.");
        }
        if (frameColorTexture != null && next.colorVertexCount() != animation.colorVertexCount()) {
            throw new IllegalArgumentException("Colour vertex count " + next.colorVertexCount()
                + " does not match the batch's " + animation.colorVertexCount()
                + "; create a new VatInstancedMesh instead.");
        }
        boneTexture.update(next);
        if (frameColorTexture != null) frameColorTexture.update(next);
        animation = next;
    }

    /** Baked animation sampled by this batch. */
    public VatAnimationData animation() {
        return animation;
    }

    /**
     * Re-resolves every colour of this batch from {@code palette} — the <b>live palette editor</b>
     * path, the VAT counterpart of {@code MeshBlenderGroup#refreshPalette()}.
     *
     * <p>Nothing is re-baked and no GL object is created: the static vertex buffer is rebuilt from
     * {@link VatMeshData#toInterleavedVertices(ColorPalette)} (only the packed colour slot changes)
     * and re-uploaded by {@link #uploadStaticVertices} (that flush is explicit — this batch draws
     * through its own VAO and never binds its mesh, see there); when the clip carries per-frame
     * colour overrides, the {@link VatFrameColorTexture strip} is re-resolved from
     * {@link VatAnimationData#frameColorIndices()} and re-uploaded. Both fit in a few kilobytes for
     * an editor-sized mesh, so it can run on every drag tick of a colour picker.
     *
     * <p>A batch whose data carries no palette indexes (a legacy {@code .vat} file, or a clip
     * blended on the CPU) is left untouched; a textured batch keeps sampling its texture — the
     * palette only feeds the vertex colours underneath it.
     *
     * @param palette the palette to resolve the colours from (may be {@code null} → no-op)
     */
    public void refreshPalette(ColorPalette palette) {
        if (palette == null || !meshData.hasPaletteIndices()) return;
        uploadStaticVertices(meshData.toInterleavedVertices(palette));
        if (frameColorTexture != null && animation.hasFrameColorIndices()) {
            int[] strip = VatPalette.resolveFrameColors(animation.frameColorIndices(),
                meshData.vertexCount(), animation.frameCount(), palette);
            if (strip != null) frameColorTexture.update(strip);
        }
    }

    /**
     * Streams a new interleaved static vertex array to the GPU — the flush a recolour needs.
     *
     * <p>{@link Mesh#setVertices(float[])} only copies the floats into libGDX's CPU-side buffer
     * and marks the VBO <em>dirty</em>; the bytes reach OpenGL on the next
     * {@link Mesh#bind(ShaderProgram)} ({@code VertexBufferObject.bind} does the
     * {@code glBufferData} when the buffer is dirty). Every other libGDX renderer gets that bind
     * implicitly from {@link Mesh#render}, but this class issues its own
     * {@code glDrawArraysInstanced} through its VAO and never binds the mesh again — so without
     * this explicit flush an edited palette kept the colours of the first upload on screen.</p>
     *
     * <p>The bind runs <b>inside</b> the VAO so the attribute pointers it re-specifies land in the
     * very state block the draw call uses (a bind outside a VAO is invalid on a GL 3 core
     * profile), and the unbind runs after the VAO was released so the VAO keeps its enabled
     * attribute arrays — the same order {@link #setupVao()} uses at construction time.</p>
     */
    private void uploadStaticVertices(float[] interleaved) {
        gpuMesh.setVertices(interleaved);
        Gdx.gl30.glBindVertexArray(vaoHandle);
        gpuMesh.bind(shader);
        Gdx.gl30.glBindVertexArray(0);
        gpuMesh.unbind(shader);
    }

    /** The compiled shader (for custom uniforms, e.g. a global tint). */
    public ShaderProgram shader() {
        return shader;
    }

    /** The bone matrix texture (for custom binding). */
    public VatBoneTexture boneTexture() {
        return boneTexture;
    }

    /**
     * The model texture this batch draws with (texture unit 4), or {@code null} when the mesh
     * is drawn with its per-vertex palette colours. The texture is owned by the caller.
     */
    public Texture texture() {
        return texture;
    }

    /** True when this batch samples a model texture instead of the per-vertex colours. */
    public boolean hasTexture() {
        return texture != null;
    }

    // ------------------------------------------------------------------------
    // Version-12 surface pattern
    // ------------------------------------------------------------------------

    /**
     * Hands the batch its shared pattern assets (atlas, masks, flow, palette) and uploads the
     * immutable layer uniforms. Pass {@code null} to switch the pattern off.
     *
     * <p>The assets are <b>not</b> owned by this batch — one {@link VatPatternAssets} serves every
     * animation batch of the export. A batch only paints when the mesh carries the dedicated
     * {@code a_patternUv} channel; the per-instance mask (passed to {@link #add(float, float,
     * float, int)} or the full overload) chooses the visible layers.
     *
     * @param assets the shared pattern assets, or {@code null}
     * @throws IllegalArgumentException when assets are given for a mesh without pattern UVs
     */
    public void setPatternAssets(VatPatternAssets assets) {
        if (assets != null && !meshData.hasPatternUvs()) {
            throw new IllegalArgumentException(
                "The mesh has no a_patternUv channel; export it with pattern version 12 first.");
        }
        patternAssets = assets;
        if (assets != null) {
            assets.applyUniforms(shader);
        } else {
            shader.bind();
            shader.setUniformf(VatShaders.UNIFORM_HAS_PATTERN_DATA, 0f);
            shader.setUniformi(VatShaders.UNIFORM_PATTERN_LAYER_COUNT, 0);
        }
    }

    /** The shared pattern assets this batch draws with, or {@code null}. */
    public VatPatternAssets patternAssets() {
        return patternAssets;
    }

    /**
     * Hands the batch its shared <b>comic ink</b> assets (distance/arc map + ink palette) and
     * uploads the ink uniforms. Pass {@code null} to switch the outline off again — that only
     * clears a uniform, nothing is uploaded or disposed.
     *
     * <p>The outline is sampled in the dedicated {@code a_patternUv} space, so the mesh must carry
     * that channel (the version-16 exporter writes it for an ink-only document as well). The
     * assets are <b>not</b> owned by this batch: one {@link VatInkAssets} serves every animation
     * batch of the export.</p>
     *
     * <p>The outline's stable bit is OR-ed into the current {@link #defaultPatternMask()}, so the
     * convenience {@code add(...)} overloads draw it on every instance straight away. Call
     * {@link #setDefaultPatternMask(int)} afterwards (or pass an explicit mask to {@code add}) to
     * decide per instance — for example to outline only selected units.</p>
     *
     * @param assets the shared ink assets, or {@code null}
     * @throws IllegalArgumentException when assets are given for a mesh without pattern UVs
     */
    public void setInkAssets(VatInkAssets assets) {
        if (assets != null && !meshData.hasPatternUvs()) {
            throw new IllegalArgumentException("The mesh has no a_patternUv channel; the ink map "
                + "is sampled in pattern UV space, so export the mesh with ink (JSON 16) first.");
        }
        inkAssets = assets;
        shader.bind();
        if (assets != null) {
            assets.applyUniforms(shader);
            defaultPatternMask |= assets.info().maskBit();
        } else {
            shader.setUniformf(VatShaders.UNIFORM_HAS_INK, 0f);
            shader.setUniformi(VatShaders.UNIFORM_INK_BIT, -1);
        }
    }

    /** The shared comic ink assets this batch draws with, or {@code null}. */
    public VatInkAssets inkAssets() {
        return inkAssets;
    }

    /** True when ink assets are bound <b>and</b> the mesh carries pattern UVs. */
    public boolean hasInk() {
        return inkAssets != null && meshData.hasPatternUvs();
    }

    /**
     * Hands the batch the shared <b>watercolor drying-rim</b> assets (its own distance map) and
     * uploads the {@code u_rim*} uniforms. Pass {@code null} to drop the rim edge set again — the
     * drying rim then falls back to the ink map, exactly like a document without
     * {@code pattern.rim}.
     *
     * <p>The rim is sampled in the dedicated {@code a_patternUv} space like the ink and pattern
     * passes, so the mesh must carry that channel. The assets are <b>not</b> owned by this batch:
     * one {@link VatRimAssets} serves every animation batch of the export.</p>
     *
     * @param assets the shared rim assets, or {@code null}
     * @throws IllegalArgumentException when assets are given for a mesh without pattern UVs
     */
    public void setRimAssets(VatRimAssets assets) {
        if (assets != null && !meshData.hasPatternUvs()) {
            throw new IllegalArgumentException("The mesh has no a_patternUv channel; the rim map "
                + "is sampled in pattern UV space, so export the mesh with watercolor or ink first.");
        }
        rimAssets = assets;
        shader.bind();
        if (assets != null) {
            assets.applyUniforms(shader);
        } else {
            shader.setUniformf(VatShaders.UNIFORM_HAS_RIM, 0f);
            shader.setUniformf(VatShaders.UNIFORM_RIM_DISTANCE_RANGE, 0f);
            shader.setUniformf(VatShaders.UNIFORM_RIM_HALF_WIDTH, 0f);
            shader.setUniformf(VatShaders.UNIFORM_RIM_FEATHER, 0f);
            shader.setUniformi(VatShaders.UNIFORM_RIM_PALETTE_ROWS, 0);
        }
    }

    /** The shared drying-rim assets this batch draws with, or {@code null}. */
    public VatRimAssets rimAssets() {
        return rimAssets;
    }

    /** True when rim assets are bound <b>and</b> the mesh carries pattern UVs. */
    public boolean hasRim() {
        return rimAssets != null && meshData.hasPatternUvs();
    }

    // ------------------------------------------------------------------------
    // Watercolor wash (v0.19)
    // ------------------------------------------------------------------------

    /**
     * Switches the animesh-libgdx v0.19 <b>watercolor / aquarelle wash</b> of this batch on and
     * uploads its five uniforms. Pass {@code null} (or a disabled {@link WatercolorInfo}) to turn
     * it off again — that only clears the strength uniform, nothing is uploaded or disposed.
     *
     * <p>The wash needs no asset and no vertex attribute: the fragment shader samples the
     * <b>bind-pose position</b> it already has, so the clouds bend with the skinning. Pattern
     * layers and ink are optional; the drying rim follows the rim edge set
     * ({@link #setRimAssets(VatRimAssets)}) and only falls back to the ink distance map while that
     * was never set, so a rim stays off until either asset set is bound (the shader's
     * {@code u_hasRim} / {@code u_hasInk} gates).</p>
     *
     * <p>Values are clamped by {@link WatercolorInfo}, which the mesheditor writes as
     * {@code pattern.watercolor} into the JSON export and the {@code <mesh>.pattern.json} sidecar;
     * parse it with {@link WatercolorInfo#fromExport(com.badlogic.gdx.utils.JsonValue)}.</p>
     *
     * @param info the wash parameters, or {@code null} to switch the pass off
     */
    public void setWatercolor(WatercolorInfo info) {
        watercolor = info != null && info.active() ? info : null;
        uploadWatercolor(watercolor);
    }

    /** The watercolor wash this batch draws with, or {@code null} while the pass is off. */
    public WatercolorInfo watercolor() {
        return watercolor;
    }

    /** True when the watercolor wash is switched on for this batch. */
    public boolean hasWatercolor() {
        return watercolor != null;
    }

    /**
     * Writes the five {@code u_wc*} uniforms. The other four are written even when the pass is off,
     * so the values a caller reads back (or a later manual uniform edit) are always the documented
     * defaults instead of whatever an earlier frame left behind.
     */
    private void uploadWatercolor(WatercolorInfo info) {
        shader.bind();
        if (info == null) {
            shader.setUniformf(VatShaders.UNIFORM_WC_STRENGTH, 0f);
            shader.setUniformf(VatShaders.UNIFORM_WC_SCALE, WatercolorInfo.DEFAULT_SCALE);
            shader.setUniformf(VatShaders.UNIFORM_WC_BLEED, WatercolorInfo.DEFAULT_BLEED);
            shader.setUniformf(VatShaders.UNIFORM_WC_BLEED_EDGES,
                WatercolorInfo.DEFAULT_BLEED_EDGES ? 1f : 0f);
            shader.setUniformf(VatShaders.UNIFORM_WC_EDGE_DARKEN,
                WatercolorInfo.DEFAULT_EDGE_DARKEN);
            shader.setUniformf(VatShaders.UNIFORM_WC_EDGE_WIDTH, WatercolorInfo.DEFAULT_EDGE_WIDTH);
            return;
        }
        shader.setUniformf(VatShaders.UNIFORM_WC_STRENGTH, info.strength());
        shader.setUniformf(VatShaders.UNIFORM_WC_SCALE, info.scale());
        shader.setUniformf(VatShaders.UNIFORM_WC_BLEED, info.bleed());
        shader.setUniformf(VatShaders.UNIFORM_WC_BLEED_EDGES, info.bleedEdges() ? 1f : 0f);
        shader.setUniformf(VatShaders.UNIFORM_WC_EDGE_DARKEN, info.edgeDarken());
        shader.setUniformf(VatShaders.UNIFORM_WC_EDGE_WIDTH, info.edgeWidth());
    }

    /**
     * Sets the mask the convenience {@code add(...)} overloads use. Use
     * {@link PatternSetInfo#allLayerMask()} (or {@code -1} for all 32 bits) to enable every
     * authored layer, or a subset for a faction/badge variant. Default {@code 0}.
     */
    public void setDefaultPatternMask(int mask) {
        defaultPatternMask = mask;
    }

    /** Mask used by the convenience {@code add(...)} overloads. */
    public int defaultPatternMask() {
        return defaultPatternMask;
    }

    /** Sets the palette row used by the convenience {@code add(...)} overloads (default 0). */
    public void setDefaultPaletteRow(int row) {
        defaultPaletteRow = Math.max(0, row);
    }

    /** Palette row used by the convenience {@code add(...)} overloads. */
    public int defaultPaletteRow() {
        return defaultPaletteRow;
    }

    /** True when a pattern asset set is bound <b>and</b> the mesh carries pattern UVs. */
    public boolean hasPattern() {
        return patternAssets != null && meshData.hasPatternUvs();
    }

    /**
     * Re-resolves the pattern palette after a live colour edit. The atlas stores indices, so no
     * re-bake is needed; only the palette rows texture changes. The asset set is shared, so this
     * affects every batch using it.
     */
    public void refreshPatternPalette(ColorPalette palette) {
        if (patternAssets != null) patternAssets.updatePalette(palette);
    }

    /**
     * The per-frame colour strip (texture unit 1), or {@code null} when the animation carries no
     * per-frame colour overrides and the static {@code a_color} attribute is used.
     */
    public VatFrameColorTexture frameColorTexture() {
        return frameColorTexture;
    }

    /**
     * The per-vertex attachment step mask (texture unit 2), or {@code null} when
     * the mesh has no attachment geometry.
     */
    public VatStepTexture stepTexture() {
        return stepTexture;
    }

    /**
     * The per-frame attachment step flags (texture unit 3), or {@code null} when
     * the clip has no attachment state changes.
     */
    public VatFrameStepTexture stepFrameTexture() {
        return stepFrameTexture;
    }

    /**
     * Logs the GL state of every attribute (location, enabled flag, component count, stride and
     * the VBO it reads from). Useful when a pipeline change silently stops drawing: a missing
     * {@code enabled=1} or a {@code vbo=0} immediately shows which attribute is not wired up.
     */
    public void logPipelineState() {
        if (Gdx.app == null) return;
        IntBuffer out = BufferUtils.newIntBuffer(1);
        String[] names = {
            VatShaders.ATTR_POSITION, VatShaders.ATTR_COLOR,
            VatShaders.ATTR_BONE_IDS, VatShaders.ATTR_WEIGHTS,
            VatShaders.ATTR_TEXCOORD, VatShaders.ATTR_PATTERN_UV,
            VatShaders.ATTR_PATTERN_LOCAL_UV, VatShaders.ATTR_PATTERN_FLOW,
            VatShaders.ATTR_INSTANCE_POS, VatShaders.ATTR_INSTANCE_FRAME,
            VatShaders.ATTR_INSTANCE_ROT, VatShaders.ATTR_INSTANCE_SCALE,
            VatShaders.ATTR_INSTANCE_TINT, VatShaders.ATTR_INSTANCE_PATTERN_MASK
        };
        Gdx.gl30.glBindVertexArray(vaoHandle);
        Gdx.app.log("VatInstancedMesh", String.format(
            "VAO=%d instanceVbo=%d vertices=%d stride=%d",
            vaoHandle, instanceVboHandle, meshData.vertexCount(), VatFormat.FLOATS_PER_VERTEX * 4));
        for (String name : names) {
            int loc = shader.getAttributeLocation(name);
            if (loc < 0) {
                Gdx.app.log("VatInstancedMesh", "  " + name + ": <not declared / optimised out>");
                continue;
            }
            int enabled = queryAttrib(loc, GL20.GL_VERTEX_ATTRIB_ARRAY_ENABLED, out);
            int size = queryAttrib(loc, GL20.GL_VERTEX_ATTRIB_ARRAY_SIZE, out);
            int stride = queryAttrib(loc, GL20.GL_VERTEX_ATTRIB_ARRAY_STRIDE, out);
            int vbo = queryAttrib(loc, GL20.GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING, out);
            Gdx.app.log("VatInstancedMesh", String.format(
                "  %-16s loc=%d enabled=%d size=%d stride=%d vbo=%d",
                name, loc, enabled, size, stride, vbo));
        }
        Gdx.gl30.glBindVertexArray(0);
    }

    private static int queryAttrib(int location, int pname, IntBuffer out) {
        out.put(0, 0);
        Gdx.gl.glGetVertexAttribiv(location, pname, out);
        return out.get(0);
    }

    @Override
    public void dispose() {
        gpuMesh.dispose();
        shader.dispose();
        boneTexture.dispose();
        if (frameColorTexture != null) frameColorTexture.dispose();
        if (stepTexture != null) stepTexture.dispose();
        if (stepFrameTexture != null) stepFrameTexture.dispose();

        IntBuffer handle = BufferUtils.newIntBuffer(1);
        handle.put(0, instanceVboHandle);
        Gdx.gl.glDeleteBuffers(1, handle);

        // The model texture is caller-owned (shared by every animation batch of one export).
        if (uvVboHandle != 0) {
            IntBuffer uv = BufferUtils.newIntBuffer(1);
            uv.put(0, uvVboHandle);
            Gdx.gl.glDeleteBuffers(1, uv);
        }
        if (patternUvVboHandle != 0) {
            IntBuffer patternUv = BufferUtils.newIntBuffer(1);
            patternUv.put(0, patternUvVboHandle);
            Gdx.gl.glDeleteBuffers(1, patternUv);
        }
        if (patternLocalUvVboHandle != 0) {
            IntBuffer patternLocalUv = BufferUtils.newIntBuffer(1);
            patternLocalUv.put(0, patternLocalUvVboHandle);
            Gdx.gl.glDeleteBuffers(1, patternLocalUv);
        }
        if (patternFlowVboHandle != 0) {
            IntBuffer patternFlow = BufferUtils.newIntBuffer(1);
            patternFlow.put(0, patternFlowVboHandle);
            Gdx.gl.glDeleteBuffers(1, patternFlow);
        }
        IntBuffer maskVbo = BufferUtils.newIntBuffer(1);
        maskVbo.put(0, patternMaskVboHandle);
        Gdx.gl.glDeleteBuffers(1, maskVbo);

        IntBuffer vao = BufferUtils.newIntBuffer(1);
        vao.put(0, vaoHandle);
        Gdx.gl30.glDeleteVertexArrays(1, vao);
    }
}