package com.jb.rts.mesh.vat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless checks on the generated GLSL. Compilation itself needs a GL context (see
 * {@code :desktop:runVatDemo}), but the dialect headers and the attribute/uniform contract can be
 * verified here so a template edit cannot silently break the shader.
 */
class VatShadersTest {

    @Test
    void desktopSourceUsesGlsl150WithAllAttributes() {
        String vertex = VatShaders.vertexShaderSource(false);
        assertTrue(vertex.startsWith("#version 150"), "desktop must compile as GLSL 1.50");
        String[] required = {
            VatShaders.ATTR_POSITION, VatShaders.ATTR_COLOR, VatShaders.ATTR_BONE_IDS,
            VatShaders.ATTR_WEIGHTS, VatShaders.ATTR_INSTANCE_POS, VatShaders.ATTR_INSTANCE_FRAME,
            VatShaders.ATTR_INSTANCE_ROT, VatShaders.ATTR_INSTANCE_SCALE,
            VatShaders.ATTR_INSTANCE_TINT,
            "u_bones", "u_projTrans", "u_frameCount", "u_loop", "texelFetch", "gl_Position"
        };
        for (String token : required) {
            assertTrue(vertex.contains(token), "vertex shader is missing '" + token + "'");
        }
        assertFalse(vertex.contains("__BONES_UNIFORM__"), "template placeholder must be replaced");
        assertFalse(vertex.contains("attribute "), "GLSL 1.50 uses in/out, not attribute");
        assertFalse(vertex.contains("varying "), "GLSL 1.50 uses in/out, not varying");
    }

    @Test
    void esSourceUsesGlsl300EsWithHighpSampler() {
        String vertex = VatShaders.vertexShaderSource(true);
        assertTrue(vertex.startsWith("#version 300 es"), "mobile must compile as GLSL ES 3.00");
        assertTrue(vertex.contains("precision highp float"), "ES needs a float precision");
        assertTrue(vertex.contains("uniform highp sampler2D u_bones"),
            "ES requires highp for the float bone texture");
        assertTrue(vertex.contains("texelFetch"), "ES 3.0 supports texelFetch");
        assertFalse(vertex.contains("__BONES_UNIFORM__"), "template placeholder must be replaced");
    }

