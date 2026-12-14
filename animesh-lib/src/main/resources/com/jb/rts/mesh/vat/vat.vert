// Vertex stage of the VAT instanced pipeline (see docs/VAT_INSTANCING.md §4).
//
// This file is the *shared body*: VatShaders prepends the #version header (and the GLSL ES
// precision qualifier) and fills the placeholder lines further down with dialect-specific
// sampler declarations, because GLSL ES requires `highp` for vertex texture fetch. Never add a
// #version line here — it must stay the first line of the generated source, and never repeat a
// placeholder name in a comment: the substitution is textual and would inject a declaration.

// ---- static (bind pose) vertex stream --------------------------------------
in vec3  a_position;        // bind-pose position (x, y, z = draw order)
in vec4  a_color;           // Usage.ColorPacked per-vertex RGBA
in vec3  a_boneIds;         // up to 3 bone rows  (into the VAT texture)
in vec3  a_weights;         // matching blend weights, sum == 1.0
in vec2  a_texcoord0;       // model texture coordinate (only when the mesh has UVs)
// Version-12 pattern UV, one dedicated pair per expanded vertex (only when the mesh has a
// pattern). An absent buffer leaves the generic input at (0,0), which samples the atlas's
// first texel; the layer mask is zero in that case, so nothing is painted.
in vec2  a_patternUv;
// Optional island-local planar UV. Planar layers use this instead of the packed UV so the
// lattice phase is independent of the object's packed island position.
in vec2  a_patternLocalUv;
// Version-14 per-object flow index: selects the object's own slice in the flow texture array.
// An absent buffer leaves the generic input at 0 (the first object's map).
in float a_patternFlow;

// ---- per-instance stream (updated every frame) ------------------------------
in vec2  a_instancePos;     // world position of this entity
in float a_instanceFrame;   // fractional frame index, e.g. 4.5
in float a_instanceRot;     // rotation in radians
in vec2  a_instanceScale;   // per-entity scale (1,1 = unchanged)
in vec4  a_instanceTint;    // per-entity tint (1,1,1,1 = unchanged)
in uint  a_instancePatternMask; // bit n = pattern layer with stable bit n is enabled
in float a_instancePaletteRow;  // palette row of this entity (0 = default)

uniform mat4  u_projTrans;  // camera.combined
uniform float u_frameCount; // number of baked frames in u_bones
uniform float u_loop;       // 1.0 = wrap the last frame back to frame 0

// ---- optional per-frame colour strip (RGBA8, one texel per vertex and frame) ---
uniform float u_hasFrameColors;   // 1.0 = sample u_frameColors instead of a_color
uniform float u_colorRowLength;   // texels per row of the strip (wraps at this width)
uniform float u_colorVertexCount; // vertex rows of the strip

__BONES_UNIFORM__
__FRAME_COLORS_UNIFORM__
__STEP_UNIFORM__
__STEP_FRAMES_UNIFORM__

// ---- attachment step mask (one texel per vertex, RGBA8) --------------------
uniform float u_hasStep;        // 1.0 = u_step holds the attachment mask
uniform float u_stepRowLength;  // texels per row of the mask

// ---- per-frame attachment step flags (one texel per frame, RGBA8) ---------
uniform float u_hasStepFrames;      // 1.0 = u_stepFrames holds the flags
uniform float u_stepFrameRowLength; // texels per row of the frame mask

// ---- optional model texture (sampled in the fragment shader) ---------------
uniform float u_hasTexture;         // 1.0 = the mesh is drawn with u_texture

out vec4 v_color;
out vec2 v_uv;
// Rest-pose position BEFORE skinning / instancing (mesh units). The fragment shader's
// diagnostic body mask (see u_debugPattern) is derived from it, which is what makes a
// marking follow the skin instead of sliding over the screen.
out vec2 v_localPos;
out vec2 v_patternUv;
out vec2 v_patternLocalUv;
// Flat: every corner of a triangle belongs to the same object, so the index never interpolates.
flat out float v_patternFlow;
// Integer varyings must be flat: the per-instance mask is constant across the whole triangle.
flat out uint v_instancePatternMask;
// Palette row is also per-instance; pass it as a flat integer so no row is interpolated.
flat out int v_instancePaletteRow;

// One column of the baked 4x4 matrix of `bone` at `frame`.
// Texture layout: x = frame * 4 + column, y = bone.
vec4 boneColumn(int bone, int frame, int column) {
    return texelFetch(u_bones, ivec2(frame * 4 + column, bone), 0);
}

/**
 * Colour of `vertex` at `frame` from the per-frame strip. The strip is stored
 * row-major with `u_colorRowLength` texels per row, so a mesh with more vertices
 * than GL_MAX_TEXTURE_SIZE still fits.
 */
vec4 frameColor(int frame, int vertex) {
    int texel = frame * int(u_colorVertexCount) + vertex;
    int row   = int(u_colorRowLength);
    return texelFetch(u_frameColors, ivec2(texel % row, texel / row), 0);
}

