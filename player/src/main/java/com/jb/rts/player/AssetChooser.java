package com.jb.rts.player;

import com.badlogic.gdx.Gdx;

import java.io.File;
import java.util.function.Consumer;

import javax.swing.JFileChooser;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * The player's <b>system file chooser</b>: a Swing {@link JFileChooser} that runs on a daemon
 * thread and hands the picked path back on the <b>render thread</b>.
 *
 * <p>LWJGL3 has no native file dialog, so Swing is used. The dialog must <b>not</b> run on the
 * render thread (that would freeze the window while it is open), so it is opened on a daemon
 * thread and the result is forwarded with {@code Gdx.app.postRunnable} — the callback can
 * therefore touch the screen and its GL resources directly. The jpackage app-image bundles
 * {@code java.desktop} for this, see {@code player/build.gradle}.</p>
 *
 * <p>Shared by the two dialogs of the player: <b>Load…</b> (a mesh export, see
 * {@link ExportSelection#chooseFile(Consumer)}) and <b>Load image…</b> in the panel's
 * background block (see {@link ScreenBackground#loadImage(String)}).</p>
 */
public final class AssetChooser {

    private AssetChooser() {}

    /**
     * Shows the system file dialog and hands the picked file back on the render thread.
     *
     * @param title          dialog title, e.g. {@code "Open mesh export"}
     * @param description    filter description the dialog shows, e.g. {@code "Mesh export (*.json)"}
     * @param extensions     file extensions the dialog offers (lower case, without the dot)
     * @param startDir       directory the dialog opens in ({@code null} keeps the last used one)
     * @param onRenderThread receives the absolute path of the picked file; {@code null} does nothing
     */
    public static void choose(String title, String description, String[] extensions, File startDir,
                              Consumer<String> onRenderThread) {
        if (onRenderThread == null) return;
        String[] exts = extensions != null ? extensions.clone() : new String[0];
        Thread chooser = new Thread(() -> {
            try {
                JFileChooser dialog = new JFileChooser();
                dialog.setDialogTitle(title);
                if (exts.length > 0) {
                    dialog.setFileFilter(new FileNameExtensionFilter(description, exts));
                }
                if (startDir != null && startDir.isDirectory()) {
                    dialog.setCurrentDirectory(startDir);
                }
                if (dialog.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return;
                File chosen = dialog.getSelectedFile();
                if (chosen == null) return;
                String path = chosen.getAbsolutePath();
                Gdx.app.postRunnable(() -> onRenderThread.accept(path));
            } catch (RuntimeException e) {
                if (Gdx.app != null) {
                    Gdx.app.error("AssetChooser", "File chooser failed: " + e.getMessage(), e);
                }
            }
        }, "animesh-file-chooser");
        chooser.setDaemon(true);
        chooser.start();
    }
}