    @Test
    void shaderImplementsTheVersion12PatternContract() {
        for (boolean es : new boolean[]{false, true}) {
            String label = es ? "ES" : "desktop";
            String vertex = VatShaders.vertexShaderSource(es);
            String fragment = VatShaders.fragmentShaderSource(es);

            assertTrue(vertex.contains("in vec2  a_patternUv;"),
                label + ": the dedicated pattern UV attribute is missing");
            assertTrue(vertex.contains("in uint  a_instancePatternMask;"),
                label + ": the per-instance 32-bit mask attribute is missing");
            assertTrue(vertex.contains("out vec2 v_patternUv;"),
                label + ": the pattern UV must reach the fragment stage");
            assertTrue(vertex.contains("flat out uint v_instancePatternMask;"),
                label + ": integer varyings must be flat");
            assertTrue(vertex.contains("v_patternUv = a_patternUv;"),
                label + ": the pattern UV must be forwarded unmodified");
            assertTrue(vertex.contains("v_patternLocalUv = a_patternLocalUv;"),
                label + ": the optional planar UV must be forwarded");
            assertTrue(vertex.contains("in float a_instancePaletteRow;"),
                label + ": the per-instance palette row attribute is missing");
            assertTrue(vertex.contains("flat out int v_instancePaletteRow;"),
                label + ": the palette row must be a flat varying");
            assertTrue(vertex.contains("v_instancePatternMask = a_instancePatternMask;"),
                label + ": the instance mask must be forwarded");

            assertTrue(fragment.contains("in vec2 v_patternUv;"),
                label + ": the fragment stage needs the pattern UV");
            assertTrue(fragment.contains("flat in uint v_instancePatternMask;"),
                label + ": the fragment stage needs the flat instance mask");
            assertTrue(fragment.contains(VatShaders.UNIFORM_PATTERN_ATLAS),
                label + ": the palette-index atlas sampler is missing");
            assertTrue(fragment.contains(VatShaders.UNIFORM_PATTERN_MASKS),
                label + ": the mask texture array is missing");
            assertTrue(fragment.contains(VatShaders.UNIFORM_PATTERN_FLOW),
                label + ": the flow-coordinate texture array is missing");
            assertTrue(fragment.contains("sampler2DArray " + VatShaders.UNIFORM_PATTERN_FLOW),
                label + ": the per-object flow must be a texture array (v14)");
            assertTrue(fragment.contains("sampler2DArray " + VatShaders.UNIFORM_PATTERN_FLOW_DIR),
                label + ": the per-object flow direction array is missing");
            assertTrue(fragment.contains("flat in float v_patternFlow;"),
                label + ": the fragment stage needs the per-object flow index");
            assertTrue(fragment.contains(VatShaders.UNIFORM_HAS_PATTERN_FLOW),
                label + ": a pre-14 export keeps its per-layer flow index");
            assertTrue(fragment.contains(VatShaders.UNIFORM_PATTERN_PALETTE),
                label + ": the palette lookup sampler is missing");
            assertTrue(fragment.contains(VatShaders.UNIFORM_PATTERN_PALETTE_ROWS),
                label + ": the palette row count uniform is missing");
            assertTrue(fragment.contains(VatShaders.UNIFORM_PATTERN_ATLAS_SIZE),
                label + ": the LOD atlas-size uniform is missing");
            assertTrue(fragment.contains(VatShaders.UNIFORM_HAS_PATTERN_LOCAL_UV),
                label + ": the planar local-UV switch is missing");
            assertTrue(fragment.contains("smoothstep(1.0, 3.0, footprint)"),
                label + ": distant layers must fade to the dominant palette colour");
            assertTrue(fragment.contains("u_patternRect[16]"),
                label + ": the uniform arrays must match MAX_PATTERN_LAYERS");
            assertTrue(fragment.contains(VatShaders.UNIFORM_PATTERN_OFFSET),
                label + ": the planar/skeleton offset uniform is missing");
            assertTrue(fragment.contains("u_patternAdapt[16]"),
                label + ": the shape-control uniform array must match MAX_PATTERN_LAYERS");
            assertTrue(fragment.contains(VatShaders.UNIFORM_PATTERN_ADAPT),
                label + ": the flowStretch/chevron uniform is missing");
            assertTrue(fragment.contains("patternFlowRotation("),
                label + ": skeleton stamps must rotate with the exported flow directions");
            assertTrue(fragment.contains("fu = mix(worldUv.x"),
                label + ": flowStretch must blend toward the solved flow coordinates");
            assertTrue(fragment.contains("alternating * chevronAngle"),
                label + ": chevronAngle must alternate per lattice column");
            assertTrue(fragment.contains("texture(" + VatShaders.UNIFORM_PATTERN_FLOW_DIR),
                label + ": the flow direction array must be sampled");
            assertTrue(fragment.contains("textureLod(" + VatShaders.UNIFORM_PATTERN_ATLAS),
                label + ": the atlas must be sampled at LOD 0");
            assertTrue(fragment.contains("1u << bit"),
                label + ": the instance mask must be tested as a 32-bit bitfield");
            assertTrue(fragment.contains("texture(" + VatShaders.UNIFORM_PATTERN_MASKS),
                label + ": the coverage mask must be sampled");
            assertTrue(fragment.contains("decode16("),
                label + ": the 16-bit flow coordinates must be decoded");

            assertFalse(vertex.contains("in float a_pattern;"),
                label + ": the superseded coverage attribute must be gone");
            assertFalse(fragment.contains("u_patternTexture"),
                label + ": the old single-tile path must be gone");
            for (String source : new String[]{vertex, fragment}) {
                assertFalse(source.matches("(?s).*__[A-Z][A-Z0-9_]*__.*"),
                    label + ": an unreplaced placeholder would not compile");
            }
            if (es) {
                assertTrue(fragment.contains("uniform highp sampler2DArray "
                        + VatShaders.UNIFORM_PATTERN_MASKS),
                    "ES needs an explicit highp sampler2DArray");
                assertTrue(fragment.contains("precision highp int;"),
                    "ES needs highp int for the 32-bit mask");
            }
        }
    }

