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
#ifdef MRT_WORLD_Z
/**
 * World z (metres) of this fragment. Only declared when the consumer compiles this stage with
 * `#define MRT_WORLD_Z` (Map2D's plant batches): the VAT pipeline itself is 2D and renders straight
 * to the screen, while a world renderer writes the height into a second render target (location 1)
 * so a post-processing pass can grade / fog every world pixel by its depth.
 */
in float v_worldZ;
#endif

__TEXTURE_UNIFORM__
uniform float u_hasTexture;  // 1.0 = sample u_texture instead of v_color

// ---- version-12 surface pattern: layers x (mask, flow, index atlas) ----------
// The UV is baked per object in the editor; layer selection is the per-instance 32-bit mask.
// Coverage/masks/flow/atlas are sampled with nearest filtering (indices must not be averaged).
__PATTERN_ATLAS_UNIFORM__
__PATTERN_MASKS_UNIFORM__
__PATTERN_FLOW_UNIFORM__
__PATTERN_FLOW_DIR_UNIFORM__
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
uniform vec4  u_patternAdapt[16];   // (flowStretch 0..1, chevronAngle 0..45°, -, -)
uniform vec4  u_patternBits[16];    // (bit, blendCode, dominantIndex, averageCoverage)

// ---- version-16 comic ink outline: one baked distance/arc map in pattern UV space ----
__INK_MAP_UNIFORM__
__INK_PALETTE_UNIFORM__
uniform float u_hasInk;             // 1.0 = the batch bound an ink map
uniform int   u_inkBit;             // instance-mask bit of the outline, -1 = off
uniform float u_inkDistanceRange;   // mesh units encoded by R:G
uniform float u_inkArcRange;        // mesh units encoded by B:A
uniform float u_inkHalfWidth;       // authored width / 2, mesh units
// ---- watercolor drying-rim edge set (pattern.rim): independent of the ink outline ----
__RIM_MAP_UNIFORM__
__RIM_PALETTE_UNIFORM__
uniform float u_hasRim;             // 1.0 = the batch bound a rim map
uniform float u_rimDistanceRange;   // mesh units encoded by the rim map's R:G
uniform float u_rimHalfWidth;       // rim offset / 2, mesh units (the rim starts there)
uniform float u_rimFeather;         // softness of the rim's inner boundary, mesh units
uniform int   u_rimPaletteRows;     // 256-wide rows of the rim palette (bleed colour lookup)
uniform float u_inkFeather;         // anti-alias band, mesh units
uniform float u_inkOpacity;
uniform vec4  u_inkColor;           // non-premultiplied; a = master alpha
uniform int   u_inkPaletteIndex;    // >= 0 selects a palette colour
uniform int   u_inkPaletteRows;
uniform int   u_inkMotif;           // 0 solid, 1 dash, 2 stitch
uniform float u_inkRepeat;          // mesh units per motif repeat

uniform vec4  u_overrideColor;
uniform float u_useOverride;

// ---- diagnostic rest-pose body mask (see VatInstancedMesh#setDebugPattern) ----
uniform float u_debugPattern; // 0 = off, 1 = neutral preview, 2 = owned preview
uniform vec3  u_debugColor;   // team colour painted where the mask is 1
uniform vec2  u_localMin;     // bind-pose bounds: (minX, minY)
uniform vec2  u_localSize;    // bind-pose bounds: (width, height), never 0

#ifdef MRT_WORLD_Z
// Multi-render-target world output: location 0 = ungraded colour, location 1 = world z (R16F in
// the consumer's target). Defined by the consumer; without it this stage is byte-identical to the
// single-output screen pass MeshPlayer and the VAT demo compile.
layout(location = 0) out vec4 fragColor;
layout(location = 1) out float outWorldZ;
#else
out vec4 fragColor;
#endif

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

