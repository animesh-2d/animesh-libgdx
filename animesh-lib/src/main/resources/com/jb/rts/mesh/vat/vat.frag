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
/** Version-12 packed per-object pattern UV. */
in vec2 v_patternUv;
/** Optional island-local planar UV (only when the mesh carries the planar channel). */
in vec2 v_patternLocalUv;
/** Version-14 flow texture-array slice of this fragment's object (flat, per vertex). */
flat in float v_patternFlow;
/** Per-instance layer mask; bit n enables the layer with stable bit n. */
flat in uint v_instancePatternMask;
/** Per-instance palette row (0 = default). */
flat in int v_instancePaletteRow;

__TEXTURE_UNIFORM__
uniform float u_hasTexture;  // 1.0 = sample u_texture instead of v_color

// ---- version-12 surface pattern: layers x (mask, flow, index atlas) ----------
// The UV is baked per object in the editor; layer selection is the per-instance 32-bit mask.
// Coverage/masks/flow/atlas are sampled with nearest filtering (indices must not be averaged).
__PATTERN_ATLAS_UNIFORM__
__PATTERN_MASKS_UNIFORM__
__PATTERN_FLOW_UNIFORM__
__PATTERN_PALETTE_UNIFORM__
uniform float u_hasPatternData;   // 1.0 = the batch has pattern assets
uniform float u_hasPatternFlow;   // 1.0 = a_patternFlow selects the slice (v14)
uniform int   u_patternLayerCount;
uniform float u_patternWorldSpan; // mesh units covered by the packed UV square
uniform float u_patternAtlasSize; // palette-index atlas edge in texels
uniform int   u_patternPaletteRows; // number of 256-wide palette rows
uniform float u_hasPatternLocalUv; // 1.0 = a_patternLocalUv is present
uniform vec4  u_patternRect[16];  // atlas rect (u0, v0, u1, v1)
uniform vec4  u_patternRange[16]; // flow range (minU, maxU, minV, maxV)
uniform vec4  u_patternLattice[16]; // (stepU, stepV, stagger, scale)
uniform vec4  u_patternOffset[16];  // (offsetU, offsetV, baseAngle, fanAngle)
uniform vec4  u_patternDetail[16];  // (jitterAngle, opacity, planar, flowIndex)
uniform vec4  u_patternBits[16];    // (bit, blendCode, dominantIndex, averageCoverage)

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

/** Decodes the 16-bit-per-axis flow coordinate stored in R:G (u) and B:A (v). */
float decode16(vec2 rg) {
    return (rg.r * 255.0 * 256.0 + rg.g * 255.0) / 65535.0;
}

/** Flow coordinate map of the selected object (version 14: one array slice per object). */
vec4 sampleFlow(vec2 uv, int index) {
    return texture(u_patternFlow, vec3(uv, float(index)));
}

/**
 * Resolves one layer for one fragment. Returns {@code rgb = motif colour}, {@code a = coverage};
 * an empty result means "nothing to draw". The 32-bit instance mask is tested before any
 * texture fetch, so disabled layers cost one bit test.
 *
 * <p>At distance the palette-index atlas is minified below one texel per pixel. Averaging
 * palette indices is meaningless, so the layer fades to its dominant palette colour and average
 * coverage instead of aliasing.</p>
 */
vec3 paletteColor(float index255) {
    int rows = max(u_patternPaletteRows, 1);
    int row = clamp(v_instancePaletteRow, 0, rows - 1);
    return texture(u_patternPalette,
        vec2((index255 + 0.5) / 256.0, (float(row) + 0.5) / float(rows))).rgb;
}

/** Per-cell rotation: planar badges use only the base angle. */
float patternAngle(vec4 offset, float jitterAngle, float planar, float column, float row) {
    return radians(planar > 0.5
            ? offset.z
            : offset.z + column * offset.w
                    + (fract(sin(dot(vec2(column, row), vec2(127.1, 311.7))) * 43758.5453)
                            - 0.5) * jitterAngle);
}

/**
 * One motif stamp in layer space, returned premultiplied so overlapping stamps composite
 * source-over inside the layer. `centred` is the fragment position in cell units relative to the
 * stamp centre; `scale` enlarges the stamp beyond its cell (1.0 = exactly one cell, > 1
 * overlaps the neighbours).
 */
vec4 patternStamp(vec4 rect, vec2 centred, float scale, float angle, float coverage,
                  float opacity, float fade, float dominantIndex, float averageCoverage) {
    // `local / scale` is the whole overlap mechanism: a larger stamp samples the same atlas
    // tile over a wider cell footprint instead of shrinking the motif with the cell.
    vec2 uv = vec2(centred.x * cos(angle) - centred.y * sin(angle),
                   centred.x * sin(angle) + centred.y * cos(angle)) / scale + 0.5;
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThanEqual(uv, vec2(1.0)))) {
        return vec4(0.0);
    }
    vec4 idx = textureLod(u_patternAtlas, mix(rect.xy, rect.zw, uv), 0.0);
    if (idx.a <= 0.0) return vec4(0.0);
    vec3 motif = mix(paletteColor(idx.r * 255.0), paletteColor(idx.g * 255.0), idx.b);
    vec3 rgb = mix(motif, paletteColor(dominantIndex), fade);
    float alpha = mix(idx.a * coverage, averageCoverage, fade) * opacity;
    return vec4(rgb * alpha, alpha);
}

