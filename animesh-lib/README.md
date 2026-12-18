# animesh-lib

The Animesh **playback library**: load a 2D mesh export, bake an animation once, draw any number
of animated copies with a single instanced draw call.

* Published as `com.jb.rts:animesh-lib:<version>` (`animeshVersion` in the root
  `gradle.properties`, currently **0.2**).
* Depends on **libGDX core** (`api com.badlogicgames.gdx:gdx`), which consumers therefore inherit
  automatically. No natives, no JSON library, no UI toolkit, no assets.
* **Bundles [gdx-ai](https://github.com/libgdx/gdx-ai) 1.8.2** (`implementation`, pure Java, no
  natives) for `UnitEntityBehaviour`; consumers need nothing extra unless they use gdx-ai
  themselves.
* Needs **Java 17+** and **OpenGL ES 3.0 / OpenGL 3.x** at runtime.

## What it does

```
mesh exports (.json)  ──►  MeshExportLoader  ──►  MeshExport      (poses, palette, bones, clips,
    or baked .vat                                            texture + UVs, attachment mask)
                                                   │
                       VatSkinBaker / VatPoseBaker ┤ (bake ONCE per animation)
                                                   ▼
                                     VatMeshData + VatAnimationData
                                                   │
                                        VatInstancedMesh  (upload once)
                                                   ▼
                        begin() → add(x, y, frame) … → render(camera)   = 1 draw call
```

## Usage

```java
// 1 — load the export (JSON) or a pre-baked .vat file
MeshExport export = MeshExportLoader.load(Gdx.files.internal("meshes/fire-export.json"));
//    or: VatFile.FileContent baked = VatFile.loadAll(Gdx.files.internal("meshes/fire.vat"));

// 2 — bake the animation you want to play (once, at load time)
BlendableMesh bindPose = export.meshes.get(0);          // rest pose, shared topology
MeshSkinClip clip      = export.skinClips.get(0);       // e.g. "idle"
VatSkinBaker.Result baked =
        VatSkinBaker.bake(export.name + "_" + clip.name, bindPose, export.skin, clip, export.palette);

// 3 — upload and draw: every copy shares ONE mesh and ONE bone texture
VatInstancedMesh batch = new VatInstancedMesh(baked.mesh(), baked.animation(), 10_000);
batch.begin();
for (Unit unit : units) {
    batch.add(unit.x, unit.y, baked.animation().frameAt(unit.lifeTime));  // fractional frame
}
batch.render(camera.combined);   // glDrawArraysInstanced — one call for all units
```

Exports **without** a bone table are baked from their poses with `VatPoseBaker` instead; textured
exports pass the picture to the batch:
`new VatInstancedMesh(mesh, animation, maxInstances, texture)`.

Optional diagnostic: the shader can paint a procedural **rest-pose body mask** over every instance,
which is how team markings are evaluated before any of them exist (the player cycles it with **T**).
It is off by default and free when off:

```java
batch.setDebugPattern(VatShaders.PATTERN_OWNED);   // 0 = off, 1 = neutral, 2 = owned (team gold)
```

### Surface patterns (version-14 layers, per-object flow)

A painted mesh carries the dedicated per-vertex **pattern UV** stream (`a_patternUv`), the optional
**island-local planar** stream (`a_patternLocalUv`), the version-14 **per-object flow index**
(`a_patternFlow`) plus the layer metadata. The runtime loads the palette-index atlas, one coverage
mask per layer, a flow-coordinate **texture array** and a flow-**direction** texture array (one
slice per connected object each) and a 256-wide
× 4-row palette texture into one shared, disposable `VatPatternAssets`; instances choose layers with
a 32-bit mask and a palette row:

