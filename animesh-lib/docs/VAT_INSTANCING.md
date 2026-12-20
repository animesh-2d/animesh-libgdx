# GPU skinning with Vertex Animation Textures (VAT) + hardware instancing

`com.jb.rts.mesh.vat` replaces the per-pose VBO of `com.jb.rts.mesh.blend` for animated crowds.
Instead of streaming vertex displacements (which burns one vertex attribute per pose and caps a
group at ~12 poses), **all bone matrices of an animation live in one `RGBA32F` texture** and the
skinning happens entirely in the vertex shader. The CPU never multiplies a matrix per object — it
only writes *position* + *fractional frame index* into a per-instance buffer.

Measured on the dev machine (1280×720, uncapped): **100 000 instances → 1 draw call, ~250 fps**
(`./gradlew :player:runVatDemo -Pvat.benchmark=true`).

```
                 mesheditor (.json)                    runtime (animesh-lib)
  Mesh + Animation ──VatExporter──► VatMeshData  ──►  static VBO (uploaded once)
                                 └► VatAnimationData ─► RGBA32F texture (uploaded once)
                                                          │
  entity list (x, y, frame) ──► instance VBO (10 floats/instance, streamed per frame)
                                                          │
                             glDrawArraysInstanced ───────┴──► N instances, 1 draw call
```

---

## 1. Bone matrix texture (`VatFormat`, `VatBoneTexture`)

| axis | meaning |
|------|---------|
| `x` (width)  | `frame * 4 + column` — four texels per matrix, one per matrix column |
| `y` (height) | bone row |
| format       | `GL_RGBA32F`, `NEAREST`, `CLAMP_TO_EDGE` (interpolation is done manually) |

A texel `(frame*4 + c, bone)` holds **column `c`** of that bone's 4×4 matrix, i.e. the same order as
`Matrix4.val` (column-major). The 16 floats of a matrix are contiguous:

```
[m00,m10,m20,m30,  m01,m11,m21,m31,  m02,m12,m22,m32,  m03,m13,m23,m33]
 └── column 0 ──┘   └── column 1 ──┘   └── column 2 ──┘   └── column 3 ──┘ (translation = m03/m13)
```

Flat index: `VatFormat.matrixFloatOffset(bone, frame, frameCount) = (bone*frameCount + frame)*16`.

For the 2D affine matrices this editor produces, column 2 is always `(0,0,1,0)`; the shader skips it
(18 vertex texture fetches per vertex instead of 24).

Width = `frameCount * 4` must not exceed `GL_MAX_TEXTURE_SIZE` (4096 → 1024 frames, 16384 → 4096).

## 2. Static vertex buffer (uploaded once)

`VatMeshData.toInterleavedVertices()` — 10 floats / 40 bytes per vertex, triangles are implicit
(`3t, 3t+1, 3t+2`), so no index buffer is needed:

| offset | attribute | usage | type |
|-------:|-----------|-------|------|
| 0  | `a_position`   | `Usage.Position`    | `vec3` float |
| 12 | `a_color`      | `Usage.ColorPacked` | 4 × `GL_UNSIGNED_BYTE`, normalized |
| 16 | `a_boneIds`    | `Usage.Generic`, unit 0 | `vec3` float (bone rows) |
| 28 | `a_weights`    | `Usage.Generic`, unit 1 | `vec3` float (sum = 1) |

Vertices are **expanded per triangle corner** (the editor stores colours per corner), exactly like
`MeshExportLoader`. Weight resolution keeps the three strongest influences and renormalizes them.
Vertices without any bone weight are bound to a synthetic `<bind-pose>` row whose matrices are
identity for every frame, so they stay in their bind pose instead of collapsing to the origin.

**Optional UV buffer.** A textured mesh (`MeshExport.uvs`, one `{u, v}` pair per expanded vertex)
uploads a *second* static VBO with `a_texcoord0` (2 floats, divisor 0). Untextured meshes never
create it, so their vertex footprint stays exactly 40 bytes.

## 3. Instance stream (per frame)

`VatInstancedMesh.add(...)` writes 10 floats (40 bytes) per instance:

| offset | contents | attribute |
|-------:|----------|-----------|
| 0  | `x, y`            | `a_instancePos` (vec2) |
| 8  | fractional frame  | `a_instanceFrame` (float, e.g. `4.5`) |
| 12 | rotation (radians)| `a_instanceRot` (float) |
| 16 | `scaleX, scaleY`  | `a_instanceScale` (vec2) |
| 24 | `r, g, b, a` tint | `a_instanceTint` (vec4) |

The buffer is uploaded with a single `glBufferSubData` per frame and drawn with
`glDrawArraysInstanced(GL_TRIANGLES, 0, vertexCount, instanceCount)`.

## 3a. Per-frame colour strip (colour blending on the GPU)

The mesheditor can override the colours of individual animation frames
(`animations[].frames[].colors`, e.g. fire flicker or a damage flash). The static VBO holds only
one colour per vertex, so those overrides live in an optional **`GL_RGBA8` texture** owned by
`VatFrameColorTexture` (built by `VatPalette.resolveFrames`):

| axis | meaning |
|------|---------|
| texel | `frame * vertexCount + vertex` (`VatFormat.frameColorTexel`) |
| `x`   | `texel % rowLength`, `rowLength = min(vertexCount, 2048)` |
| `y`   | `texel / rowLength` |
| format | `GL_RGBA8`, `NEAREST`, `CLAMP_TO_EDGE` — 4 bytes per vertex and frame |

The strip wraps at `VatFormat.COLOR_TEXTURE_MAX_WIDTH` texels, so a large mesh never exceeds
`GL_MAX_TEXTURE_SIZE` (the bone texture could not be larger anyway). The vertex shader fetches the
colours of frames `f0`/`f1` with `texelFetch` (row = `gl_VertexID`, no extra attribute needed
because the index buffer is trivial) and `mix()`es them with the same `t` it uses for the
positions — exactly the CPU blend renderer's `Σ colour(slot_i)·w_i / Σ w_i` for two slots.

The strip is `null`/`u_hasFrameColors = 0` when no frame deviates from the bind pose, so ordinary
meshes pay nothing at all. A binary `.vat` file does not carry the strip (yet) and falls back to
the static `a_color`; the mesheditor **JSON** export does.

### Colour changes are cross-faded, not snapped

The mesheditor stores colours **per keyframe** (palette indexes) and the exporter subdivides every
keyframe interval into many sampled frames for the bone rotation — the intermediate frames inherit
the *previous* keyframe's colours. A colour change would therefore land on a single frame boundary
and snap.

Colour *indexes* cannot be interpolated, so `VatPalette.resolveFrames` resolves them to RGBA first
and then rewrites each run of identical colours as
`mix(previousColour, newColour, k / runLength)` (`VatPalette.smoothColorChanges`):

