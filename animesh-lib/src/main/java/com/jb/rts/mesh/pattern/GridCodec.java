package com.jb.rts.mesh.pattern;

import com.badlogic.gdx.utils.Base64Coder;

import java.io.ByteArrayOutputStream;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Lossless text codec for the two <b>dense authored grids</b> of a pattern set: the per-layer
 * coverage masks and the per-object flow direction grids.
 *
 * <p>Since export version 17 the editor stores no pattern images at all: every bitmap of the
 * pattern stack is derived at load time by {@code com.jb.rts.mesh.pattern.bake}, except the two
 * grids an artist paints or combs. Those are not small parameters, so they travel inside the JSON
 * as one <b>zlib-compressed, Base64-encoded byte string</b> ({@code codec = "zlib"}). The encoding
 * is byte-exact: {@code decode(encode(raw))} returns the identical bytes, so the editor round trip
 * and the runtime bake see the same input the artist painted.</p>
 *
 * <p><b>Layout of the raw bytes</b> (before encoding, decided by the caller):</p>
 * <ul>
 *   <li>coverage mask — {@code size * size} bytes, one coverage value per texel, row-major,
 *       rows top-down (the layout {@code PatternLayer.mask} has always had);</li>
 *   <li>flow directions — {@code size * size * 2} bytes, two bytes per texel interleaved:
 *       {@code [angle0, confidence0, angle1, confidence1, ...]} (angle = {@code 360/256}
 *       degrees, confidence {@code 0} = no direction).</li>
 * </ul>
 *
 * <p>Pure Java ({@code java.util.zip} + libGDX's {@link Base64Coder}); usable without GL from the
 * editor, the runtime loader and unit tests alike.</p>
 */
public final class GridCodec {

    /** Identifier the JSON carries next to the data ({@code "codec": "zlib"}). */
    public static final String ZLIB = "zlib";

    private GridCodec() {
    }

    /**
     * Compresses {@code raw} (zlib) and encodes it as Base64.
     *
     * @throws IllegalArgumentException when {@code raw} is {@code null}
     */
    public static String encode(byte[] raw) {
        if (raw == null) throw new IllegalArgumentException("raw grid must not be null");
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
        try {
            deflater.setInput(raw);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, raw.length / 4));
            byte[] buffer = new byte[8192];
            while (!deflater.finished()) {
                int written = deflater.deflate(buffer);
                if (written <= 0) break;
                out.write(buffer, 0, written);
            }
            return new String(Base64Coder.encode(out.toByteArray()));
        } finally {
            deflater.end();
        }
    }

    /**
     * Decodes a string produced by {@link #encode(byte[])}.
     *
     * @param text          the Base64 text from the JSON
     * @param expectedBytes exact byte count the caller expects ({@code maskSize²} for a mask,
     *                      {@code flowSize² * 2} for a direction grid); {@code <= 0} skips the check
     * @throws IllegalArgumentException when the text is missing, corrupt or has the wrong size —
     *                                  never silently returns a short grid, because that would
     *                                  render a different marking than the artist authored
     */
    public static byte[] decode(String text, int expectedBytes) {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("grid data is missing");
        }
        byte[] packed;
        try {
            packed = Base64Coder.decode(text);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("grid data is not valid Base64", e);
        }
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(packed);
            ByteArrayOutputStream out = new ByteArrayOutputStream(
                expectedBytes > 0 ? expectedBytes : Math.max(64, packed.length * 4));
            byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                int written = inflater.inflate(buffer);
                if (written <= 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break;
                    break;
                }
                out.write(buffer, 0, written);
            }
            byte[] raw = out.toByteArray();
            if (expectedBytes > 0 && raw.length != expectedBytes) {
                throw new IllegalArgumentException("grid data holds " + raw.length
                    + " bytes, expected " + expectedBytes);
            }
            return raw;
        } catch (DataFormatException e) {
            throw new IllegalArgumentException("grid data is not valid zlib", e);
        } finally {
            inflater.end();
        }
    }

    /**
     * True when {@code text} decodes to exactly {@code expectedBytes} bytes; a cheap validation
     * for loaders that want to fall back instead of failing hard.
     */
    public static boolean isValid(String text, int expectedBytes) {
        try {
            decode(text, expectedBytes);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