```java
// JSON export: reads "pattern" and the sidecars next to it.
// Baked .vat: pass the "<mesh>.pattern.json" sidecar written by the editor.
VatPatternAssets pattern = VatPatternAssets.load(Gdx.files.internal("meshes/unit.pattern.json"));

batch.setPatternAssets(pattern);                 // null switches the pattern off
batch.setDefaultPatternMask(pattern.info().allLayerMask()); // handles bit 31 correctly
batch.setDefaultPaletteRow(1);                   // 0 = authored palette, 1..3 = variants
batch.add(x, y, frame, patternMask, paletteRow); // or select both per instance

// live palette edit, no re-bake:
pattern.updatePalette(editedPalette);            // row 0
pattern.updatePalette(2, oilPalette);            // one 256-wide row
```

* `VatMeshData.patternUvs()` and `patternLocalUvs()` are two floats per expanded vertex, each
  uploaded as its **own** optional VBO (`a_patternUv`, `a_patternLocalUv`); `patternFlow()` adds the
  version-14 `a_patternFlow` index (one float per vertex, `PAT4`). A mesh without them
  keeps the old 40-byte vertex layout; older `.vat` files load unchanged (legacy `PAT1` skipped,
  `PAT3`/`PAT4` are additive).
* `a_instancePatternMask` is a real **32-bit integer** attribute (`glVertexAttribIPointer`); bit
  *n* enables the layer whose stable `bit` is *n*. The fragment shader draws at most 16 layers
  (`VatShaders.MAX_PATTERN_LAYERS`); loading more is an explicit error, while all 32 mask bits
  remain addressable.
* A layer only paints where its **coverage mask** is painted. The editor writes masks as 8-bit
  grayscale PNGs, which libGDX decodes into an alpha-only pixmap (RGB reads 255), so
  `VatPatternAssets` rewrites every mask with the coverage in **R** before uploading the array —
  without that, `.r` is `1` everywhere and the motif covers the whole mesh.
* `a_instancePaletteRow` is one float per instance (divisor 1). The shader clamps it into the
  loaded palette rows and recolours the same index atlas per instance.
* Each layer carries `stepU`/`stepV`/`scale` (scale `0.10..10`, above `1` overlaps its neighbours),
  atlas rectangle, opacity and blend mode plus the **planar** flag, `offsetU`/`offsetV`, the
  version-14 shape controls `flowStretch` (`0..1`) and `chevronAngle` (`0..45°`). Skeleton layers
  sample the flow **texture array** slice named by `a_patternFlow` (each connected object owns its
  own solved map); planar layers use `patternLocalUv * worldSpan` (falling back to the packed UV for
  old exports), so badges stay rigid and no longer inherit the island's packing origin.
* Skeleton stamps also rotate with the exported **direction** array (cell of `pattern_flow.png` or a
  version-14 `pattern_flow_<i>.png`, angle R / confidence G, sampled with a nearest filter). Base
  rotation `0°` therefore stays parallel to
  the flow arrows: `flowStretch = 0` leaves the lattice's world +U axis as the stamp frame, `1`
  follows the solver's cross-flow axis, and a confidence-0 texel turns the flow rotation off (the
  stamp stays on the lattice).
  `chevronAngle` tilts even columns by `-angle` and odd ones by `+angle` (`0` = strictly aligned).
* The atlas is sampled at LOD 0 with nearest filtering: its channels are palette indices
  (`R/G` = the two colours, `B` = blend, `A` = coverage), so mip-mapping would average unrelated
  colours. At distance the shader fades to `palette[dominantIndex] * averageCoverage`.
* `setDebugPattern(...)` above is the independent **procedural** diagnostic; it is not the authored
  pattern path.
* Objects the export marks as a pattern **motif** (`"motif": true`, or an `id` a layer names in
  `pattern.layers[*].motif.objectId`) are already baked into `patterns_atlas.png`, so
  `MeshExportLoader` leaves their triangles out of the geometry: the pattern paints once and the
  mesh bounds/hitboxes keep the pattern-free silhouette
  (`MeshExport.excludedMotifTriangles` reports the count; skin and colour tables are compacted to
  match).