    @Test
    void shaderImplementsTheVersion16InkContract() {
        for (boolean es : new boolean[]{false, true}) {
            String label = es ? "ES" : "desktop";
            String fragment = VatShaders.fragmentShaderSource(es);

            assertTrue(fragment.contains(VatShaders.UNIFORM_INK_MAP),
                label + ": the ink map sampler is missing");
            assertTrue(fragment.contains("sampler2D " + VatShaders.UNIFORM_INK_MAP),
                label + ": the ink map must be a sampler2D");
            assertTrue(fragment.contains(VatShaders.UNIFORM_INK_PALETTE),
                label + ": the ink palette sampler is missing");
            for (String uniform : new String[]{
                VatShaders.UNIFORM_HAS_INK, VatShaders.UNIFORM_INK_BIT,
                VatShaders.UNIFORM_INK_DISTANCE_RANGE, VatShaders.UNIFORM_INK_ARC_RANGE,
                VatShaders.UNIFORM_INK_HALF_WIDTH, VatShaders.UNIFORM_INK_FEATHER,
                VatShaders.UNIFORM_INK_OPACITY, VatShaders.UNIFORM_INK_COLOR,
                VatShaders.UNIFORM_INK_PALETTE_INDEX, VatShaders.UNIFORM_INK_PALETTE_ROWS,
                VatShaders.UNIFORM_INK_MOTIF, VatShaders.UNIFORM_INK_REPEAT}) {
                assertTrue(fragment.contains(uniform), label + ": missing uniform '" + uniform + "'");
            }
            assertTrue(fragment.contains("vec4 inkSample()"),
                label + ": the ink pass needs its sampling helper");
            assertTrue(fragment.contains("texture(" + VatShaders.UNIFORM_INK_MAP + ", v_patternUv)"),
                label + ": the map must be sampled in pattern UV space (no new attribute)");
            assertTrue(fragment.contains("decode16(texel.rg) * u_inkDistanceRange"),
                label + ": R:G must decode to the distance in mesh units");
            assertTrue(fragment.contains("decode16(texel.ba) * u_inkArcRange"),
                label + ": B:A must decode to the along-stroke arc length");
            assertTrue(fragment.contains("smoothstep(u_inkHalfWidth - feather,"),
                label + ": the authored feather must anti-alias the stroke edge");
            assertTrue(fragment.contains("step(0.5, phase)"),
                label + ": the dash motif must be a function of the arc length");
            assertTrue(fragment.contains("u_inkPaletteIndex >= 0"),
                label + ": a palette-indexed ink colour must reach the ink palette");
            assertTrue(fragment.contains("1u << uint(u_inkBit)"),
                label + ": the outline must use its own stable instance-mask bit");
            assertTrue(fragment.contains("if (u_hasInk > 0.5)"),
                label + ": the ink pass must be skippable for an unpainted mesh");
            assertTrue(fragment.contains("rgb = ink.rgb + rgb * (1.0 - ink.a)"),
                label + ": premultiplied ink must composite over the surface");
            assertFalse(fragment.contains("__INK_MAP_UNIFORM__"),
                label + ": the ink sampler placeholder must be replaced");
            assertFalse(fragment.contains("__INK_PALETTE_UNIFORM__"),
                label + ": the ink palette placeholder must be replaced");
            if (es) {
                assertTrue(fragment.contains("uniform highp sampler2D u_inkMap"),
                    "ES needs an explicit sampler precision");
            }
        }
    }

