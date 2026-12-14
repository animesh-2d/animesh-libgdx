package com.jb.rts.player.ui;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.ui.CheckBox;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.SelectBox;
import com.badlogic.gdx.scenes.scene2d.ui.Skin;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextField;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.IntArray;
import com.jb.rts.mesh.pattern.PatternLayerInfo;
import com.jb.rts.mesh.pattern.PatternSetInfo;
import com.jb.rts.player.InstanceField;
import com.jb.rts.player.ScreenBackground;

import java.util.List;
import java.util.function.IntConsumer;

/**
 * The mesh player's <b>parameter panel</b>: instance count, size randomisation, placement, the
 * <b>background</b>, the <b>FSM block</b> and the export's <b>colour table</b> — built on the
 * family's {@link ControlPanel} so it looks and behaves exactly like every other player screen's
 * controls.
 *
 * <p>Rows (three-column {@code label | widget | value}, sized from {@link UiLayout}):</p>
 * <ul>
 *   <li><b>Count (Enter)</b> — type how many copies to draw and press <b>Enter</b>. The panel
 *       never applies a value itself: {@link Listener#instanceCountEntered(String)} returns the
 *       count that was actually applied (clamped), which is written back into the field.</li>
 *   <li><b>Size deviation (%)</b> — slider for the maximum random size deviation, e.g. {@code 30}
 *       means each copy is {@code 1 ± 0.3} times the mesh size.</li>
 *   <li><b>Placement</b> — {@code Grid} or {@code Random}; instances are always drawn in
 *       descending y (lower copies in front).</li>
 *   <li><b>Background</b> — the window's clear colour (the shared colour picker edits the live
 *       {@link ScreenBackground#color()} in place), <b>Load image…</b> / <b>Clear image</b> for a
 *       picture behind the meshes and the <b>Image fit</b> selector
 *       ({@code Cover} / {@code Fit} / {@code Stretch}). A note line below names the loaded
 *       image.</li>
 *   <li><b>FSM</b> — the {@link FsmControlsSection} block: one trigger button per clip, the
 *       crossfade spinner, the playback transport and the live readout.</li>
 *   <li><b>Colours</b> — one row per colour of the loaded export's palette (the JSON's
 *       {@code "colors"} array), each with the shared {@link ColorPickerDialog}. Editing a row
 *       recolours exactly the mesh parts that reference that palette index; the live changes are
 *       forwarded so the 3D view updates while the user drags.</li>
 * </ul>
 *
 * <p>The panel holds callbacks only, never the screen, so it can be re-wired freely.
 * {@link #setInstanceCount(int)}, {@link #setPalette(List, List, String)} and
 * {@link #setBackgroundImage(String)} mirror the screen's state without firing the listener
 * (programmatic refills are guarded).</p>
 */
public final class MeshPlayerControls extends ControlPanel {

    /** Receives every user change; the screen owns the state and mirrors it back. */
    public interface Listener {
        /**
         * The user typed a count and confirmed with Enter.
         *
         * @param text the raw field text
         * @return the count that was applied (the panel displays it), or a negative value when the
         *         entry was invalid and the field should keep its text
         */
        int instanceCountEntered(String text);

        /** The size-deviation slider moved (percent, {@code 0..100}). */
        void sizeDeviationChanged(float percent);

        /** The placement selector changed. */
        void placementChanged(InstanceField.Layout layout);

        /** The user asked for a background image — the screen opens the file chooser. */
        void backgroundImageRequested();

        /** The user removed the background image again. */
        void backgroundImageCleared();

        /** The image-fit selector of the background block changed. */
        void backgroundFitChanged(ScreenBackground.Fit fit);

        /**
         * One palette colour of the loaded export was edited — called on <b>every</b> picker
         * change, so the screen can recolour while the user is still dragging.
         *
         * @param index palette entry (0-based; the index the mesh parts reference)
         * @param color the live colour instance the picker edits
         */
        void paletteColorChanged(int index, Color color);

        /** A version-12 pattern layer checkbox changed; {@code bit} is the layer's stable bit. */
        void patternLayerToggled(int bit, boolean enabled);

        /** The global pattern palette row changed (0 = default, 1..N = runtime variants). */
        void patternPaletteRowChanged(int row);
    }

    /** Colour of the colour table's and the background block's note lines (muted, like hints). */
    private static final Color NOTE_COLOR = new Color(0.55f, 0.59f, 0.67f, 1f);

    /** Placement modes in selector order; index 0 = {@link InstanceField.Layout#GRID}. */
    private static final InstanceField.Layout[] PLACEMENTS = InstanceField.Layout.values();

    /** Background image-fit modes in selector order; index 0 = {@link ScreenBackground.Fit#COVER}. */
    private static final ScreenBackground.Fit[] FITS = ScreenBackground.Fit.values();

