# FSM visualiser (mesh player)

The mesh player **always** drives its animation from a **gdx-ai state machine** and shows that
machine as an interactive node graph. There is no mode switch and no "bypass" box — the machine is
the animation system. This page documents the black-box contract; you never need to read the code to
use it.

```
 .json / .vat export ──► Anim list ──► PlayerAnimationFsm ──► currentAnim / blendTarget / blendWeight
                                        (rules per clip)             │
                                                                     ▼
                                           VatInstancedMesh + AnimationBlend (one draw call)
                                         │
                                         └──► FsmGraphOverlay (nodes, arrows, live colours)
                                              FsmControlsSection (buttons, spinner, readout)
```

## What is on screen

| Where | What |
|---|---|
| lower-left | the **state graph**: one node per loaded clip, one arrow per directed transition |
| panel → **FSM** | one trigger button per clip, the **Crossfade (s)** spinner, the transport, the readout |
| bottom-right bar | export selector, **Load…**, **Close** (no animation paging buttons — the graph does that) |

## Transitions are never blocked

The rules are **descriptive, not restrictive**. A click on a node, a state button or a hotkey always
transitions — a visualiser has to let you try every transition of a file. What the rules still decide:

1. **What the graph paints** — a target the rule allows is **green**, one it refuses is **red**. This
   is the only place the rules show, so "red but clickable" is intentional.