    /**
     * The version-19 watercolor wash is a self-contained fragment pass: five scalars, no texture,
     * no vertex attribute, and a strict position between the pattern loop and the ink outline so
     * the washed colour is what the outline is drawn on top of.
     */
    @Test
    void shaderImplementsTheVersion19WatercolorContract() {
        for (boolean es : new boolean[]{false, true}) {
            String label = es ? "ES" : "desktop";
            String fragment = VatShaders.fragmentShaderSource(es);

            for (String uniform : new String[]{
                VatShaders.UNIFORM_WC_STRENGTH, VatShaders.UNIFORM_WC_SCALE,
                VatShaders.UNIFORM_WC_BLEED, VatShaders.UNIFORM_WC_BLEED_EDGES,
                VatShaders.UNIFORM_WC_EDGE_DARKEN, VatShaders.UNIFORM_WC_EDGE_WIDTH}) {
                assertTrue(fragment.contains("uniform float " + uniform + ";"),
                    label + ": missing scalar uniform '" + uniform + "'");
            }
            assertTrue(fragment.contains("vec3 applyWatercolor("),
                label + ": the wash needs its helper");
            assertTrue(fragment.contains("if (u_wcStrength <= 0.001) return"),
                label + ": an unset strength must skip the whole noise block");
            assertTrue(fragment.contains("mix(baseRgb,"),
                label + ": strength must blend the wash over the base colour");
            assertTrue(fragment.contains("v_localPos"),
                label + ": the wash must sample the bind-pose position");
            assertTrue(fragment.contains("float rimStart = u_inkHalfWidth;"),
                label + ": the drying rim starts at the ink stroke edge, not at the centre line"
                    + " (the ink pass is composited over the wash and would hide it)");

            int pattern = fragment.indexOf("patternLayer(i)");
            int wash = fragment.indexOf("applyWatercolor(rgb)");
            int ink = fragment.indexOf("inkSample();");
            assertTrue(wash > 0, label + ": main() must call the wash");
            assertTrue(pattern < 0 || wash > pattern,
                label + ": the wash must run after the pattern layers");
            assertTrue(ink < 0 || wash < ink,
                label + ": the wash must run before the ink outline is composited");
        }
    }

    /**
     * The drying rim reads its own distance map ({@code pattern.rim}) when the batch has one, so a
     * watercolor rim needs no ink outline; the ink map stays as the fallback for pre-rim exports.
     */
    @Test
    void shaderImplementsTheDryingRimEdgeSetContract() {
        for (boolean es : new boolean[]{false, true}) {
            String label = es ? "ES" : "desktop";
            String fragment = VatShaders.fragmentShaderSource(es);

            assertTrue(fragment.contains("sampler2D " + VatShaders.UNIFORM_RIM_MAP),
                label + ": the rim map must be a sampler2D");
            assertTrue(fragment.contains("sampler2D " + VatShaders.UNIFORM_RIM_PALETTE),
                label + ": the colour-edge bleed needs the rim palette");
            for (String uniform : new String[]{
                VatShaders.UNIFORM_HAS_RIM, VatShaders.UNIFORM_RIM_DISTANCE_RANGE,
                VatShaders.UNIFORM_RIM_HALF_WIDTH, VatShaders.UNIFORM_RIM_FEATHER}) {
                assertTrue(fragment.contains("uniform float " + uniform + ";"),
                    label + ": missing rim uniform '" + uniform + "'");
            }
            assertTrue(fragment.contains("uniform int   " + VatShaders.UNIFORM_RIM_PALETTE_ROWS + ";"),
                label + ": the rim palette needs its row count");
            assertTrue(fragment.contains("vec3 rimPaletteColor(float index255)"),
                label + ": the bleed needs its palette helper");
            assertTrue(fragment.contains(
                    "texture(" + VatShaders.UNIFORM_RIM_MAP + ", v_patternUv)"),
                label + ": the rim map is sampled in pattern UV space (no new attribute)");
            assertTrue(fragment.contains("decode16(rimTexel.rg)"),
                label + ": R:G must decode to the rim distance in mesh units");
            assertTrue(fragment.contains("rimPaletteColor(rimTexel.b * 255.0)"),
                label + ": B carries the neighbour palette index of the colour-edge bleed");
            assertTrue(fragment.contains("float smear = rimTexel.a * bleed"),
                label + ": A carries the bleed band strength");
            assertTrue(fragment.contains(
                    "if (u_wcBleedEdges > 0.5 && u_hasRim > 0.5 && rimTexel.a > 0.002)"),
                label + ": the bleed is gated by its toggle and the rim map");
            assertTrue(fragment.contains("float rimStart = u_rimHalfWidth;"),
                label + ": the rim starts at its own offset, not at an ink stroke edge");
            assertTrue(fragment.contains("smoothstep(rimStart - feather, rimStart + feather, dist)"),
                label + ": u_rimFeather softens the rim's inner boundary");
            assertTrue(fragment.contains(
                    "if (edgeDarken > 0.001 && (u_hasRim > 0.5 || u_hasInk > 0.5))"),
                label + ": the rim runs for a rim map or the ink fallback, and never without one");
            assertTrue(fragment.contains("float rimStart = u_inkHalfWidth;"),
                label + ": the ink fallback keeps the rim outside the ink stroke");
            assertFalse(fragment.contains("__RIM_MAP_UNIFORM__"),
                label + ": the rim sampler placeholder must be replaced");
            if (es) {
                assertTrue(fragment.contains("uniform highp sampler2D u_rimMap"),
                    "ES needs an explicit sampler precision");
            }
        }
    }