/**
 * Stamp rotation (radians) that keeps the motif parallel to the flow arrows.
 *
 * `u_patternFlowDir` is one slice per connected object and holds the exported
 * `pattern_flow_<i>.png` bytes: R = flow angle (0..1 = 0..360°), G = confidence. Sample it with a
 * nearest filter - the angle wraps from 255 back to 0, so linear filtering would invent a 180°
 * band across that seam. A texel with confidence 0 returns 0 and keeps the stamp on the world
 * lattice (planar badges never reach this code).
 *
 * The pattern UV V axis grows with the mesh Y axis everywhere in this feature, and the atlas and
 * coordinate maps are baked in the same frame, so the decoded (cos, sin) pair needs no extra Y
 * flip: direction and lattice live in one frame. The motif is sampled with R(angle), so its long
 * axis (atlas +U) shows up rotated by -angle. The lattice's own +U axis is the mesh axis only
 * while flowStretch is 0; at 1 the solver integrates it across the flow (R90 of it), and
 * following that frame is what stops a stretched lattice from turning every motif by 90°.
 */
float patternFlowRotation(int flowSlice, float flowStretch) {
    vec4 dirRaw = texture(u_patternFlowDir, vec3(v_patternUv, float(flowSlice)));
    if (dirRaw.g <= 0.0) return 0.0;
    vec2 flowDir = vec2(cos(dirRaw.r * 6.28318530718),
                        sin(dirRaw.r * 6.28318530718));
    float flowAngle = atan(flowDir.y, flowDir.x);
    vec2 frameDir = mix(vec2(1.0, 0.0), vec2(-flowDir.y, flowDir.x), flowStretch);
    if (dot(frameDir, frameDir) < 1e-8) return 0.0;
    return atan(frameDir.y, frameDir.x) - flowAngle;
}

/**
 * Per-cell rotation: planar badges use only the base angle. Skeleton layers add the fan angle
 * per column, the alternating chevron tilt (even columns -chevronAngle, odd columns
 * +chevronAngle) and the flow-derived `flowRotation`; 0 for chevron/jitter keeps every stamp
 * strictly aligned with the flow arrows.
 */
