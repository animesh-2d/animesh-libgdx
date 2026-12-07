package com.jb.rts.player;

import com.jb.rts.mesh.vat.VatAnimationData;

import java.util.Locale;

/**
 * The <b>playback rule</b> of one animation clip, derived from its baked {@link VatAnimationData}.
 * The FSM ({@link PlayerAnimationFsm}) uses it to decide which transitions are allowed and where a
 * finished clip returns to.
 *
 * <p><b>Looping is a property of the clip, not of its name.</b> The player loads <em>arbitrary</em>
 * exports at runtime, and the export's own {@code "looping"} flag is carried into
 * {@link VatAnimationData} for <b>both</b> skinned and bone-less (pose-baked) files, so this class
 * reads {@link VatAnimationData#looping()} directly. A clip called {@code runf_l} that declares
 * {@code "looping": true} therefore loops, exactly like {@code walk}, and a {@code walk} that
 * declares {@code "looping": false} plays once. Nothing is inferred from the spelling of a name.</p>
 *
 * <table summary="rule table">
 *   <tr><th>rule</th><th>behaviour</th></tr>
 *   <tr><td>{@link #LOOPING}</td><td>clip declares itself looping; plays forever and may be
 *       interrupted by any other state</td></tr>
 *   <tr><td>{@link #ONE_SHOT}</td><td>clip does not loop; plays once, blocks locomotion while it
 *       runs, then returns to {@code idle} (or the locomotion state it came from)</td></tr>
 *   <tr><td>{@link #TERMINAL}</td><td>clip does not loop and has a terminal name ({@code die}, …);
 *       plays once, holds the last frame and blocks every outgoing transition unless the user
 *       forces a blend</td></tr>
 * </table>
 */
public enum AnimationRule {

    /** Loops forever and can be left at any time ({@code idle}, {@code walk}, {@code run}, …). */
    LOOPING("Looping"),

    /** Plays once, locks locomotion while it runs, then falls back to idle. */
    ONE_SHOT("One-Shot \u2192 Idle"),

    /** Plays once, holds the final frame and locks every exit ({@code die}). */
    TERMINAL("Terminal");

    /**
     * Lower-case animation names that play once and then <b>hold the last frame</b> forever
     * ({@link #TERMINAL}). Only consulted for clips that do <b>not</b> loop: whether a clip loops is
     * the clip's own {@code looping} flag, never its name.
     */
    private static final String[] TERMINAL_NAMES = {
        "die", "death", "dead", "dying", "corpse", "collapse",
    };

    private final String label;

    AnimationRule(String label) {
        this.label = label;
    }

    /** Human-readable rule name for the graph tooltip and the panel ({@code "One-Shot → Idle"}). */
    public String label() {
        return label;
    }

    /** {@code true} for {@link #LOOPING} — the clip never finishes. */
    public boolean loops() {
        return this == LOOPING;
    }

    /** {@code true} for {@link #ONE_SHOT} — the clip blocks locomotion while it plays. */
    public boolean isAction() {
        return this == ONE_SHOT;
    }

    /** {@code true} for {@link #TERMINAL} — the clip never yields control back. */
    public boolean isTerminal() {
        return this == TERMINAL;
    }

    /**
     * Derives the rule of an animation from its baked clip.
     *
     * <p>The clip's own {@code looping} flag is authoritative — <b>never</b> its name. A bone-less
     * export (baked through {@link com.jb.rts.mesh.vat.VatPoseBaker}) and a skinned one (baked
     * through {@link com.jb.rts.mesh.vat.VatSkinBaker}) both carry the file's {@code "looping"}
     * value into {@link VatAnimationData}, so the two paths classify identically. A single-frame
     * clip is always {@link #ONE_SHOT}: with one keyframe there is nothing to visibly loop.</p>
     *
     * <p>Only when the clip does <b>not</b> loop is the name consulted, and then solely to decide
     * between the two non-looping behaviours: a terminal name (e.g. {@code die}) <em>holds</em> its
     * last frame ({@link #TERMINAL}); every other non-looping clip is a {@link #ONE_SHOT} that
     * returns to idle. That never overrides the loop flag above.</p>
     *
     * @param animationName the clip's name as the export wrote it (may be {@code null})
     * @param animation     the baked clip, or {@code null} when the animation failed to bake
     * @return the inferred rule, never {@code null}
     */
    public static AnimationRule infer(String animationName, VatAnimationData animation) {
        // Looping comes straight from the data. A single frame cannot visibly loop, so it is a
        // one-shot even if the file declares looping.
        if (animation != null && animation.looping() && animation.frameCount() > 1) {
            return LOOPING;
        }
        // Not looping: a terminal name holds its last frame instead of returning to idle; every
        // other non-looping clip is a one-shot. This decides what happens *after* the clip only.
        String key = normalize(animationName);
        for (String terminal : TERMINAL_NAMES) {
            if (key.equals(terminal)) return TERMINAL;
        }
        return ONE_SHOT;
    }

    /**
     * Normalises an animation name for matching: lower case, and only the <b>first word</b> is kept
     * — so {@code "Walk_01"}, {@code "walk"}, {@code "WALK "} and {@code "Die (hit)"} all match.
     *
     * <p>The first word is what the exporter puts in front of a variant marker; anything after the
     * first separator is decoration ({@code "die (hit)"}, {@code "walk 2"}) and must not be glued to
     * the key, or {@code "die (hit)"} would become {@code "diehit"} and match nothing.</p>
     *
     * @param name the raw name (may be {@code null})
     * @return the key, possibly empty
     */
    static String normalize(String name) {
        if (name == null) return "";
        StringBuilder key = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean wordChar = Character.isLetter(c) || Character.isDigit(c);
            if (wordChar) {
                key.append(Character.toLowerCase(c));
            } else if (key.length() > 0) {
                // A separator after the first word ends the key.
                break;
            }
        }
        return key.toString();
    }

    @Override
    public String toString() {
        return name().toLowerCase(Locale.ROOT) + " (" + label + ")";
    }
}