    @Test
    void fragmentSourceDeclaresItsOwnOutput() {
        for (boolean es : new boolean[]{false, true}) {
            String fragment = VatShaders.fragmentShaderSource(es);
            assertTrue(fragment.startsWith(es ? "#version 300 es" : "#version 150"));
            assertTrue(fragment.contains("out vec4 fragColor"),
                "core/ES 3 shaders cannot write gl_FragColor");
            assertFalse(fragment.contains("gl_FragColor"));
            assertTrue(fragment.contains("u_overrideColor"));
        }
    }

    @Test
    void fragmentSourceUsesIndependentStepsAndTheOverlapKernel() {
        String fragment = VatShaders.fragmentShaderSource(false);
        assertTrue(fragment.contains("(stepU, stepV, stagger, scale)"),
            "u_patternLattice packs the two spacing axes and the motif scale");
        assertTrue(fragment.contains("(offsetU, offsetV, baseAngle, fanAngle)"),
            "the angles moved into the free slots of u_patternOffset");
        assertTrue(fragment.contains("float stepU = max(lattice.x, 1e-4)"));
        assertTrue(fragment.contains("float stepV = max(lattice.y, 1e-4)"));
        assertTrue(fragment.contains("float scale = clamp(lattice.w, 0.05, 10.0)"),
            "the overlap kernel must cover the editor's 0.10..10 scale range");
        assertTrue(fragment.contains("int reach = int(ceil(scale * 0.5 - 0.5))"),
            "the neighbour reach must follow the scale (five rings at 10)");
        assertTrue(fragment.contains("if (scale > 1.0)"),
            "scale <= 1 must stay on the single-atlas-lookup fast path");
        assertTrue(fragment.contains("stamp.rgb + accum.rgb"),
            "overlapping stamps must composite source-over inside the layer");
        assertTrue(fragment.contains("accum.rgb / accum.a"),
            "fixed-function blending expects straight, non-premultiplied colour");
    }

    @Test
    void shaderSamplesOneTexelPerMatrixColumn() {
        String vertex = VatShaders.vertexShaderSource(false);
        // x = frame * 4 + column, y = bone  -> the layout documented in VatFormat.
        assertTrue(vertex.contains("ivec2(frame * 4 + column, bone)"),
            "texel lookup must follow the frame*4 + column layout");
        // exactly three columns per influence and frame (column 2 is the constant affine column)
        assertTrue(vertex.contains("boneColumn(bone, frame, 0)"));
        assertTrue(vertex.contains("boneColumn(bone, frame, 1)"));
        assertTrue(vertex.contains("boneColumn(bone, frame, 3)"));
        assertFalse(vertex.contains("boneColumn(bone, frame, 2)"));
        // frames are blended by mixing the skinned positions, not the matrix columns
        assertTrue(vertex.contains("skinFrame(bone, weight, p, f0)"));
        assertTrue(vertex.contains("skinFrame(bone, weight, p, f1)"));
        assertTrue(vertex.contains("mix(skinFrame(bone, weight, p, f0),"));
    }

