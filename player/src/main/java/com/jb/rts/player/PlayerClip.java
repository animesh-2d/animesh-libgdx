package com.jb.rts.player;

import com.jb.rts.mesh.vat.VatAnimationData;
import com.jb.rts.mesh.vat.VatInstancedMesh;

import java.util.ArrayList;
import java.util.List;

/**
 * One clip of a loaded file: its name, frame count and the VAT batch that draws it.
 *
 * <p>Produced by {@link MeshClipLoader} and consumed by the mesh player, which draws
 * {@link #group} (or a {@link AnimationBlend} of two clips' groups) as one instanced draw call. The
 * batch is owned by the screen: whoever built the list must {@code dispose()} every
 * {@link #group} when another file is loaded.</p>
 *
 * <p>Clips of one export do not have to come from the same bake: {@link ClipBakePlan} keeps most
 * animations on the shared skin and pose-bakes only the odd ones. {@link AnimationBlend} therefore
 * mixes a pair only when their matrix rows mean the same thing.</p>
 *
 * <h3>The synthetic rest clip is kept, but never listed</h3>
 * <p>Every export carries its <b>default (bind) pose</b> as one extra pose group named {@code rest}
 * ({@code MeshExportLoader.REST_POSE_NAME}) — that is the geometry every frame's offsets are added
 * to, not an animation the artist authored. {@link MeshClipLoader} bakes it into a one-frame clip
 * flagged {@link #synthetic}. It stays in the loaded list on purpose: it shares the export's skin
 * and mesh, so {@link AnimationBlend} can crossfade it with any skinned clip, and a static export
 * (only a bind pose) still has something to draw. {@link #playable(List)} is what the player feeds
 * to its labels, paging and state machine, and it leaves the synthetic clip out — otherwise the
 * animation list shows a clip called {@code rest} that only ever holds the default position.</p>
 */
public final class PlayerClip {

    /** The animation name as the export wrote it. */
    public final String name;

    /** Number of frames in the clip. */
    public final int frameCount;

    /** The instanced batch that draws the clip, or {@code null} when the bake failed. */
    public final VatInstancedMesh group;

    /** Why the batch could not be built, or {@code null} when it was. */
    public final String error;

    /**
     * {@code true} when the clip is the export's <b>synthetic rest (bind) pose</b>, not an
     * animation the export declares. Such a clip is never listed or played — see
     * {@link #playable(List)}.
     */
    public final boolean synthetic;

    /** A clip of an authored animation ({@code synthetic == false}). */
    public PlayerClip(String name, int frameCount, VatInstancedMesh group, String error) {
        this(name, frameCount, group, error, false);
    }

    /**
     * @param name       the animation name
     * @param frameCount number of frames
     * @param group      the instanced batch, or {@code null} on failure
     * @param error      the failure message, or {@code null} on success
     * @param synthetic  {@code true} for the export's rest/bind pose, which no player lists
     */
    public PlayerClip(String name, int frameCount, VatInstancedMesh group, String error,
                      boolean synthetic) {
        this.name = name != null ? name : "";
        this.frameCount = frameCount;
        this.group = group;
        this.error = error;
        this.synthetic = synthetic;
    }

    /**
     * The clips of {@code clips} that are real animations, in the same order: everything except the
     * synthetic rest (bind) pose. GL-free, so the rule is testable without a window.
     *
     * @param clips the loaded clips (may be {@code null})
     * @return a new list of the playable clips, never {@code null}
     */
    public static List<PlayerClip> playable(List<PlayerClip> clips) {
        if (clips == null) return new ArrayList<>();
        List<PlayerClip> out = new ArrayList<>(clips.size());
        for (PlayerClip clip : clips) {
            if (clip != null && !clip.synthetic) out.add(clip);
        }
        return out;
    }

    /**
     * The clips a player lists, labels and feeds to its state machine: {@link #playable(List)}. A
     * file that carries nothing but its bind pose (a static export) keeps that clip as its single
     * entry, so the mesh still draws instead of leaving an empty window.
     *
     * @param clips the loaded clips (may be {@code null})
     * @return a new list, never {@code null}
     */
    public static List<PlayerClip> listed(List<PlayerClip> clips) {
        List<PlayerClip> playable = playable(clips);
        if (!playable.isEmpty() || clips == null) return playable;
        List<PlayerClip> fallback = new ArrayList<>(clips.size());
        for (PlayerClip clip : clips) {
            if (clip != null) fallback.add(clip);
        }
        return fallback;
    }

    /** True when the clip has a batch that can be drawn. */
    public boolean isPlayable() {
        return group != null;
    }

    /** The baked animation of the batch, or {@code null} when the bake failed. */
    public VatAnimationData animation() {
        return group != null ? group.animation() : null;
    }

    @Override
    public String toString() {
        return name + (synthetic ? " (bind pose)" : "") + " (" + frameCount + " frames"
            + (error != null ? ", failed: " + error : "") + ")";
    }
}