2. **Where the machine goes after a one-shot clip finished** — the clip's **authored follow-up**
   first (see [Authored follow-ups](#authored-follow-ups-pose-driven-chains)), then the locomotion
   state it interrupted, then `idle`.
3. **How a clip's clock is read** — looping clips wrap, terminal clips hold their last frame.

A load places the machine on the clip the player starts drawing (animation 0), not on the inferred
`idle` state, so graph and screen agree from the first frame even for a file without an `idle` clip
(the bundled dino has `walk`, `run`, `die`).

## Paging with the keyboard

<kbd>←</kbd>/<kbd>→</kbd> (also <kbd>P</kbd>/<kbd>N</kbd>, <kbd>Space</kbd>) step through the clips
as a **hard cut**, not as a transition: the machine follows the pick, the clip restarts at frame 0
and any crossfade is dropped. That keeps the graph honest in both directions:

- the bright green node is always the clip that is on screen, and
- clicking any *other* node afterwards is a real transition from that clip.

## Rules — driven by the clip's own `looping` flag

You load arbitrary exports, so nothing can be hard-wired. **Whether a clip loops is the clip's own
`looping` flag, honoured verbatim for both skinned and bone-less exports** — it is never inferred
from the animation's name. A clip called `runf_l` that declares `"looping": true` loops exactly like
`walk`, and a `walk` that declares `"looping": false` plays once.

The name is consulted only for clips that do **not** loop, to pick between the two one-shot
behaviours (normalised: lower case, first word only, so `die`, `Dead` and `die (hit)` all match):

| Rule | Chosen by | Behaviour |
|---|---|---|
| **Looping** | `VatAnimationData.looping()` (the export's `"looping"` flag) | Plays forever; every target is green. |
| **One-Shot → Idle** | `"looping": false` and a non-terminal name | Plays once; **paints** `idle`/`walk`/`run`/`sprint` red while it runs, then continues with its **authored follow-up** if it has one, otherwise returns to the state it interrupted (or `idle`). Another action may take over (green). |
| **Terminal** | `"looping": false` and a terminal name (`die`, `death`, `dead`, `dying`, `corpse`, `collapse`) | Plays once, holds the final frame, paints every exit red and never leaves by itself (use **Reset**). |

A single-frame clip is always a one-shot (a one-pose loop looks identical, so it would read as a
frozen state).

Both playback paths carry the same flag: a skinned export keeps it on `MeshSkinClip.looping`
(`VatSkinBaker`), and a bone-less export keeps it in `MeshExport.animationLooping`, which
`MeshClipLoader` passes to `VatPoseBaker`. A skinned export whose odd clip had to fall back to the
pose bake keeps the flag on `MeshExport.animationLooping` for that clip only. So the rule table is
identical for either kind of file.

A one-shot whose clip has **no authored duration** (`duration() == 0`, e.g. a legacy pose bake) has
no end to detect, so it stays until you transition away or press **Reset**.

## Authored follow-ups (pose-driven chains)

An export can be authored as a **chain of one-shot clips** that hand over seamlessly: `jump_l` ends in
exactly the pose `fly_l` starts with, `fly_l` ends where `land_l` begins, `land_l` ends on `walk_l`'s
first frame. Nothing in the file *names* that order — `jump_l` could be followed by anything — but the
baked poses carry it, so the player reads it out of the data instead of guessing from clip names:

- **Detection** (`com.jb.rts.player.FollowUpAnalysis`, GL-free). The last frame's baked bone matrices
  of every clip that plays once are compared element-wise with the first frame's matrices of every
  other clip. A candidate matches when the largest absolute difference stays within
  `DEFAULT_EPSILON` (1e-3, translation columns included) and both clips bake the same `boneCount`.
  A bone-less export bakes its expanded vertex rows as bones, so the very same test compares vertex
  poses there. `FollowUpChainExportTest` guards that whole path: it bakes an inline export through
  the same bone-less bake the player uses and fails if `jump_l → fly_l → land_l → walk_l` stops being
  detected (or if the bake's row layout ever drifts from what the comparison assumes).
- **Only a unique successor is chained.** An export with two clips that start with the same pose (a
  mirrored `fly_l` / `fly_r` pair) is *reported* on the graph but never guessed: the machine falls back
  to the interrupted locomotion state exactly as it did before. A clip is never its own follow-up, so
  an action whose last pose equals its first cannot chain into itself forever.
- **Only a non-looping clip can start a chain**, and only a clip with at least two frames: a looping
  clip has no resting end pose, and a single-frame clip has no second pose to compare. The *end* of a
  chain is normally a looping clip (`walk_l`), which then simply loops.
- **When the chain is taken**: `PlayerAnimationFsm.completeFinishedAction()` runs when a one-shot's
  clock reaches its announced length. It transitions to the unique follow-up when there is one,
  otherwise to the interrupted locomotion state (or `idle`). Terminal clips never chain.
- **What it costs**: one `O(clips² × bones)` pass per load with an early exit on the first differing
  float, and only an `int[]` per state afterwards — no clip data is retained, and the graph allocates
  nothing while drawing.

The chains are visible before you play them: every follow-up is a **dashed cyan** arrow (see the next
section), and the tooltip of its source node names the successor as `→ next`.

## What the graph shows

Nodes are the loaded clips on a circle, the first one at the top. An arrow is drawn for every
*directed* pair; a bidirectional pair (`walk ↔ run`) is split into two parallel arrows so both tips
are visible.

**Crowded graphs hide arrows instead of squeezing them.** The nodes have a fixed pixel size, so with
many clips the gap between two neighbours becomes narrower than an arrow needs. From about **thirteen
clips** on (26 px nodes on a 132 px ring), an arrow between two immediate neighbours is no longer
drawn — it collapses to a dot inside its source node, which the two node bodies cover anyway. Nothing
pokes out of the ring and the graph stays drawable for any clip count; arrows between states that are
two or more steps apart are still shown (even at 24 clips), so the shape of the graph remains readable.

| Colour | Meaning |
|---|---|
| **bright green** | the active state (the clip on screen) |
| **green** | a **legal** target: the active state's rule allows this transition |
| **red** | an **illegal** target: the rule refuses it — the graph's only "no" signal |
| **amber** | the state being faded out; the running transition's arrow is amber with a dot walking along it |
| **dashed cyan** | an **authored follow-up**: the target's first pose is the source's last pose — drawn for every such pair of the file, not just the active state's |

Arrows use the same coding (green = legal, red = illegal, amber = the crossfade in flight). The
**dashed** cyan arrow is drawn *on top* of that coding because it answers a different question: the
colour says what the **rule** allows, the dashing what the **file** authored. A dashed arrow is omitted
only while its own transition is in flight (the amber arrow already shows it).

**Click a node** to transition to it — always accepted, whatever the colour. **Hover** a node for a
tooltip with its rule, clip length, whether the rule calls it `legal` or `blocked by rule`, and
`→ successor` when the clip has a unique authored follow-up.

The click is part of the screen's input chain: the stage (panel, navigation bar, drop-downs) sees it
first, so a widget always wins. Only a click that really hits a node is consumed; a click anywhere
else in the window falls through and keeps its original meaning.

## Panel controls

| Control | Effect |
|---|---|
| **state buttons** | One per loaded clip (`1  idle`, `2  walk`, …), three per row. Bright green = active, green = legal from here, red = the rule refuses it (the button still works). Hotkeys <kbd>1</kbd>…<kbd>9</kbd> press the first nine. |
| **Crossfade (s)** | Numeric **spinner** (`-` / field / `+`): **0 – 60 s in 100 ms steps**, default **0.2 s**. Type a value (both `.` and `,` work) and confirm with **Enter**, or focus elsewhere; the value is snapped onto the 100 ms grid and clamped, so `0.17` becomes `0.2` and `75` becomes `60`. Applies to the **next** transition; a running fade keeps the length it started with. Back to 0.2 s after every load. |
| **Pause / Resume** | Freezes the clip clocks (the graph keeps animating). |
| **+1 Frame** | Advances the clock by `1/60 s` **while paused** only. |
| **Time scale (x)** | 0 – 2× playback speed. |
| **Reset** | Back to the start state, all clocks at 0, no crossfade — the way out of a terminal state. |
| **readout** | Current clip, `← outgoing N%` during a fade, and `localTime / duration`. |
| **rule line** | The active clip's rule (`Rule: One-Shot …`), `(overridden)` when you changed it, and `· chains into X` when the clip has a unique authored follow-up. |

## Diagnosing a click that does nothing

A graph click travels through four gates; a click that changes nothing has to die at one of them.
Press <kbd>F9</kbd> (or start with `-Danimesh.traceFsm=true`) and every left click is logged under
the `FsmTrace` tag — no rebuild needed, and it costs nothing while off:

| Log line | Meaning |
|---|---|
| `click LOST before the graph: the stage consumed it \| stageHit=… \| rootTouchable=…` | The press never reached the graph listener. `stageHit` names the actor chain under the cursor (deepest first), `rootTouchable` the stage root's touchability. If `stageHit` reports *no touchable actor* while `rootTouchable=enabled`, the press was fired at the stage root — see the first pitfall below. |
| `click NOT consumed: hit no node (clicked X,Y; nodes 0=x/y … r=26)` | The press arrived but missed every node body. Compare the clicked point with the node centres: if the click was visually on a node, the coordinates are being scaled (see below). |
| `click NOT consumed: node N hit, but the pointer is over a widget` | Correct behaviour: the panel or the nav bar owns that pixel, so the widget gets the click. |
| `click consumed: node A -> B …` | The click worked: the machine went from state `A` to state `B` (`blendTarget` shows the clip being faded out). |
| `click consumed: node A -> A … node A requested, but it is already the active state` | Correct behaviour: clicking the bright green node does not restart its phase (use **Reset** to replay it). |

The trace also prints `window=…` and `backBuffer=…`. When these differ (HiDPI scaling), event
coordinates and the graph geometry are in different pixel spaces and the graph is drawn at one place
while being clickable at another; that is the first thing to check if every click misses.

## Pitfalls

**The stage root must be `childrenOnly`.** A `Stage`'s root is a `Group`, and a `Group` is
`Touchable.enabled` by default (only `Table` defaults to `childrenOnly`). `Stage.touchDown` fires a
press at the root when no actor is under the cursor, and a listener on the root marks it handled — so
the stage returns `true` for clicks on **empty space** and every later input processor (the graph's
click handler) never sees them. The graph lives on empty space by design, so this silently disabled
*every* node click while the graph still drew perfectly. `PlayerScreen.create()` sets
`stage.getRoot().setTouchable(Touchable.childrenOnly)`; `MeshPlayerFsmGlTest` fails if that is
removed. The same trap applies to any actor added to the stage that is not a widget: give it
`childrenOnly` or `disabled`, never leave a `Group`/`Container` at `enabled` over the 3D view.

**`ShapeRenderer` batches must never leak.** `ShapeRenderer.begin()` throws
`IllegalStateException("Call end() before beginning a new shape batch.")` when the instance is
already inside a batch. `MeshPlayer` deliberately catches drawing exceptions to keep the window
alive, so a single leaked `begin()` would repeat that error on *every* later frame.
`FsmGraphOverlay` therefore pairs each pass with its own `finally { end(); }`, and closes a stray
batch left over from an earlier frame instead of throwing again.

**Arrow heads go in the filled pass.** `ShapeType.Line` silently drops `triangle()`, so the heads
are drawn in the filled pass and only the shafts in the line pass.

**The shape renderer needs a pixel projection.** The graph geometry is in screen pixels;
`FsmController` rebuilds the projection only when the window size changes, so a resize moves the
graph correctly and no `Matrix4` is allocated per frame.

**The graph never touches the screen edges.** Its centre is *derived* from the geometry — the
`FSM_GRAPH_MARGIN_X/Y` (100 px) plus the line width, node radius and ring radius — in
`UiLayout.fsmGraphCenterX/Y`. Do not hand-tune a centre: `FsmGraphLayoutTest` asserts that the
outermost node keeps its 100 px margin for 1..16 states and after a resize.

## Where the code lives

The feature is deliberately spread over small classes, so `MeshPlayer` stays readable:

| Class | Responsibility |
|---|---|
| `com.jb.rts.player.AnimationRule` | derives `Looping` / `One-Shot` / `Terminal` from the clip's `looping` flag (terminal by name) |
| `com.jb.rts.player.FollowUpAnalysis` | the file's **pose-continuity chains**: which clip's last pose is which clip's first pose (GL-free, unit-tested) |
| `com.jb.rts.player.DynamicAnimState` | one gdx-ai state node per loaded clip |
| `com.jb.rts.player.PlayerAnimationFsm` | the machine: rule verdict, authored follow-up chaining, crossfade bookkeeping, clocks |
| `com.jb.rts.player.FsmController` | owns the machine + graph + `ShapeRenderer`, writes the screen's fields |
| `com.jb.rts.player.ui.FsmGraphLayout` | node/arrow geometry (GL-free, unit-tested; `moveTo` re-anchors without allocation) |
| `com.jb.rts.player.ui.FsmGraphOverlay` | draws the graph, colours, tooltip, hit test (`place` re-anchors on resize) |
| `com.jb.rts.player.ui.FsmControlsSection` | the panel block (buttons, crossfade spinner, transport, readout) |
| `com.jb.rts.player.ui.NumberSpinner` | the `-` / field / `+` numeric entry (snap + clamp, GL-free arithmetic) |
| `com.jb.rts.MeshPlayer` | wires it up: `updateFsm`, `drawFsmGraph`, `clickFsmGraph` |

## How the renderer is driven

The machine never touches GPU resources. Each frame the player copies the values it already had:

| Field | From |
|---|---|
| `currentAnim` | `fsm.currentIndex()` |
| `blendTarget` | `fsm.blendTarget()` — the outgoing clip, or `-1` |
| `blendWeight` | `fsm.blendWeight()` — the **outgoing** clip's share: `1` when the fade starts, `0` when it has finished |
| `time` | `fsm.localTime()` — wrapped for looping clips, clamped for terminal ones |

`AnimationBlend` mixes `0 = current clip, 1 = target clip`, and the target of a crossfade *is* the
clip being faded out — hence the direction of `blendWeight` above. Feeding the fade progress here
instead would render the crossfade backwards (the outgoing pose snapping back in at the end).

The incoming clip's clock **restarts when the fade begins** and runs while the fade is drawn, so both
clips are on screen for the whole transition and the incoming one is simply picked up where the fade
left it. Committing the fade never rewinds it — a 60 s fade therefore ends exactly where it was
playing, with no pop. The existing `AnimationBlend` batch and the single instanced draw call are
unchanged, so **every instance on screen (1 or 10 000) transitions together**.

## Lifecycle

- The machine is rebuilt on **every load** (`loadFile`), on success *and* failure, so it never refers
  to clips of a previous file. The graph is re-laid for the new state count and the crossfade spinner
  snaps back to the default, because the new machine starts with `DEFAULT_FADE_SECONDS`.
- `ShapeRenderer` is created in `onCreate()` and disposed in `onDispose()`, together with the rest of
  the screen's resources.
- The graph hit test is skipped while the cursor is over a widget (`isPointerOverUi()`), so the panel
  and the nav bar always win.

## See also

- [`MESH_ANIMATION.md`](MESH_ANIMATION.md) — clip timing, crossfade and the library-side unit FSM
- [`VAT_INSTANCING.md`](VAT_INSTANCING.md) — the instanced rendering pipeline
- [`MESH_BLEND.md`](MESH_BLEND.md) — the export format