* Authoring side and the exact JSON fields: the editor's `export/README.md` (JSON **version 16**:
  `"patternUv"`, optional `"patternLocalUv"`, `"patternFlow"`, `"pattern"` with
  `layers`/`flowFields`/`flowCount`/`flowSize`/`coordRange` plus the `flowAtlas`/`flowCoordAtlas`
  grids and the optional `ink` block, `patterns_atlas.png`, mask PNGs,
  `pattern_flow.png`/`pattern_flow_coord.png` and `pattern_ink.png`).

### Comic ink outlines (version 16)

The editor's **ink pass** bakes the authored edge set of every connected object into one
`pattern_ink.png` (RGBA8: `R:G` = 16-bit distance to the tapered ribbon outline, `B:A` = 16-bit
along-stroke arc length) and writes a `pattern.ink` block beside it (`bit`, `enabled`, `width`,
`feather`, `color`/`paletteIndex`, `motif`, `mapSize` and the two decode ranges). The runtime
samples that map in the **same `a_patternUv` space** — no new vertex attribute, and an ink-only
document needs no pattern atlas, mask array or flow maps:

```java
// JSON export, or the "<mesh>.pattern.json" sidecar written next to a baked .vat
VatInkAssets ink = VatInkAssets.load(Gdx.files.internal("meshes/unit.pattern.json"));

batch.setInkAssets(ink);      // ORs the outline bit into the default mask; null switches it off
batch.add(x, y, frame);       // plain instances already draw the authored outline

ink.updatePalette(teamPalette);   // palette-indexed ink colour, no re-bake
ink.updatePalette(1, oilPalette); // one 256-wide row
ink.dispose();
```

* `InkSetInfo` parses/clamps the block GL-free (same limits as the editor's `InkSet`) and exposes
  `active()`, `halfWidth()`, `maskBit()` and `motifCode()`.
* A line is drawn where the decoded distance is inside `width / 2`; `feather` is the anti-aliased
  band. The map's gutter keeps real distance values, so an outer silhouette stroke is not clipped
  at the triangle border.
* `motif` is `solid`, `dash` (50 % duty) or `stitch` (sine thread) and is a pure function of
  `fract(along / motifRepeatLength)` — changing the repeat never rebakes the map.
* The outline is gated by **its own stable bit** of the 32-bit per-instance mask, exactly like a
  pattern layer, so a game can outline selected instances only
  (`batch.add(x, y, frame, mask)` / `batch.setDefaultPatternMask(...)`).
* Texture units **9** (map, linear filtering — the channels are continuous fields) and **10**
  (256-wide ink palette, nearest), matching the editor preview. `VatInkAssets.load` returns `null`
  for a document whose ink is disabled, and a missing map fails loudly instead of drawing nothing.


### Watercolor / aquarelle wash (v0.19)

The editor's **Watercolor** tab writes an optional `pattern.watercolor` block (five floats +
`enabled`). The runtime washes the composed surface colour — base + pattern layers, before the ink
outline — into pigment pools. It allocates nothing: **no texture, no vertex attribute**, only five
uniforms on the batch.

```java
WatercolorInfo wash = WatercolorInfo.fromExport(
    new JsonReader().parse(Gdx.files.internal("meshes/unit.animesh.export.json")));
batch.setWatercolor(wash);   // null / disabled / strength 0 = off
batch.setWatercolor(null);   // switch the pass off again
```

