package com.jb.rts.mesh.vat;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GLSL sources for the GPU skinning stage.
 *
 * <p>The GLSL itself lives in two resource files that ship inside the jar —
 * {@code src/main/resources/com/jb/rts/mesh/vat/vat.vert} and {@code vat.frag} — so it can be
 * edited with syntax highlighting and diffed as a shader. This class is only the assembly layer:
 * it prepends the dialect header, fills the {@code __TOKEN__} lines of the bodies (sampler
 * declarations) and compiles the pair. {@code assets/} is not involved: a consumer of the library
 * has nothing to copy.</p>
 *
 * <p>A single shader body is used for both dialects; only the {@code #version} header (and the
 * {@code highp} sampler qualifier required by GLSL ES) differ:
 * <ul>
 *   <li>Desktop OpenGL 3.2+ / core profile: {@code #version 150} + {@code texelFetch}</li>
 *   <li>OpenGL ES 3.0 / WebGL 2: {@code #version 300 es} + {@code texelFetch}</li>
 * </ul>
 * Both support vertex texture fetch and instancing, which is all this technique needs.
 *
 * <h3>What the vertex shader does</h3>
 * <ol>
 *   <li>Turns {@code a_instanceFrame} into frames {@code N} and {@code N+1} plus a blend factor
 *       {@code t} (modulo for looping clips, clamp otherwise).</li>
 *   <li>For each of the three bone influences it fetches the three meaningful <em>columns</em>
 *       ({@code 0}, {@code 1}, {@code 3}) of the baked 4x4 matrix for both frames and lerps them
 *       with {@code t} — 18 {@code texelFetch} calls, no dynamic loops, no matrix uniforms.</li>
 *   <li>Applies the resulting 2D affine matrices to the bind-pose position weighted by
 *       {@code a_weights} (linear blend skinning), then the per-instance scale / rotation /
 *       translation and finally the projection matrix.</li>
 *   <li>Mixes the <b>colours</b> of the same two frames when the animation carries a per-frame
 *       colour strip ({@code u_frameColors}, see {@link VatFrameColorTexture}) — this is the GPU
 *       equivalent of the CPU blend renderer's colour blending. Without a strip the static
 *       {@code a_color} attribute is used, exactly as before.</li>
 *   <li>Forwards the optional version-12 {@code a_patternUv} and the <b>flat</b> 32-bit
 *       {@code a_instancePatternMask} to the fragment stage. The layer loop then samples the
 *       mask array, the flow coordinate <b>and direction</b> arrays and the palette-index
 *       atlas; the direction array rotates every skeleton stamp so base rotation {@code 0°}
 *       stays parallel to the flow arrows. See {@link VatPatternAssets}.</li>
 *   <li>Forwards the comic ink outline (version 16) through the same {@code v_patternUv}: the
 *       fragment stage samples the baked distance/arc map and draws the authored stroke where the
 *       decoded distance is inside {@code halfWidth}, gated by the outline's own mask bit. See
 *       {@link VatInkAssets} and {@code InkSetInfo}.</li>
 * </ol>
 *
 * <p>The z coordinate is <b>not</b> skinned: the mesheditor uses it purely for draw-order
 * (see {@code Mesh.Z_STEP}), so it is passed through unchanged.
 *
 * <h3>Optional model texture</h3>
 * A mesh painted with the editor's texture atlas carries per-vertex UVs
 * ({@link #ATTR_TEXCOORD}, uploaded as a second static VBO). The vertex shader forwards them as
 * {@code v_uv} and, when {@link #UNIFORM_HAS_TEXTURE} is {@code 1}, replaces the per-vertex
 * (Gouraud) colour with the per-instance tint. The fragment shader then samples
 * {@link #UNIFORM_TEXTURE} (texture unit 4) and multiplies it by that tint; fully transparent
 * texels are discarded. Untextured meshes are byte-identical to the previous shader behaviour.
 *
 * <h3>Rest-pose position for diagnostics</h3>
 * The vertex shader captures {@code a_position.xy} <b>before</b> skinning and forwarding it as
 * {@code v_localPos}. The fragment shader's optional body mask
 * ({@link #UNIFORM_DEBUG_PATTERN}, see {@code VatInstancedMesh#setDebugPattern}) derives its
 * veins from that value, so a marking is glued to the rest pose and bends with the limbs instead
 * of sliding over the screen. The value arrives in <b>mesh units</b>; the batch normalises it with
 * the bind-pose bounds ({@link #UNIFORM_LOCAL_MIN}, {@link #UNIFORM_LOCAL_SIZE}) so the pattern
 * fits a mesh authored in millimetres and one authored in metres without retuning. With
 * {@code u_debugPattern = 0} (the default) the fragment shader is a no-op besides one comparison.
 *
 * <h3>Gated attachments (size 0)</h3>
 * A <b>gated</b> attachment is a bone whose baked matrix has scale&nbsp;0 for the frames in which
 * it is "off": the position and orientation are kept, so every vertex weighted to it collapses
 * exactly onto the bone centre instead of vanishing to the origin. The shader needs no special
 * case for that — a zero-length column pair cannot produce a NaN, it just draws the collapsed
 * geometry. What it <em>must</em> not do is interpolate between a collapsed and a placed bone,
 * which is why {@link VatAnimationData#isStepFrame(int)} marks the switch frames: a flagged
 * interval snaps to {@code t = 0} (the earlier frame) instead of mixing both states.
 *
 * <h3>Texture layout reminder</h3>
 * {@code x = frame*4 + column}, {@code y = bone} — one {@code RGBA32F} texel per matrix column,
 * four columns per frame (see {@link VatFormat}). Column 2 of an affine 2D matrix is always
 * {@code (0,0,1,0)} and is therefore never fetched.
 *
 * <p>Colour strip: {@code texel = frame*vertexCount + vertex}, folded into
 * {@code (texel % rowLength, texel / rowLength)} (see {@link VatFormat#frameColorTexel}).
 */
public final class VatShaders {

    /** Vertex attribute aliases — must match the {@code VertexAttribute}s of {@link VatInstancedMesh}. */
    public static final String ATTR_POSITION       = "a_position";
    public static final String ATTR_COLOR          = "a_color";
    public static final String ATTR_BONE_IDS       = "a_boneIds";
    public static final String ATTR_WEIGHTS        = "a_weights";
    /** Per-vertex model texture coordinate (only present when the mesh has UVs). */
    public static final String ATTR_TEXCOORD       = "a_texcoord0";
    /** Per-vertex version-12 pattern UV (only present when the mesh has a pattern). */
    public static final String ATTR_PATTERN_UV = "a_patternUv";
    /**
     * Optional per-vertex island-local planar UV. Present only when the export carries the
     * additive planar channel; planar layers use it so their lattice phase does not depend on
     * where the object's island was packed.
     */
    public static final String ATTR_PATTERN_LOCAL_UV = "a_patternLocalUv";
    /**
     * Optional per-vertex flow texture-array index (version 14). Selects the object's own
     * coordinate map, so each shape has an independent field.
     */
    public static final String ATTR_PATTERN_FLOW = "a_patternFlow";
    /** Per-instance 32-bit layer mask; bit {@code n} enables the layer with that stable bit. */
    public static final String ATTR_INSTANCE_PATTERN_MASK = "a_instancePatternMask";
    /** Per-instance palette row (float attribute, divisor 1; 0 = default palette). */
    public static final String ATTR_INSTANCE_PALETTE_ROW = "a_instancePaletteRow";
    public static final String ATTR_INSTANCE_POS   = "a_instancePos";
    public static final String ATTR_INSTANCE_FRAME = "a_instanceFrame";
    public static final String ATTR_INSTANCE_ROT   = "a_instanceRot";
    public static final String ATTR_INSTANCE_SCALE = "a_instanceScale";
    public static final String ATTR_INSTANCE_TINT  = "a_instanceTint";

    /** Sampler of the bone matrix texture (texture unit 0). */
    public static final String UNIFORM_BONES = "u_bones";
    /** Sampler of the optional per-frame colour strip (texture unit 1). */
    public static final String UNIFORM_FRAME_COLORS = "u_frameColors";
    /** {@code 1.0} when {@link #UNIFORM_FRAME_COLORS} holds a per-frame colour strip. */
    public static final String UNIFORM_HAS_FRAME_COLORS = "u_hasFrameColors";
    /** Texels per row of the colour strip ({@link VatFormat#colorRowLength(int)}). */
    public static final String UNIFORM_COLOR_ROW_LENGTH = "u_colorRowLength";
    /** Vertex rows of the colour strip ({@link VatAnimationData#colorVertexCount()}). */
    public static final String UNIFORM_COLOR_VERTEX_COUNT = "u_colorVertexCount";
    /** Sampler of the optional per-vertex step mask (texture unit 2). */
    public static final String UNIFORM_STEP = "u_step";
    /** {@code 1.0} when {@link #UNIFORM_STEP} holds a step mask. */
    public static final String UNIFORM_HAS_STEP = "u_hasStep";
    /** Texels per row of the step mask ({@link VatFormat#colorRowLength(int)}). */
    public static final String UNIFORM_STEP_ROW_LENGTH = "u_stepRowLength";
    /** Sampler of the optional per-frame attachment step mask (texture unit 3). */
    public static final String UNIFORM_STEP_FRAMES = "u_stepFrames";
    /** {@code 1.0} when {@link #UNIFORM_STEP_FRAMES} holds per-frame step flags. */
    public static final String UNIFORM_HAS_STEP_FRAMES = "u_hasStepFrames";
    /** Texels per row of the per-frame step mask. */
    public static final String UNIFORM_STEP_FRAME_ROW_LENGTH = "u_stepFrameRowLength";
    /** Sampler of the optional model texture (texture unit 4). */
    public static final String UNIFORM_TEXTURE = "u_texture";
    /** {@code 1.0} when {@link #UNIFORM_TEXTURE} holds the mesh's model texture. */
    public static final String UNIFORM_HAS_TEXTURE = "u_hasTexture";

    // ---- version-12 surface patterns (see PatternSetInfo / VatPatternAssets) -------------

    /** {@code 1.0} when the batch has pattern assets and the layer loop may run. */
    public static final String UNIFORM_HAS_PATTERN_DATA = "u_hasPatternData";
    /** {@code 1.0} when {@code a_patternFlow} selects the flow slice (version 14 exports). */
    public static final String UNIFORM_HAS_PATTERN_FLOW = "u_hasPatternFlow";
    /** Number of active layers in the uniform arrays ({@code 0..16}). */
    public static final String UNIFORM_PATTERN_LAYER_COUNT = "u_patternLayerCount";
    /** Mesh units covered by the packed UV square (planar layers). */
    public static final String UNIFORM_PATTERN_WORLD_SPAN = "u_patternWorldSpan";
    /** Palette-index atlas edge in texels, used for the screen-space LOD fade. */
    public static final String UNIFORM_PATTERN_ATLAS_SIZE = "u_patternAtlasSize";
    /** Number of 256-wide palette rows in {@link #UNIFORM_PATTERN_PALETTE}. */
    public static final String UNIFORM_PATTERN_PALETTE_ROWS = "u_patternPaletteRows";
    /** {@code 1.0} when {@link #UNIFORM_HAS_PATTERN_LOCAL_UV} selects the island-local UVs. */
    public static final String UNIFORM_HAS_PATTERN_LOCAL_UV = "u_hasPatternLocalUv";
    /** Palette-index atlas (R/G indices, B blend, A coverage), texture unit 5. */
    public static final String UNIFORM_PATTERN_ATLAS = "u_patternAtlas";
    /** Coverage masks, one array slice per layer, texture unit 6. */
    public static final String UNIFORM_PATTERN_MASKS = "u_patternMasks";
    /** One flow-coordinate array slice per connected object, texture unit 7. */
    public static final String UNIFORM_PATTERN_FLOW = "u_patternFlow";
    /**
     * One flow-<b>direction</b> array slice per connected object (angle R, confidence G),
     * texture unit 8. The stamps rotate with it, so base rotation {@code 0°} stays parallel to
     * the flow arrows; sample it with a nearest filter (the angle wraps from 255 to 0).
     */
    public static final String UNIFORM_PATTERN_FLOW_DIR = "u_patternFlowDir";
    /** 256-wide palette texture with one row per palette variant, texture unit 11. */
    public static final String UNIFORM_PATTERN_PALETTE = "u_patternPalette";
    /** Maximum layers the fragment shader can draw (the instance mask still has 32 bits). */
    public static final int MAX_PATTERN_LAYERS = 16;

    // ---- version-16 comic ink outline (see InkSetInfo / VatInkAssets) --------------------

    /** Distance/arc map of the comic ink outline, texture unit 9. */
    public static final String UNIFORM_INK_MAP = "u_inkMap";
    /** 256-wide palette of a palette-indexed ink colour, texture unit 10. */
    public static final String UNIFORM_INK_PALETTE = "u_inkPalette";
    /** {@code 1.0} when the batch has ink assets and the outline pass may run. */
    public static final String UNIFORM_HAS_INK = "u_hasInk";
    /** Instance-mask bit of the outline ({@code -1} = off). */
    public static final String UNIFORM_INK_BIT = "u_inkBit";
    /** Mesh units encoded by the map's {@code R:G} distance channel. */
    public static final String UNIFORM_INK_DISTANCE_RANGE = "u_inkDistanceRange";
    /** Mesh units encoded by the map's {@code B:A} arc-length channel. */
    public static final String UNIFORM_INK_ARC_RANGE = "u_inkArcRange";
    /** Authored stroke width / 2, mesh units. */
    public static final String UNIFORM_INK_HALF_WIDTH = "u_inkHalfWidth";
    /** Anti-aliased band around {@link #UNIFORM_INK_HALF_WIDTH}, mesh units. */
    public static final String UNIFORM_INK_FEATHER = "u_inkFeather";
    /** Master opacity of the outline. */
    public static final String UNIFORM_INK_OPACITY = "u_inkOpacity";
    /** Non-premultiplied ink colour ({@code a} = master alpha). */
    public static final String UNIFORM_INK_COLOR = "u_inkColor";
    /** Palette slot of the ink colour, or {@code -1} for {@link #UNIFORM_INK_COLOR}. */
    public static final String UNIFORM_INK_PALETTE_INDEX = "u_inkPaletteIndex";
    /** Number of 256-wide rows in {@link #UNIFORM_INK_PALETTE}. */
    public static final String UNIFORM_INK_PALETTE_ROWS = "u_inkPaletteRows";
    /** Motif code: {@code 0} solid, {@code 1} dash, {@code 2} stitch. */
    public static final String UNIFORM_INK_MOTIF = "u_inkMotif";
    /** Mesh units per motif repeat (the dash/stitch phase is derived from the arc length). */
    public static final String UNIFORM_INK_REPEAT = "u_inkRepeat";

    // ---- watercolor drying-rim edge set (see RimSetInfo / VatRimAssets) -------------------

    /** Distance map of the rim edge set, texture unit 12 (independent of {@link #UNIFORM_INK_MAP}). */
    public static final String UNIFORM_RIM_MAP = "u_rimMap";
    /** 256-wide palette of the colour-edge bleed, texture unit 13. */
    public static final String UNIFORM_RIM_PALETTE = "u_rimPalette";
    /** Number of 256-wide rows in {@link #UNIFORM_RIM_PALETTE}. */
    public static final String UNIFORM_RIM_PALETTE_ROWS = "u_rimPaletteRows";
    /** {@code 1.0} when the batch has rim assets: the drying rim samples {@link #UNIFORM_RIM_MAP}. */
    public static final String UNIFORM_HAS_RIM = "u_hasRim";
    /** Mesh units encoded by the rim map's {@code R:G} distance channel. */
    public static final String UNIFORM_RIM_DISTANCE_RANGE = "u_rimDistanceRange";
    /** Rim offset / 2, mesh units — where the drying rim starts, measured from the edge set. */
    public static final String UNIFORM_RIM_HALF_WIDTH = "u_rimHalfWidth";
    /** Softness of the rim's inner boundary, mesh units. */
    public static final String UNIFORM_RIM_FEATHER = "u_rimFeather";

    // ---- watercolor / aquarelle wash (animesh-libgdx v0.19, see WatercolorInfo) ----------

    /**
     * Master blend of the watercolor wash: {@code 0} = off (the fragment shader then skips all
     * noise) and {@code 1} = the washed colour replaces the base. Uploaded by
     * {@link VatInstancedMesh#setWatercolor(com.jb.rts.mesh.pattern.WatercolorInfo)}.
     */
    public static final String UNIFORM_WC_STRENGTH = "u_wcStrength";
    /** Wash noise frequency in mesh units (lower = larger pigment pools). */
    public static final String UNIFORM_WC_SCALE = "u_wcScale";
    /** Domain-warp strength of the wet-on-wet pigment bleeding. */
    public static final String UNIFORM_WC_BLEED = "u_wcBleed";
    /**
     * {@code 1.0} = wet-on-wet <b>colour edge bleed</b>: the wash takes on the colour of the region
     * across the nearest rim edge (the rim map's {@code B:A} channels). Needs rim assets.
     */
    public static final String UNIFORM_WC_BLEED_EDGES = "u_wcBleedEdges";
    /** Coffee-stain drying rim intensity; needs the ink map ({@link #UNIFORM_HAS_INK}). */
    public static final String UNIFORM_WC_EDGE_DARKEN = "u_wcEdgeDarken";
    /** Width of the drying rim in mesh units. */
    public static final String UNIFORM_WC_EDGE_WIDTH = "u_wcEdgeWidth";

    /** Per-layer atlas rectangle: {@code (u0, v0, u1, v1)}. */
    public static final String UNIFORM_PATTERN_RECT = "u_patternRect";
    /** Per-layer flow coordinate range: {@code (minU, maxU, minV, maxV)}. */
    public static final String UNIFORM_PATTERN_RANGE = "u_patternRange";
    /** Per-layer lattice: {@code (stepU, stepV, stagger, scale)}. */
    public static final String UNIFORM_PATTERN_LATTICE = "u_patternLattice";
    /** Per-layer phase offsets and angles: {@code (offsetU, offsetV, baseAngle, fanAngle)}. */
    public static final String UNIFORM_PATTERN_OFFSET = "u_patternOffset";
    /** Per-layer detail: {@code (jitterAngle, opacity, planar, flowIndex)}. */
    public static final String UNIFORM_PATTERN_DETAIL = "u_patternDetail";
    /** Per-layer shape controls: {@code (flowStretch 0..1, chevronAngle 0..45°, -, -)}. */
    public static final String UNIFORM_PATTERN_ADAPT = "u_patternAdapt";
    /** Per-layer flags: {@code (bit, blendCode, dominantIndex, averageCoverage)}. */
    public static final String UNIFORM_PATTERN_BITS = "u_patternBits";

    // ---- diagnostic rest-pose body mask (see VatInstancedMesh#setDebugPattern) ----------

    /**
     * Mask mode: {@link #PATTERN_OFF} (default), {@link #PATTERN_NEUTRAL} or {@link #PATTERN_OWNED}.
     * The pattern is derived from {@code v_localPos}, so it is glued to the rest pose.
     */
    public static final String UNIFORM_DEBUG_PATTERN = "u_debugPattern";
    /** Team colour the owned preview paints the mask with (default solar gold {@code #FFB830}). */
    public static final String UNIFORM_DEBUG_COLOR = "u_debugColor";
    /** Bind-pose bounds used to normalise {@code v_localPos}: the {@code (x, y)} minimum. */
    public static final String UNIFORM_LOCAL_MIN = "u_localMin";
    /** Bind-pose bounds used to normalise {@code v_localPos}: the {@code (width, height)} extent. */
    public static final String UNIFORM_LOCAL_SIZE = "u_localSize";

    /** {@link #UNIFORM_DEBUG_PATTERN} value that draws the mesh unchanged. */
    public static final int PATTERN_OFF = 0;
    /** Mask mode that paints the mask as "not owned" ({@code base × 0.55}). */
    public static final int PATTERN_NEUTRAL = 1;
    /** Mask mode that paints the mask in {@link #UNIFORM_DEBUG_COLOR}. */
    public static final int PATTERN_OWNED = 2;

    private VatShaders() {}

    // -----------------------------------------------------------------------
    // Shader sources — packaged resources, filled in per dialect
    // -----------------------------------------------------------------------

    /**
     * Class path location of the shared vertex body. It ships <b>inside</b> {@code animesh-lib.jar}
     * ({@code src/main/resources}), so a consumer never has to copy a shader into
     * {@code assets/} — and the body cannot drift away from the Java that fills its tokens.
     */
    public static final String VERTEX_RESOURCE = "com/jb/rts/mesh/vat/vat.vert";

    /** Class path location of the shared fragment body (see {@link #VERTEX_RESOURCE}). */
    public static final String FRAGMENT_RESOURCE = "com/jb/rts/mesh/vat/vat.frag";

    /**
     * The two bodies, read from the jar on first use. The JVM's class initialisation makes this
     * lazy and thread-safe without locking: code that only reads this class's constants never
     * pays for the file system, and the first shader costs one read for both stages.
     */
    private static final class Source {
        static final String VERTEX = read(VERTEX_RESOURCE);
        static final String FRAGMENT = read(FRAGMENT_RESOURCE);
    }

    /** A {@code __TOKEN__} that nothing replaced (its line in the .vert/.frag went away). */
    private static final Pattern TOKEN = Pattern.compile("__[A-Z][A-Z0-9_]*__");

    /**
     * Reads a shader body from the class path and normalises its line endings to {@code \n}, so a
     * CRLF checkout compiles to the same GLSL (and reports the same line numbers) as an LF one.
     *
     * @throws IllegalStateException when the resource is missing or unreadable — a packaging
     *         mistake, which would otherwise surface as an empty shader and a confusing GL error
     */
    private static String read(String resource) {
        ClassLoader loader = VatShaders.class.getClassLoader();
        InputStream stream = loader != null
            ? loader.getResourceAsStream(resource)
            : ClassLoader.getSystemResourceAsStream(resource);
        if (stream == null) {
            throw new IllegalStateException("Shader resource '" + resource + "' is missing from"
                + " the class path. It ships inside animesh-lib.jar, so a shading, filtering or"
                + " repackaging step dropped it.");
        }
        try (InputStream in = stream) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                .replace("\r\n", "\n")
                .replace('\r', '\n');
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read shader resource '" + resource + "'", e);
        }
    }

    /**
     * Fails loudly while the message is still readable: a leftover token is not valid GLSL, and
     * {@link String#replace} would otherwise drop it into the shader silently.
     */
    private static String resolved(String source) {
        Matcher token = TOKEN.matcher(source);
        if (token.find()) {
            throw new IllegalStateException("Shader placeholder '" + token.group()
                + "' was never replaced: the token in vat.vert / vat.frag no longer matches the"
                + " assembly in VatShaders.");
        }
        return source;
    }

    /**
     * The dialect header. {@code highp} is mandatory in the vertex stage (it fetches texels);
     * the fragment stage only mixes 8-bit colours, so it stays at {@code mediump} on ES.
     */
    private static String header(boolean esProfile) {
        if (!esProfile) return "#version 150\n";
        // `highp int` is mandatory for the 32-bit instance mask: ES defaults ints to mediump.
        // Fragment floats stay highp too because atlas/UV maths and 16-bit decoding need it.
        return "#version 300 es\n#ifdef GL_ES\nprecision highp float;\nprecision highp int;\n#endif\n";
    }

    /**
     * Sampler declaration for one texture slot. GLSL ES requires {@code highp} on every sampler a
     * stage fetches from; desktop GLSL 150 rejects the qualifier, so it is the dialect that differs
     * (never the body).
     */
    private static String sampler(boolean esProfile, String name, String comment) {
        return "uniform " + (esProfile ? "highp " : "") + "sampler2D " + name + ";  // " + comment
            + "\n";
    }

    private static String samplerArray(boolean esProfile, String name, String comment) {
        return "uniform " + (esProfile ? "highp " : "") + "sampler2DArray " + name + ";  // "
            + comment + "\n";
    }

    // -----------------------------------------------------------------------
    // Assembly
    // -----------------------------------------------------------------------

    /** True when the running backend compiles GLSL ES shaders (Android / iOS / WebGL). */
    public static boolean isEsProfile() {
        if (Gdx.app == null) return false;
        Application.ApplicationType type = Gdx.app.getType();
        return type == Application.ApplicationType.Android
            || type == Application.ApplicationType.iOS
            || type == Application.ApplicationType.WebGL;
    }

    /**
     * Complete vertex shader source for the given dialect: the dialect header, the shared body from
     * {@link #VERTEX_RESOURCE}, and the four sampler declarations that body reserves as tokens.
     */
    public static String vertexShaderSource(boolean esProfile) {
        return resolved(header(esProfile) + Source.VERTEX
            .replace("__BONES_UNIFORM__",
                sampler(esProfile, UNIFORM_BONES, "baked bone matrices (RGBA32F)"))
            .replace("__FRAME_COLORS_UNIFORM__",
                sampler(esProfile, UNIFORM_FRAME_COLORS, "per-frame vertex colours (RGBA8)"))
            .replace("__STEP_UNIFORM__",
                sampler(esProfile, UNIFORM_STEP, "per-vertex attachment step mask (RGBA8)"))
            .replace("__STEP_FRAMES_UNIFORM__",
                sampler(esProfile, UNIFORM_STEP_FRAMES, "per-frame attachment step flags (RGBA8)")));
    }

    /**
     * Complete fragment shader source for the given dialect: the dialect header, the shared body
     * from {@link #FRAGMENT_RESOURCE} and its model-texture + version-12 pattern sampler
     * declarations.
     */
    public static String fragmentShaderSource(boolean esProfile) {
        return resolved(header(esProfile) + Source.FRAGMENT
            .replace("__TEXTURE_UNIFORM__",
                sampler(esProfile, UNIFORM_TEXTURE, "model texture (RGBA8)"))
            .replace("__PATTERN_ATLAS_UNIFORM__",
                sampler(esProfile, UNIFORM_PATTERN_ATLAS, "palette-index pattern atlas (RGBA8)"))
            .replace("__PATTERN_MASKS_UNIFORM__",
                samplerArray(esProfile, UNIFORM_PATTERN_MASKS,
                    "coverage masks, one array slice per layer"))
            .replace("__PATTERN_FLOW_UNIFORM__",
                samplerArray(esProfile, UNIFORM_PATTERN_FLOW,
                    "baked flow coordinates, one array slice per object"))
            .replace("__PATTERN_FLOW_DIR_UNIFORM__",
                samplerArray(esProfile, UNIFORM_PATTERN_FLOW_DIR,
                    "flow directions (angle R, confidence G), one array slice per object"))
            .replace("__PATTERN_PALETTE_UNIFORM__",
                sampler(esProfile, UNIFORM_PATTERN_PALETTE, "256-wide pattern palette"))
            .replace("__INK_MAP_UNIFORM__",
                sampler(esProfile, UNIFORM_INK_MAP,
                    "version-16 comic ink map (R:G distance, B:A arc length)"))
            .replace("__INK_PALETTE_UNIFORM__",
                sampler(esProfile, UNIFORM_INK_PALETTE, "256-wide ink palette"))
            .replace("__RIM_MAP_UNIFORM__",
                sampler(esProfile, UNIFORM_RIM_MAP,
                    "watercolor drying-rim distance map (R:G distance)"))
            .replace("__RIM_PALETTE_UNIFORM__",
                sampler(esProfile, UNIFORM_RIM_PALETTE,
                    "256-wide palette of the colour-edge bleed")));
    }

    /**
     * Compiles the shader pair for the current backend.
     *
     * @throws IllegalStateException when compilation or linking fails (the GL log is included)
     */
    public static ShaderProgram createProgram() {
        boolean es = isEsProfile();
        ShaderProgram program = new ShaderProgram(
            vertexShaderSource(es), fragmentShaderSource(es));
        if (!program.isCompiled()) {
            String log = program.getLog();
            program.dispose();
            throw new IllegalStateException(
                "VAT shader compilation failed (" + (es ? "GLSL ES" : "GLSL 150") + "):\n" + log);
        }
        return program;
    }
}