    @Test
    void shaderBlendsPerFrameColoursWhenTheStripIsPresent() {
        for (boolean es : new boolean[]{false, true}) {
            String vertex = VatShaders.vertexShaderSource(es);
            String label = es ? "ES" : "desktop";
            assertTrue(vertex.contains(VatShaders.UNIFORM_FRAME_COLORS),
                label + ": colour strip sampler missing");
            assertTrue(vertex.contains(VatShaders.UNIFORM_HAS_FRAME_COLORS),
                label + ": colour strip switch missing");
            assertTrue(vertex.contains(VatShaders.UNIFORM_COLOR_ROW_LENGTH),
                label + ": colour strip row length missing");
            assertTrue(vertex.contains(VatShaders.UNIFORM_COLOR_VERTEX_COUNT),
                label + ": colour strip vertex count missing");
            assertTrue(vertex.contains("texelFetch(u_frameColors"),
                label + ": colour strip must be fetched with texelFetch");
            assertTrue(vertex.contains("gl_VertexID"),
                label + ": the colour row is the expanded vertex index (gl_VertexID)");
            assertFalse(vertex.contains("__FRAME_COLORS_UNIFORM__"),
                label + ": template placeholder must be replaced");
            if (es) {
                assertTrue(vertex.contains("uniform highp sampler2D u_frameColors"),
                    "ES requires highp for vertex texture fetch");
            }
            // Without a strip the static per-vertex colour must still be used.
            assertTrue(vertex.contains("vec4 baseColor = a_color;"),
                label + ": a_color must stay the fallback");
        }
    }

    @Test
    void shaderSamplesTheModelTextureInsteadOfTheVertexColours() {
        for (boolean es : new boolean[]{false, true}) {
            String label = es ? "ES" : "desktop";
            String vertex = VatShaders.vertexShaderSource(es);
            String fragment = VatShaders.fragmentShaderSource(es);

            assertTrue(vertex.contains(VatShaders.ATTR_TEXCOORD),
                label + ": the UV attribute is missing");
            assertTrue(vertex.contains("out vec2 v_uv;"),
                label + ": the UV varying must be forwarded to the fragment stage");
            assertTrue(vertex.contains("v_uv = a_texcoord0;"),
                label + ": the UV must come from the vertex stream");
            assertTrue(vertex.contains(VatShaders.UNIFORM_HAS_TEXTURE),
                label + ": the texture switch is missing");

            assertTrue(fragment.contains(VatShaders.UNIFORM_TEXTURE),
                label + ": the model texture sampler is missing");
            assertTrue(fragment.contains("texture(" + VatShaders.UNIFORM_TEXTURE),
                label + ": the model texture must be sampled with texture()");
            assertTrue(fragment.contains("in vec2 v_uv;"),
                label + ": the fragment stage needs the UV varying");
            assertFalse(fragment.contains("__TEXTURE_UNIFORM__"),
                label + ": template placeholder must be replaced");
            if (es) {
                assertTrue(fragment.contains("uniform highp sampler2D u_texture"),
                    "ES needs an explicit sampler precision");
            }
        }
    }

    @Test
    void shaderSnapsAttachmentVerticesInsteadOfBlending() {
        for (boolean es : new boolean[]{false, true}) {
            String vertex = VatShaders.vertexShaderSource(es);
            String label = es ? "ES" : "desktop";
            assertTrue(vertex.contains(VatShaders.UNIFORM_STEP),
                label + ": step mask sampler missing");
            assertTrue(vertex.contains(VatShaders.UNIFORM_HAS_STEP),
                label + ": step mask switch missing");
            assertTrue(vertex.contains(VatShaders.UNIFORM_STEP_ROW_LENGTH),
                label + ": step mask row length missing");
            assertTrue(vertex.contains("texelFetch(u_step"),
                label + ": step mask must be fetched with texelFetch");
            assertTrue(vertex.contains("isStepVertex(gl_VertexID)"),
                label + ": the step row is the expanded vertex index (gl_VertexID)");
            assertTrue(vertex.contains(VatShaders.UNIFORM_STEP_FRAMES),
                label + ": per-frame step sampler missing");
            assertTrue(vertex.contains(VatShaders.UNIFORM_HAS_STEP_FRAMES),
                label + ": per-frame step switch missing");
            assertTrue(vertex.contains("texelFetch(u_stepFrames"),
                label + ": per-frame step flags must be fetched with texelFetch");
            assertTrue(vertex.contains("frameIsStep(f1)"),
                label + ": only intervals ending at a state change may snap");
            assertTrue(vertex.contains("t = 0.0;"),
                label + ": attachment vertices must hold the previous frame at a switch");
            assertFalse(vertex.contains("__STEP_UNIFORM__"),
                label + ": template placeholder must be replaced");
            assertFalse(vertex.contains("__STEP_FRAMES_UNIFORM__"),
                label + ": template placeholder must be replaced");
            if (es) {
                assertTrue(vertex.contains("uniform highp sampler2D u_step"),
                    "ES requires highp for vertex texture fetch");
                assertTrue(vertex.contains("uniform highp sampler2D u_stepFrames"),
                    "ES requires highp for vertex texture fetch");
            }
        }
    }