* `WatercolorInfo` parses/clamps the block GL-free (same limits as the editor's `WatercolorSet`)
  and exposes `active()`. `fromExport` reads `pattern.watercolor` of a JSON export **or** the
  `<mesh>.pattern.json` sidecar; `PatternSetInfo#watercolor()` also carries it for a document that
  has pattern layers.
* Uniforms: `u_wcStrength` (master blend), `u_wcScale` (pool frequency, mesh units), `u_wcBleed`
  (wet-on-wet warp), `u_wcEdgeDarken` and `u_wcEdgeWidth` (mesh units). Recommended
  `0.55 / 0.75 / 0.40 / 0.50` plus a rim sized to the model (≈1 % of the mesh size).
* The drying rim starts at the **ink stroke edge** (`u_inkHalfWidth`) and grows outward — the ink
  outline is composited over the wash, so a rim from the stroke centre line would be hidden under
  it. The ink distance map has to encode as far as `halfWidth + edgeWidth`
  (`u_inkDistanceRange`); the mesheditor bakes that range while the wash is active.
* The wash basis is the **bind-pose position** (`v_localPos`, or `v_patternLocalUv *
  u_patternWorldSpan` when the planar channel exists), so the clouds deform with the skinning and
  any mesh can be washed — pattern layers and ink are optional.
* `u_wcStrength = 0` (also the GL default for an unset uniform) skips every noise sample, so a
  document without the block pays one comparison per fragment.
* The coffee-stain drying rim follows the **rim edge set** (`pattern.rim`, `RimSetInfo` +
  `VatRimAssets`, map on texture unit 12, palette on 13): its own distance map over the colour-region
  boundaries, object outlines or a copy of the ink lines, so a rim needs **no ink outline**. Upload
  it with `batch.setRimAssets(VatRimAssets.load(...))`; without it the rim falls back to the ink map
  (`u_hasInk`, `u_inkMap`, `u_inkDistanceRange`) and without either the pools still paint.
  `u_rimHalfWidth` is the rim's offset from its edges, `u_rimFeather` softens that inner boundary.
* **Colour-edge wet bleed** (`u_wcBleedEdges`, default on): inside the authored bleed band the wash
  mixes toward the neighbouring region's colour — the rim map's `B` channel names the palette index,
  `A` the band strength — so colours actually run across an object's colour edge (`u_wcBleed` alone
  is only a noise domain warp). Needs the rim assets; rows of the rim palette recolour it per team.
* `MeshClipLoader` applies the block (and the rim assets) automatically (export JSON or sidecar; a
  malformed block logs and draws unwashed) and `AnimationBlend` inherits both on a blended batch.
* `VatRimAssets` is yours to dispose (one instance serves every batch of the export), like
  `VatInkAssets`.



### CPU pose blending (crossfading animations)

For small numbers of units the CPU pose blender plays several poses of one mesh in a single draw
call. `MeshBlendAnimator` picks the poses and crossfades between clips; `UnitEntityBehaviour` drives
it from a gdx-ai state machine:

```java
MeshExport export = MeshExportLoader.load(Gdx.files.internal("meshes/dino-export.json"));
MeshBlenderGroup group = new MeshBlenderGroup(table, export.name, export.palette);

Map<String, MeshAnimationClip> clips =
        MeshAnimationClip.loadAllFromExport(export, Set.of("idle", "walk"));
UnitEntityBehaviour behaviour = new UnitEntityBehaviour(unit, clips); // unit implements UnitEntity

// per frame — nothing is allocated here
behaviour.update(Gdx.graphics.getDeltaTime());  // IDLE ⇄ WALK, ATTACK, DIE
group.setBlend(behaviour.command());
group.render(camera.combined);
```

State, clip and fade table plus the sampling rules: [`docs/MESH_ANIMATION.md`](docs/MESH_ANIMATION.md).

### Frame timing

`VatAnimationData.frameAt(seconds)` maps playback time onto the export's own keyframe times
(`"frameTimes"`), so a clip plays exactly as fast as it does in the editor.
`wrapFrame(frame)` loops a fractional frame index without interpolating from the last pose back
to the first.

### Memory ownership

| object | who disposes it |
|--------|-----------------|
| `VatInstancedMesh` (VBO, VAO, shader, bone/colour/step textures) | **you** — `dispose()` |
| the model `Texture` passed to the constructor | **you** — one picture serves every batch of the export |
| `VatPatternAssets` (atlas, masks, flow coordinates + directions, palette) | **you** — `dispose()`; one instance serves every batch of the export |
| `VatInkAssets` (ink distance/arc map + ink palette) | **you** — `dispose()`; one instance serves every batch of the export |
| `VatRimAssets` (watercolor drying-rim distance map + rim palette, units 12/13) | **you** — `dispose()`; one instance serves every batch of the export |
| `MeshExport`, `VatMeshData`, `VatAnimationData`, `PatternSetInfo`, `InkSetInfo` | nobody — plain Java data, garbage collected |