* every run start keeps its authored keyframe colour exactly,
* a run of a single frame is left alone (sparse exports already blend in the shader),
* a colour that changes on every frame (flicker) keeps its hard per-frame switch.

For a subdivided export this reproduces exactly the cross-fade the CPU blend renderer produced
before the export was densified.

### Editing palette colours at runtime (`refreshPalette`)

The colours are **indexes** into the export's `ColorPalette`, and the palette is mutable — the
mesheditor's colour panel and the mesh player's colour table both edit it. To make such an edit show
up without a re-bake, the bake keeps the indexes next to the resolved colours:

| data | keeps |
|------|-------|
| `VatMeshData.paletteIndices()` | the bind pose's colour index per expanded vertex |
| `VatAnimationData.frameColorIndices()` | the strip's colour index per (frame, vertex) |

`VatInstancedMesh.refreshPalette(palette)` then does what `MeshBlenderGroup.refreshPalette()` does
for the CPU blender, with the same "cheap, no re-bake" contract:

1. the static vertex buffer is rebuilt from `VatMeshData.toInterleavedVertices(palette)` (only the
   packed `a_color` slot changes) and re-uploaded. The re-upload is **explicit**: libGDX's
   `Mesh.setVertices` only marks its VBO dirty and streams the bytes in `Mesh.bind`, so a batch that
   draws through its own VAO would keep the old colours on screen forever. `VatInstancedMesh`
   therefore binds the mesh inside its VAO (the attribute pointers it re-specifies must land in the
   state block the draw call uses) and unbinds it after releasing the VAO,
2. when the clip carries per-frame colours, the strip is re-resolved from `frameColorIndices()` with
   `VatPalette.resolveFrameColors` — including the cross-fades described above — and re-uploaded
   (`VatFrameColorTexture.update(int[])`).

