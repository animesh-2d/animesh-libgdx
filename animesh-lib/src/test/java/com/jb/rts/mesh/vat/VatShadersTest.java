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
    void shaderProjectsThePatternTileThroughTheCoverageChannel() {
        for (boolean es : new boolean[]{false, true}) {
            String label = es ? "ES" : "desktop";
            String vertex = VatShaders.vertexShaderSource(es);
            String fragment = VatShaders.fragmentShaderSource(es);

            assertTrue(vertex.contains(VatShaders.ATTR_PATTERN),
                label + ": the coverage attribute is missing");
            assertTrue(vertex.contains("out float v_pattern;"),
                label + ": the coverage varying must reach the fragment stage");
            assertTrue(vertex.contains("v_pattern  = a_pattern;")
                    || vertex.contains("v_pattern = a_pattern;"),
                label + ": the coverage must be forwarded unmodified");
            // The tile must be projected from the REST pose: v_localPos is captured before
            // skinning, so a marking bends with the limb.
            assertTrue(vertex.contains("v_localPos = a_position.xy;"),
                label + ": the rest-pose position must be captured before skinning");
            assertTrue(fragment.contains("in float v_pattern;"),
                label + ": the fragment stage needs the coverage varying");
            assertTrue(fragment.contains("v_localPos"),
                label + ": the tile projection must use the rest-pose position");

            String[] uniforms = {
                VatShaders.UNIFORM_HAS_PATTERN_TEXTURE, VatShaders.UNIFORM_PATTERN_ORIGIN,
                VatShaders.UNIFORM_PATTERN_DIR, VatShaders.UNIFORM_PATTERN_SPACING,
                VatShaders.UNIFORM_PATTERN_COLOR, VatShaders.UNIFORM_PATTERN_STRENGTH
            };
            for (String uniform : uniforms) {
                assertTrue(fragment.contains(uniform),
                    label + ": the pattern uniform '" + uniform + "' is missing");
            }
            assertTrue(fragment.contains(VatShaders.UNIFORM_PATTERN_TEXTURE),
                label + ": the pattern sampler is missing");
            assertFalse(fragment.contains("__PATTERN_UNIFORM__"),
                label + ": template placeholder must be replaced");
            if (es) {
                assertTrue(fragment.contains(
                        "uniform highp sampler2D " + VatShaders.UNIFORM_PATTERN_TEXTURE),
                    "ES needs an explicit sampler precision");
            }
            // GL_REPEAT is what makes the projection seamless, so the tile coordinate must not
            // be clamped or wrapped in the shader.
            assertFalse(fragment.contains("fract("),
                label + ": the tile coordinate must rely on the texture wrap, not fract()");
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