Never create these objects inside `render()`: bake and upload once, then only call
`begin()` / `add(...)` / `render(...)` per frame.

## Packages

| package | content |
|---------|---------|
| `com.jb.rts.mesh` | `MetricUnit` — the export's `measurement` unit (mm/cm/m/km ⇄ metres) |
| `com.jb.rts.mesh.blend` | export loading (`MeshExportLoader`, `SkinExportParser`), the model (`MeshExport`, `BlendableMesh`, `ColorPalette`, `MeshSkin`, `MeshSkinClip`), the classic CPU pose blenders (`MeshBlender`, `MeshBlenderGroup`, `InstancedMeshBlenderGroup`) and animation control (`MeshAnimationClip`, `MeshBlendAnimator`, `UnitEntityBehaviour`) |
| `com.jb.rts.mesh.vat` | the GPU pipeline: `VatFormat`, `VatMeshData`, `VatAnimationData`, `VatSkinBaker`, `VatPoseBaker`, `VatVertexOffsetBaker`, `VatAnimationBlender`, `VatInstancedMesh`, `VatPatternAssets`, `VatInkAssets`, `VatRimAssets`, `VatFile` (+ the textures `VatBoneTexture`, `VatFrameColorTexture`, `VatStepTexture`, `VatFrameStepTexture`) |
| `com.jb.rts.mesh.pattern` | version-12/16 pattern metadata: `PatternSetInfo`, `PatternLayerInfo`, `PatternFlowInfo`, `PatternBlend`, `InkSetInfo` (no GL types, safe in a headless loader) |

The GLSL is **not** a Java string: it lives in `src/main/resources/com/jb/rts/mesh/vat/vat.vert`
and `vat.frag`, packaged inside the jar. `VatShaders` only prepends the dialect header and fills the
sampler placeholders — see [§4 of the VAT guide](docs/VAT_INSTANCING.md#4-vertex-shader-vatshaders).

## Build & publish

```bash
./gradlew :animesh-lib:build                # jar, sources-jar, javadoc-jar + tests
./gradlew :animesh-lib:test                 # tests only (GL-free, no window)
./gradlew :animesh-lib:publishToMavenLocal  # -> ~/.m2/repository/com/jb/rts/animesh-lib/
```

Artifacts: `animesh-lib/build/libs/animesh-lib-<version>.jar` (plus `-sources` and `-javadoc`).
CI publishes the same artifacts to GitHub Packages for `v*` tags.

## Tests

`src/test/java` covers the loader, the palette model, the animation controller
(`MeshAnimationClipTest`, `MeshBlendAnimatorTest`, `UnitEntityBehaviourTest`), the skin/pose bakers,
the VAT formats and the binary `.vat` container. The real-export tests read
`../test-assets/meshes/*` (shipped in the repository, not in the library jar — the player bundles
them for its example selector); they are skipped only if that directory is missing.

All of them are GL-free. The one behaviour that only a GPU can verify — a palette edit reaching the
uploaded vertex buffer (`VatInstancedMesh.refreshPalette`) — is covered by the opt-in live-GL test
`VatPaletteGlTest` in the `:player` module (`./gradlew :player:test -Panimesh.gl=true`). The comic
ink pass has the same split: `InkSetInfoTest` parses/clamps the `pattern.ink` block and
`VatShadersTest` guards its GLSL contract headlessly, while `VatInkGlTest` draws the outline with a
real GL context (stroke paint, per-instance mask bit, far-distance rejection, palette row).

See [`docs/MESH_BLEND.md`](docs/MESH_BLEND.md) and [`docs/VAT_INSTANCING.md`](docs/VAT_INSTANCING.md)
for the export format and the pipeline internals.
