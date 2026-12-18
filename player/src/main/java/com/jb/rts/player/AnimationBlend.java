package com.jb.rts.player;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.utils.Disposable;
import com.jb.rts.mesh.vat.VatAnimationBlender;
import com.jb.rts.mesh.vat.VatAnimationData;
import com.jb.rts.mesh.vat.VatInstancedMesh;
import com.jb.rts.mesh.vat.VatMeshData;

/**
 * The <b>crossfade batch</b> of the mesh player: one extra VAT batch that plays the mix of the clip
 * on screen and the clip being faded out (e.g. <i>walk</i> → <i>run</i>).
 *
 * <p>The batch is built lazily, once per clip pair. While only the blend <b>weight</b> changes (the
 * state machine's fade advances), it is re-uploaded through
 * {@link VatInstancedMesh#updateAnimation(VatAnimationData)} — a few kilobytes of bone matrices
 * instead of a shader compile and a full VBO upload. A different pair rebuilds the batch.
 * {@link #select} runs once per rendered frame, so a whole fade costs at most one blend and one
 * texture upload per frame.</p>
 *
 * <p>Blending needs the two clips to share their mesh (identical expanded vertex count) and their
 * matrix layout — the same skin, or two pose-baked clips ({@link #sameMatrixLayout}); otherwise
 * {@link #error()} explains why the preview fell back to the plain clip. All GL work happens on
 * the render thread, in the caller's frame.</p>
 *
 * <p>The blended batch <b>does not own</b> the export texture — it is handed to it by the screen
 * and lives as long as the export.</p>
 */
public final class AnimationBlend implements Disposable {

    /** The blended batch, or {@code null} while no pair is selected / the pair cannot blend. */
    private VatInstancedMesh group;
    private VatInstancedMesh from;
    private VatInstancedMesh to;
    private float weight;
    private String error;
    /** True after a failed build for this pair, so the same invalid request is not retried. */
    private boolean failed;

    /**
     * Ensures the preview batch matches the requested pair and weight.
     *
     * <p>Call it every frame with the current animation's batch and the selected target; it is a
     * cheap no-op when nothing changed. An invalid request clears the preview (and reports the
     * reason through {@link #error()}) instead of throwing, so a broken pair never stops the
     * player.</p>
     *
     * @param fromClip the batch of the animation on screen
     * @param toClip   the outgoing clip being faded out, or {@code null} for "no crossfade"
     * @param weight   blend weight in {@code 0..1} ({@code 0} = from, {@code 1} = to)
     * @return the blended batch to draw, or {@code null} to draw {@code fromClip} unchanged
     */
    public VatInstancedMesh select(VatInstancedMesh fromClip, VatInstancedMesh toClip,
                                   float weight) {
        float w = MathUtils.clamp(weight, 0f, 1f);
        if (fromClip == null || toClip == null || fromClip == toClip) {
            clear();
            return null;
        }
        if (from == fromClip && to == toClip && failed) {
            return null;
        }
        if (group != null && from == fromClip && to == toClip) {
            if (w != this.weight) {
                this.weight = w;
                updateAnimation();
            }
            return error == null ? group : null;
        }
        disposeGroup();
        this.from = fromClip;
        this.to = toClip;
        this.weight = w;
        this.error = null;
        this.failed = false;
        if (fromClip.meshData().vertexCount() != toClip.meshData().vertexCount()) {
            error = "The clips have different geometry ("
                + fromClip.meshData().vertexCount() + " / "
                + toClip.meshData().vertexCount() + " vertices).";
            failed = true;
            return null;
        }
        if (!sameMatrixLayout(fromClip.meshData(), fromClip.animation(),
                              toClip.meshData(), toClip.animation())) {
            error = "The clips were baked for different skins (one skinned, one pose-baked), "
                + "so their bone matrices cannot be mixed.";
            failed = true;
            return null;
        }
        try {
            VatAnimationData blended = VatAnimationBlender.blend(
                fromClip.animation(), toClip.animation(), w);
            group = new VatInstancedMesh(fromClip.meshData(), blended,
                Math.max(1, fromClip.maxInstances()), fromClip.texture());
            // A blended batch is a new VatInstancedMesh and starts without pattern/ink assets
            // (VatInstancedMesh only owns its own textures). The layer mask/row are applied by
            // the screen every frame, but the atlas/flow/palette/ink bindings must be inherited.
            if (fromClip.hasPattern()) {
                group.setPatternAssets(fromClip.patternAssets());
            }
            if (fromClip.hasInk()) {
                group.setInkAssets(fromClip.inkAssets());
            }
            // The drying-rim edge set is its own asset (map + palette), so a blended batch has to
            // inherit it too — otherwise the rim (and its colour-edge bleed) would vanish mid-fade.
            if (fromClip.hasRim()) {
                group.setRimAssets(fromClip.rimAssets());
            }
            // The wash is pure uniform state, so a blended batch only has to inherit the values.
            if (fromClip.hasWatercolor()) {
                group.setWatercolor(fromClip.watercolor());
            }
            if (Gdx.app != null) {
                Gdx.app.log("AnimationBlend", "Blending '" + fromClip.animation().name() + "' -> '"
                    + toClip.animation().name() + "' at " + Math.round(w * 100f) + "% ("
                    + blended.frameCount() + " frames).");
            }
        } catch (RuntimeException e) {
            error = e.getMessage() != null ? e.getMessage() : e.toString();
            failed = true;
            disposeGroup();
            if (Gdx.app != null) {
                Gdx.app.error("AnimationBlend", "Cannot blend: " + error, e);
            }
            return null;
        }
        return group;
    }

