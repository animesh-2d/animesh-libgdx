package com.jb.rts.player;

import com.jb.rts.mesh.blend.BlendableMesh;
import com.jb.rts.mesh.blend.MeshExport;
import com.jb.rts.mesh.blend.MeshExportLoader;
import com.jb.rts.mesh.blend.MeshSkin;
import com.jb.rts.mesh.blend.MeshSkinClip;
import com.jb.rts.mesh.vat.VatVertexOffsetBaker;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Decides <b>per animation group</b> how one export is baked — without touching OpenGL, so the
 * decision can be tested headlessly.
 *
 * <h3>Why this exists</h3>
 * The player used to choose one path for the whole export: as soon as a single group had no usable
 * skin clip, every animation was baked through {@link com.jb.rts.mesh.vat.VatPoseBaker} and all
 * blending was lost. A skinned export with one odd animation therefore paid the pose path's
 * {@code vertexCount} matrix rows for <em>all</em> of its clips. This plan keeps the decision
 * local to the group:
 *
 * <ul>
 *   <li>{@link Kind#SKINNED} — the group has a clip that
 *       {@link VatVertexOffsetBaker#isAlignable can be aligned} with its poses. All such groups
 *       share the export's one widened skin ({@link VatVertexOffsetBaker#bakeAll}) and can be
 *       blended.</li>
 *   <li>{@link Kind#REST} — the skinned export's {@code rest} pose: one identity frame on the
 *       shared skin. It is the bind pose, not an authored animation: the player never lists it
 *       (see {@link Group#bindPose()}), it only keeps the default pose available for blending.</li>
 *   <li>{@link Kind#POSE} — everything else (bone-less export, missing clip, unalignable clip);
 *       baked on its own through {@link com.jb.rts.mesh.vat.VatPoseBaker}, no blending.</li>
 * </ul>
 *
 * <p>{@link MeshClipLoader} performs the bakes this plan describes. If the <em>shared</em> skin
 * bake fails anyway, {@link #withoutSkinned(String)} demotes exactly the skinned groups to
 * {@link Kind#POSE} — the rest group keeps its cheap identity animation, and groups that were
 * already pose-baked are untouched.</p>
 */
final class ClipBakePlan {

    /** How one animation group is baked. */
    enum Kind {
        /** Shared-skin bake ({@link com.jb.rts.mesh.vat.VatSkinBaker}); blendable. */
        SKINNED,
        /** One-frame identity clip on the shared skin (the export's {@code rest} pose). */
        REST,
        /** Per-group {@link com.jb.rts.mesh.vat.VatPoseBaker} bake; not blendable. */
        POSE
    }

    /**
     * One animation group and its bake path.
     *
     * @param name   animation name (the pose group key)
     * @param frames the group's poses, in export order
     * @param kind   how the group is baked
     * @param clip   the group's skin clip, or {@code null} when it is not {@link Kind#SKINNED}
     * @param reason why the group is not skinned ({@code null} for skinned/rest groups)
     */
    record Group(String name, List<BlendableMesh> frames, Kind kind, MeshSkinClip clip,
                 String reason) {

        /**
         * True when this group is the export's <b>synthetic rest (bind) pose</b>, not an authored
         * animation: the skinned export's {@link Kind#REST} group, or the pose-path group named
         * {@code rest} ({@link MeshExportLoader#REST_POSE_NAME}) a bone-less export gets for its
         * default pose. {@link MeshClipLoader} marks such a clip {@code synthetic}, so the player
         * neither lists nor plays it, while the batch stays usable as a blend partner.
         */
        boolean bindPose() {
            return kind == Kind.REST || MeshExportLoader.REST_POSE_NAME.equals(name);
        }
    }

    private final List<Group> groups;
    private final List<Group> skinned;

    private ClipBakePlan(List<Group> groups) {
        this.groups = List.copyOf(groups);
        List<Group> skinnedGroups = new ArrayList<>();
        for (Group group : this.groups) {
            if (group.kind() == Kind.SKINNED) skinnedGroups.add(group);
        }
        this.skinned = List.copyOf(skinnedGroups);
    }

    /**
     * Plans every group of {@code export}.
     *
     * @param export the loaded export
     * @param byName the export's poses grouped by animation name (see
     *               {@code MeshClipLoader.groupPoses})
     */
    static ClipBakePlan of(MeshExport export, Map<String, List<BlendableMesh>> byName) {
        if (export.skin == null) {
            List<Group> groups = new ArrayList<>(byName.size());
            for (Map.Entry<String, List<BlendableMesh>> entry : byName.entrySet()) {
                groups.add(new Group(entry.getKey(), entry.getValue(), Kind.POSE, null,
                    "the export has no skin"));
            }
            return new ClipBakePlan(groups);
        }
        BlendableMesh bindPose = export.meshes.isEmpty() ? null : export.meshes.get(0);
        return decide(export.skin, export.skinClips, bindPose, byName);
    }

    /**
     * GL-free core of {@link #of(MeshExport, Map)}: decides the path of every group from the skin,
     * its clips and the bind pose. Package-private so tests can supply a mismatch the JSON loader
     * currently never produces.
     *
     * @param skin     the export's skin (non-{@code null})
     * @param clips    the export's baked clips (may be {@code null}/empty)
     * @param bindPose the first export pose the skin binds to, or {@code null}
     * @param byName   poses grouped by animation name
     */
    static ClipBakePlan decide(MeshSkin skin, List<MeshSkinClip> clips, BlendableMesh bindPose,
                               Map<String, List<BlendableMesh>> byName) {
        List<Group> groups = new ArrayList<>(byName.size());
        for (Map.Entry<String, List<BlendableMesh>> entry : byName.entrySet()) {
            String name = entry.getKey();
            List<BlendableMesh> frames = entry.getValue();
            MeshSkinClip clip = clipNamed(clips, name);
            if (clip == null) {
                if (bindPose != null && MeshExportLoader.REST_POSE_NAME.equals(name)) {
                    groups.add(new Group(name, frames, Kind.REST, null, null));
                } else {
                    groups.add(new Group(name, frames, Kind.POSE, null,
                        "the export has no skin clip named '" + name + "'"));
                }
            } else if (VatVertexOffsetBaker.isAlignable(bindPose, skin, clip, frames)) {
                groups.add(new Group(name, frames, Kind.SKINNED, clip, null));
            } else {
                groups.add(new Group(name, frames, Kind.POSE, null,
                    "its clip (" + clip.frameCount + " frames) cannot be aligned with the "
                        + frames.size() + " exported pose(s)"));
            }
        }
        return new ClipBakePlan(groups);
    }

    /** Every group, in export order. */
    List<Group> groups() {
        return groups;
    }

    /** The groups that share the export's skin, in export order. */
    List<Group> skinnedGroups() {
        return skinned;
    }

    /** True when at least one group can use the shared skin. */
    boolean hasSkinned() {
        return !skinned.isEmpty();
    }

    /**
     * Returns a copy in which every {@link Kind#SKINNED} group is demoted to {@link Kind#POSE}.
     * Used when {@link VatVertexOffsetBaker#bakeAll} fails even though every clip passed
     * {@link VatVertexOffsetBaker#isAlignable}: the shared skin cannot be built, so those groups
     * fall back individually. {@link Kind#REST} and existing {@link Kind#POSE} groups keep their
     * path.
     *
     * @param reason why the shared bake failed (logged by the caller)
     */
    ClipBakePlan withoutSkinned(String reason) {
        if (skinned.isEmpty()) return this;
        List<Group> demoted = new ArrayList<>(groups.size());
        for (Group group : groups) {
            demoted.add(group.kind() == Kind.SKINNED
                ? new Group(group.name(), group.frames(), Kind.POSE, null, reason)
                : group);
        }
        return new ClipBakePlan(demoted);
    }

    private static MeshSkinClip clipNamed(List<MeshSkinClip> clips, String name) {
        if (clips == null) return null;
        for (MeshSkinClip clip : clips) {
            if (clip.name.equals(name)) return clip;
        }
        return null;
    }
}

