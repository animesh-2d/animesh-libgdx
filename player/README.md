# player

Download AnimeshPlayer-windows.zip from the Releases page, extract it, and run AnimeshPlayer.exe (on Windows, click More info → Run anyway if SmartScreen prompts).

## Run

```bash
./gradlew :player:run                  # plays the long-neck dinosaur (meshes/dino_longneck-export.json)
./gradlew :player:runVatDemo           # VAT benchmark: 100k instances, 1 draw call
./gradlew :player:fatJar               # build/libs/AnimeshPlayer-<version>.jar  (java -jar …)
./gradlew :player:jpackageImage        # build/jpackage/AnimeshPlayer/  (self-contained app)
```

On startup the player looks for a `meshes` directory next to the working directory (the
repository checkout, i.e. `player/assets/meshes`); its exports are scanned and the **long-neck
dinosaur** is played (one copy — raise **Count (Enter)** in the panel for a crowd). When no dino
export is available the first known export is played instead. The **export selector** on the left
of the navigation bar then lists every export the player knows: the scanned files, the **examples
bundled in the jar** (all a downloaded player has, see [Bundled assets](#bundled-assets)) and
everything opened with **Load…** / drag & drop. If an export fails to load, the error is reported
in the window and the navigation bar stays usable: **Load…** opens another file (drag & drop works
too), so a broken export never leaves you stuck.

## Controls

| control | action |
|---------|--------|
| **export selector** (drop-down, bottom-right) | switch to another known export — the bundled examples, the files scanned at startup and everything opened since |
| **Load…** button | opens a file chooser and plays the selected `*.json` / `*.vat` export |
| drag & drop | dropping an export onto the window plays it too; dropping a `*.png` / `*.jpg` / `*.jpeg` / `*.bmp` picture makes it the background (see the **Background** rows below) |
| **state graph** (lower-left) | one node per animation of the loaded file; click a node to crossfade to it. Green = legal for the active state's rule, red = illegal (the click still works — the rules only colour the graph), amber = fading out |
| **1** … **9** | press the first nine state buttons of the panel's **FSM** block |
| **Crossfade (s)** (panel) | spinner for the length of the next crossfade: **0 – 60 s in 100 ms steps** (default 0.2 s) |
| **Pause** / **+1 Frame** / **Reset** (panel) | freeze the clip clocks / advance one frame while paused / back to the start state |
| **Time scale (x)** (panel) | 0 – 2× playback speed |
| **←** / **→** (also **P** / **N**, **Space**) | page through the animations as a hard cut (the graph follows) |
| **Count (Enter)** (panel) | number of copies to draw — type a number and confirm with **Enter**; **I** focuses the field (max 10 000). One copy is drawn on startup |
| **Size deviation (%)** (panel) | randomises each copy's size by up to ± the given percentage of its authored size |
| **Placement** (panel) | **Grid** or **Random**; instances are always sorted by descending y, so lower copies are drawn in front |
| **Colour** (panel, *Background*) | the window's clear colour — the picker edits a live colour, so the background changes while it is dragged |
| **Load image… / Clear image** (panel, *Background*) | puts a picture behind the meshes / removes it again (the clear colour shows again). Dropping a `*.png` / `*.jpg` / `*.jpeg` / `*.bmp` onto the window does the same |
| **Image fit** (panel, *Background*) | **Cover** (fills the window, crops the overhang), **Fit** (shows the whole picture, the colour shows as bars) or **Stretch** (fills the window, may distort) |
| **Colours** (panel) | one row per colour of the loaded file (the JSON's `colors`); editing a row recolours only the mesh parts that use it, live while the picker is dragged. A `.vat` sidecar supplies its palette through `VatPatternAssets` (patterns) or `VatInkAssets` (ink); a **textured** export (like the bundled fire) keeps sampling its texture, so only the palette of an untextured export is visible |
| **Pattern** (panel) | one checkbox per authored version-12 layer (all ticked after a load) and a single **Palette row** selector (0 = authored, 1–3 = team/oil/reserve demo variants). The mask is per instance but the player applies one global mask/row, so a marking can be compared without editing the export. A version-16 **comic ink outline** (`pattern_ink.png` + `pattern.ink`) is drawn automatically from the export JSON or the `pattern.json` sidecar, on the same mask's own bit. An authored v0.19 **watercolor wash** (`pattern.watercolor`) is applied automatically as well — it washes the composed surface before the ink outline, and its drying rim needs the ink map |
| mouse wheel | zooms the drawing area (top-right corner shows the factor); over the parameter panel or the navigation bar it belongs to the UI — it scrolls the panel's form instead |
| left-drag | pans the drawing area — the grabbed copy stays under the cursor at every zoom level. Only the instance grid moves: the FSM graph, the HUD, the panel and the navigation bar keep their place. A drag that starts on a widget or on a graph node belongs to the UI, and dragging the panel scrolls its form instead |
| W A S D / arrow keys | pan |
| **T** | cycles the **diagnostic body mask** of the VAT instanced shader: off, **neutral** (the veins darkened) and **owned** (the veins painted in solar gold). It is evaluated on the *rest pose* (`v_localPos`, captured before skinning), so the veins bend with the limbs, and it is anti-aliased with `fwidth`, so it stays readable when a copy is only 5 x 5 px. The top-right corner names the active mask, so an overlay is never mistaken for the mesh's real colours. Off by default and free when off (one uniform comparison) - see [`animesh-lib/docs/VAT_INSTANCING.md`](../animesh-lib/docs/VAT_INSTANCING.md#3d-diagnostic-rest-pose-body-mask-optional-off-by-default) |
| **Close**, **Esc** | exit |
| **F9** | toggles the diagnostics trace — every graph click is then logged under the `FsmTrace` tag, so a click that does nothing names the gate it died at (see [`animesh-lib/docs/FSM_VISUALIZER.md`](../animesh-lib/docs/FSM_VISUALIZER.md#diagnosing-a-click-that-does-nothing)) |

The collapsible parameter panel sits below the file name and can be reduced to a single line with
its ▼ button. The panel never grows past the bottom of the window: a form that is taller than the
window (in the HD window the colour table of a textured export sits below the fold) scrolls inside
the panel — wheel over the panel to reach it, and the form re-expands when the window is made
larger. The HUD shows the file name (top-left), the current animation — plus the clip being
faded out while a transition runs — the instance count and fps (bottom-left) and the zoom factor
(top-right).

## Bundled assets

```
assets/meshes/fire-export.json      the fire example (animation: idle)
assets/meshes/fire_texture.png      its model texture (referenced by "textureFile")
assets/skin/                        Scene2D skin (uiskin.json/.atlas/.png)
assets/fonts/NotoSans-Regular.ttf   the UI font generated at runtime (gdx-freetype)
packaging/Animesh.ico               the app-image icon (jpackage --icon)
```

`assets` is the module's resource root, so all of it is packaged into the jar.

The other watchable examples are **not copied** into this module: `../test-assets/meshes` — the
real editor output the library's tests read — is bundled straight into the jar by the `examples`
source set in [`build.gradle`](build.gradle), landing there as `meshes/<file>.json`:

```
meshes/dino_longneck-export.json    skinned: walk, run, die — the export played on startup
meshes/fire-export.json             idle, textured (from ./assets)
meshes/tree_redwood-export.json     pose animation, no bones
meshes/test animation-export.json   skinned, animated vertex colours
```

Every export also carries its **default (bind) pose** as an extra pose group called `rest`. The
loader still builds that clip — it shares the export's skin and mesh, so it can be crossfaded with a
skinned clip, and a file with nothing but a bind pose (like `tree_redwood-export.json`) still draws
its mesh — but the player never lists or plays it: the state graph, the panel's trigger buttons, the
HUD counter (`n/N  name`) and the arrow keys only see the animations the export really declares
(`PlayerClip#listed`).

`MeshPlayer.BUNDLED_EXAMPLES` names them, `MeshPlayer.DEFAULT_EXAMPLE` is its first entry (the dino,
played on startup) and the export selector offers them; `BundledExamplesTest` fails when that
list and the folder drift apart or when the Gradle wiring stops putting a file on the class path.
Only the **fat jar / app-image** carries them — the plain `player` jar is published for the
editor's OpenGL preview and stays small.

`assets` and the `examples` source set together mean the app-image needs no files next to the
executable. To play another export, either use **Load…** or drop the file onto the window; its
texture must sit next to the JSON, exactly as the editor exports it. A dropped **picture**
(`*.png`, `*.jpg`, `*.jpeg`, `*.bmp`) becomes the background instead, see the panel's
*Background* block.

## Packaging

`./gradlew :player:jpackageImage` builds one fat jar and hands it to the `jpackage` of the Java
17 toolchain (never the one on `PATH`), producing an app-image with its own runtime:

```
player/build/jpackage/AnimeshPlayer/
  AnimeshPlayer.exe        the player (Windows; bin/AnimeshPlayer on Linux/macOS)
  app/AnimeshPlayer-1.0.jar
  runtime/                 private JDK runtime (java.base, java.desktop, java.logging, jdk.unsupported)
```

* `java.desktop` is required for the Swing file chooser behind **Load…**,
  `jdk.unsupported` for GLFW's `Unsafe` usage.
* The icon is only applied on Windows (jpackage accepts `.ico` there); the other platforms use
  their default icon.
* The player opens a **resizable HD window (1280×720)** instead of going fullscreen, and keeps that
  window at 16:9: GLFW scales the other edge with every interactive resize, so widening the window
  raises its height and lowering it narrows the window — the preview is never letterboxed (see
  `com.jb.rts.player.desktop.HdWindow`). OpenGL is 3.3 — the VAT pipeline needs
  `glVertexAttribDivisor`, vertex texture fetch and `RGBA32F` textures.

## Module layout

```
src/main/java/com/jb/rts/MeshPlayer.java              the screen (ApplicationAdapter subclass)
src/main/java/com/jb/rts/player/                        InstanceField (grid/random, y z-order, sizes),
                                                        ViewPan (camera pan offset + drag gesture),
                                                        AnimationBlend (crossfade preview),
                                                        ScreenBackground (clear colour + background
                                                        image with its fit mode), AssetChooser (Swing
                                                        file dialog off the render thread),
                                                        PlayerAnimationFsm / FsmController (state machine
                                                        + graph), FollowUpAnalysis (pose-chain
                                                        detection), MeshFileResolver (path/classpath)
src/main/java/com/jb/rts/player/ui/                     PlayerScreen, NavBar, HudOverlay, UiSkin, UiLayout,
                                                        ControlPanel, MeshPlayerControls,
                                                        FsmControlsSection, NumberSpinner, FsmGraphLayout,
                                                        FsmGraphOverlay, ColorPicker, ColorPickerDialog
src/main/java/com/jb/rts/player/                       VatDemoApplication (100k-instance demo)
src/main/java/com/jb/rts/player/desktop/              MeshPlayerLauncher (main class), HdWindow (windowed
                                                    16:9 HD window), VatDemoLauncher
src/test/java                                        frame timing, y-orientation, path resolution,
                                                     instance layout, instance-count entry, FSM rules,
                                                     crossfade and pose chains, spinner arithmetic,
                                                     palette recolour and wheel/UI routing (live GL,
                                                     opt-in)
```

The `com.jb.rts.player.ui` classes are a **copy** of the Scene2D chrome the rest of the Animesh
family uses (the editor's own libGDX screens): the library must stay UI- and asset-free, so the
player carries its own. Keeping them in their own package also means the editor can put this jar
on its class path next to its own `com.jb.rts.ui` toolkit without a class collision. The colour
picker is the family's colour editor, so editing a palette colour in the player looks and behaves
exactly like the one in the editor. `MeshPlayerControls` is the player's own panel on top of the
copied `ControlPanel`; `InstanceField` and `AnimationBlend` are GL-free (the former test-covered), so
the player's layout and blending logic do not depend on a window.

## Tests

```bash
./gradlew :player:test                    # GL-free: frame timing, orientation, export resolution,
                                          # instance layout/count entry, FSM rules + crossfade,
                                          # pose-chain detection (unit + baked-export end-to-end),
                                          # spinner arithmetic, colour-table titles,
                                          # drag-pan arithmetic (ViewPan)
./gradlew :player:test -Panimesh.gl=true  # + VatPaletteGlTest, WheelRoutingGlTest,
                                          # MeshPlayerFsmGlTest, MeshPlayerPanGlTest,
                                          # ScreenBackgroundGlTest, VatPatternGlTest,
                                          # VatInkGlTest and
                                          # VatDiagnosticPatternGlTest (need a GPU, hidden window)
```

The `*GlTest` classes need a real GL context. `VatPaletteGlTest` draws a mesh, edits a palette
colour, redraws and compares the framebuffer — the only way to catch a forgotten VBO upload in the
VAT palette refresh (a libGDX `Mesh` streams its vertices on `bind`, and the instanced batch draws
through its own VAO). `WheelRoutingGlTest` builds the real skin, nav bar and panel on a stage and
checks the input routing: `stage.hit(…)` must find nothing in the drawing area (so the wheel there
zooms the world) and the panel must hold the stage's scroll focus only while the cursor is over it.
`MeshPlayerFsmGlTest` runs the whole screen (graph, world, HUD) in a hidden window and drives the
machine end to end — the only way to catch a leaked `ShapeRenderer.begin()` or a graph that draws
but cannot be clicked. `MeshPlayerPanGlTest` drives a left drag through the real input chain and
checks that the camera moves by the converted pixel delta while the graph nodes keep their screen
positions — and that a drag starting on the panel never pans the grid behind it.
`ViewPanTest` covers the same gesture GL-free: drag direction (the content follows the cursor), the
per-axis world-per-pixel ratio and pointer ownership. `ScreenBackgroundGlTest` writes a picture,
loads it as the background, draws it (clear + image) and reads texels back: the image must show at
the window's centre, a **Fit** picture must leave the clear colour visible in the bars, and a failed
second load must keep the picture the user already had. `ScreenBackgroundTest` covers the same
placement maths and the live-colour contract without a window. `VatDiagnosticPatternGlTest` draws one
quad that fills the viewport and reads the frame buffer back for the three diagnostic body-mask
modes: **off** must leave every pixel untouched, **neutral** may only darken, and **owned** must
paint the boosted team colour over the same mask — the only way to catch a uniform that is declared
but never uploaded, which leaves the overlay invisible without any GL error. `VatInkGlTest` draws the
version-16 comic outline from a synthetic distance/arc map: the stroke must paint the authored
colour, the outline's mask bit must gate it per instance, a texel at the far end of the distance
range must paint nothing, and a palette row must recolour a palette-indexed outline.
All of them are **opt-in** so that a headless CI needs no display; GLFW also requires the OS main
thread on macOS, so run them on Windows/Linux.