Both are kilo­bytes for an editor-sized mesh, so a colour picker can call this on every drag tick.
A batch whose data carries no indexes (a legacy `.vat` file, or a clip blended by
`VatAnimationBlender`, which mixes two palettes' resolved RGBA) is left untouched; a **textured**
mesh keeps sampling its texture, because the palette only feeds the vertex colours underneath it.

## 3b. Attachment step mask (`VatStepTexture`)

Attachment geometry (bones of type `ATTACHMENT` and their weighted vertices) is either **placed on
a slot** or **collapsed to size 0** in a frame. Blending those two states would make the attachment
grow/shrink during the transition, so attachment vertices must switch **instantly** at a keyframe.

The mesheditor writes the attachment's shared vertex indices as the JSON array `stepVertices`.
`MeshExportLoader` expands them to the per-corner layout and `VatMeshData` carries them into
`VatStepTexture`, a one-texel-per-vertex `GL_RGBA8` texture (red channel = 1 for attachment
vertices, same row folding as the colour strip, bound to **texture unit 2**):

| axis | meaning |
|------|---------|
| texel | `vertex` |
| `x`   | `vertex % rowLength`, `rowLength = min(vertexCount, 2048)` |
| `y`   | `vertex / rowLength` |
| format | `GL_RGBA8`, `NEAREST`, `CLAMP_TO_EDGE` |

The vertex shader samples it with `gl_VertexID` to identify attachment vertices. For those vertices it
also samples the optional **per-frame step texture** (`VatFrameStepTexture`, texture unit 3): a frame
is flagged when its effective attachment state differs from the previous frame. Only an interval
that ends at a flagged frame is snapped (`t = 0`, the attachment holds the previous frame); in every
other interval it interpolates normally, so an attached object follows a moving slot smoothly while
a placement/removal is still instantaneous. The exporter gives every in-between frame the state of
the interval's **start** keyframe for the same reason (`FrameSampler`).

A mesh without attachments does not create the per-vertex texture (`u_hasStep = 0`) and a clip
without state changes does not create the per-frame texture (`u_hasStepFrames = 0`); both pay
nothing. Both VAT bake paths use the masks: `VatSkinBaker.meshData(..., stepVertices)` /
`MeshSkinClip.stepFrames` for real skinning and `VatPoseBaker.bake(..., stepVertices, stepFrames)`
for the pose fallback.

**Mask contract:** "no attachments" is an **empty** mask (`MeshExport#stepVertices` is empty, never
`null`, and `VatMeshData.stepVertices()` returns an empty array in that case). `VatMeshData`
accepts `null` *and* an empty array; any other length than `0` or `vertexCount` is rejected. Only
treating the empty array as a mismatch made every MeshPlayer group of a normal (attachment-free)
export fail to build, so the player drew nothing at all (`VatMeshDataStepMaskTest`).

### The `frameTimes` switch pair (editor JSON 7)

The editor no longer needs the mask to describe a switch. A **gated** attachment is a bone whose
baked matrix has scale 0 while it is off — position and orientation are kept, so its weighted
vertices collapse onto the bone centre and no NaN can appear — and the switch itself is a
**zero-length pair** in `frameTimes`: two neighbouring frames with the same timestamp, the earlier
one holding the old state, the later one the new state. Because no time passes between them, no
renderer can land between the two states:

| path | how the switch survives |
|------|-------------------------|
| `MeshExportLoader` → `VatSkinBaker` / `VatPoseBaker` | both keep the authored `frameTimes` (`MeshClipLoader` hands them to the pose baker as well) |
| `VatAnimationData.frameAt` | binary search takes the **later** index on an equal time (`<=`); a span ≤ 1e-6 s gives `t = 0` |
| `VatAnimationData.wrapFrame` | an instance phase that lands inside the pair is moved onto the pair's earlier frame |
| shader | nothing to do — a scale-0 matrix collapses its vertices instead of mixing states |
| `.vat` write / read | the time block is stored verbatim, so a loaded clip re-derives the switch |
| `VatAnimationBlender` | its output timeline is **uniform**, so it has to materialise step flags — `isStepFrame()` folds the mask and the pair together |

The pair is always **interior** (a clip never starts or ends inside a state change), pairs never
overlap, and every other time is non-decreasing. `VatAnimationData.isSwitchSample(int)` /
`hasSwitchSamples()` expose the rule; `hasStepFrames()` and `isStepFrame(int)` report a pair as a
step, which is exactly what `VatFrameStepTexture`, `VatInstancedMesh` and `VatAnimationBlender`
consume — no format version bump, no shader change. A writer must never drop the duplicated
entries.

The JSON **mask** (`stepVertices` + `stepFrames`) keeps working where the editor writes it, so
existing exports are unchanged. The binary `.vat` container still has no block for it — with a
switch pair it no longer needs one.

## 3c. Model texture (optional)

A mesh painted with the editor's texture atlas (`ColorsPanel` → *Generate Texture*) stores the
picture name in `mesh.textureFile` and one normalised UV per vertex in `mesh.uvVertices`. The
JSON export (version 6) carries both as `"textureFile"` and `"uvVertices"`, and
`JsonMeshExporter#export` copies the picture next to the JSON, so the pair can be moved/loaded
from any directory.

Runtime:

| piece | where |
|-------|-------|
| UV attribute | `a_texcoord0` (vec2), separate static VBO, per expanded vertex |
| sampler | `u_texture` on **texture unit 4** |
| switch | `u_hasTexture` (`1.0` when the batch was built with a `Texture`) |
| owner | the caller (`MeshPlayer`) — all animation batches of one export share one `Texture` |

The vertex shader forwards `v_uv` and, when `u_hasTexture` is set, replaces the vertex colour with
the per-instance tint; the fragment shader samples the atlas and multiplies it by that tint, and
discards texels with `alpha <= 0.0039` (the atlas background). Blending
(`GL_SRC_ALPHA/GL_ONE_MINUS_SRC_ALPHA`) is enabled only for those draws. `u_hasTexture = 0`
restores the exact previous Gouraud behaviour, so untextured meshes are unaffected — including
their per-frame colour strip.

`MeshPlayer` loads the picture from the JSON's directory (`textureFile`), falls back to the corner
colours when it is missing, and logs one line per loaded texture. Reference artefact:
`assets/meshes/fire-export.json` + `assets/meshes/fire_texture.png`.

> `.vat` files do not carry UVs (the container has no block for them), so a texture cannot be
> restored from a baked file yet. Use the JSON export for textured meshes.

## 3d. Diagnostic rest-pose body mask (optional, off by default)

An **evaluation aid**, not a gameplay feature: it paints procedural glowing veins onto the
**rest pose** so team markings can be judged long before real ones are authored. It never runs
unless a mode is set, and it does not touch the animation pipeline.

```java
batch.setDebugPattern(VatShaders.PATTERN_OWNED);   // 0 = off (default), 1 = neutral, 2 = owned
int mode = batch.debugPattern();
```

| mode | effect |
|------|--------|
| `PATTERN_OFF` (0) | drawn unchanged; the fragment shader costs one uniform comparison |
| `PATTERN_NEUTRAL` (1) | where the mask is 1 the colour becomes `base × 0.55` — the dormant/unowned look |
| `PATTERN_OWNED` (2) | where the mask is 1 the colour becomes `u_debugColor × 1.25` (default solar gold `#FFB830`) |

How it works:

- The vertex shader captures `v_localPos = a_position.xy` **before** the skinning block, so the
  pattern rides along with every limb instead of sliding over the mesh like a screen-space overlay.
- The fragment shader normalises it with the mesh's bind-pose bounds — `u_localMin` /
  `u_localSize`, computed once in the `VatInstancedMesh` constructor from
  `meshData.positions()` — so the same constants fit a mesh authored in metres (the reference dino
  is ~6.6 × 6.7 units) and one authored in millimetres.
- The veins are `sin(uv.y·24 + uv.x·16)` inside an ellipse over the torso, anti-aliased with
  `fwidth`: as an instance shrinks to a few pixels the derivative grows and the thin lines merge
  into a smooth glowing core instead of shimmering. That zoom-out readability (5 × 5 px) is what
  the diagnostic exists to check.
- `PATTERN_OFF` short-circuits the whole block (`if (u_debugPattern > 0.5)`), so the normal path
  keeps its exact colour.

The mode is uploaded by `shader.bind()` **and** by `setDebugPattern`, because a crossfaded batch
rebuilds its program at `PATTERN_OFF` — call it once per frame; an unchanged mode is a single int
compare. Anything outside the three constants throws `IllegalArgumentException`.

Viewer: **T** cycles off → neutral → owned and logs the new state; the top-right corner shows
`mask: neutral` / `mask: owned` so an overlay is never mistaken for the mesh's real colours.
Headless: `./gradlew :player:runVatDemo -Pvat.pattern=2` (the demo HUD repeats the mode).

Guarded by `VatDiagnosticPatternGlTest` (opt-in, `-Panimesh.gl=true`): it draws a quad that fills
the viewport and reads the frame buffer back to prove OFF is a no-op, neutral only darkens, and
owned paints the boosted team colour over the *same* mask. `VatShadersTest` checks the GLSL
contract for both dialects (varying captured before skinning, `fwidth` AA, skippable block).


## 3e. Authored surface patterns (version 14: per-object flow + layer mask)

The gameplay counterpart of 3d: the **editor authors** the markings as layers of a palette-index
atlas, coverage masks and baked flow coordinates. The runtime draws them through the dedicated
`a_patternUv` + optional `a_patternLocalUv` + `a_patternFlow` attributes and a **32-bit per-instance
mask**; no pattern bones exist any more.

| Layer | Where it lives |
|---|---|
| pattern UV | `VatMeshData.patternUvs()` — one `vec2` per **expanded** vertex (`a_patternUv`, its own static VBO) |
| planar local UV | `VatMeshData.patternLocalUvs()` — optional additive `a_patternLocalUv` VBO (two floats per expanded vertex) |
| flow index | `VatMeshData.patternFlow()` — optional additive `a_patternFlow` VBO (one float per expanded vertex, `PAT4`); selects the object's flow slice |
| layer selection | `a_instancePatternMask` — one `GL_UNSIGNED_INT` per instance (`glVertexAttribIPointer`, bit *n* = layer bit *n*) |
| palette row | `a_instancePaletteRow` — one float per instance (divisor 1) into a 256-wide × N-row palette texture |
| textures | `VatPatternAssets`: `patterns_atlas.png` (R/G indices, B blend, A coverage), `TextureArray` of masks (coverage in **R**, normalised on load), **one `TextureArray` of flow coordinates and one of flow directions** (one slice per connected object each; directions use a nearest filter), 256×4 palette |
| metadata | `PatternSetInfo` (`PatternLayerInfo` + `PatternFlowInfo`), parsed from JSON v14 or the `.pattern.json` sidecar of a `.vat` |

```java
VatPatternAssets pattern = VatPatternAssets.load(exportJson); // or the .pattern.json sidecar
batch.setPatternAssets(pattern);
batch.setDefaultPatternMask(pattern.info().allLayerMask());
batch.setDefaultPaletteRow(1);                 // all instances use the team variant row
batch.add(x, y, frame, 0b01, 2);               // per-instance subset + oil row
```

- The atlas is sampled at **LOD 0 with nearest filtering**: its bytes are palette indices, so a mip
  chain would average unrelated colours. Coverage masks and 16-bit flow maps use linear filtering
  (continuous fields). Once the screen-space footprint exceeds a few atlas texels, the shader
  fades to `palette[dominantIndex] * averageCoverage` instead of aliasing.
- **Masks are normalised to the red channel.** The editor writes each coverage mask as an 8-bit
  **grayscale** PNG (color type 0); libGDX decodes those into an *alpha-only* pixmap (RGB reads
  255, the coverage lands in A). Uploaded as-is, the shader's `texture(u_patternMasks, …).r`
  sample would be `1` on every texel and the motif would cover the whole mesh instead of the
  painted islands. `VatPatternAssets` therefore rewrites every mask with the coverage in **R**
  (G/B `0`, A `255`) before uploading the array, so `.r` is correct for grayscale *and* RGBA masks.
- A **planar** layer uses `patternLocalUv * worldSpan + offset`; a skeleton layer samples the flow
  **texture array** slice named by `a_patternFlow` (a cell of `pattern_flow_coord.png`, or the
  version-14 `pattern_flow_coord_<i>.png`) and decodes it with
  the pattern-wide `coordRange`, then applies `offsetU`/`offsetV`. Every connected object owns its
  own field (its own map, solved per island), so a thin ear or spike follows its own direction
  instead of a neighbouring shape's. Both paths
  feed the same brick lattice (`stepU`, `stepV`, `scale`, `stagger`, `baseAngle`, `fanAngle`,
  `jitterAngle`). `stepU`/`stepV` are independent repeat distances (across/along the flow), so
  motifs can be packed tighter on one axis only. `scale` decouples the stamp size from the cell:
  values above `1` sample the motif at `local / scale`, so neighbouring stamps overlap and
  composite source-over inside the layer. `scale <= 1` evaluates a single cell (one atlas lookup);
  larger stamps add the neighbour rings within `ceil(scale/2 - 0.5)` cells, which covers the whole
  `0.10..10` range (`PatternLayerInfo.MAX_SCALE`: five rings / 11×11 cells at `10`). Exports before
  v13 only carry `step`, which fills both axes.
  Legacy v12/v13 exports have no `PAT4` block, so `a_patternFlow` stays 0 and the shader samples the
  first flow map exactly like the old single-field contract.
- **Stamp orientation comes from the direction array.** The direction map is no longer
  tooling-only data: the runtime binds it as `u_patternFlowDir` (**nearest** filter, because the
  angle wraps from 255 back to 0) and rotates every skeleton stamp with it. Version 15 packs the
  maps of all objects into `pattern_flow.png` / `pattern_flow_coord.png` (one grid per type, cell
  `i` = flow index `i`) and `VatPatternAssets` cuts the cells into the array slices on the CPU, so
  the shader, the sampler units and both filters are identical to a version-14 per-field export
  (which still loads). Base rotation `0°`
  therefore shows the motifs parallel to the editor's flow arrows; the shader's frame correction
  keeps that true when `flowStretch` (`0..1`, default `0`) blends the lattice from the rigid
  island-local world UV toward the solved flow coordinates. `chevronAngle` (`0..45°`, default `0`)
  tilts even lattice columns by `-angle` and odd columns by `+angle`; `0` keeps every stamp
  strictly aligned with the flow.
- All three pattern vertex streams are optional and independent of the model texture UV stream. An
  older `.vat` file loads unchanged; its legacy `PAT1` single-coverage block is skipped. A mesh with
  no UVs keeps the exact previous 40-byte vertex layout.
- The fragment shader draws at most **16 layers** (`VatShaders.MAX_PATTERN_LAYERS`); the mask still
  addresses all 32 stable bits. Loading a pattern with more drawn layers is an explicit error rather
  than silently dropping markings.
- `updatePalette(ColorPalette)` rebuilds palette row 0; `updatePalette(row, palette)` rebuilds one
  variant row. The atlas never has to be re-baked for a faction colour change.
- **Motif objects are not geometry.** An object the export marks as a motif (`"motif": true`, or an
  `id` a layer names in `motif.objectId`) is baked into `patterns_atlas.png`; `MeshExportLoader`
  drops its triangles from the loaded topology (and compacts the per-corner skin/colour tables), so
  the shader paints the motif **once** and the mesh bounds/hitboxes stay the pattern-free
  silhouette. `MeshExport.excludedMotifTriangles` reports the count; the player logs it.
- Authoring, JSON field names (version 14) and the sidecar PNG contract: the editor repository's
  `export/README.md` and `PatternSurfaceLayout`.

Guarded by `PatternSetInfoTest` (v14 per-object detection, sparse flow indices, shape-control
parsing/clamping), `MeshExportPatternTest`, `MeshExportMotifTest` (motif objects are
neither drawn nor included in the bounds; skin/colour tables compacted), `MeshExportMotifTest`'s VAT
counterpart `VatMotifExclusionTest` (pose and skin bakes), `VatMeshDataPatternTest` (defensive copy,
length/NaN handling, local planar channel, flow-index validation), `VatFilePatternTest`
(PAT2/PAT3/PAT4 round trip + legacy PAT1 skip), `VatShadersTest` (direction-array rotation,
flowStretch/chevron, scale-10 kernel) and the GL tests `VatPatternGlTest`
(real shader, mask bit, palette row, atlas paint, direction-map load, and that a **half-painted
mask restricts the lattice** for both an RGBA mask and the editor's 8-bit grayscale PNG) and
`VatDiagnosticPatternGlTest` (procedural mask only).


## 3f. Comic ink outlines (version 16; version 17 ships the edges)

The authored **ink edge set** — the outline the artist paints on the mesh in the editor — is turned
into one distance/arc map and drawn by the same fragment stage that paints the patterns. It shares
the `a_patternUv` space (so an ink-only document still needs that one stream) but nothing else:
its own uniforms, its own palette and its own texture units.

**Since export version 17 there is no ink image.** `pattern.ink` carries the authored edges
(`objects[].edges`, canonical `min << 32 | max` keys), the bind-pose `vertices` those keys index
and the `islands` they live in; `VatInkAssets.load` bakes the identical RGBA8 map with
`InkMapBake.bake(InkSetInfo, worldSpan, watercolor)` at load time (including the drying-rim
allowance of an active watercolor wash), so the export is self-contained and no two meshes can
overwrite each other's outline. Version-16 and older exports still name a baked image
(`mapFile` + optional `mapRect` inside the export's own atlas, plus `distanceRange`/`arcRange`)
and keep loading whole.

| Layer | Where it lives |
|---|---|
| map | v17: baked from `pattern.ink` at load (no file). v16: `pattern_ink.png` (or the ink cell of `<base>.patterns/atlas.png`) — RGBA8 in pattern UV space: `R:G` = 16-bit **distance** to the tapered ribbon outline (mesh units, normalised by the decode range), `B:A` = 16-bit **along-stroke arc length** (normalised too) |
| metadata | `InkSetInfo` (parsed from `pattern.ink` of JSON v16/v17 or the `.pattern.json` sidecar): `bit`, `enabled`, `width`, `feather`, `taperEnds`, `taperLength`, `opacity`, `color`/`paletteIndex`, `motif`, `motifRepeatLength`, `mapSize`, the two decode ranges (v16) or `objects`/`vertices`/`islands` (v17) |
| assets | `VatInkAssets`: map texture (unit **9**, **linear** filtering) + 256-wide × N-row ink palette (unit **10**, nearest) |
| instance selection | the outline's **stable bit** of the same 32-bit `a_instancePatternMask` used by the layers |

```java
VatInkAssets ink = VatInkAssets.load(Gdx.files.internal("meshes/unit.pattern.json"));
batch.setInkAssets(ink);              // ORs the ink bit into the default mask; null = off
ink.updatePalette(teamPalette);       // palette-indexed colour, no re-bake
```

- A fragment is inked where `decode16(map.rg) * distanceRange <= halfWidth`
  (`halfWidth = width / 2`); `feather` is the `smoothstep` band around that edge. The map is baked
  with a **gutter** around every island, so the outer silhouette stroke keeps its full width across
  the triangle border instead of being clipped there.
- `motif` (`solid`, `dash`, `stitch`) is derived from the arc length:
  `phase = fract(along / motifRepeatLength)`, dash = `step(0.5, phase)`, stitch =
  `0.5 + 0.5·sin(2π·phase)`. Changing the repeat is one uniform — never a re-bake.
- `paletteIndex >= 0` samples the **ink palette** with the instance's palette row, so a faction
  outline needs only `updatePalette(row, palette)`. Otherwise the authored `color` is used.
- `VatInkAssets.load` returns `null` when the block is missing or disabled (`InkSetInfo.active()`
  is false), so a game pays nothing for a document without ink. A declared map that is missing
  throws instead of silently drawing no outline.
- The map is sampled with **linear** filtering: its channels are continuous 16-bit fields, not
  indices, so interpolation is what keeps a 2-pixel outline smooth when zoomed out.

Guarded by `InkSetInfoTest` (block parsing, clamping, `active()`/`maskBit()`/`motifCode()`),
`VatShadersTest#shaderImplementsTheVersion16InkContract` (samplers, decode, mask bit, compositing)
and the opt-in GL test `VatInkGlTest` (`./gradlew :player:test -Panimesh.gl=true`): a real shader
paints the stroke, the mask bit gates it per instance, a far-distance texel paints nothing and a
palette row recolours a palette-indexed outline.



## 3g. Watercolor / aquarelle wash (v0.19)

The authored **watercolor wash** bends the composed surface colour (base + pattern layers, before
the ink outline) into pigment pools. It is the cheapest pass in the library: **five float uniforms,
no texture, no vertex attribute** — the fragment shader samples the bind-pose position it already
carries (`v_localPos`, or `v_patternLocalUv * u_patternWorldSpan` when the planar channel exists),
so the clouds bend with the skinning and no export needs a new stream.

| Item | Where it lives |
|---|---|
| metadata | `WatercolorInfo` (parsed from `pattern.watercolor` of a JSON export or the `.pattern.json` sidecar): `enabled`, `strength`, `scale`, `bleed`, `edgeDarken`, `edgeWidth`, `bleedEdges` |
| uniforms | `u_wcStrength`, `u_wcScale`, `u_wcBleed`, `u_wcBleedEdges`, `u_wcEdgeDarken`, `u_wcEdgeWidth` (`VatShaders.UNIFORM_WC_*`) |
| pass order | base → pattern layers → **watercolor** → comic ink |
| optional input | the **rim edge set** (§3h: `u_hasRim`, `u_rimMap`, `u_rimPalette`, `u_rimDistanceRange`, `u_rimHalfWidth`, `u_rimFeather`) drives the coffee-stain drying rim **and** the colour-edge bleed; without it the ink distance map (`u_hasInk`, `u_inkMap`, `u_inkDistanceRange`) drives the rim only |

```java
WatercolorInfo wash = WatercolorInfo.fromExport(new JsonReader().parse(
    Gdx.files.internal("meshes/unit.animesh.export.json")));
batch.setWatercolor(wash);            // null / disabled = off, u_wcStrength = 0
```

- `u_wcStrength = 0` (the GL default for an unset uniform) makes `applyWatercolor` return the base
  colour, so a document without the block costs one comparison per fragment.
- Recommended values: `strength 0.55`, `scale 0.75`, `bleed 0.40`, `edgeDarken 0.50`,
  `bleedEdges true`. `scale` and `edgeWidth` are **mesh units**; `strength`, `bleed` and
  `edgeDarken` are `0..1` fractions. `WatercolorInfo` clamps every value (and falls back to the
  default for NaN/infinite input), so a hand-written document cannot feed the shader an undefined
  number.
- **`u_wcBleed` is a domain warp, not a colour transport**: it warps the *noise field* (where the
  pigment pools), so it never mixes colours across an object's colour boundary. Moving colour across
  a colour edge is the separate **colour-edge bleed** below (`u_wcBleedEdges`).
- The drying rim draws while a **rim edge set** is bound (`u_hasRim`, §3h) — its own distance map
  follows the colour-region boundaries, the object outlines or a copy of the ink lines, so a rim
  needs **no ink outline**. Only while no rim set exists does the rim fall back to the ink map
  (`u_hasInk`, `u_inkMap`, `u_inkDistanceRange`), which is what pre-rim exports relied on. With
  neither map the rim stays off and the wash still paints its pools.
- **With the ink fallback the rim is measured outward from the ink stroke edge** (`u_inkHalfWidth`),
  because the ink outline is composited *over* the wash: a rim measured from the stroke centre line
  is hidden underneath the line. With a rim edge set the rim starts at `u_rimHalfWidth` (half the
  authored offset) and `u_rimFeather` softens that inner boundary. Either way `u_wcEdgeWidth` is
  the width of the visible band, in mesh units — size it to the model (≈1 % of the mesh, 0.5–2 %
  looks natural; 0.5–2 units is right for a 30–100 unit mesh, tens of units for a 1500-unit
  creature).
- The rim can only reach as far as its distance map encodes: `u_rimDistanceRange` (or
  `u_inkDistanceRange` on the fallback) has to cover `halfWidth + u_wcEdgeWidth`, otherwise the
  band is clamped to the map's "far" value and never shows. The mesheditor's `InkMapBaker` bakes
  that range while the wash is active (the range shrinks back when the wash is switched off,
  keeping the 16-bit precision for the stroke).
- `setWatercolor` writes all five uniforms even when switching the pass off, so a manual uniform
  edit never leaks into the next document.
- The player wires it automatically: `MeshClipLoader` parses `pattern.watercolor` (export JSON or
  sidecar, a malformed block logs and draws unwashed) and `AnimationBlend` copies the wash onto a
  blended batch.
- Exports keep version 16: the block is optional, self-contained and skipped by readers that do not
  know it.

Guarded by `WatercolorInfoTest` (parsing, clamping, `active()`, `PatternSetInfo#watercolor()`) and
`VatShadersTest#shaderImplementsTheVersion19WatercolorContract` (uniform names, the `<= 0.001`
no-op gate, and the pass order between the pattern loop and the ink outline).


## 3h. Drying-rim edge set (`pattern.rim`)

The coffee-stain rim of the wash used to be a property of the comic ink line: it sampled the ink
distance map, so a document without ink showed no rim at all. The rim now owns an **independent
edge set** with its own distance map — same pattern UV space, same baking rules, **no instance
mask bit** (it rides the wash, which is a per-batch uniform block).

| Item | Where it lives |
|---|---|
| metadata | `RimSetInfo` (parsed from `pattern.rim` of a JSON export or the `.pattern.json` sidecar): `enabled`, `preset`, `width`, `feather`, `mapFile`, `mapSize`, `distanceRange` |
| map | `pattern_rim.png` — RGBA8 in pattern UV space: `R:G` = 16-bit **distance** to the rim edge set (mesh units, normalised by `rim.distanceRange`); `B` = palette index of the region across the nearest rim edge, `A` = bleed band strength (`255` at the edge, `0` outside the authored band or where there is no second region) |
| uniforms | `u_hasRim`, `u_rimMap`, `u_rimPalette`, `u_rimPaletteRows`, `u_rimDistanceRange`, `u_rimHalfWidth`, `u_rimFeather` (`VatShaders.UNIFORM_RIM_*`) |
| assets | `VatRimAssets`: map texture on unit **12** (linear filtering) + 256-wide × N-row palette on unit **13** (nearest), rows via `updatePalette(row, ColorPalette)` |

```java
RimSetInfo rim = RimSetInfo.fromExport(new JsonReader().parse(
    Gdx.files.internal("meshes/unit.animesh.export.json")));
VatRimAssets rimAssets = VatRimAssets.load(Gdx.files.internal("meshes/unit.pattern.json"));
batch.setRimAssets(rimAssets);   // null = back to the ink fallback
rimAssets.dispose();
```

- The rim is drawn from `u_rimHalfWidth` (half the authored offset) outwards; `u_wcEdgeWidth`
  (mesh units) is the visible band width and `u_rimFeather` softens the inner boundary.
- **Colour-edge wet bleed** (`u_wcBleedEdges`, default on): inside the authored bleed band the wash
  mixes toward the *other* region's colour, looked up in the rim palette by the map's `B` channel
  (`rimPaletteColor(texel.b * 255)`), weighted by the `A` band strength, `u_wcBleed` and a wash-noise
  mask so the smear breaks into tongues. Because `B` is a palette index and the palette has rows per
  instance, a team/faction recolour reaches the bleed without re-baking the map — and it is the only
  way colour crosses an object's colour edge: a forward fragment shader cannot see its neighbour.
  The band width (mesh units) is authored in the mesheditor (*Watercolor* tab, *Bleed band*) and
  baked into `A`, so the runtime needs no length uniform for it.
- **The rim edge set is authored in the mesheditor** (the *Watercolor* tab): a preset fills it from
  the colour-region boundaries (`COLOR_REGIONS`: each object's outline plus the internal edges where
  the painted colour changes), from the object outlines / outer silhouette / all triangle edges, or
  *Copy from ink lines* seeds it from the comic ink outline. Afterwards it is an ordinary edge set
  and is edited with the same brush as the ink set.
- The map's `distanceRange` covers `halfWidth + 1.45 * edgeWidth` while the wash is active, so the
  widest noisy rim is real distance data, not the map's "far" clamp.
- `VatRimAssets.load` returns `null` when the block is missing or disabled (`RimSetInfo.active()` is
  false), so a game pays nothing for a document without a rim set. A missing map fails loudly
  instead of drawing nothing. `MeshClipLoader` wires it automatically (export JSON or sidecar).
- **Backwards compatible**: a document without `pattern.rim` keeps its ink-backed rim — the shader
  branches on `u_hasRim` first and falls back to `u_hasInk`. Exports keep version 16: the block is
  additive and optional, like `pattern.watercolor`.

Guarded by `RimSetInfoTest` (parsing, clamping, `active()`, `halfWidth()`,
`PatternSetInfo#rim()`) and `VatShadersTest#shaderImplementsTheDryingRimEdgeSetContract` (samplers,
uniforms, decode, the `u_hasRim` branch, the `u_wcBleedEdges` bleed and the ink fallback).


## 4. Vertex shader (`VatShaders`)

The GLSL itself lives in two resources **inside the jar** —
`animesh-lib/src/main/resources/com/jb/rts/mesh/vat/vat.vert` and `vat.frag` — so it is edited with
syntax highlighting and reviewed as a shader, not as string literals. `VatShaders` is only the
assembly layer: it reads each body once (`VatShaders.VERTEX_RESOURCE` / `FRAGMENT_RESOURCE`, cached
in a lazily initialised holder), prepends the dialect header, and fills the `__…_UNIFORM__` lines of
the body with the dialect's sampler declarations. Both directions of that split fail loudly instead
of producing a broken shader: a missing resource throws when the first shader is built, and a
placeholder that survives the substitution throws naming the token (a repeated placeholder name in
a *comment* counts — the substitution is textual).

Nothing lives in `assets/`: the files are packaged by `processResources`, so any consumer of
`animesh-lib.jar` gets them without copying anything.

One body, two dialects — `#version 150` on desktop, `#version 300 es` on Android/iOS/WebGL
(`texelFetch` exists in both). Only the header and the sampler qualifiers differ:
`precision highp float` + `uniform highp sampler2D …` in the vertex stage (mandatory for texture
fetches on ES), `precision mediump float` in the fragment stage (it only mixes 8-bit colours).
What the body does:

1. `a_instanceFrame` → `f0 = floor(f)`, `f1 = f0+1`, `t = fract(f)`; `mod` for looping clips,
   `clamp` otherwise.
2. Per influence (3×): fetch columns `0`, `1`, `3` for `f0` and `f1`, `mix` them with `t`, apply the
   affine 2D matrix to the bind-pose position and multiply by the weight
   (`x' = m00·x + m01·y + m03`, `y' = m10·x + m11·y + m13`).
3. Per instance: `scale → rotate → translate`, tint the colour, `z` passes through untouched
   (it is the editor's draw-order coordinate, never skinned).
4. Colour: `a_color`, or — when the animation carries a strip — `mix(frameColor(f0, gl_VertexID),
   frameColor(f1, gl_VertexID), t)`, then `× a_instanceTint`.
5. Texture (optional, §3c): with `u_hasTexture = 1` the colour above is replaced by
   `a_instanceTint` alone, `v_uv = a_texcoord0` is forwarded, and the fragment shader samples
   `u_texture` and discards fully transparent texels.
6. `v_localPos = a_position.xy` is forwarded untouched (captured *before* step 2) — only the
   optional diagnostic body mask (§3d) reads it.

## 5. Authoring / export (mesheditor)

```java
Mesh mesh = MeshSingleton.getInstance().getMesh();
VatExportOptions options = new VatExportOptions();      // y-up, origin-relative, px

VatExporter.Prepared prepared = VatExporter.prepare(mesh, options);   // static mesh + bone table
for (Animation anim : mesh.animations) {
    VatExporter.Export result = VatExporter.bake(prepared, anim, options);
    if (!result.report().isExact(0.5f)) {
        LOG.warn("{}: {}", anim.name, result.report().summary());
    }
    VatFile.write(new FileHandle(new File(outDir, anim.name + ".vat")),
                  result.mesh(), result.animation());
}
```

The per-bone matrix is

```
M(bone, frame) = T(centre_frame) · R(angle_frame − angle_bind) · S(len_frame / len_bind) · T(−centre_bind)
```

which is exactly what `AnimationTransformUtil.deformVertices` does when a bone is dragged, so the
GPU reproduces the authored frames (verified by `VatExporter.validate`, which reconstructs every
frame on the CPU with the shader's maths).

## 6. Runtime loading

```java
VatFile.Content content = VatFile.load(Gdx.files.internal("meshes/dino_walk.vat"));
VatInstancedMesh batch = new VatInstancedMesh(content.mesh(), content.animation(), 200_000);

float baseFrame = content.animation().frameAt(stateTime);   // keyframe times are baked in
batch.begin();
for (Unit u : units) {
    batch.add(u.x, u.y, content.animation().wrapFrame(baseFrame + u.phase),
              u.facing, u.scale, u.scale, 1f, 1f, 1f, 1f);
}
batch.render(camera.combined);                              // ONE draw call
```

### Multi-clip container (`VAT2`)

`VatFile.writeAll(file, mesh, clips)` stores the static mesh **once** plus every animation
(`VatFile.loadAll` reads them back; version-1 single-clip files still load). `VatExportCli`
writes one `<mesh>.vat` per model this way.

### JSON exports (version 6)

`JsonMeshExporter` writes a `"skin"` block (introduced in version 4) — bone table, bind transforms
(from `mesh.defaultPose`), expanded `boneIds`/`weights` (top-3, normalized) and `sourceVertex` — plus
per-frame `boneMatrices` and `frameTimes`/`looping`. `MeshExportLoader` parses it into
`MeshSkin` + `MeshSkinClip`, and `VatSkinBaker` repacks the 6-float matrices into the
16-float texture layout (no trigonometry at runtime). `MeshPlayer` decides <b>per animation
group</b> (`MeshClipLoader` → `ClipBakePlan`): every group whose clip aligns with its poses shares
one widened skin (`VatVertexOffsetBaker.bakeAll`, blendable), the `rest` pose gets one identity
frame on that skin, and only groups that cannot align (bone-less export, missing clip, frame-count
mismatch) fall back to `VatPoseBaker` (one translation bone per vertex, not blendable). One odd
clip therefore no longer downgrades the whole export.

**Version 5** adds the attachment data: the top-level `stepVertices` array is expanded
into the per-vertex step mask described in §3b, and every frame may carry an informational
`attachments` map (`slotId → attachment name`). The baked bones and vertices already
contain the resolved attachment state (placed on the slot or collapsed to size 0); both VAT bake
paths receive the step mask.

**Version 6** adds the model texture (§3c): the top-level `textureFile` (bare file name, next to
the JSON) and `uvVertices` (one `{u, v}` per **shared** vertex, `-1` = unset). The loader expands
them to the per-corner layout and both VAT bake paths (`VatSkinBaker.meshData(...)`,
`VatPoseBaker.bake(...)`) carry them into `VatMeshData.uvs()`. Exports without a texture are
unchanged apart from the version number.

**Version 7** adds the gated attachment pose (§3b): an attachment bone is baked with scale 0 instead
of 1, and a switch is expressed as a zero-length pair in `frameTimes` (see *The `frameTimes` switch
pair* above). Nothing else changes — the bump only states that duplicated times are legal, so
version 5 and 6 files keep loading exactly as before and no `VatFormat` version changed.

### Baked frame density (rotations!)

The shader only blends the two **baked** frames around the current time. With two authored
keyframes 90° apart that blend is a straight line between the two poses — vertices would slide
along a chord instead of rotating around their bone. The exporters therefore subdivide every
keyframe interval so that no bone rotates more than `FrameSampler.MAX_BONE_STEP_DEGREES` (8°):

* root-bone centres, lengths and scales are interpolated linearly,
* directions are interpolated by **angle** (shortest path), so the bone really rotates,
* a child bone's centre keeps its offset in the parent's interpolated frame, so a rotating chain
  swings around its parent instead of sliding along the chord,
* the vertex snapshot of an intermediate frame is deformed from the bind pose with those
  interpolated bones (`AnimationTransformUtil` maths), so validation and the legacy blend
  renderer see the same pose as the GPU.

A 90° turn between two keyframes becomes 12 baked steps (13 frames, texture `52x26` for 26 bones)
instead of a single chord. Clips are capped at `FrameSampler.MAX_FRAMES` (1000) frames.

### Editor preview (same maths)

The animation panel displays interpolated poses through
`Position.createInterpolated(Mesh, pos1, pos2, weight)`, which uses the **same** bone maths as the
exporter: bone directions are blended by angle, child-bone centres follow their interpolated parent
(`AnimationTransformUtil.interpolateBoneTransforms`), and the skinned vertices are deformed from
`mesh.defaultPose` with those interpolated bones (`AnimationTransformUtil.deformFromDefaultPose`).
On top of that the editor adds the linearly blended *residual* between a keyframe's stored vertices
and the pose its bones describe, so keyframes with directly edited vertices are reproduced exactly
(a shader driven only by bone matrices cannot represent such residuals). The editor therefore shows
the arc, not the chord — previously it lerped bone directions and vertices component-wise, so a 90°
turn collapsed the bone to ~70.7 % of its length and the vertices slid along the chord while the
exported shader showed the correct rotation. Vertices without a bone weight (and meshes without a
captured default pose) keep the linear blend as a fallback. The 3-argument
`Position.createInterpolated(pos1, pos2, weight)` remains the geometry-only blend for callers that
have no mesh/skin context.

## 6a. Blending two clips at runtime (`VatAnimationBlender`)

`VatAnimationBlender.blend(from, to, weight)` mixes two baked clips of the same mesh into a third
`VatAnimationData` (e.g. walk → run):

* both clips are sampled at the same **normalised** phase (`i / (frames - 1)`), so clips of
  different lengths stay in step; the shorter clip's keyframes are picked by nearest phase
  (the GPU still interpolates between the surrounding output frames);
* the result has the **longer clip's frame count** and a uniform timeline spanning
  `lerp(from.duration(), to.duration(), weight)` — the texture dimensions therefore stay constant
  for one pair, which is what makes in-place updates possible (even at weight 0 and 1);
* bone matrices are decomposed into translation / rotation / scale, the rotation is slerped
  (shortest path) and the rest is lerped; a collapsed (zero-scale) bone falls back to an
  element-wise lerp, so a hidden attachment cannot produce NaN;
* per-frame colour strips are lerped channel-wise when **both** clips carry one for the same vertex
  count; step frames are OR-ed, so attachments keep snapping (a step is either the export's per-frame
  mask or a `frameTimes` switch pair — see `VatAnimationData.isStepFrame(int)`);
* `looping` of the result is `from.looping() || to.looping()`.

**One shared skin per export.** A hand-animated vertex gets its own synthetic matrix row
(`VatVertexOffsetBaker`), so baking every clip on its own gives each clip a different row count
(the dino's `walk` has 120, its `run` 111) — such clips cannot be mixed row by row. Bake the whole
file with `VatVertexOffsetBaker.bakeAll(...)` instead: it collects the **union** of hand-animated
vertices, appends one row per union vertex and returns one result per clip, all sharing the same
skin. `VatSkinBaker.meshData(bindPose, sharedSkin, palette, …)` then yields one `VatMeshData` for
every animation, and the clips' matrices line up. The mesh player does exactly that.

**Clips that cannot share the skin.** A bone-less export, a missing clip or a clip whose frame
count does not match its poses is pose-baked on its own (`ClipBakePlan` decides per animation
group, so the rest of the export keeps the shared, blendable skin). Such a clip **must not** be
mixed with a skinned one: its rows are vertices, not bones. `AnimationBlend` therefore refuses a
pair whose layouts differ (`AnimationBlend.sameMatrixLayout`) and reports the reason instead of
letting coincidentally equal row counts produce garbage.

**Updating a running batch.** `VatInstancedMesh.updateAnimation(next)` swaps the clip without
rebuilding the mesh, the VAO or the shader program: it rewrites the bone-matrix texture (and the
colour strip) with `glTexSubImage2D` (`VatBoneTexture#update`, `VatFrameColorTexture#update`). The
next clip must have the **same** bone count, frame count and colour-strip layout — which the
blender guarantees for one pair. This is the interactive path behind the player's blend slider:
`MeshPlayer` keeps one extra `VatInstancedMesh` per selected pair and re-uploads only a few
kilobytes per weight change (`AnimationBlend`).

```java
VatAnimationData walkRun = VatAnimationBlender.blend(
        walk.animation(), run.animation(), 0.35f);
VatInstancedMesh blended = new VatInstancedMesh(walk.meshData(), walkRun,
        walk.maxInstances(), walk.texture());
...
// Slider moved: only the matrices are re-uploaded.
blended.updateAnimation(VatAnimationBlender.blend(
        walk.animation(), run.animation(), 0.5f));
```

Blending happens on the **CPU** when the weight changes — ideal for previews and for a handful of
clips. A game that blends many pairs per frame would bake the mixed clips up front or extend the
vertex shader with a second bone texture and a per-instance weight.

## 7. Limits & troubleshooting

* **OpenGL ES 3.0 / OpenGL 3.2 core required** (`Gdx.gl30 != null`) — instancing, vertex texture
  fetch and `RGBA32F`. The LWJGL3 launcher already requests `GLEmulation.GL30, 3, 3`.
* **The camera's near/far plane must cover the mesh `z`.** The shader forwards `a_position.z`
  (the editor's draw-order coordinate) unchanged, and exported `z` values are often tiny
  non-zero floats (e.g. `1.26e-5`). With an `OrthographicCamera` default `near = 0` those
  vertices land just outside the clip volume and their triangles vanish — the mesh appears as a
  few slivers. Set a symmetric range (e.g. `near = -zLimit`, `far = zLimit`, `MeshPlayer` and
  `VatDemoApplication` do this) or zero the `z` when baking if draw order is irrelevant.
* **Never create the geometry `Mesh` with the default constructor on GL3**: libgdx then uses a
  `VertexBufferObjectWithVAO`, and `Mesh.bind()` silently binds *its* VAO instead of the instanced
  one (nothing is drawn). Pass `Mesh.VertexDataType.VertexBufferObject` — `VatInstancedMesh` does.
  `VatInstancedMesh.logPipelineState()` prints enabled flags/size/stride/VBO per attribute for such
  cases.
* **Three influences per vertex.** Change `VatFormat.INFLUENCES` to 4 *and* the two vertex
  attributes, the shader `vec3` → `vec4` and the exporter's `MAX_INFLUENCES`.
* **Per-frame colour overrides are baked into a colour strip** (see §3a). Only the mesheditor
  **JSON** export carries them; a binary `.vat` file still stores one colour per vertex
  (`VatFile` has no colour block), so playing a `.vat` shows the bind-pose colours.
* **Frames edited without bones** (or produced by blending two poses) can deviate slightly; that is
  what `VatExporter.ValidationReport` reports (`maxError`/`meanError` in export units).
* **The pose fallback is size-guarded before it allocates.** `VatPoseBaker.bake(..., Limits)`
  checks its cost (`rows × frames × 64 bytes`, texture = `frames × 4` wide and one row per expanded
  vertex) against `GL_MAX_TEXTURE_SIZE` and a 64 MiB CPU budget *before* the matrix array is
  allocated; `MeshClipLoader` passes the context's real `GL_MAX_TEXTURE_SIZE` and logs the exact
  cost of every pose-baked clip. A clip that does not fit is reported as that clip's
  `PlayerClip.error` — it no longer risks an `OutOfMemoryError` for the whole export.
* Instances inside one call are not depth/alpha sorted — keep one VAT group per draw layer, or
  sort the instances **before** adding them. The mesh `z` coordinate still works because it is
  passed through unchanged. The mesh player places its crowd through `InstanceField`, which always
  sorts by descending y, so lower copies are drawn last (in front).