    @Test
    void shaderForwardsTheRestPosePositionForTheDiagnosticMask() {
        for (boolean es : new boolean[]{false, true}) {
            String label = es ? "ES" : "desktop";
            String vertex = VatShaders.vertexShaderSource(es);
            String fragment = VatShaders.fragmentShaderSource(es);

            assertTrue(vertex.contains("out vec2 v_localPos;"),
                label + ": the rest-pose varying is missing");
            assertTrue(vertex.contains("v_localPos = a_position.xy;"),
                label + ": the varying must carry the bind-pose position");
            // Captured BEFORE the skinning block: otherwise the mask would slide over the mesh.
            assertTrue(vertex.indexOf("v_localPos = a_position.xy;")
                    < vertex.indexOf("vec2 skinned ="),
                label + ": v_localPos must be captured before the skinning");
            assertTrue(fragment.contains("in vec2 v_localPos;"),
                label + ": the fragment stage needs the rest-pose varying");

            for (String uniform : new String[]{
                VatShaders.UNIFORM_DEBUG_PATTERN, VatShaders.UNIFORM_DEBUG_COLOR,
                VatShaders.UNIFORM_LOCAL_MIN, VatShaders.UNIFORM_LOCAL_SIZE}) {
                assertTrue(fragment.contains(uniform), label + ": missing uniform '" + uniform + "'");
            }
            assertTrue(fragment.contains("fwidth("),
                label + ": the veins must be anti-aliased or they shimmer when zoomed out");
            // PATTERN_OFF skips the whole mask block, so the normal path is unchanged.
            assertTrue(fragment.contains("if (u_debugPattern > 0.5)"),
                label + ": the mask must be skippable");
            assertTrue(fragment.contains("u_debugColor * 1.25"),
                label + ": the owned preview paints the boosted team colour");
            assertFalse(fragment.contains("gl_FragColor"));
        }
    }

    /**
     * The GLSL now lives in {@code src/main/resources/.../vat.vert} and {@code vat.frag}. This
     * guards the two ways that split can fail silently: a resource that is not on the class path
     * (a packaging/filtering mistake — {@link VatShaders#vertexShaderSource(boolean)} throws) and a
     * placeholder in the body that the assembly no longer fills (invalid GLSL, and the compiler
     * error would point at a token instead of the mistake).
     */
    @Test
    void shaderBodiesArePackagedAndFullyAssembled() {
        String vertexBody = resource(VatShaders.VERTEX_RESOURCE);
        String fragmentBody = resource(VatShaders.FRAGMENT_RESOURCE);
        assertTrue(vertexBody.contains("void main()"), "vat.vert lost its main()");
        assertTrue(fragmentBody.contains("void main()"), "vat.frag lost its main()");
        assertFalse(vertexBody.stripLeading().startsWith("#version"),
            "the bodies are dialect free: VatShaders owns the #version line");

        for (boolean es : new boolean[]{false, true}) {
            String label = es ? "ES" : "desktop";
            String vertex = VatShaders.vertexShaderSource(es);
            String fragment = VatShaders.fragmentShaderSource(es);
            assertTrue(vertex.startsWith(es ? "#version 300 es" : "#version 150"),
                label + ": the header must come first");
            assertTrue(!vertex.contains("\r") && !fragment.contains("\r"),
                label + ": the bodies must be normalised to LF line endings");
            for (String source : new String[]{vertex, fragment}) {
                assertFalse(source.matches("(?s).*__[A-Z][A-Z0-9_]*__.*"),
                    label + ": an unreplaced placeholder would not compile");
            }
        }
    }