float patternAngle(vec4 offset, float jitterAngle, float chevronAngle, float planar,
                   float column, float row, float flowRotation) {
    if (planar > 0.5) return radians(offset.z);
    float alternating = mod(column, 2.0) * 2.0 - 1.0;
    return radians(offset.z + column * offset.w + alternating * chevronAngle
            + (fract(sin(dot(vec2(column, row), vec2(127.1, 311.7))) * 43758.5453)
                    - 0.5) * jitterAngle) + flowRotation;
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

    // Coverage lives in R: VatPatternAssets normalises every mask on load, because the editor's
    // 8-bit grayscale PNGs decode into the alpha channel in libGDX (RGB would read 255).
    float coverage = texture(u_patternMasks, vec3(v_patternUv, float(layer))).r;
    if (coverage <= 0.003) return vec4(0.0);

    vec4 lattice = u_patternLattice[layer]; // (stepU, stepV, stagger, scale)
    vec4 detail = u_patternDetail[layer];   // (jitter, opacity, planar, flow)
    vec4 offset = u_patternOffset[layer];   // (offsetU, offsetV, baseAngle, fanAngle)
    vec4 adapt = u_patternAdapt[layer];     // (flowStretch 0..1, chevronAngle 0..45°)
    float stepU = max(lattice.x, 1e-4);
    float stepV = max(lattice.y, 1e-4);
    float stagger = lattice.z;
    // Motif scale 0.10..10 (PatternLayerInfo.MAX_SCALE); the neighbour kernel below follows it:
    // a stamp of `scale` cells reaches the cells within ceil(scale/2 - 0.5) rings.
    float scale = clamp(lattice.w, 0.05, 10.0);
    float planar = detail.z;
    float flowStretch = clamp(adapt.x, 0.0, 1.0);
    float chevronAngle = clamp(adapt.y, 0.0, 45.0);
    vec4 range = u_patternRange[layer];

    float fu;
    float fv;
    float flowRotation = 0.0;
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
        float flowU = mix(range.x, range.y, decode16(raw.rg)) + offset.x;
        float flowV = mix(range.z, range.w, decode16(raw.ba)) + offset.y;
        // Flow stretch: 1 keeps the solved flow parametrization (its local gradient drifts in
        // narrow regions, so the motif stretches there); 0 keeps the rigid island-local world
        // lattice, which is uniform in mesh units. The blend is a straight mix of both
        // coordinate sets and therefore continuous (no lattice seams).
        vec2 worldUv = u_hasPatternLocalUv > 0.5 ? v_patternLocalUv : v_patternUv;
        fu = mix(worldUv.x * u_patternWorldSpan + offset.x, flowU, flowStretch);
        fv = mix(worldUv.y * u_patternWorldSpan + offset.y, flowV, flowStretch);
        // Base rotation 0 = parallel to the flow arrows: rotate the stamp with the same
        // direction field the editor's arrows are sampled from.
        flowRotation = patternFlowRotation(flowSlice, flowStretch);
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
            patternAngle(offset, detail.x, chevronAngle, planar, column, row, flowRotation),
            coverage, detail.y, fade, flags.z, flags.w);
    // scale <= 1 is the non-overlapping fast path: exactly one atlas lookup. Only a larger
    // stamp can cross its cell edge. A stamp of `scale` cells reaches ceil(scale/2 - 0.5) rings:
    // one ring is exact up to scale 3, five rings (an 11x11 cell neighbourhood) at MAX_SCALE.
    if (scale > 1.0) {
        int reach = int(ceil(scale * 0.5 - 0.5));
        for (int dy = -reach; dy <= reach; dy++) {
            for (int dx = -reach; dx <= reach; dx++) {
                if (dx == 0 && dy == 0) continue;
                float cx = column + float(dx);
                // Every column carries its own brick phase, so the row base moves with it.
                float gy = grid.y - mod(cx, 2.0) * stagger;
                float cy = floor(gy) + float(dy);
                vec2 neighbour = vec2(grid.x - cx, gy - cy) - 0.5;
                vec4 stamp = patternStamp(rect, neighbour, scale,
                        patternAngle(offset, detail.x, chevronAngle, planar, cx, cy,
                            flowRotation),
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

/** Colour of the ink pass: its own palette (per-instance row) or the uniform colour. */
vec3 inkPaletteColor(float index255) {
    int rows = max(u_inkPaletteRows, 1);
    int row = clamp(v_instancePaletteRow, 0, rows - 1);
    return texture(u_inkPalette,
        vec2((index255 + 0.5) / 256.0, (float(row) + 0.5) / float(rows))).rgb;
}

/**
 * Colour of the wash's colour-edge bleed: the rim palette (per-instance row), addressed by the
 * palette index the rim map stores in its B channel. Rows work like the ink palette, so a team /
 * faction recolour reaches the bleed without re-baking the map.
 */
vec3 rimPaletteColor(float index255) {
    int rows = max(u_rimPaletteRows, 1);
    int row = clamp(v_instancePaletteRow, 0, rows - 1);
    return texture(u_rimPalette,
        vec2((index255 + 0.5) / 256.0, (float(row) + 0.5) / float(rows))).rgb;
}

/**
 * One comic ink sample in pattern UV space (version 16), premultiplied like patternLayer().
 *
 * The baked map stores two 16-bit fields: R:G is the distance to the tapered ribbon outline and
 * B:A the along-stroke arc length. A line is drawn where
 * `distance <= u_inkHalfWidth`, with `u_inkFeather` as the anti-aliased band; the dash / stitch
 * motifs are pure functions of the arc length, so changing the repeat never rebakes the map.
 * The outline is gated by its own stable bit of the per-instance mask, exactly like a layer.
 */
vec4 inkSample() {
    if (u_inkBit < 0 || (v_instancePatternMask & (1u << uint(u_inkBit))) == 0u) {
        return vec4(0.0);
    }
    vec4 texel = texture(u_inkMap, v_patternUv);
    float distance = decode16(texel.rg) * u_inkDistanceRange;
    float along = decode16(texel.ba) * u_inkArcRange;
    float feather = max(u_inkFeather, 1e-4);
    float coverage = 1.0 - smoothstep(u_inkHalfWidth - feather,
                                      u_inkHalfWidth + feather, distance);
    if (coverage <= 0.0) return vec4(0.0);

    float phase = fract(along / max(u_inkRepeat, 1e-4));
    if (u_inkMotif == 1) {
        coverage *= step(0.5, phase);                        // dash (50 % duty)
    } else if (u_inkMotif == 2) {
        coverage *= 0.5 + 0.5 * sin(phase * 6.28318530718);  // stitch / thread
    }
    if (coverage <= 0.0) return vec4(0.0);

    vec3 rgb = u_inkPaletteIndex >= 0
        ? inkPaletteColor(float(u_inkPaletteIndex)) : u_inkColor.rgb;
    float alpha = coverage * u_inkOpacity * u_inkColor.a;
    return vec4(rgb * alpha, alpha);
}

// ---- Watercolor / Aquarelle Wash (Effect 2: cloudy washes, Effect 3: wet-edge rims) ----
//
// Default behaviour: OpenGL initialises all unset float uniforms to 0.0, so when
// u_wcStrength is not uploaded (or set to 0.0) this pass is a no-op and leaves the base
// colours completely untouched.
//
// Recommended values for a clearly visible, natural aquarelle look:
//   u_wcStrength   = 0.55   // Master blend (0.0 = off, 0.45–0.65 = natural wash, 0.85+ = heavy)
//   u_wcScale      = 0.75   // Cloud frequency in mesh units (lower = larger pools; try 0.5–1.5)
//   u_wcBleed      = 0.40   // Domain-warp swirl for wet-on-wet pigment bleeding (try 0.25–0.60)
//   u_wcEdgeDarken = 0.50   // Coffee-stain border intensity where a rim map (u_rimMap) or the ink map exists (0.0 = off, 0.4–0.7 = clear rim)
//   u_wcEdgeWidth  = rim    // Width of the drying pigment rim in MESH UNITS, measured outward
//                           // from the ink stroke edge (u_inkHalfWidth) — the rim is drawn next
//                           // to the line, the line itself is composited afterwards. Size it to
//                           // the model: roughly 1 % of the mesh (0.5–2 % looks natural), i.e.
//                           // tens of units for a 1500-unit creature, a fraction of one for a
//                           // 30-unit prop. The ink distance map must encode that far
//                           // (u_inkDistanceRange >= u_inkHalfWidth + u_wcEdgeWidth); the
//                           // mesheditor bakes that range while the wash is active.
uniform float u_wcStrength;
uniform float u_wcScale;
uniform float u_wcBleed;
uniform float u_wcBleedEdges;   // 1.0 = wet bleed across colour edges (rim map B:A)
uniform float u_wcEdgeDarken;
uniform float u_wcEdgeWidth;

float wcHash(vec2 p) {
    p = fract(p * vec2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

float wcNoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = wcHash(i);
    float b = wcHash(i + vec2(1.0, 0.0));
    float c = wcHash(i + vec2(0.0, 1.0));
    float d = wcHash(i + vec2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float wcFbm(vec2 p) {
    float v = 0.0;
    float amp = 0.5;
    mat2 rot = mat2(0.80, 0.60, -0.60, 0.80);
    for (int i = 0; i < 4; i++) {
        v += amp * wcNoise(p);
        p = rot * p * 2.03 + vec2(17.1, 31.7);
        amp *= 0.5;
    }
    return v;
}

vec3 applyWatercolor(vec3 baseRgb) {
    if (u_wcStrength <= 0.001) return baseRgb;

    float scale      = u_wcScale      > 0.001 ? u_wcScale      : 0.75;
    float bleed      = u_wcBleed      > 0.001 ? u_wcBleed      : 0.40;
    float edgeDarken = max(u_wcEdgeDarken, 0.0);
    float edgeWidth  = u_wcEdgeWidth  > 0.001 ? u_wcEdgeWidth  : 0.10;

    vec2 basePos = (u_hasPatternLocalUv > 0.5 ? v_patternLocalUv * u_patternWorldSpan : v_localPos)
                   * scale;

    // 1. Multi-Skalen-Turbulenz:
    //    - 'wash': große Wasserpfützen
    //    - 'tendrils': hochfrequente, verzerrte Kapillar-Verästelungen (wie Bild 2 & 3)
    //    - 'grain': feine Papier-Körnung, in der sich Pigment absetzt
    vec2 warp = vec2(
        wcFbm(basePos + vec2(3.2, 1.7)),
        wcFbm(basePos + vec2(8.5, 6.1))
    ) - 0.5;
    float wash = wcFbm(basePos + warp * bleed * 2.5);

    vec2 fineWarp = vec2(
        wcFbm(basePos * 3.5 + warp * 2.0),
        wcFbm(basePos * 3.5 - warp * 2.0)
    ) - 0.5;
    // Ridge-Noise (1.0 - abs(n * 2.0 - 1.0)) erzeugt feine, faserige Verästelungen!
    float ridge1 = 1.0 - abs(wcNoise(basePos * 6.0 + fineWarp * 3.2) * 2.0 - 1.0);
    float ridge2 = 1.0 - abs(wcNoise(basePos * 14.0 + fineWarp * 4.5) * 2.0 - 1.0);
    float tendrils = ridge1 * 0.65 + ridge2 * 0.35;

    float grain = wcNoise(basePos * 28.0 + warp * 0.8);

    // 2. Papierweiß-Durchscheinen & Pigment-Pool (wie Bild 1 & 3):
    //    Dünne Stellen werden deutlich heller (Papier scheint durch), dicke Stellen satter.
    float waterPool = mix(wash, grain, 0.22);
    // Lift toward paper white in thin areas, deepen pigment in dense pools
    vec3 paperWhite = vec3(0.97, 0.96, 0.93);
    float paperLift = smoothstep(0.55, 0.15, waterPool) * 0.42;
    vec3 wcRgb = mix(baseRgb, paperWhite, paperLift);

    float pigmentDensity = smoothstep(0.35, 0.85, waterPool + (tendrils - 0.5) * 0.25);
    wcRgb = pow(max(wcRgb, vec3(1e-4)), vec3(mix(0.92, 1.45, pigmentDensity)));

    // 3. Echter Kapillar-Color-Bleed an Farbgrenzen (wie Bild 2 Pink/Blau & Bild 3):
    //    Statt weichem Verlauf wird die Bleed-Distanz durch 'tendrils' + 'wash' ausgefranst,
    //    sodass feine, scharfe Farb-Finger in die Nachbarfläche hineinlaufen.
    vec4 rimTexel = u_hasRim > 0.5 ? texture(u_rimMap, v_patternUv) : vec4(0.0);
    if (u_wcBleedEdges > 0.5 && u_hasRim > 0.5 && rimTexel.a > 0.002) {
        vec3 bleedRgb = rimPaletteColor(rimTexel.b * 255.0);
        // Gleiche Papier- & Pigment-Behandlung für die einblutende Farbe
        vec3 bleedWashed = mix(bleedRgb, paperWhite, paperLift * 0.7);
        bleedWashed = pow(max(bleedWashed, vec3(1e-4)), vec3(mix(0.92, 1.45, pigmentDensity)));

        // rimTexel.a ist 1.0 direkt an der Kante und fällt nach innen auf 0.0 ab.
        // Durch Subtraktion der hochfrequenten Kapillar-Maske entstehen scharfe, ausgefranste Zungen!
        float capillaryReach = rimTexel.a * clamp(bleed * 1.6, 0.0, 1.5);
        float threshold = mix(0.85, 0.15, clamp(capillaryReach, 0.0, 1.0));
        float fingerMask = smoothstep(threshold - 0.12, threshold + 0.12, tendrils * 0.65 + wash * 0.35);
        // Direkt an der Kante (rimTexel.a > 0.85) immer leichter Übertritt
        float smear = max(fingerMask * step(0.02, rimTexel.a), smoothstep(0.82, 1.0, rimTexel.a) * bleed);

        // Subtraktives/multiplikatives Mischen (wie echte nasse Pigmente) statt bloßem RGB-mix
        vec3 wetMix = mix(bleedWashed, wcRgb * bleedWashed * 1.25, 0.35);
        wcRgb = mix(wcRgb, wetMix, clamp(smear, 0.0, 1.0));
    }

    // 4. Scharfer Trocknungsrand / Coffee-Stain Rim (wie Bild 1 Berge & Bild 3):
    //    Pigment sammelt sich an der Grenze und bildet eine dunkle, gesättigte Kante
    //    mit scharfem Abfall nach innen.
    if (edgeDarken > 0.001 && (u_hasRim > 0.5 || u_hasInk > 0.5)) {
        float dist;
        float rim;
        float rimWidth = max(edgeWidth * (0.45 + 1.1 * wash), 1e-4);
        if (u_hasRim > 0.5) {
            dist = decode16(rimTexel.rg) * u_rimDistanceRange;
            float rimStart = u_rimHalfWidth;
            float feather = max(u_rimFeather, 1e-4);
            // Schärfere innere Kante (typisch für getrocknete Wasserpfütze)
            float band = clamp((dist - rimStart) / rimWidth, 0.0, 1.0);
            float ridgeProfile = smoothstep(0.0, 0.25, band) * (1.0 - smoothstep(0.65, 1.0, band));
            rim = ridgeProfile * smoothstep(rimStart - feather, rimStart + feather, dist);
        } else {
            dist = decode16(texture(u_inkMap, v_patternUv).rg) * u_inkDistanceRange;
            float rimStart = u_inkHalfWidth;
            float band = clamp((dist - rimStart) / rimWidth, 0.0, 1.0);
            rim = smoothstep(0.0, 0.20, band) * (1.0 - smoothstep(0.65, 1.0, band));
        }

        // Echte Pigment-Konzentration (dunkler & gesättigter, niemals aufgehellt)
        float concentrate = clamp(rim * edgeDarken * (0.7 + 0.6 * grain), 0.0, 1.0);
        vec3 concentratedPigment = pow(max(wcRgb, vec3(1e-4)), vec3(1.85)) * 0.88;
        wcRgb = mix(wcRgb, concentratedPigment, concentrate);
    }

    return mix(baseRgb, clamp(wcRgb, 0.0, 1.0), clamp(u_wcStrength, 0.0, 1.0));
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
    // Version-19 watercolor wash: bends the surface colour (and any pattern layer) into pigment
    // pools. A no-op while u_wcStrength is 0, so an unwashed document pays one comparison.
    rgb = applyWatercolor(rgb);
    // Version-16 comic outline: drawn over the surface (and any pattern) so the line stays
    // crisp. inkSample() returns premultiplied colour, so compositing is source-over.
    if (u_hasInk > 0.5) {
        vec4 ink = inkSample();
        rgb = ink.rgb + rgb * (1.0 - ink.a);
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
#ifdef MRT_WORLD_Z
    // The height of the world point this fragment shades (never graded here: a post pass does it).
    outWorldZ = v_worldZ;
#endif
}
