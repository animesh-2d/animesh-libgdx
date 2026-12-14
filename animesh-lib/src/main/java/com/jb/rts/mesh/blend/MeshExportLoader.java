package com.jb.rts.mesh.blend;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.utils.IntArray;
import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import com.jb.rts.mesh.pattern.PatternSetInfo;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Loads the 2D mesheditor <em>export</em> JSON format into the blend package's model.
 *
 * <h3>Input format</h3>
 * This is the self-describing document produced by the editor's JSON exporter. The real-life
 * examples the tests use live in {@code test-assets/meshes} (e.g. {@code tree_redwood-export.json},
 * {@code dino_longneck-export.json}). Structure (bones arrive as a version-4 {@code "skin"} block or
 * the legacy top-level {@code "bones"} table and become a {@link MeshSkin}, see below):
 * <pre>{@code
 * {
 *   "name": "tree_redwood",
 *   "measurement": "mm",                                               // optional, default "mm"
 *   "yUp": true,                                                       // optional, default true
 *   "textureFile": "fire_texture.png",                                 // optional (v6), next to this file
 *   "colors": [ { "name": "fur", "red": 151, "green": 95, "blue": 49, "alpha": 1 }, ... ],
 *   "vertices": [ { "x": 0.0, "y": 0.0, "z": 0.0 }, ... ],             // default pose (shared positions)
 *   "uvVertices": [ { "u": 0.0, "v": 0.0 }, ... ],                     // optional (v6), one per shared vertex
 *   "objects": [
 *     { "name": "head", "triangles": [
 *       { "vertices": [60,61,62], "colors": [2,2,2] }, ...             // per-corner colour indexes
 *     ] }
 *   ],
 *   "animations": [ { "name": "walk", "frames": [
 *     { "name": "...", "offsets": [ { "x":..., "y":..., "z":... }, ... ] }  // one pose each: increments
 *   ] } ]                                                                   // over the default pose
 * }
 * }</pre>
 *
 * <p><b>Y orientation.</b> The exporter writes cartesian coordinates with positive y pointing
 * <b>upwards</b> by default and records that in the optional top-level {@code "yUp"} flag
 * ({@code JsonExportOptions.cartesianYUp}). Loading does <b>not</b> transform the coordinates —
 * {@link MeshExport#yUp} simply reports which convention the file used, so the renderer can
 * mirror y once when (and only when) the file kept the editor's y-down screen space. Files
 * without the flag are assumed to be y-up, because that is what the exporter has written since
 * cartesian coordinates were introduced (and what all current exports in
 * {@code assets/meshes} contain).
 *
 * <p><b>Textures (version 6).</b> A mesh that was painted with
 * {@code TextureAtlasExporter} names its picture in the optional top-level
 * {@code "textureFile"} (a bare file name, written next to the export by
 * {@code JsonMeshExporter#export}) and stores one normalised {@code {u, v}} pair per
 * <b>shared</b> vertex in {@code "uvVertices"}. The loader expands them to the per-corner
 * layout ({@link MeshExport#uvs}) so renderers can sample the texture instead of the
 * per-corner palette colours ({@link MeshExport#hasTexture()}). A {@code -1} component is
 * the editor's "unset" marker.
 *
 * <p><b>Attachments (version 5).</b> The top-level {@code "stepVertices"} array lists shared
 * vertex indices whose frame transitions must not be blended (attachment geometry). Each
 * animation may carry {@code "attachmentSteps"} (one boolean per baked frame) marking the frames
 * where the effective attachment state changes; {@link MeshExport#animationStepFrames} exposes
 * them for the pose fallback, while {@link SkinExportParser} stores them on every
 * {@link MeshSkinClip}. A missing array means "no attachments / no switches".
 *
 * <p><b>Keyframe times.</b> Each animation may carry {@code "frameTimes"} (seconds per authored
 * frame) and {@code "fps"}; missing times fall back to the uniform {@code i / fps} grid. Because
 * zero-length intervals are dropped (see below), the times kept for the surviving poses are stored
 * on {@link MeshExport#animationFrameTimes} — one entry per animation, aligned 1:1 with
 * {@link BlendableMesh#poseIndex}. {@link MeshAnimationClip} builds its clips from exactly that
 * map, so the blend player needs no JSON access at all.
 *
 * <p><b>Positions are deltas, not snapshots.</b> Export version ≥ 2 stores every frame's
 * positions as {@code offsets} relative to the top-level {@code vertices} (which hold the mesh's
 * <em>default pose</em>): {@code absoluteVertex[i] = vertices[i] + offsets[i]} for x, y <em>and</em>
 * z. Complying loaders reconstruct the absolute pose. For backwards compatibility, frames with an
 * explicit absolute {@code vertices} list (legacy pre-version-2 format) are also
 * accepted, as are frames without any position data (they equal the default pose).
 * A missing {@code z} is treated as {@code 0}.
 *
 * <h3>What the loader produces</h3>
 * <ul>
 *   <li>A {@link ColorPalette} from {@code colors}.</li>
 *   <li>An <b>expanded</b> topology from {@code objects}-&gt;triangles. Because the same shared
 *       vertex may carry <em>different</em> colour indexes in different triangles, every
 *       triangle-corner becomes its own vertex (with its own colour index). This lets each
 *       triangle keep its corners' colours without bleeding into neighbours.</li>
 *   <li>One {@link BlendableMesh} <em>per pose</em>: the rest pose (top-level {@code vertices})
 *       and every animation frame. All poses share the same expanded topology &amp; colour
 *       indexes – only positions differ, so colours are identical across frames.</li>
 * </ul>
 *
 * <p><b>One pose per baked frame.</b> Two frames that share a keyframe time are a zero-length
 * interval: {@link SkinExportParser} keeps only the later pose's matrices, so the loader drops the
 * superseded pose as well and renumbers the remaining ones. That keeps the pose list index-aligned
 * with {@link MeshExport#skinClips} — the per-frame colour overrides and
 * {@code com.jb.rts.mesh.vat.VatVertexOffsetBaker}'s hand-animated vertices rely on it.
 *
 * <p><b>Pose naming.</b> Every pose is named {@code <export name>_<animation name>_<index>}
 * (the default pose is {@code <export name>_rest_0}, see {@link #REST_POSE_NAME}), but the name
 * string is an <em>identifier</em> only: {@link BlendableMesh#prefix()},
 * {@link BlendableMesh#poseName()} and {@link BlendableMesh#poseIndex()} are stored as fields and
 * handed to the pose explicitly. They are never re-parsed from the name, so an animation name that
 * itself contains {@code '_'} (e.g. {@code "walk_l"}) survives loading unchanged — which is what
 * keeps {@code walk_l} and {@code run_l} two separate animations for the clip tooling and the
 * player's state machine.
 *
 * <p><b>Damaged input:</b> triangles whose vertex indexes fall outside the {@code vertices}
 * array are skipped instead of aborting the load — they cannot be drawn anyway and the
 * mesheditor's own renderer ignores them as well. The count is exposed as
 * {@link MeshExport#skippedTriangles}.
 *
 * <p><b>Pattern motifs are not geometry.</b> An export may mark whole objects as <em>motifs</em>
 * — the artwork an authored surface pattern paints (a feather, a badge, fur tufts). Such an
 * object declares {@code "motif": true}, or its {@code "id"} is named by a version-12
 * {@code pattern.layers[*].motif.objectId}. That artwork is already baked into
 * {@code patterns_atlas.png} and is painted by the pattern shaders, so the loader leaves its
 * triangles out of the expanded topology: drawing them as well would show the motif twice (as
 * flat, untextured geometry) and would stretch the bounds/hitboxes a game derives from
 * {@link MeshExport#meshes}. The per-corner tables the export writes over <b>every</b> triangle
 * (skin influences, per-frame colour overrides) are compacted through the same mapping, so the
 * remaining vertices stay aligned; {@link MeshExport#excludedMotifTriangles} reports how many
 * triangles were left out.
 *
 * <p><b>Bones are not ignored.</b> A version&nbsp;4 {@code "skin"} block (or the legacy
 * version&nbsp;2/3 top-level {@code "bones"} weights plus per-frame centre/direction keyframes) is
 * parsed by {@link SkinExportParser} into a {@link MeshSkin} and one {@link MeshSkinClip} per
 * animation. {@link MeshExport#skin} and {@link MeshExport#skinClips} expose them for GPU skinning
 * ({@code VatSkinBaker}), while {@link MeshExport#meshes} still holds the per-frame pose
 * snapshots used by the
 * CPU blend renderer and by the bone-less pose bake ({@code VatPoseBaker}).
 */
public final class MeshExportLoader {

    /**
     * Pose name of the export's default pose (top-level {@code vertices}). The player and the
     * clip tooling recognise it by this name, so it must stay {@code "rest"}.
     */
    public static final String REST_POSE_NAME = "rest";

    private MeshExportLoader() {}

    /** Reads and parses {@code file}. */
    public static MeshExport load(FileHandle file) {
        return loadFromString(file.readString());
    }

    /** Parses an export document from its raw JSON text. */
    public static MeshExport loadFromString(String json) {
        return load(new JsonReader().parse(json));
    }

    /** Parses an already-parsed JSON document. */
    public static MeshExport load(JsonValue root) {
        String name = root.has("name") ? root.getString("name") : "mesh";
        // Measurement unit written by the exporter; unspecified/blank defaults to millimetres.
        String measurement = (root.has("measurement") && !root.getString("measurement").isBlank())
            ? root.getString("measurement").trim()
            : "mm";
        // Orientation of the y values. The mesheditor's exporter writes cartesian y-up data by
        // default and marks it with "yUp"; only exports that kept the editor's y-down screen
        // space declare "yUp": false. Files without the flag are assumed to be y-up (see the
        // class documentation) — they must not be mirrored a second time.
        boolean yUp = root.getBoolean("yUp", true);

        // Model texture (version 6): bare file name next to the export file. Missing/blank
        // means "no texture" and the per-corner colours are drawn exactly as before.
        String textureFile = root.has("textureFile") ? root.getString("textureFile", "").trim() : "";
        if (textureFile.isEmpty()) textureFile = null;

        ColorPalette palette = ColorPalette.fromJson(root.get("colors"));

        // ---- default pose (top-level vertices, x/y/z) ----
        JsonValue vertArray = root.get("vertices");
        int    sharedCount = vertArray != null ? vertArray.size : -1;
        float[] defaultPos = vertArray != null ? parsePositions(vertArray) : new float[0];

        // ---- expanded topology (per triangle-corner: shared vertex ref + colour index) ----
        // Objects the export baked into the pattern atlas are skipped here (see the class
        // documentation): their artwork is painted by the pattern shaders, not drawn as geometry.
        Set<String> motifObjectIds = readMotifObjectIds(root.get("pattern"));
        List<Short> sharedRefs = new ArrayList<>();
        Topology topology = buildTopology(root, palette, sharedRefs, sharedCount, motifObjectIds);
        int      e        = topology.expandedVertices();

        // Files without a top-level "vertices" list (e.g. the exporter's
        // include-vertices = off option) fall back to the highest referenced shared vertex —
        // motif objects included, so their shared vertices stay addressable by the frame tables.
        if (sharedCount < 0) {
            sharedCount = topology.sourceVertexSpan();
        }
        if (defaultPos.length != sharedCount * BlendableMesh.POSITION_FLOATS) {
            defaultPos = zeroPositions(sharedCount);
        }

        short[] indices      = new short[e];
        for (int i = 0; i < e; i++) indices[i] = (short) i;

        int[] colorIndices = topology.colorIndices();

        // ---- expanded default positions (base/rest pose, shared by every frame) ----
        float[] expandedDefaultPos = expandPositions(defaultPos, sharedRefs);

        // ---- poses ----
        List<BlendableMesh> meshes = new ArrayList<>();

        // Rest pose = the default pose with zero offsets.
        // The prefix/poseName/poseIndex are passed explicitly (never re-parsed from the name
        // string): "<prefix>_<poseName>_<poseIndex>" is an identifier only, and an animation
        // name that itself contains '_' (e.g. "walk_l") cannot be read back out of it — parsing
        // would silently merge "walk_l" and "run_l" into one pose group called "l".
        meshes.add(new BlendableMesh(name + "_" + REST_POSE_NAME + "_0",
            expandedDefaultPos, new float[expandedDefaultPos.length],
            colorIndices, indices, name, REST_POSE_NAME, 0));

        // Animation frames (deltas over the default pose, or legacy absolute vertices).
        JsonValue anims = root.get("animations");
        java.util.Map<String, boolean[]> animationStepFrames = new java.util.LinkedHashMap<>();
        // Deduplicated keyframe times per animation, 1:1 with the kept poses below. Handed to
        // MeshExport so MeshAnimationClip can be built without re-reading the JSON.
        java.util.Map<String, float[]> animationFrameTimes = new java.util.LinkedHashMap<>();
        java.util.Map<String, Float> animationFps = new java.util.LinkedHashMap<>();
        // Per-animation "looping" flag, honored verbatim by both playback paths (see
        // MeshExport#animationLooping). Bone-less exports keep it here; skinned clips keep the same
        // value on MeshSkinClip.looping. It is an author property, never inferred from the name.
        java.util.Map<String, Boolean> animationLooping = new java.util.LinkedHashMap<>();
        if (anims != null) {
            int animIndex = 0;
            for (JsonValue anim = anims.child; anim != null; anim = anim.next, animIndex++) {
                String animName = anim.has("name") ? anim.getString("name") : ("anim" + animIndex);
                JsonValue frames = anim.get("frames");
                if (frames == null) continue;
                boolean[] rawSteps = readAttachmentSteps(anim.get("attachmentSteps"), frames.size);
                java.util.List<Boolean> keptSteps = new ArrayList<>();
                // Zero-length keyframe intervals (two poses sharing a time) are merged by
                // SkinExportParser: the later pose wins. The same pose has to be dropped here,
                // otherwise the pose list and the baked clip would drift apart and consumers that
                // pair them by index (per-frame colours, hand-animated vertices — see
                // VatVertexOffsetBaker) would apply every later frame's data to the wrong pose.
                float fps = anim.getFloat("fps", SkinExportParser.DEFAULT_FPS);
                // The export's own looping property (default: does not loop).
                boolean looping = anim.getBoolean("looping", false);
                float[] times = SkinExportParser.readTimes(anim.get("frameTimes"), frames.size, fps);
                java.util.List<Float> keptTimes = new ArrayList<>(frames.size);
                int frameIndex = 0;
                int keptIndex = 0;
                for (JsonValue frame = frames.child; frame != null; frame = frame.next, frameIndex++) {
                    if (frameIndex + 1 < frames.size
                            && times[frameIndex + 1] <= times[frameIndex]
                                + SkinExportParser.TIME_EPSILON) {
                        // Superseded pose: its attachment switch (if any) happens at
                        // the same instant, so keep it on the surviving frame.
                        if (rawSteps != null && frameIndex < rawSteps.length && rawSteps[frameIndex]
                                && !keptSteps.isEmpty()) {
                            keptSteps.set(keptSteps.size() - 1, true);
                        }
                        continue;
                    }
                    float[] sharedOffs = sharedPoseOffsets(frame, defaultPos, sharedCount);
                    float[] expandedOffs = expandPositions(sharedOffs, sharedRefs);
                    // Per-frame colour-index overrides (version 3+). When absent,
                    // the frame uses the mesh default colours (shared across all poses).
                    int[] frameColors = collectFrameColors(frame, colorIndices, e,
                        topology.sourceExpandedVertices(), topology.keptSourceIndex());
                    // Explicit pose fields (see the rest pose above): the animation name may
                    // contain '_' and must survive as a whole, otherwise the poses of two
                    // animations would end up in one group.
                    meshes.add(new BlendableMesh(name + "_" + animName + "_" + keptIndex,
                        expandedDefaultPos, expandedOffs,
                        frameColors, indices, name, animName, keptIndex));
                    keptSteps.add(rawSteps != null && frameIndex < rawSteps.length
                        && rawSteps[frameIndex]);
                    keptTimes.add(times[frameIndex]);
                    keptIndex++;
                }
                if (!keptTimes.isEmpty()) {
                    float[] frameTimes = new float[keptTimes.size()];
                    for (int i = 0; i < frameTimes.length; i++) frameTimes[i] = keptTimes.get(i);
                    animationFrameTimes.put(animName, frameTimes);
                    animationFps.put(animName, fps);
                    animationLooping.put(animName, looping);
                }
                if (keptSteps.stream().anyMatch(Boolean::booleanValue)) {
                    boolean[] steps = new boolean[keptSteps.size()];
                    for (int i = 0; i < steps.length; i++) steps[i] = keptSteps.get(i);
                    animationStepFrames.put(animName, steps);
                }
            }
        }

        // ---- skin (bones + weights + baked matrices), null for bone-less exports ----
        // The skin tables are written over every expanded corner of the file, motif objects
        // included, so they are compacted through the topology's kept-index map here.
        SkinExportParser.Parsed skin = SkinExportParser.parse(root, sharedRefs, sharedCount, e,
            topology.sourceExpandedVertices(), topology.keptSourceIndex());

        return new MeshExport(name, measurement, yUp, palette, meshes,
            skin != null ? skin.skin() : null,
            skin != null ? skin.clips() : List.of(),
            sharedCount, topology.skippedTriangles(), topology.excludedMotifTriangles(),
            readStepVertices(root, sharedRefs, sharedCount, e),
            animationStepFrames,
            animationFrameTimes,
            animationFps,
            animationLooping,
            textureFile,
            readUvs(root, sharedRefs, sharedCount, e),
            PatternSetInfo.fromJson(root.get("pattern")),
            readPatternUvs(root, sharedRefs, sharedCount, e),
            readPatternLocalUvs(root, sharedRefs, sharedCount, e),
            readPatternFlow(root, sharedRefs, sharedCount, e));
    }

    /**
     * Reads {@code animations[].attachmentSteps} (one boolean per authored frame).
     * Returns {@code null} when the array is absent or does not match the frame count.
     */
    private static boolean[] readAttachmentSteps(JsonValue node, int frameCount) {
        if (node == null || node.size != frameCount) return null;
        boolean[] steps = new boolean[frameCount];
        boolean any = false;
        for (int i = 0; i < frameCount; i++) {
            steps[i] = node.get(i).asBoolean();
            any |= steps[i];
        }
        return any ? steps : null;
    }

    /**
     * Expands the export's {@code "stepVertices"} (shared vertex indices of
     * attachment geometry) to the per-corner vertex layout the renderers use.
     * Missing array → empty mask (ordinary meshes pay nothing).
     */
    private static boolean[] readStepVertices(JsonValue root, List<Short> sharedRefs,
                                              int sharedCount, int expandedCount) {
        JsonValue node = root.get("stepVertices");
        if (node == null || node.size == 0) return new boolean[0];
        boolean[] shared = new boolean[Math.max(sharedCount, 0)];
        for (JsonValue value = node.child; value != null; value = value.next) {
            int index = value.asInt();
            if (index >= 0 && index < shared.length) {
                shared[index] = true;
            }
        }
        boolean[] expanded = new boolean[expandedCount];
        for (int i = 0; i < expandedCount && i < sharedRefs.size(); i++) {
            int source = sharedRefs.get(i);
            expanded[i] = source >= 0 && source < shared.length && shared[source];
        }
        return expanded;
    }

    /**
     * Expands the export's {@code "uvVertices"} array (one {@code {u, v}} pair per
     * <em>shared</em> vertex, version 6) to the per-corner vertex layout the renderers use.
     * A missing/empty array means "no texture coordinates" and returns an empty array, so
     * ordinary meshes pay nothing. A present array must match the shared vertex count —
     * silently misaligning UVs would paint a garbage texture.
     */
    private static float[] readUvs(JsonValue root, List<Short> sharedRefs,
                                   int sharedCount, int expandedCount) {
        JsonValue node = root.get("uvVertices");
        if (node == null || node.size == 0) return new float[0];
        requireSize(node, sharedCount, "uvVertices");
        float[] shared = new float[sharedCount * MeshExport.UV_FLOATS];
        for (int i = 0; i < sharedCount; i++) {
            JsonValue uv = node.get(i);
            shared[i * 2]     = uv.getFloat("u", -1f);
            shared[i * 2 + 1] = uv.getFloat("v", -1f);
        }
        float[] expanded = new float[expandedCount * MeshExport.UV_FLOATS];
        for (int i = 0; i < expandedCount; i++) {
            int source = sharedRefs.get(i);
            expanded[i * 2]     = shared[source * 2];
            expanded[i * 2 + 1] = shared[source * 2 + 1];
        }
        return expanded;
    }

    /**
     * Expands the version-12 {@code "patternUv"} array (one {@code {u, v}} pair per
     * <em>shared</em> vertex) to the per-corner layout. Missing/empty means no pattern; a present
     * array must match the shared vertex count.
     */
    private static float[] readPatternUvs(JsonValue root, List<Short> sharedRefs,
                                          int sharedCount, int expandedCount) {
        JsonValue node = root.get("patternUv");
        if (node == null || node.size == 0) return new float[0];
        requireSize(node, sharedCount, "patternUv");
        float[] shared = new float[sharedCount * MeshExport.PATTERN_UV_FLOATS];
        for (int i = 0; i < sharedCount; i++) {
            JsonValue uv = node.get(i);
            shared[i * 2]     = uv.getFloat("u", 0f);
            shared[i * 2 + 1] = uv.getFloat("v", 0f);
        }
        float[] expanded = new float[expandedCount * MeshExport.PATTERN_UV_FLOATS];
        for (int i = 0; i < expandedCount; i++) {
            int source = sharedRefs.get(i);
            expanded[i * 2]     = shared[source * 2];
            expanded[i * 2 + 1] = shared[source * 2 + 1];
        }
        return expanded;
    }

    /**
     * Expands the version-14 {@code "patternFlow"} array (one index per <em>shared</em> vertex) to
     * the per-corner layout. Missing/empty means a v12/v13 export; a present array must match the
     * shared vertex count.
     */
    private static float[] readPatternFlow(JsonValue root, List<Short> sharedRefs,
                                           int sharedCount, int expandedCount) {
        JsonValue node = root.get("patternFlow");
        if (node == null || node.size == 0) return new float[0];
        requireSize(node, sharedCount, "patternFlow");
        float[] shared = new float[sharedCount * MeshExport.PATTERN_FLOW_FLOATS];
        for (int i = 0; i < sharedCount; i++) {
            shared[i] = node.get(i).asFloat();
        }
        float[] expanded = new float[expandedCount * MeshExport.PATTERN_FLOW_FLOATS];
        for (int i = 0; i < expandedCount; i++) {
            int source = sharedRefs.get(i);
            expanded[i] = shared[source];
        }
        return expanded;
    }

    /**
     * Expands the additive v12 {@code "patternLocalUv"} array (one island-local {@code {u, v}}
     * pair per <em>shared</em> vertex) to the per-corner layout. Missing/empty means a legacy
     * export; planar layers then fall back to the packed UV.
     */
    private static float[] readPatternLocalUvs(JsonValue root, List<Short> sharedRefs,
                                               int sharedCount, int expandedCount) {
        JsonValue node = root.get("patternLocalUv");
        if (node == null || node.size == 0) return new float[0];
        requireSize(node, sharedCount, "patternLocalUv");
        float[] shared = new float[sharedCount * MeshExport.PATTERN_LOCAL_UV_FLOATS];
        for (int i = 0; i < sharedCount; i++) {
            JsonValue uv = node.get(i);
            shared[i * 2]     = uv.getFloat("u", 0f);
            shared[i * 2 + 1] = uv.getFloat("v", 0f);
        }
        float[] expanded = new float[expandedCount * MeshExport.PATTERN_LOCAL_UV_FLOATS];
        for (int i = 0; i < expandedCount; i++) {
            int source = sharedRefs.get(i);
            expanded[i * 2]     = shared[source * 2];
            expanded[i * 2 + 1] = shared[source * 2 + 1];
        }
        return expanded;
    }

    /**
     * Reads the object ids that version-12 {@code pattern.layers[*].motif.objectId} fields point
     * at. Such an object is the drawing a layer paints, already baked into
     * {@code patterns_atlas.png}; see the class documentation. Missing/blank ids are ignored, and
     * a document without a {@code pattern} block returns an empty set (ordinary meshes pay
     * nothing).
     */
    private static Set<String> readMotifObjectIds(JsonValue pattern) {
        if (pattern == null) return Set.of();
        JsonValue layers = pattern.get("layers");
        if (layers == null) return Set.of();
        Set<String> ids = null;
        for (JsonValue layer = layers.child; layer != null; layer = layer.next) {
            JsonValue motif = layer.get("motif");
            if (motif == null || !motif.isObject()) continue;
            JsonValue objectId = motif.get("objectId");
            if (objectId == null || !(objectId.isString() || objectId.isNumber())) continue;
            String id = objectId.asString();
            if (id.isEmpty()) continue;
            if (ids == null) ids = new LinkedHashSet<>();
            ids.add(id);
        }
        return ids != null ? ids : Set.of();
    }

    /**
     * True when {@code obj} is a pattern <b>motif</b>: either the object declares
     * {@code "motif": true}, or its {@code "id"} is referenced by a layer's
     * {@code motif.objectId}. Such an object is painted by the pattern shaders from the baked
     * atlas, so its triangles must not become render geometry (see the class documentation).
     */
    private static boolean isMotifObject(JsonValue obj, Set<String> motifObjectIds) {
        JsonValue motif = obj.get("motif");
        // Guard the type: "motif" is an object on some exports (the layer side uses it as one).
        if (motif != null && motif.isBoolean() && motif.asBoolean()) return true;
        if (motifObjectIds.isEmpty()) return false;
        JsonValue id = obj.get("id");
        return id != null && (id.isString() || id.isNumber())
            && motifObjectIds.contains(id.asString());
    }

    /**
     * Builds the expanded topology in one pass: appends one {@code sharedVertexIndex} per kept
     * triangle-corner into {@code refs}, collects the matching colour indexes and records where
     * every kept corner came from in the export's own (motif-included) corner order.
     *
     * <p>Triangles of a pattern <b>motif</b> object are <b>left out</b> — their artwork is baked
     * into {@code patterns_atlas.png} (see the class documentation). Triangles that reference a
     * vertex outside the export's {@code vertices} array are <b>skipped</b> (they cannot
     * contribute geometry); the mesheditor's renderer ignores such leftovers too. Both counts are
     * reported through the returned record.
     *
     * @param sharedCount number of entries in the export's {@code vertices} array, or a negative
     *                    value when the export has no vertex table (nothing to validate against)
     * @return the kept vertex/corner counts, the colour indexes in the same order, the corner map
     *         and both skip counts
     */
    private static Topology buildTopology(JsonValue root, ColorPalette palette, List<Short> refs,
                                          int sharedCount, Set<String> motifObjectIds) {
        JsonValue objects = root.get("objects");
        if (objects == null) {
            throw new IllegalArgumentException("Export must contain an \"objects\" array.");
        }
        IntArray colors     = new IntArray();
        IntArray keptSource = new IntArray();
        // Corners of *every* object in document order, motif objects included. The export writes
        // its per-corner tables (skin influences, per-frame colours) over exactly this sequence.
        int sourceExpanded = 0;
        // Highest shared vertex any triangle references, motif objects included — the fallback
        // vertex count for exports whose top-level "vertices" array is missing.
        int sourceVertexSpan = 0;
        int motifTriangles = 0;
        int skipped = 0;
        for (JsonValue obj = objects.child; obj != null; obj = obj.next) {
            JsonValue tris = obj.get("triangles");
            if (tris == null) continue;
            boolean motif = isMotifObject(obj, motifObjectIds);
            for (JsonValue tri = tris.child; tri != null; tri = tri.next) {
                JsonValue tverts = tri.get("vertices");
                JsonValue tcols  = tri.get("colors");
                if (tverts == null || tverts.size != 3) {
                    throw new IllegalArgumentException(
                        "Each triangle needs a \"vertices\" array of exactly 3 indexes.");
                }
                if (tcols == null || tcols.size != 3) {
                    throw new IllegalArgumentException(
                        "Each triangle needs a \"colors\" array of exactly 3 colour indexes.");
                }
                if (!hasValidVertexIndices(tverts, sharedCount)) {
                    skipped++;
                    continue;
                }
                for (int c = 0; c < 3; c++) {
                    int sharedIdx = tverts.getInt(c);
                    sourceVertexSpan = Math.max(sourceVertexSpan, sharedIdx + 1);
                    int colIdx = tcols.getInt(c);
                    validateColor(palette, colIdx);
                    if (motif) continue;
                    refs.add((short) sharedIdx);
                    colors.add(colIdx);
                    keptSource.add(sourceExpanded + c);
                }
                sourceExpanded += 3;
                if (motif) motifTriangles++;
            }
        }
        if (refs.isEmpty()) {
            if (motifTriangles > 0 && skipped == 0) {
                throw new IllegalArgumentException("Export contains only pattern-motif triangles;"
                    + " the visible mesh would be empty.");
            }
            throw new IllegalArgumentException(skipped == 0
                ? "Export contains no triangles."
                : "Export contains no usable triangles (all " + skipped
                    + " reference non-existent vertices).");
        }
        return new Topology(refs.size(), sourceExpanded, sourceVertexSpan, colors.toArray(),
            keptSource.toArray(), motifTriangles, skipped);
    }

    /**
     * Returns {@code true} when all three vertex indexes of a triangle are non-negative and
     * (if known) lie inside the export's shared vertex table.
     *
     * @param tverts    the triangle's {@code vertices} array (exactly 3 entries)
     * @param sharedCount number of shared vertices, or a negative value when unknown
     */
    private static boolean hasValidVertexIndices(JsonValue tverts, int sharedCount) {
        for (int c = 0; c < 3; c++) {
            int idx = tverts.getInt(c);
            if (idx < 0) return false;
            if (sharedCount >= 0 && idx >= sharedCount) return false;
        }
        return true;
    }

    /**
     * Result of {@link #buildTopology}.
     *
     * @param expandedVertices        kept triangle corners (the new, motif-free vertex count)
     * @param sourceExpandedVertices  corners of <b>every</b> object, motif objects included — the
     *                                layout the export's own per-corner tables use
     * @param sourceVertexSpan        highest referenced shared vertex + 1 over every object
     *                                (motifs included); the vertex-count fallback for exports
     *                                without a top-level {@code vertices} array
     * @param colorIndices            one colour index per kept corner
     * @param keptSourceIndex         kept corner → source corner index (identity when the export
     *                                has no motif objects)
     * @param excludedMotifTriangles  triangles left out because they belong to a pattern motif
     * @param skippedTriangles        triangles left out because they reference missing vertices
     */
    private record Topology(int expandedVertices, int sourceExpandedVertices,
                            int sourceVertexSpan, int[] colorIndices,
                            int[] keptSourceIndex, int excludedMotifTriangles,
                            int skippedTriangles) {}

    /**
     * Reads per-frame colour-index overrides from a frame JSON node.
     * When the frame has no {@code "colors"} array, returns the {@code defaultColors}
     * array unchanged (the frame uses the mesh-default topology colours).
     *
     * <p>The override table is written over <b>every</b> expanded corner of the export (motif
     * objects included), so an array of {@code sourceExpected} entries is compacted through
     * {@code keptSourceIndex} — otherwise every vertex after a dropped motif would take its
     * neighbour's colour.
     *
     * @param frame           the animation frame JSON object
     * @param defaultColors   the mesh's default colour indices (fallback)
     * @param expected        number of kept expanded vertices
     * @param sourceExpected  number of corners of every object, motif objects included
     * @param keptSourceIndex kept corner → source corner index
     * @return either {@code defaultColors} or a newly allocated override array
     */
    private static int[] collectFrameColors(JsonValue frame, int[] defaultColors, int expected,
                                            int sourceExpected, int[] keptSourceIndex) {
        JsonValue frameCols = frame.get("colors");
        if (frameCols == null) {
            return defaultColors;
        }
        int[] colors = new int[expected];
        if (frameCols.size == expected) {
            for (int i = 0; i < expected; i++) colors[i] = frameCols.getInt(i);
            return colors;
        }
        if (frameCols.size != sourceExpected) {
            throw new IllegalArgumentException(
                "Frame \"colors\" array size (" + frameCols.size
                + ") must match expanded vertex count (" + expected + ").");
        }
        for (int i = 0; i < expected; i++) colors[i] = frameCols.getInt(keptSourceIndex[i]);
        return colors;
    }

    private static void validateColor(ColorPalette palette, int colIdx) {
        if (palette.size() == 0) {
            throw new IllegalArgumentException(
                "Export references colour indexes but defines no \"colors\" palette.");
        }
        if (colIdx < 0 || colIdx >= palette.size()) {
            throw new IllegalArgumentException(
                "Colour index " + colIdx + " out of range [0," + palette.size()
                + ") of the exported palette.");
        }
    }

    // -----------------------------------------------------------------------
    // Pose building
    // -----------------------------------------------------------------------

    /** Maps shared vertex positions through the expansion refs into per-vertex arrays. */
    private static float[] expandPositions(float[] sharedPos, List<Short> sharedRefs) {
        int e = sharedRefs.size();
        float[] positions = new float[e * BlendableMesh.POSITION_FLOATS];
        for (int i = 0; i < e; i++) {
            int s = sharedRefs.get(i).shortValue();
            positions[i * 3]     = sharedPos[s * 3];
            positions[i * 3 + 1] = sharedPos[s * 3 + 1];
            positions[i * 3 + 2] = sharedPos[s * 3 + 2];
        }
        return positions;
    }

    /**
     * Extracts the per-vertex <b>offsets</b> (deltas) for one animation frame. Three cases are
     * supported:
     * <ul>
     *   <li>{@code offsets} present (current format): plain per-vertex increments.</li>
     *   <li>{@code vertices} present (legacy format): absolute positions minus the default pose.</li>
     *   <li>neither present: the frame equals the default pose (zero offsets).</li>
     * </ul>
     */
    private static float[] sharedPoseOffsets(JsonValue frame, float[] defaultPos, int sharedCount) {
        JsonValue offs = frame.get("offsets");
        if (offs != null) {
            requireSize(offs, sharedCount, "offsets");
            float[] offsets = new float[sharedCount * BlendableMesh.POSITION_FLOATS];
            for (int i = 0; i < sharedCount; i++) {
                JsonValue o = offs.get(i);
                int oi = i * 3;
                offsets[oi]     = o.getFloat("x", 0f);
                offsets[oi + 1] = o.getFloat("y", 0f);
                offsets[oi + 2] = o.getFloat("z", 0f);
            }
            return offsets;
        }
        JsonValue verts = frame.get("vertices");
        if (verts != null) {
            requireSize(verts, sharedCount, "vertices");
            float[] abs = parsePositions(verts);
            float[] offsets = new float[sharedCount * BlendableMesh.POSITION_FLOATS];
            for (int i = 0; i < sharedCount; i++) {
                int oi = i * 3;
                offsets[oi]     = abs[oi]     - defaultPos[oi];
                offsets[oi + 1] = abs[oi + 1] - defaultPos[oi + 1];
                offsets[oi + 2] = abs[oi + 2] - defaultPos[oi + 2];
            }
            return offsets;
        }
        return new float[sharedCount * BlendableMesh.POSITION_FLOATS];
    }

    /** Parses an absolute {@code [{x,y,z}, …]} array into {@code [x,y,z,…]} floats. */
    private static float[] parsePositions(JsonValue arr) {
        int n = arr.size;
        float[] pos = new float[n * BlendableMesh.POSITION_FLOATS];
        for (int i = 0; i < n; i++) {
            JsonValue v = arr.get(i);
            pos[i * 3]     = v.getFloat("x", 0f);
            pos[i * 3 + 1] = v.getFloat("y", 0f);
            pos[i * 3 + 2] = v.has("z") ? v.getFloat("z") : 0f;
        }
        return pos;
    }

    private static float[] zeroPositions(int sharedCount) {
        return new float[sharedCount * BlendableMesh.POSITION_FLOATS];
    }

    private static void requireSize(JsonValue arr, int sharedCount, String field) {
        if (arr.size != sharedCount) {
            throw new IllegalArgumentException(
                "Animation frame " + field + " count (" + arr.size
                + ") must match the export's shared vertex count (" + sharedCount + ").");
        }
    }
}
