package com.jb.rts.player;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.Texture.TextureFilter;
import com.jb.rts.mesh.blend.BlendableMesh;
import com.jb.rts.mesh.blend.ColorPalette;
import com.jb.rts.mesh.blend.MeshExport;
import com.jb.rts.mesh.blend.MeshExportLoader;
import com.jb.rts.mesh.blend.MeshSkin;
import com.jb.rts.mesh.blend.MeshSkinClip;
import com.jb.rts.mesh.pattern.WatercolorInfo;
import com.jb.rts.mesh.vat.VatAnimationData;
import com.jb.rts.mesh.vat.VatBoneTexture;
import com.jb.rts.mesh.vat.VatFile;
import com.jb.rts.mesh.vat.VatFormat;
import com.jb.rts.mesh.vat.VatInstancedMesh;
import com.jb.rts.mesh.vat.VatMeshData;
import com.jb.rts.mesh.vat.VatPoseBaker;
import com.jb.rts.mesh.vat.VatInkAssets;
import com.jb.rts.mesh.vat.VatPatternAssets;
import com.jb.rts.mesh.vat.VatRimAssets;
import com.jb.rts.mesh.vat.VatSkinBaker;
import com.jb.rts.mesh.vat.VatVertexOffsetBaker;
import com.badlogic.gdx.utils.JsonReader;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns a {@code .json} mesh export or a baked {@code .vat} file into the player's clip list, and
 * computes the geometry bounds the camera needs.
 *
 * <p>This is the <b>loading and baking half</b> of the mesh player, split out so the screen only has
 * to deal with rendering, input and UI. Everything here runs on the render thread and owns native
 * resources through {@link #result()}:</p>
 *
 * <ul>
 *   <li>the <b>model texture</b> of an export (version 6) — one picture serves every clip;</li>
 *   <li>one {@link VatInstancedMesh} per animation, baked through {@link VatSkinBaker} whenever its
 *       clip can share the export's skin (the prerequisite for blending) and through
 *       {@link VatPoseBaker} for every group that cannot (bone-less exports, missing or
 *       unalignable clips). The decision is made per group by {@link ClipBakePlan}, so one odd
 *       animation no longer forces the whole export onto the pose path and no longer disables
 *       blending for the clips that <em>do</em> fit the skin.</li>
 * </ul>
 *
 * <p><b>The rest pose is not an animation.</b> Every export carries its default (bind) pose as an
 * extra pose group named {@code rest} ({@code MeshExportLoader.REST_POSE_NAME}); a bone-less export
 * gets the same group for its default pose through {@link ClipBakePlan.Group#bindPose()}. It is
 * baked like any other group (one identity frame on the shared skin when the export has bones, so
 * it can be crossfaded with the skinned clips) but the {@link PlayerClip} it becomes is flagged
 * {@link PlayerClip#synthetic}: {@link PlayerClip#playable(List)} drops it, which is the list the
 * player lists, pages through and feeds to its state machine.</p>
 *
 * <p>A loader instance is single-use: construct it, read {@link #result()}, then keep it around as
 * the owner of the texture and dispose it with {@link #dispose()} — after disposing every
 * {@link PlayerClip#group} of the result. A failed load throws and leaves no batches behind.</p>
 */
public final class MeshClipLoader {

    /**
     * Fallback cycle length in seconds for animations that carry <b>no timing of their own</b>
     * (single-frame {@code rest} poses, legacy pose bakes without keyframe times).
     */
    public static final float ANIM_SECONDS = 4f;

    /**
     * Everything a successful load produced: the parsed export (or {@code null} for {@code .vat}),
     * the static mesh of a {@code .vat} file ({@code null} for JSON), and the clips.
     */
    public static final class Loaded {
        /** The parsed JSON export, or {@code null} when a {@code .vat} file was loaded. */
        public final MeshExport export;
        /** The static mesh of a {@code .vat} file, or {@code null} for a JSON export. */
        public final VatMeshData vatMesh;
        /**
         * One entry per animation group, in export order — including the export's synthetic rest
         * (bind) pose, which {@link PlayerClip#synthetic} flags; {@link PlayerClip#playable(List)}
         * drops it.
         */
        public final List<PlayerClip> clips;

        Loaded(MeshExport export, VatMeshData vatMesh, List<PlayerClip> clips) {
            this.export = export;
            this.vatMesh = vatMesh;
            this.clips = clips;
        }
    }

    private final Texture exportTexture;
    private final VatPatternAssets exportPattern;
    private final VatInkAssets exportInk;
    private final WatercolorInfo exportWatercolor;
    private final VatRimAssets exportRim;
    private final MeshExport export;
    private final VatMeshData vatMesh;
    private final List<PlayerClip> clips;
    private final float[] bounds;
    private final float boundsMinZ;
    private final float boundsMaxZ;

    /**
     * Loads one file.
     *
     * @param path   the file to load; resolved with {@link MeshFileResolver#handleFor(String)}
     * @param copies instance capacity of every batch (e.g. {@code MeshPlayer.MAX_INSTANCE_COUNT})
     * @throws RuntimeException when the file cannot be read or baked
     */
    public MeshClipLoader(String path, int copies) {
        if (isVatPath(path)) {
            VatFile.FileContent content = VatFile.loadAll(MeshFileResolver.handleFor(path));
            this.exportTexture = null;
            this.exportPattern = loadVatPattern(path);
            this.exportInk = loadInk(patternSidecar(path));
            this.exportWatercolor = loadWatercolor(patternSidecar(path));
            this.exportRim = loadRim(patternSidecar(path));
            this.export = null;
            this.vatMesh = content.mesh();
            List<PlayerClip> result = new ArrayList<>();
            for (VatAnimationData animation : content.animations()) {
                result.add(new PlayerClip(animation.name(), animation.frameCount(),
                    new VatInstancedMesh(vatMesh, animation, copies), null));
            }
            this.clips = result;
            attachPattern();
            attachInk();
            attachWatercolor();
            attachRim();
            Gdx.app.log("MeshClipLoader", "VAT file: " + vatMesh.vertexCount() + " vertices, "
                + content.animations().size() + " clip(s)");
        } else {
            MeshExport loaded = MeshExportLoader.load(MeshFileResolver.handleFor(path));
            if (loaded.skippedTriangles > 0) {
                // Damaged meshes must not stop the preview, but the user should know.
                Gdx.app.log("MeshClipLoader", "WARNING: '" + MeshFileResolver.shortName(path)
                    + "' skipped " + loaded.skippedTriangles
                    + " triangle(s) that reference non-existent vertices.");
            }
            if (loaded.excludedMotifTriangles > 0) {
                // Expected for an authored pattern: the motif artwork is painted from the atlas.
                Gdx.app.log("MeshClipLoader", "'" + MeshFileResolver.shortName(path) + "': "
                    + loaded.excludedMotifTriangles + " pattern-motif triangle(s) are baked into "
                    + "the pattern atlas and were excluded from the geometry.");
            }
            convertExportToWorldYUp(loaded);
            this.exportTexture = loadExportTexture(path, loaded);
            this.exportPattern = loadExportPattern(path, loaded);
            this.exportInk = loadInk(MeshFileResolver.handleFor(path));
            this.exportWatercolor = loadWatercolor(MeshFileResolver.handleFor(path));
            this.exportRim = loadRim(MeshFileResolver.handleFor(path));
            this.export = loaded;
            this.vatMesh = null;
            this.clips = buildClips(loaded, copies);
            attachPattern();
            attachInk();
            attachWatercolor();
            attachRim();
            Gdx.app.log("MeshClipLoader", loaded.skin != null
                ? "JSON export: " + loaded.skin.boneCount() + " bone row(s), "
                    + loaded.skinClips.size() + " baked clip(s)"
                : "JSON export without bones: using the per-vertex pose fallback");
        }
        float[] box = new float[4];
        float[] z = new float[2];
        computeBounds(export, vatMesh, box, z);
        this.bounds = box;
        this.boundsMinZ = z[0];
        this.boundsMaxZ = z[1];
    }

    /** Everything the load produced. */
    public Loaded result() {
        return new Loaded(export, vatMesh, clips);
    }

    /**
     * The loaded clips, in export order. The export's synthetic rest (bind) pose is included and
     * flagged {@link PlayerClip#synthetic} — build the animation list with
     * {@link PlayerClip#playable(List)} so it never shows up as a playable animation.
     */
    public List<PlayerClip> clips() {
        return clips;
    }

    /** The export's model texture, or {@code null} when it has none (owned by this loader). */
    public Texture texture() {
        return exportTexture;
    }

    /** The export's pattern assets, or {@code null} when it has none (owned by this loader). */
    public VatPatternAssets pattern() {
        return exportPattern;
    }

    /** The export's comic ink assets, or {@code null} (owned by this loader). */
    public VatInkAssets ink() {
        return exportInk;
    }

    /** The export's watercolor wash, or {@code null} when the document has none. */
    public WatercolorInfo watercolor() {
        return exportWatercolor;
    }

    /** The export's drying-rim assets, or {@code null} when the document has no rim edge set. */
    public VatRimAssets rim() {
        return exportRim;
    }

    /**
     * Palette used by the loaded file, or {@code null}. JSON exports expose their
     * {@link MeshExport#palette}; a {@code .vat} sidecar carries its palette through
     * {@link VatPatternAssets#sourcePalette()} (patterns) or {@link VatInkAssets#sourcePalette()}
     * (ink).
     */
    public ColorPalette palette() {
        if (export != null) return export.palette;
        if (exportPattern != null) return exportPattern.sourcePalette();
        if (exportInk != null) return exportInk.sourcePalette();
        return exportRim != null ? exportRim.sourcePalette() : null;
    }

    /** {@code [minX, minY, maxX, maxY]} of the loaded geometry. */
    public float[] bounds() {
        return bounds;
    }

    /** Lowest z of the loaded geometry (the editor's draw-order coordinate). */
    public float boundsMinZ() {
        return boundsMinZ;
    }

    /** Highest z of the loaded geometry. */
    public float boundsMaxZ() {
        return boundsMaxZ;
    }

    /** True for baked {@code .vat} files (case-insensitive). */
    public static boolean isVatPath(String path) {
        return path != null && path.toLowerCase(java.util.Locale.ROOT).endsWith(".vat");
    }

    /** Releases the export texture and pattern/ink/rim assets; clip batches are freed by their owner. */
    public void dispose() {
        if (exportTexture != null) exportTexture.dispose();
        if (exportPattern != null) exportPattern.dispose();
        if (exportInk != null) exportInk.dispose();
        if (exportRim != null) exportRim.dispose();
    }

    // ------------------------------------------------------------------ texture

    /**
     * Loads the export's model texture (version 6) from the JSON file's directory, or returns
     * {@code null} when the export has none.
     *
     * <p>Failures never abort the load: an export that names a texture the checkout does not contain
     * still plays with its per-corner palette colours.</p>
     */
    private static Texture loadExportTexture(String exportPath, MeshExport e) {
        if (!e.hasTexture()) return null;
        if (!e.hasUvs()) {
            Gdx.app.log("MeshClipLoader", "WARNING: '" + MeshFileResolver.shortName(exportPath)
                + "' declares texture '" + e.textureFile + "' but carries no uvVertices"
                + " — drawing its palette colours.");
            return null;
        }
        // Same resolution as the export itself: next to the JSON on disk, or inside the jar.
        FileHandle textureFile = MeshFileResolver.handleFor(exportPath).parent().child(e.textureFile);
        if (!textureFile.exists()) {
            Gdx.app.error("MeshClipLoader", "Texture '" + e.textureFile + "' not found at "
                + textureFile.path() + " — drawing the palette colours instead.");
            return null;
        }
        Texture texture = new Texture(textureFile);
        // The atlas is authored at a fixed resolution and drawn at arbitrary scale.
        texture.setFilter(TextureFilter.Linear, TextureFilter.Linear);
        Gdx.app.log("MeshClipLoader", "Model texture: " + textureFile.name() + " ("
            + texture.getWidth() + "x" + texture.getHeight() + ")");
        return texture;
    }

    /**
     * Loads the version-12 pattern assets named by an export. A missing sidecar never aborts the
     * load: the mesh still plays with its palette colours, and the warning names the file.
     */
    /**
     * Loads the {@code <mesh>.pattern.json} sidecar written next to a baked {@code .vat}. The
     * binary file carries the UV stream; this sidecar carries layer metadata and the palette.
     */
    private static VatPatternAssets loadVatPattern(String path) {
        FileHandle sidecar = patternSidecar(path);
        if (sidecar == null) return null;
        try {
            return VatPatternAssets.load(sidecar);
        } catch (RuntimeException ex) {
            Gdx.app.error("MeshClipLoader", "Pattern sidecar '" + sidecar.name()
                + "' could not be loaded (" + ex.getMessage() + ") - drawing without patterns.");
            return null;
        }
    }

    /** The existing {@code <mesh>.pattern.json} of a baked {@code .vat}, or {@code null}. */
    private static FileHandle patternSidecar(String path) {
        FileHandle vat = MeshFileResolver.handleFor(path);
        String name = vat.name();
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        String base = lower.endsWith(".vat")
            ? name.substring(0, name.length() - 4) : name;
        FileHandle sidecar = vat.parent().child(base + ".pattern.json");
        return sidecar.exists() ? sidecar : null;
    }

    /**
     * Loads the version-16 comic ink outline named by an export JSON (or by a
     * {@code <mesh>.pattern.json} sidecar, which carries the same {@code pattern} block). A missing
     * map never aborts the load: the mesh plays without the outline and the log names it.
     *
     * @param metadataJson the export JSON or pattern sidecar, or {@code null}
     * @return the ink assets, or {@code null} when the document has no (active) outline
     */
    private static VatInkAssets loadInk(FileHandle metadataJson) {
        if (metadataJson == null || !metadataJson.exists()) return null;
        try {
            VatInkAssets ink = VatInkAssets.load(metadataJson);
            if (ink != null && Gdx.app != null) {
                Gdx.app.log("MeshClipLoader", "Ink: bit " + ink.info().bit() + ", "
                    + ink.info().motif() + ", width " + ink.info().width() + ", map "
                    + ink.map().getWidth() + "x" + ink.map().getHeight());
            }
            return ink;
        } catch (RuntimeException ex) {
            Gdx.app.error("MeshClipLoader", "Ink outline of '" + metadataJson.name()
                + "' could not be loaded (" + ex.getMessage() + ") - drawing without ink.");
            return null;
        }
    }

    private static VatPatternAssets loadExportPattern(String exportPath, MeshExport e) {
        if (!e.hasPatterns()) return null;
        FileHandle json = MeshFileResolver.handleFor(exportPath);
        try {
            VatPatternAssets assets = VatPatternAssets.load(e.pattern, json.parent(), e.palette);
            if (assets != null && Gdx.app != null) {
                Gdx.app.log("MeshClipLoader", "Pattern: " + assets.layerCount() + " layer(s), "
                    + assets.masks().getDepth() + " mask slice(s)");
            }
            return assets;
        } catch (RuntimeException ex) {
            Gdx.app.error("MeshClipLoader", "Pattern assets of '"
                + MeshFileResolver.shortName(exportPath) + "' could not be loaded ("
                + ex.getMessage() + ") - drawing without patterns.");
            return null;
        }
    }

    /** Hands the shared pattern assets to every batch whose mesh carries {@code a_patternUv}. */
    private void attachPattern() {
        if (exportPattern == null) return;
        int allLayers = exportPattern.info().allLayerMask();
        for (PlayerClip clip : clips) {
            if (clip.group == null || !clip.group.meshData().hasPatternUvs()) continue;
            clip.group.setPatternAssets(exportPattern);
            clip.group.setDefaultPatternMask(allLayers);
        }
    }

    /**
     * Hands the shared comic ink assets to every batch whose mesh carries {@code a_patternUv}.
     *
     * <p>Runs after {@link #attachPattern()}: {@code setInkAssets} ORs the outline's stable bit
     * into the batch's default mask, which {@code attachPattern()} would otherwise overwrite with
     * the layer bits alone.</p>
     */
    private void attachInk() {
        if (exportInk == null) return;
        for (PlayerClip clip : clips) {
            if (clip.group == null || !clip.group.meshData().hasPatternUvs()) continue;
            clip.group.setInkAssets(exportInk);
        }
    }

    /**
     * Loads the optional watercolor wash ({@code pattern.watercolor}, animesh-libgdx v0.19) from an
     * export JSON or a {@code <mesh>.pattern.json} sidecar. A missing or malformed block never
     * aborts the load: the mesh plays without the wash.
     *
     * <p>Read straight from the document instead of going through {@link VatPatternAssets}: the
     * wash needs no texture, so it also applies to a document that has neither pattern layers nor
     * ink (where no asset set exists).</p>
     */
    private static WatercolorInfo loadWatercolor(FileHandle metadataJson) {
        if (metadataJson == null || !metadataJson.exists()) return null;
        try {
            WatercolorInfo info = WatercolorInfo.fromExport(new JsonReader().parse(metadataJson));
            if (info != null && Gdx.app != null) {
                Gdx.app.log("MeshClipLoader", "Watercolor: " + (info.active() ? "on" : "off")
                    + ", strength " + info.strength() + ", scale " + info.scale()
                    + ", bleed " + info.bleed() + ", edge " + info.edgeDarken()
                    + "/" + info.edgeWidth());
            }
            return info;
        } catch (RuntimeException ex) {
            Gdx.app.error("MeshClipLoader", "Watercolor block of '" + metadataJson.name()
                + "' could not be read (" + ex.getMessage() + ") - drawing without watercolor.");
            return null;
        }
    }

    /** Hands the watercolor wash to every batch; the wash needs no texture or vertex channel. */
    private void attachWatercolor() {
        if (exportWatercolor == null) return;
        for (PlayerClip clip : clips) {
            if (clip.group == null) continue;
            clip.group.setWatercolor(exportWatercolor);
        }
    }

    /**
     * Loads the optional drying-rim edge set ({@code pattern.rim} + {@code pattern_rim.png}) from an
     * export JSON or a {@code <mesh>.pattern.json} sidecar. A missing map never aborts the load: the
     * wash then keeps drawing its rim from the ink map (or without a rim) and the log names it.
     */
    private static VatRimAssets loadRim(FileHandle metadataJson) {
        if (metadataJson == null || !metadataJson.exists()) return null;
        try {
            VatRimAssets rim = VatRimAssets.load(metadataJson);
            if (rim != null && Gdx.app != null) {
                Gdx.app.log("MeshClipLoader", "Rim: " + rim.info().preset() + ", width "
                    + rim.info().width() + ", map " + rim.map().getWidth() + "x"
                    + rim.map().getHeight());
            }
            return rim;
        } catch (RuntimeException ex) {
            Gdx.app.error("MeshClipLoader", "Rim edge set of '" + metadataJson.name()
                + "' could not be loaded (" + ex.getMessage() + ") - drawing without a rim map.");
            return null;
        }
    }

    /**
     * Hands the shared rim assets to every batch whose mesh carries {@code a_patternUv}; the rim map
     * is sampled in pattern UV space like the ink and pattern passes.
     */
    private void attachRim() {
        if (exportRim == null) return;
        for (PlayerClip clip : clips) {
            if (clip.group == null || !clip.group.meshData().hasPatternUvs()) continue;
            clip.group.setRimAssets(exportRim);
        }
    }

    /** The export's texture, but only for mesh data that actually carries UVs. */
    private Texture textureFor(VatMeshData meshData) {
        return exportTexture != null && meshData.hasUvs() ? exportTexture : null;
    }

    // ------------------------------------------------------------------ baking

    /**
     * Bakes one clip per pose group, each group on the path {@link ClipBakePlan} chose.
     *
     * <p>All {@link ClipBakePlan.Kind#SKINNED} groups share one widened skin
     * ({@link VatVertexOffsetBaker#bakeAll}) and therefore one {@link VatMeshData}, so they can be
     * blended. Every other group is baked on its own through {@link VatPoseBaker}. A failure stays
     * local to its group: it becomes a {@link PlayerClip} with an {@link PlayerClip#error} while
     * the rest of the export keeps playing.</p>
     */
    private List<PlayerClip> buildClips(MeshExport e, int copies) {
        Map<String, List<BlendableMesh>> byName = groupPoses(e);
        ClipBakePlan plan = ClipBakePlan.of(e, byName);

        List<VatVertexOffsetBaker.Result> patched = List.of();
        MeshSkin sharedSkin = null;
        VatMeshData sharedMeshData = null;
        if (plan.hasSkinned()) {
            try {
                List<ClipBakePlan.Group> skinned = plan.skinnedGroups();
                patched = VatVertexOffsetBaker.bakeAll(e.meshes.get(0), e.skin,
                    skinnedClips(skinned), skinnedFrames(skinned),
                    VatVertexOffsetBaker.DEFAULT_EPSILON);
                sharedSkin = patched.get(0).skin();
                sharedMeshData = VatSkinBaker.meshData(e.meshes.get(0), sharedSkin, e.palette,
                    e.stepVertices, e.uvs, e.patternUvs, e.patternLocalUvs, e.patternFlow);
            } catch (IllegalArgumentException ex) {
                Gdx.app.log("MeshClipLoader", "WARNING: cannot bake one shared skin ("
                    + ex.getMessage() + ") - baking those clips through the pose fallback; "
                    + "they cannot be blended.");
                plan = plan.withoutSkinned("the shared skin bake failed: " + ex.getMessage());
                patched = List.of();
                sharedSkin = null;
                sharedMeshData = null;
            }
        }

        VatPoseBaker.Limits poseLimits = poseLimits();
        List<PlayerClip> result = new ArrayList<>();
        for (ClipBakePlan.Group groupPlan : plan.groups()) {
            String name = groupPlan.name();
            List<BlendableMesh> frames = groupPlan.frames();
            VatInstancedMesh group = null;
            String error = null;
            try {
                if (groupPlan.kind() == ClipBakePlan.Kind.SKINNED && sharedSkin != null) {
                    VatVertexOffsetBaker.Result patch =
                        patchedFor(plan.skinnedGroups(), patched, name);
                    VatAnimationData animation = VatSkinBaker.animation(e.name + "_" + name,
                        sharedSkin, patch.clip(), frames, e.palette);
                    group = new VatInstancedMesh(sharedMeshData, animation, copies,
                        textureFor(sharedMeshData));
                    Gdx.app.log("MeshClipLoader", "  -> VAT skin group '" + name + "' created ("
                        + sharedSkin.boneCount() + " matrix rows, " + animation.frameCount()
                        + " frames" + colorInfo(group) + vertexOffsetInfo(patch) + ")");
                } else if (groupPlan.kind() == ClipBakePlan.Kind.REST) {
                    // The rest pose needs no per-frame geometry: identity matrices on the skin are
                    // enough. If a failed shared bake demoted the clips, `e.skin` still works.
                    MeshSkin restSkin = sharedSkin != null ? sharedSkin : e.skin;
                    VatMeshData restMesh = sharedMeshData != null ? sharedMeshData
                        : VatSkinBaker.meshData(e.meshes.get(0), restSkin, e.palette,
                            e.stepVertices, e.uvs, e.patternUvs, e.patternLocalUvs, e.patternFlow);
                    VatAnimationData animation =
                        VatSkinBaker.restAnimation(restSkin, frameRate(1));
                    group = new VatInstancedMesh(restMesh, animation, copies,
                        textureFor(restMesh));
                    Gdx.app.log("MeshClipLoader", "  -> VAT rest group '" + name + "' created ("
                        + restSkin.boneCount() + " matrix rows, 1 frame" + colorInfo(group)
                        + ", bind pose - not listed as an animation)");
                } else {
                    if (groupPlan.reason() != null) {
                        Gdx.app.log("MeshClipLoader", "  pose fallback '" + name + "': "
                            + groupPlan.reason());
                    }
                    group = bakePoseGroup(e, name, frames, copies, poseLimits);
                }
            } catch (RuntimeException ex) {
                error = ex.getMessage();
                Gdx.app.error("MeshClipLoader", "Cannot build VAT group for animation '"
                    + name + "': " + error);
            }
            result.add(new PlayerClip(name,
                group != null ? group.animation().frameCount() : frames.size(), group, error,
                groupPlan.bindPose()));
        }
        if (sharedSkin != null) {
            Gdx.app.log("MeshClipLoader", "Shared skin: " + sharedSkin.boneCount()
                + " matrix rows for " + plan.skinnedGroups().size()
                + " clip(s) - those animations can be blended.");
        }
        return result;
    }

    /** Groups the export's poses by animation name, preserving their export order. */
    private static Map<String, List<BlendableMesh>> groupPoses(MeshExport e) {
        Map<String, List<BlendableMesh>> byName = new LinkedHashMap<>();
        for (BlendableMesh m : e.meshes) {
            String anim = m.poseName();
            if (anim == null || anim.isEmpty()) anim = "rest";
            byName.computeIfAbsent(anim, k -> new ArrayList<>()).add(m);
        }
        Gdx.app.log("MeshClipLoader", "buildClips: " + byName.size() + " groups from "
            + e.meshes.size() + " meshes");
        for (Map.Entry<String, List<BlendableMesh>> entry : byName.entrySet()) {
            Gdx.app.log("MeshClipLoader", "  group '" + entry.getKey() + "': "
                + entry.getValue().size() + " frames");
        }
        return byName;
    }

    /** Log suffix describing the per-frame colour strip of a group ({@code ""} when it has none). */
    private static String colorInfo(VatInstancedMesh group) {
        if (group == null || group.frameColorTexture() == null) return "";
        return ", per-frame colours "
            + group.frameColorTexture().width() + "x" + group.frameColorTexture().height();
    }

    /** Log suffix describing the hand-animated vertex rows restored by the offset baker. */
    private static String vertexOffsetInfo(VatVertexOffsetBaker.Result patched) {
        if (patched == null) return "";
        return ", " + patched.rowCount() + " hand-animated vertex row(s), max offset "
            + String.format(java.util.Locale.ROOT, "%.4f", patched.maxResidual());
    }

    /**
     * Nominal frame rate for the <b>pose-fallback</b> bake only (exports without a skin block).
     * It is the grid the animation falls back to when the export has no {@code frameTimes};
     * choosing it this way keeps such a fallback at {@link #ANIM_SECONDS} instead of an arbitrary
     * length. Authored times, when present, take precedence (see
     * {@code VatPoseBaker.bake(..., frameTimes, ...)}).
     */
    private static float frameRate(int frameCount) {
        return frameCount > 1 ? (frameCount - 1) / ANIM_SECONDS : 1f;
    }

    /**
     * Bakes one pose group with {@link VatPoseBaker}, honoring the export's authored keyframe
     * times, attachment switches and {@code looping} flag.
     *
     * <p>The exact matrix cost is logged and checked against the context's
     * {@code GL_MAX_TEXTURE_SIZE} and {@link VatPoseBaker#DEFAULT_MAX_MATRIX_BYTES} <b>before</b>
     * the baker allocates its matrix array; an oversized clip fails here (and becomes a
     * {@link PlayerClip#error}) instead of exhausting the heap.</p>
     */
    private VatInstancedMesh bakePoseGroup(MeshExport e, String name, List<BlendableMesh> frames,
                                           int copies, VatPoseBaker.Limits limits) {
        boolean[] attachmentSteps = e.animationStepFrames.get(name);
        if (attachmentSteps != null && attachmentSteps.length != frames.size()) {
            attachmentSteps = null;
        }
        // Authored keyframe times keep the export's speed and carry the editor's zero-length
        // attachment switch pairs (the pose path has no step mask to fall back on, because a
        // .vat container cannot store one).
        float[] frameTimes = e.animationFrameTimes.get(name);
        if (frameTimes != null && frameTimes.length != frames.size()) {
            frameTimes = null;
        }
        // Honor the export's own "looping" flag for this animation on the bone-less path. It is
        // never inferred from the name: a clip called runf_l loops exactly when the file says so,
        // the same as a skinned clip. A missing flag means "does not loop".
        boolean looping = Boolean.TRUE.equals(e.animationLooping.get(name));

        int rows = frames.get(0).vertexCount();
        Gdx.app.log("MeshClipLoader", "  pose bake '" + name + "': " + rows + " rows x "
            + frames.size() + " frames = " + VatPoseBaker.formatBytes(
                VatPoseBaker.matrixBytes(rows, frames.size())) + " matrices (texture "
            + VatFormat.textureWidth(frames.size()) + "x" + rows + ", limit "
            + limits.maxTextureSize() + ")");
        VatPoseBaker.Result baked = VatPoseBaker.bake(
            e.name + "_" + name, frames, e.palette, frameRate(frames.size()), looping,
            frameTimes, e.stepVertices, attachmentSteps, e.uvs, e.patternUvs,
            e.patternLocalUvs, e.patternFlow, limits);
        VatInstancedMesh group = new VatInstancedMesh(baked.mesh(), baked.animation(), copies,
            textureFor(baked.mesh()));
        Gdx.app.log("MeshClipLoader", "  -> VAT pose group '" + name + "' created ("
            + baked.mesh().vertexCount() + " vertices, "
            + baked.animation().frameCount() + " frames" + colorInfo(group) + ")");
        return group;
    }

    /**
     * Limits every pose bake is checked against before it allocates its matrix array: the real
     * {@code GL_MAX_TEXTURE_SIZE} (rows = expanded vertices, width = frames * 4) and the library's
     * {@link VatPoseBaker#DEFAULT_MAX_MATRIX_BYTES 64 MiB} CPU budget.
     */
    private static VatPoseBaker.Limits poseLimits() {
        return new VatPoseBaker.Limits(VatBoneTexture.maxTextureSize(),
            VatPoseBaker.DEFAULT_MAX_MATRIX_BYTES);
    }

    /** The clips of the skinned groups, in the order {@code bakeAll} expects. */
    private static List<MeshSkinClip> skinnedClips(List<ClipBakePlan.Group> groups) {
        List<MeshSkinClip> clips = new ArrayList<>(groups.size());
        for (ClipBakePlan.Group group : groups) clips.add(group.clip());
        return clips;
    }

    /** The poses of the skinned groups, in the order {@code bakeAll} expects. */
    private static List<List<BlendableMesh>> skinnedFrames(List<ClipBakePlan.Group> groups) {
        List<List<BlendableMesh>> frames = new ArrayList<>(groups.size());
        for (ClipBakePlan.Group group : groups) frames.add(group.frames());
        return frames;
    }

    /** The shared-skin bake belonging to {@code name}; the list is aligned with the plan. */
    private static VatVertexOffsetBaker.Result patchedFor(List<ClipBakePlan.Group> groups,
                                                          List<VatVertexOffsetBaker.Result> patched,
                                                          String name) {
        for (int i = 0; i < groups.size(); i++) {
            if (groups.get(i).name().equals(name)) return patched.get(i);
        }
        throw new IllegalStateException("No shared-skin bake for animation '" + name + "'.");
    }

    // ------------------------------------------------------------------ coordinates

    /**
     * Re-orients the loaded poses into the player's world space, the standard math system
     * (<b>+x right, +y up</b>).
     *
     * <p>The mesheditor is a JavaFX editor whose y axis grows <b>downward</b>, but its exporter
     * negates every written y value by default and records that in the export's {@code "yUp"} flag.
     * Such an export is <b>already</b> in the player's convention and must be used as-is —
     * mirroring it again makes the mesh appear upside-down. Only exports that explicitly kept the
     * editor's y-down space ({@code "yUp": false}) are mirrored, once.</p>
     *
     * <p>Every pose of one export shares the <b>same</b> {@code defaultPositions} array, so the base
     * array must be flipped exactly once instead of once per pose.</p>
     *
     * @param e the export to re-orient in place
     */
    public static void convertExportToWorldYUp(MeshExport e) {
        if (e.yUp) return;
        // Identity-based set: poses of one export share the same base array instance.
        java.util.Set<float[]> flippedBase =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (BlendableMesh m : e.meshes) {
            if (flippedBase.add(m.defaultPositions)) {
                flipY(m.defaultPositions);
            }
            flipY(m.positions);
        }
        // The baked skin must be mirrored the same way.
        if (e.skin != null) e.skin.flipY();
        for (MeshSkinClip clip : e.skinClips) clip.flipY();
    }

    /** Negates the y component of an interleaved {@code [x, y, z, …]} array. */
    private static void flipY(float[] xyz) {
        for (int i = 1; i < xyz.length; i += BlendableMesh.POSITION_FLOATS) {
            xyz[i] = -xyz[i];
        }
    }

    // ------------------------------------------------------------------ bounds

    /**
     * Computes the geometry bounds.
     *
     * @param export  the JSON export, or {@code null}
     * @param vatMesh the static {@code .vat} mesh, or {@code null}
     * @param box     receives {@code minX, minY, maxX, maxY}
     * @param z       receives {@code minZ, maxZ}
     */
    private static void computeBounds(MeshExport export, VatMeshData vatMesh, float[] box,
                                      float[] z) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        float minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        if (vatMesh != null) {
            float[] positions = vatMesh.positions();
            for (int i = 0; i + 2 < positions.length; i += 3) {
                float x = positions[i];
                float y = positions[i + 1];
                float zz = positions[i + 2];
                if (x < minX) minX = x;
                if (y < minY) minY = y;
                if (zz < minZ) minZ = zz;
                if (x > maxX) maxX = x;
                if (y > maxY) maxY = y;
                if (zz > maxZ) maxZ = zz;
            }
        }
        if (export != null) {
            for (BlendableMesh m : export.meshes) {
                for (int i = 0; i < m.positions.length; i += BlendableMesh.POSITION_FLOATS) {
                    float x = m.defaultPositions[i] + m.positions[i];
                    float y = m.defaultPositions[i + 1] + m.positions[i + 1];
                    float zz = m.defaultPositions[i + 2] + m.positions[i + 2];
                    if (x < minX) minX = x;
                    if (y < minY) minY = y;
                    if (zz < minZ) minZ = zz;
                    if (x > maxX) maxX = x;
                    if (y > maxY) maxY = y;
                    if (zz > maxZ) maxZ = zz;
                }
            }
        }
        if (minZ == Float.MAX_VALUE) minZ = 0f;
        if (maxZ == -Float.MAX_VALUE) maxZ = 0f;
        z[0] = minZ;
        z[1] = maxZ;
        // Guard against degenerate/empty bounds.
        if (maxX - minX < 1e-4f) maxX = minX + 1;
        if (maxY - minY < 1e-4f) maxY = minY + 1;
        box[0] = minX;
        box[1] = minY;
        box[2] = maxX;
        box[3] = maxY;
    }
}