    /** Re-bakes the current pair at the new weight and swaps the texture content in place. */
    private void updateAnimation() {
        try {
            VatAnimationData blended = VatAnimationBlender.blend(
                from.animation(), to.animation(), weight);
            group.updateAnimation(blended);
            error = null;
        } catch (RuntimeException e) {
            error = e.getMessage() != null ? e.getMessage() : e.toString();
            failed = true;
            disposeGroup();
            if (Gdx.app != null) {
                Gdx.app.error("AnimationBlend", "Cannot update the blend: " + error, e);
            }
        }
    }

    /** The blended batch to draw, or {@code null} when the plain clip is used. */
    public VatInstancedMesh group() {
        return error == null ? group : null;
    }

    /** Why the last request could not be blended, or {@code null} while everything is fine. */
    public String error() {
        return error;
    }

    /** Drops the preview (another clip pair needs a new batch, or a file/colour changed). */
    public void clear() {
        disposeGroup();
        from = null;
        to = null;
        weight = 0f;
        error = null;
        failed = false;
    }

    private void disposeGroup() {
        if (group != null) {
            group.dispose();
            group = null;
        }
    }

    /**
     * Whether two clips may be mixed: their matrix rows must mean the same thing.
     *
     * <p>Two skinned clips of one export (the {@code SKINNED}/{@code REST} groups of
     * {@link ClipBakePlan}) share the very same {@link VatMeshData} instance, so identity is enough.
     * Two pose-baked clips each own their mesh, but every row is one expanded vertex weighted 1 —
     * the layout {@link com.jb.rts.mesh.vat.VatPoseBaker} writes — so they mix too. A skinned clip
     * against a pose-baked one is <b>refused</b>: their row counts can match by coincidence while
     * row {@code i} addresses a bone in one clip and a vertex in the other, which
     * {@link VatAnimationBlender} would happily mix into nonsense.</p>
     *
     * <p>Package-private (and GL-free) so a headless test can pin the rule; the batches themselves
     * need a GL context.</p>
     */
    static boolean sameMatrixLayout(VatMeshData aMesh, VatAnimationData aAnimation,
                                    VatMeshData bMesh, VatAnimationData bAnimation) {
        if (aMesh == bMesh) {
            return true;
        }
        return isPoseBake(aMesh, aAnimation) && isPoseBake(bMesh, bAnimation);
    }

    /**
     * True when row {@code v} of the matrices skins vertex {@code v} with weight 1, i.e. the mesh
     * was baked by {@link com.jb.rts.mesh.vat.VatPoseBaker} (one translation bone per expanded
     * vertex). A skinned export can only look like this by accident, and then the rows still mean
     * exactly what a pose bake means, so mixing stays correct.
     */
    private static boolean isPoseBake(VatMeshData mesh, VatAnimationData animation) {
        int vertices = mesh.vertexCount();
        if (animation == null || animation.boneCount() != vertices) {
            return false;
        }
        int[] boneIds = mesh.boneIds();
        float[] weights = mesh.weights();
        int influences = mesh.influences();
        for (int v = 0; v < vertices; v++) {
            int base = v * influences;
            if (weights[base] != 1f) {
                return false;
            }
            for (int k = 0; k < influences; k++) {
                if (boneIds[base + k] != v) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Frees the blended batch; the export texture and the source batches stay owned elsewhere. */
    @Override
    public void dispose() {
        clear();
    }
}