    private final Listener listener;
    private final TextField countField;
    private final Label countValue;
    /** Holds one {@code label | swatch | hex} row per palette colour; rebuilt per loaded export. */
    private final Table paletteTable;
    /** One checkbox per version-12 pattern layer (rebuilt per loaded export). */
    private final Table patternTable;
    private final Label patternNote;
    private final Array<CheckBox> patternChecks = new Array<>();
    private final IntArray patternCheckBits = new IntArray();
    private SelectBox<String> patternPaletteRowBox;
    /** Names the loaded background image (or says that the colour alone is the background). */
    private final Label backgroundNote;

    /** The FSM block (state trigger buttons, crossfade spinner, transport); built once. */
    private final FsmControlsSection fsmSection;
    /** Forwards the FSM block's callbacks to the screen; {@code null} until it is wired. */
    private FsmControlsSection.Listener fsmListener;

    /**
     * The listener the block is built with: it forwards to {@link #fsmListener} whenever the screen
     * has set one, so the widgets can be created before the screen exists (the panel is built first)
     * and are never rebuilt afterwards.
     */
    private final FsmControlsSection.Listener fsmForwarder = new FsmControlsSection.Listener() {
        @Override
        public void stateRequested(int index) {
            if (fsmListener != null) fsmListener.stateRequested(index);
        }

        @Override
        public void fadeSecondsChanged(float seconds) {
            if (fsmListener != null) fsmListener.fadeSecondsChanged(seconds);
        }

        @Override
        public void pauseToggled() {
            if (fsmListener != null) fsmListener.pauseToggled();
        }

        @Override
        public void stepFrameRequested() {
            if (fsmListener != null) fsmListener.stepFrameRequested();
        }

        @Override
        public void timeScaleChanged(float scale) {
            if (fsmListener != null) fsmListener.timeScaleChanged(scale);
        }

        @Override
        public void resetRequested() {
            if (fsmListener != null) fsmListener.resetRequested();
        }
    };

    /** True while widgets are refilled programmatically, so no listener fires. */
    private boolean refilling;

    /**
     * Builds the panel.
     *
     * @param skin          the shared toolkit skin
     * @param instanceCount initial instance count shown in the field
     * @param layout        initial placement mode
     * @param background    the screen's background (its live colour is edited in place here)
     * @param listener      callbacks into the screen
     */
    public MeshPlayerControls(Skin skin, int instanceCount, InstanceField.Layout layout,
                              ScreenBackground background, Listener listener) {
        super(skin, "Mesh player");
        if (listener == null) throw new IllegalArgumentException("listener cannot be null.");
        if (background == null) throw new IllegalArgumentException("background cannot be null.");
        this.listener = listener;

        header("Instances");
        countField = new TextField(Integer.toString(instanceCount), skin);
        countField.setMaxLength(6);
        countField.setAlignment(Align.center);
        countValue = textFieldRow("  Count (Enter)", countField);
        countValue.setText(Integer.toString(instanceCount));
        addCountListeners();

        slider("  Size deviation (%)", 0f, 100f, 1f, 0f, true,
            listener::sizeDeviationChanged);
        selectRow("  Placement", labels(PLACEMENTS), indexOf(layout),
            index -> listener.placementChanged(PLACEMENTS[index]));

        header("Background");
        // The colour row edits the background's live Color in place, so the next frame is already
        // cleared with the picked colour — no callback is needed for it.
        colorRow("  Colour", background.color());
        selectRow("  Image fit", labels(FITS), indexOf(background.fit()),
            index -> listener.backgroundFitChanged(FITS[index]));
        button("Load image…", listener::backgroundImageRequested);
        button("Clear image", listener::backgroundImageCleared);
        backgroundNote = label("");
        backgroundNote.setColor(NOTE_COLOR);
        // Mirror the background's current state, so a panel created after an image was already
        // loaded (or with none) says so immediately.
        setBackgroundImage(background.imageLabel());

        header("FSM");
        fsmSection = new FsmControlsSection(skin, fsmForwarder);
        form().add(fsmSection).colspan(COLUMNS).growX();
        form().row();

        header("Pattern");
        patternTable = new Table(skin);
        patternTable.top().left();
        patternTable.defaults().left().pad(1f);
        patternNote = label("");
        patternNote.setColor(NOTE_COLOR);
        patternNote.setWrap(true);
        patternNote.setAlignment(Align.left);
        form().add(patternNote).colspan(COLUMNS).growX().left().row();
        form().add(patternTable).colspan(COLUMNS).growX().row();

        header("Colours");
        paletteTable = new Table(skin);
        paletteTable.top().left();
        paletteTable.defaults().left().pad(1f);
        // The table scrolls on its own so a 64-colour palette cannot outgrow the stage height.
        ScrollPane paletteScroll = new ScrollPane(paletteTable, skin);
        paletteScroll.setFadeScrollBars(false);
        paletteScroll.setScrollingDisabled(true, false);
        paletteScroll.setOverscroll(false, false);
        form().add(paletteScroll).colspan(COLUMNS).growX()
            .maxHeight(UiLayout.COLOR_TABLE_MAX_HEIGHT).row();
        statusLine();
    }