    /**
     * Every sampler the stages fetch from is declared exactly once. A repeated placeholder name in
     * a comment (the substitution is textual) or a lost slot would otherwise inject a duplicate or
     * missing declaration, which only the GL compiler would notice.
     */
    @Test
    void everySamplerIsDeclaredExactlyOnce() {
        for (boolean es : new boolean[]{false, true}) {
            String label = es ? "ES" : "desktop";
            String vertex = VatShaders.vertexShaderSource(es);
            String fragment = VatShaders.fragmentShaderSource(es);
            String[] vertexSamplers = {
                VatShaders.UNIFORM_BONES, VatShaders.UNIFORM_FRAME_COLORS,
                VatShaders.UNIFORM_STEP, VatShaders.UNIFORM_STEP_FRAMES
            };
            for (String sampler : vertexSamplers) {
                assertTrue(count(vertex, "sampler2D " + sampler + ";") == 1,
                    label + ": '" + sampler + "' must be declared once in the vertex stage");
                assertTrue(count(fragment, "sampler2D " + sampler + ";") == 0,
                    label + ": the fragment stage must not redeclare '" + sampler + "'");
            }
            assertTrue(count(fragment, "sampler2D " + VatShaders.UNIFORM_TEXTURE + ";") == 1,
                label + ": the model texture must be declared once in the fragment stage");
            assertTrue(count(vertex, "sampler2D " + VatShaders.UNIFORM_TEXTURE + ";") == 0,
                label + ": the vertex stage must not declare the model texture");

            String[] fragmentSamplers = {
                VatShaders.UNIFORM_PATTERN_ATLAS, VatShaders.UNIFORM_PATTERN_PALETTE,
                VatShaders.UNIFORM_INK_MAP, VatShaders.UNIFORM_INK_PALETTE,
                VatShaders.UNIFORM_RIM_MAP, VatShaders.UNIFORM_RIM_PALETTE
            };
            for (String sampler : fragmentSamplers) {
                assertTrue(count(fragment, "sampler2D " + sampler + ";") == 1,
                    label + ": '" + sampler + "' must be declared once in the fragment stage");
                assertTrue(count(vertex, "sampler2D " + sampler + ";") == 0,
                    label + ": the vertex stage must not declare '" + sampler + "'");
            }
            assertTrue(count(fragment, "sampler2DArray " + VatShaders.UNIFORM_PATTERN_FLOW
                    + ";") == 1,
                label + ": the per-object flow array must be declared once");
            assertTrue(count(fragment, "sampler2DArray " + VatShaders.UNIFORM_PATTERN_FLOW_DIR
                    + ";") == 1,
                label + ": the per-object flow direction array must be declared once");
            assertTrue(count(fragment, "sampler2DArray " + VatShaders.UNIFORM_PATTERN_MASKS
                    + ";") == 1,
                label + ": the mask texture array must be declared once");
            assertTrue(count(vertex, "sampler2DArray " + VatShaders.UNIFORM_PATTERN_MASKS
                    + ";") == 0,
                label + ": the vertex stage must not declare the mask array");
        }
    }

    /** Reads one of the packaged shader resources the way {@code VatShaders} does. */
    private static String resource(String name) {
        try (java.io.InputStream in = VatShaders.class.getClassLoader().getResourceAsStream(name)) {
            assertTrue(in != null, "shader resource '" + name + "' is not on the test class path");
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new AssertionError("cannot read shader resource '" + name + "'", e);
        }
    }

    /** Occurrences of {@code needle} in {@code haystack}. */
    private static int count(String haystack, String needle) {
        int found = 0;
        for (int at = haystack.indexOf(needle); at >= 0; at = haystack.indexOf(needle, at + 1)) {
            found++;
        }
        return found;
    }


}