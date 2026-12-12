// Fragment stage of the VAT instanced pipeline (see docs/VAT_INSTANCING.md §4 and §3d).
//
// This file is the *shared body*: VatShaders prepends the #version header (and the GLSL ES
// precision qualifier) and fills the placeholder line below with the dialect-specific model
// texture sampler, because GLSL ES needs `highp`. Never add a #version line here, and never
// repeat a placeholder name in a comment: the substitution is textual and would inject a
// declaration.

in vec4 v_color;
in vec2 v_uv;
/** Rest-pose position from the vertex shader (before skinning). */
in vec2 v_localPos;
/** Pattern coverage of this fragment (0 = not painted, 1 = fully painted). */
in float v_pattern;

__TEXTURE_UNIFORM__
uniform float u_hasTexture;  // 1.0 = sample u_texture instead of v_color

// ---- optional surface pattern (see VatMeshData#patternWeights) ----------------
// The tile is projected from the REST pose, so a marking is glued to the skin and bends
// with the limbs instead of sliding over the screen.
__PATTERN_UNIFORM__
uniform float u_hasPatternTexture; // 1.0 = project u_patternTexture onto the rest pose
uniform vec2  u_patternOrigin;     // projection origin (rest-pose units: the pattern bone)
uniform vec2  u_patternDir;        // unit direction of the tile grid's first axis
uniform float u_patternSpacing;    // mesh units per texture repeat (the spacing slider)
uniform vec3  u_patternColor;      // team colour a marking is pulled towards
uniform float u_patternStrength;   // 0 = off, 1 = full paint

uniform vec4  u_overrideColor;
uniform float u_useOverride;

// ---- diagnostic rest-pose body mask (see VatInstancedMesh#setDebugPattern) ----
uniform float u_debugPattern; // 0 = off, 1 = neutral preview, 2 = owned preview
uniform vec3  u_debugColor;   // team colour painted where the mask is 1
uniform vec2  u_localMin;     // bind-pose bounds: (minX, minY)
uniform vec2  u_localSize;    // bind-pose bounds: (width, height), never 0

out vec4 fragColor;

/**
 * Emissive test mask glued to the rest pose.
 *
 * <p>It serves two checks: the veins must <b>bend with the limbs</b> (they are
 * computed from the bind-pose position, so skinning moves them with the mesh), and
 * they must stay <b>readable when the unit is only a few pixels wide</b>. The latter
 * is why the lines are anti-aliased with {@code fwidth}: as the mesh shrinks, the
 * screen-space derivative grows and the thin lines blend into a smooth glowing core
 * instead of shimmering.</p>
 *
 * <p>{@code local} is normalised by the mesh bounds the batch uploads, so the same
 * constants fit a mesh authored in metres (the dino: ~6.6 x 6.7) and one authored in
 * millimetres without retuning.</p>
 */
float restPoseMask(vec2 local) {
    vec2 uv = (local - u_localMin) / max(u_localSize, vec2(1e-6));
    vec2 centred = uv - 0.5;
    // ~4 vein cycles along the body; the x term makes them run diagonally.
    float wave = sin(uv.y * 24.0 + uv.x * 16.0);
    float aa = max(fwidth(wave), 1e-5);
    float veins = 1.0 - smoothstep(0.0, aa * 1.5, abs(wave) - 0.12);
    // Markings stay on the central torso: an ellipse over the normalised bounds.
    float bodyZone = 1.0 - smoothstep(0.3, 0.7, length(centred * vec2(2.4, 1.2)));
    return veins * bodyZone;
}

/**
 * Tiled surface pattern sampled from the rest pose.
 *
 * <p>{@code local} is the bind-pose position in mesh units, so the tile grid follows the skin
 * (a rotating arm carries its marking) and the same spacing fits a mesh authored in metres and
 * one authored in millimetres — the depth the camera uses never enters the maths.</p>
 *
 * <p>The tile is sampled with {@code GL_REPEAT}, which is what makes the projection seamless.
 * Far away (the zoomed-out RTS camera) a whole tile shrinks below a pixel; sampling it then
 * aliases into shimmer, so the marking fades to the tile's average value instead. That single
 * {@code smoothstep} is the anti-aliasing of the feature — no mip chain required.</p>
 *
 * @return {@code 0..1} tile intensity, already detail-reduced for the current pixel footprint
 */
float patternTile(vec2 local) {
    vec2 dir = normalize(u_patternDir + vec2(1e-6, 0.0));
    vec2 perp = vec2(-dir.y, dir.x);
    vec2 d = local - u_patternOrigin;
    vec2 uv = vec2(dot(d, dir), dot(d, perp)) / max(u_patternSpacing, 1e-4);
    // Tiles per pixel: the inverse screen-space derivative of the tile coordinate.
    float tilePixels = 1.0 / max(fwidth(uv.x) + fwidth(uv.y), 1e-6);
    float detail = smoothstep(1.5, 4.0, tilePixels);
    float texel = texture(u_patternTexture, uv).r;
    return mix(0.5, texel, detail);
}

void main() {
    vec4 base = v_color;
    if (u_hasTexture > 0.5) {
        vec4 texel = texture(u_texture, v_uv);
        // Fully transparent texels are the atlas background: drop them instead of
        // blending (keeps the tint and the override colour untouched).
        if (texel.a <= 0.0039) discard;
        // v_color carries the per-instance tint (RGB = 1 unless tinted).
        base = vec4(texel.rgb, texel.a) * v_color;
    }
    vec3 rgb = base.rgb;
    // Painted marking: coverage from the static vertex buffer, tile projected from the rest
    // pose. Uniform-driven, so an unpainted mesh pays one comparison per fragment.
    if (u_hasPatternTexture > 0.5 && u_patternStrength > 0.001) {
        float mask = clamp(v_pattern * patternTile(v_localPos), 0.0, 1.0) * u_patternStrength;
        if (mask > 0.001) {
            // Read as paint: darken what is underneath, then pull towards the team colour.
            vec3 painted = mix(base.rgb * 0.45, u_patternColor, 0.6);
            rgb = mix(rgb, painted, mask);
        }
    }
    // mix() with a 0 factor is the exact base colour, so PATTERN_OFF is a no-op and
    // costs one uniform comparison per fragment.
    if (u_debugPattern > 0.5) {
        float mask = restPoseMask(v_localPos);
        rgb = mix(rgb, rgb * 0.55, mask);              // dormant / neutral state
        if (u_debugPattern > 1.5) {
            rgb = mix(rgb, u_debugColor * 1.25, mask); // owned / team colour
        }
    }
    fragColor = mix(vec4(rgb, base.a), u_overrideColor, u_useOverride);
}