    // ------------------------------------------------------------------ state mirroring

    /** Shows {@code count} in the entry field (no listener). */
    public void setInstanceCount(int count) {
        refilling = true;
        try {
            countField.setText(Integer.toString(count));
            countValue.setText(Integer.toString(count));
        } finally {
            refilling = false;
        }
    }

    /**
     * Updates the note line under the background block: the file name of the loaded image, or the
     * hint that the colour alone fills the window. Called by the screen after a load (or a clear).
     *
     * @param fileName short name of the loaded image, or {@code null}/blank when there is none
     */
    public void setBackgroundImage(String fileName) {
        boolean hasImage = fileName != null && !fileName.isBlank();
        backgroundNote.setText(hasImage
            ? "  Image: " + fileName
            : "  No image — the colour above fills the window.");
    }

    /**
     * Rebuilds the <b>colour table</b>: one editable row per colour of the loaded export's palette,
     * in the file's order, plus an optional note (why nothing is listed, or why edits do not show).
     *
     * <p>The colour instances are owned by the screen and edited in place by the picker; every
     * change is forwarded through
     * {@link Listener#paletteColorChanged(int, Color)} so the 3D view recolours live.</p>
     *
     * @param colors live colour per palette entry, in palette order (never {@code null})
     * @param titles row titles, same size and order as {@code colors}
     * @param note   hint shown above the rows, or {@code null} for none
     */
    public void setPalette(List<Color> colors, List<String> titles, String note) {
        paletteTable.clearChildren();
        if (note != null && !note.isEmpty()) {
            Label hint = new Label("  " + note, skin);
            hint.setColor(NOTE_COLOR);
            hint.setWrap(true);
            hint.setAlignment(Align.left);
            paletteTable.add(hint).colspan(COLUMNS).width(wrapWidth()).left().padTop(4f).row();
        }
        for (int i = 0; i < colors.size() && i < titles.size(); i++) {
            final int index = i;
            final Color color = colors.get(i);
            colorRow(paletteTable, "  " + titles.get(i), color,
                () -> listener.paletteColorChanged(index, color));
        }
        paletteTable.invalidateHierarchy();
    }

    /**
     * Rebuilds the <b>Pattern</b> block: one checkbox per version-12 layer (checked according to
     * {@code mask}) and a single palette-row selector. Called after a load; a file without pattern
     * layers shows a hint and no controls, so the panel never pretends a marking exists.
     *
     * @param info        pattern metadata, or {@code null} for a file without a pattern
     * @param mask        currently enabled layer bits
     * @param paletteRows number of palette rows in the pattern asset set
     * @param paletteRow  selected global palette row
     */
    public void setPattern(PatternSetInfo info, int mask, int paletteRows, int paletteRow) {
        patternTable.clearChildren();
        patternChecks.clear();
        patternCheckBits.clear();
        patternPaletteRowBox = null;
        if (info == null || !info.hasLayers()) {
            patternNote.setText("  No version-12 surface pattern in this file.");
            patternTable.invalidateHierarchy();
            return;
        }

        patternNote.setText("  " + info.layerCount() + " layer(s) — tick to show, row tints all.");
        refilling = true;
        try {
            for (PatternLayerInfo layer : info.layers()) {
                final int bit = layer.bit();
                String name = layer.name() != null && !layer.name().isBlank()
                    ? layer.name() : "bit " + bit;
                CheckBox box = checkBox(patternTable, "  " + name,
                    (mask & (1 << bit)) != 0, enabled -> {
                        if (refilling) return;
                        listener.patternLayerToggled(bit, enabled);
                    });
                patternChecks.add(box);
                patternCheckBits.add(bit);
            }

            Array<String> rows = new Array<>(paletteRows);
            for (int i = 0; i < paletteRows; i++) {
                rows.add(i == 0 ? "Row 0 (default)" : "Row " + i);
            }
            Label rowLabel = new Label("  Palette row", skin);
            SelectBox<String> box = new SelectBox<>(skin);
            box.setItems(rows);
            box.setSelectedIndex(Math.max(0, Math.min(paletteRows - 1, paletteRow)));
            box.addListener(new ChangeListener() {
                @Override
                public void changed(ChangeEvent event, Actor actor) {
                    if (refilling) return;
                    listener.patternPaletteRowChanged(box.getSelectedIndex());
                }
            });
            patternPaletteRowBox = box;
            patternTable.add(rowLabel).width(UiLayout.FORM_LABEL_WIDTH).left();
            patternTable.add(box).width(UiLayout.FORM_WIDGET_WIDTH).left();
            patternTable.row();
        } finally {
            refilling = false;
        }
        patternTable.invalidateHierarchy();
    }