/**
 * True when `vertex` is attachment geometry and must not be blended
 * between two frames (attachment placed <-> collapsed to size 0).
 */
bool isStepVertex(int vertex) {
    if (u_hasStep <= 0.5) return false;
    int row = int(u_stepRowLength);
    return texelFetch(u_step, ivec2(vertex % row, vertex / row), 0).r > 0.5;
}

/**
 * True when the attachment state changes at `frame` relative to the
 * previous frame. The interval that ends at such a frame is snapped.
 */
bool frameIsStep(int frame) {
    if (u_hasStepFrames <= 0.5) return false;
    int row = int(u_stepFrameRowLength);
    return texelFetch(u_stepFrames, ivec2(frame % row, frame / row), 0).r > 0.5;
}

/**
 * Linear-blend skinning of a single influence for one frame.
 * Matrices are column-major:  c0 = (m00,m10,0,0)  c1 = (m01,m11,0,0)
 *                             c3 = (m03,m13,0,1)  c2 = (0,0,1,0)  -- skipped
 * so   x' = m00*x + m01*y + m03   and   y' = m10*x + m11*y + m13.
 */
vec2 skinFrame(int bone, float weight, vec2 p, int frame) {
    if (weight <= 0.0) {
        return vec2(0.0);
    }
    vec4 c0 = boneColumn(bone, frame, 0);
    vec4 c1 = boneColumn(bone, frame, 1);
    vec4 c3 = boneColumn(bone, frame, 3);
    return vec2(c0.x * p.x + c1.x * p.y + c3.x,
                c0.y * p.x + c1.y * p.y + c3.y) * weight;
}

/**
 * Blends the <b>skinned positions</b> of the two neighbouring frames instead of the
 * matrix columns. Same number of texture fetches, but exactly the editor's frame
 * blending and no shrinkage when the bone rotation between frames is large.
 */
vec2 skin(int bone, float weight, vec2 p, int f0, int f1, float t) {
    return mix(skinFrame(bone, weight, p, f0),
               skinFrame(bone, weight, p, f1), t);
}

void main() {
    // Rest pose, captured BEFORE skinning and the per-instance transform: the body
    // mask must be glued to the mesh, not to the screen.
    v_localPos = a_position.xy;
    v_patternUv = a_patternUv;
    v_patternLocalUv = a_patternLocalUv;
    v_patternFlow = a_patternFlow;
    v_instancePatternMask = a_instancePatternMask;
    v_instancePaletteRow = int(a_instancePaletteRow + 0.5);

    // ---- frame N / N+1 selection -------------------------------------------
    float frames = u_frameCount;
    float f = u_loop > 0.5
            ? mod(a_instanceFrame, frames)
            : clamp(a_instanceFrame, 0.0, frames - 1.0);

    int   f0 = int(floor(f));
    float t  = f - float(f0);
    int   f1 = f0 + 1;
    if (f1 >= int(frames)) {
        f1 = (u_loop > 0.5) ? 0 : f0;
    }

    // Attachments must switch instantly: an interval that ends at a
    // state change holds the earlier frame instead of interpolating
    // placed <-> collapsed. Other intervals interpolate normally, so an
    // attached object follows a moving slot smoothly.
    if (isStepVertex(gl_VertexID) && frameIsStep(f1)) {
        t = 0.0;
    }

    // ---- 3-influence linear blend skinning of the bind-pose position -------
    vec2 p = a_position.xy;
    vec2 skinned =
          skin(int(a_boneIds.x + 0.5), a_weights.x, p, f0, f1, t)
        + skin(int(a_boneIds.y + 0.5), a_weights.y, p, f0, f1, t)
        + skin(int(a_boneIds.z + 0.5), a_weights.z, p, f0, f1, t);

    // ---- per-instance transform: scale -> rotate -> translate --------------
    float s = sin(a_instanceRot);
    float c = cos(a_instanceRot);
    vec2 q = skinned * a_instanceScale;
    q = vec2(q.x * c - q.y * s, q.x * s + q.y * c) + a_instancePos;

    // ---- colour: per-frame strip (blended) or the static bind-pose colour --------
    vec4 baseColor = a_color;
    if (u_hasFrameColors > 0.5) {
        // gl_VertexID is the expanded vertex index (no index buffer is bound).
        baseColor = mix(frameColor(f0, gl_VertexID), frameColor(f1, gl_VertexID), t);
    }
    // A textured mesh is drawn with the texture instead of the Gouraud colours; the
    // per-instance tint stays, so tinting/alpha fading still works.
    v_color = u_hasTexture > 0.5 ? a_instanceTint : baseColor * a_instanceTint;
    v_uv = a_texcoord0;

    // z is draw order only: never skinned, never scaled.
    gl_Position = u_projTrans * vec4(q, a_position.z, 1.0);
}