vec4 patternLayer(int layer) {
    vec4 flags = u_patternBits[layer];
    uint bit = uint(flags.x + 0.5);
    if ((v_instancePatternMask & (1u << bit)) == 0u) return vec4(0.0);

    float coverage = texture(u_patternMasks, vec3(v_patternUv, float(layer))).r;
    if (coverage <= 0.003) return vec4(0.0);

    vec4 lattice = u_patternLattice[layer]; // (stepU, stepV, stagger, scale)
    vec4 detail = u_patternDetail[layer];   // (jitter, opacity, planar, flow)
    vec4 offset = u_patternOffset[layer];   // (offsetU, offsetV, baseAngle, fanAngle)
    float stepU = max(lattice.x, 1e-4);
    float stepV = max(lattice.y, 1e-4);
    float stagger = lattice.z;
    // The 3x3 neighbour kernel below is exact up to scale 3: a fragment's centred cell
    // position stays in [-0.5, 0.5), so a stamp centred two cells away can only reach it
    // once scale > 3. Keep this clamp in sync with PatternLayer.MAX_SCALE.
    float scale = clamp(lattice.w, 0.05, 3.0);
    float planar = detail.z;
    vec4 range = u_patternRange[layer];

    float fu;
    float fv;
    if (planar > 0.5) {
        // Rigid badge: use the island-local UV when the export carries it. The fallback keeps
        // old v12 exports readable, although their lattice phase includes the island packing.
        vec2 planarUv = u_hasPatternLocalUv > 0.5 ? v_patternLocalUv : v_patternUv;
        fu = planarUv.x * u_patternWorldSpan + offset.x;
        fv = planarUv.y * u_patternWorldSpan + offset.y;
    } else {
        // Version 14 selects the object's own flow slice per vertex; a pre-14 export keeps its
        // per-layer flow index (`u_patternDetail[layer].w`).
        int flowSlice = u_hasPatternFlow > 0.5
            ? int(v_patternFlow + 0.5)
            : int(detail.w + 0.5);
        vec4 raw = sampleFlow(v_patternUv, flowSlice);
        fu = mix(range.x, range.y, decode16(raw.rg)) + offset.x;
        fv = mix(range.z, range.w, decode16(raw.ba)) + offset.y;
    }

    // Independent spacing per axis: tight columns and wide rows are one setting each.
    vec2 grid = vec2(fu / stepU, fv / stepV);
    float column = floor(grid.x);
    float phase = mod(column, 2.0) * stagger;
    float row = floor(grid.y - phase);
    vec2 centred = vec2(grid.x - column, grid.y - phase - row) - 0.5;

    // Screen-space footprint in atlas texels. The atlas is 2048² and the motif is sampled with
    // nearest filtering, so once one pixel covers more than a texel the motif has to fade.
    float footprint = max(fwidth(v_patternUv.x), fwidth(v_patternUv.y)) * u_patternAtlasSize;
    float fade = smoothstep(1.0, 3.0, footprint);
    vec4 rect = u_patternRect[layer];

    vec4 accum = patternStamp(rect, centred, scale,
            patternAngle(offset, detail.x, planar, column, row),
            coverage, detail.y, fade, flags.z, flags.w);
    // scale <= 1 is the non-overlapping fast path: exactly one atlas lookup. Only a larger
    // stamp can cross its cell edge, so the remaining 8 neighbours are skipped by the guard.
    if (scale > 1.0) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dy == 0) continue;
                float cx = column + float(dx);
                // Every column carries its own brick phase, so the row base moves with it.
                float gy = grid.y - mod(cx, 2.0) * stagger;
                float cy = floor(gy) + float(dy);
                vec2 neighbour = vec2(grid.x - cx, gy - cy) - 0.5;
                vec4 stamp = patternStamp(rect, neighbour, scale,
                        patternAngle(offset, detail.x, planar, cx, cy),
                        coverage, detail.y, fade, flags.z, flags.w);
                accum = vec4(stamp.rgb + accum.rgb * (1.0 - stamp.a),
                             stamp.a + accum.a * (1.0 - stamp.a));
            }
        }
    }
    if (accum.a <= 0.0) return vec4(0.0);
    // Fixed-function NORMAL/MULTIPLY/ADD expect straight (non-premultiplied) colour.
    return vec4(accum.rgb / accum.a, accum.a);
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
    // Version-12 layers, bottom to top. The instance mask skips disabled layers before any
    // texture fetch; an unpainted mesh pays one uniform comparison per fragment.
    if (u_hasPatternData > 0.5) {
        for (int i = 0; i < u_patternLayerCount; i++) {
            vec4 paint = patternLayer(i);
            if (paint.a <= 0.0) continue;
            int blend = int(u_patternBits[i].y + 0.5);
            if (blend == 1) {
                // MULTIPLY: mix(surface, surface * motif, coverage)
                rgb = mix(rgb, rgb * paint.rgb, paint.a);
            } else if (blend == 2) {
                // ADD: surface + motif * coverage
                rgb += paint.rgb * paint.a;
            } else {
                // NORMAL: paint over the surface
                rgb = mix(rgb, paint.rgb, paint.a);
            }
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