    /** Mirrors the enabled layer bits into the checkboxes without firing the listener. */
    public void setPatternMask(int mask) {
        refilling = true;
        try {
            for (int i = 0; i < patternChecks.size; i++) {
                int bit = patternCheckBits.get(i);
                patternChecks.get(i).setChecked((mask & (1 << bit)) != 0);
            }
        } finally {
            refilling = false;
        }
    }

    /** Mirrors the selected palette row into the selector without firing the listener. */
    public void setPatternPaletteRow(int row) {
        if (patternPaletteRowBox == null) return;
        refilling = true;
        try {
            patternPaletteRowBox.setSelectedIndex(
                Math.max(0, Math.min(patternPaletteRowBox.getItems().size - 1, row)));
        } finally {
            refilling = false;
        }
    }
    public void focusInstanceCount() {
        Stage stage = getRoot().getStage();
        if (stage == null) return;
        stage.setKeyboardFocus(countField);
        countField.selectAll();
    }

    /**
     * True while a <b>text field</b> of the panel owns the keyboard (the count entry or the
     * crossfade spinner); the screen then skips its world shortcuts so letters reach the field.
     */
    public boolean hasTypingFocus() {
        Stage stage = getRoot().getStage();
        return stage != null && stage.getKeyboardFocus() instanceof TextField;
    }

    // ------------------------------------------------------------------ rows

    /** Adds a {@code label | text field | value} row and returns the value label. */
    private Label textFieldRow(String labelText, TextField field) {
        Label name = new Label(labelText, skin);
        Label value = new Label("", skin);
        value.setAlignment(Align.right);

        form().add(name).width(UiLayout.FORM_LABEL_WIDTH).left();
        form().add(field).width(UiLayout.FORM_WIDGET_WIDTH).height(30f).left();
        form().add(value).width(UiLayout.FORM_VALUE_WIDTH).right();
        form().row();
        return value;
    }

    /** Typing a count + Enter applies it; an invalid entry leaves the field untouched. */
    private void addCountListeners() {
        countField.setTextFieldListener((field, character) -> {
            if (refilling) return;
            if (character != '\n' && character != '\r') return;
            int applied = listener.instanceCountEntered(field.getText());
            if (applied < 0) return;
            setInstanceCount(applied);
        });
    }

    /** Adds a {@code label | select box | (empty value)} row and returns the select box. */
    private SelectBox<String> selectRow(String labelText, Array<String> items, int selected,
                                        IntConsumer onSelect) {
        Label name = new Label(labelText, skin);
        SelectBox<String> box = new SelectBox<>(skin);
        box.setItems(items);
        refilling = true;
        try {
            box.setSelectedIndex(selected);
        } finally {
            refilling = false;
        }
        box.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                if (refilling) return;
                onSelect.accept(box.getSelectedIndex());
            }
        });

        form().add(name).width(UiLayout.FORM_LABEL_WIDTH).left();
        form().add(box).width(UiLayout.FORM_WIDGET_WIDTH).left();
        form().add().width(UiLayout.FORM_VALUE_WIDTH);
        form().row();
        return box;
    }

    // ------------------------------------------------------------------ FSM block

    /**
     * Wires the FSM block's callbacks (called once by the screen, which owns the machine).
     *
     * @param listener the screen's callbacks, or {@code null} to ignore the block
     */
    public void setFsmListener(FsmControlsSection.Listener listener) {
        this.fsmListener = listener;
    }

    /** The FSM block, or {@code null} before the panel was built. */
    public FsmControlsSection fsmSection() {
        return fsmSection;
    }

    // ------------------------------------------------------------------ label helpers

    /** Placement labels in {@link #PLACEMENTS} order. */
    private static Array<String> labels(InstanceField.Layout[] layouts) {
        Array<String> out = new Array<>(layouts.length);
        for (InstanceField.Layout layout : layouts) out.add(layout.label());
        return out;
    }

    private static int indexOf(InstanceField.Layout layout) {
        for (int i = 0; i < PLACEMENTS.length; i++) {
            if (PLACEMENTS[i] == layout) return i;
        }
        return 0;
    }

    /** Image-fit labels in {@link #FITS} order. */
    private static Array<String> labels(ScreenBackground.Fit[] fits) {
        Array<String> out = new Array<>(fits.length);
        for (ScreenBackground.Fit fit : fits) out.add(fit.label());
        return out;
    }

    private static int indexOf(ScreenBackground.Fit fit) {
        for (int i = 0; i < FITS.length; i++) {
            if (FITS[i] == fit) return i;
        }
        return 0;
    }


}
