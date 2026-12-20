package com.jb.rts.mesh.pattern;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GridCodecTest {

    @Test
    void roundTripsASparseCoverageMaskBitForBit() {
        byte[] mask = new byte[64 * 64];
        for (int y = 10; y < 30; y++) {
            for (int x = 20; x < 44; x++) {
                mask[y * 64 + x] = (byte) (255 - ((x + y) & 0x3F));
            }
        }
        String text = GridCodec.encode(mask);
        assertTrue(text.length() < mask.length,
            "a mostly empty painted mask must shrink a lot, was " + text.length());
        assertArrayEquals(mask, GridCodec.decode(text, mask.length));
    }

    @Test
    void roundTripsEveryByteValue() {
        byte[] raw = new byte[1024];
        for (int i = 0; i < raw.length; i++) raw[i] = (byte) (i * 31 + 7);
        assertArrayEquals(raw, GridCodec.decode(GridCodec.encode(raw), raw.length));
    }

    @Test
    void roundTripsAnEmptyGrid() {
        byte[] empty = new byte[16 * 16];
        assertArrayEquals(empty, GridCodec.decode(GridCodec.encode(empty), empty.length));
    }

    @Test
    void encodingIsDeterministic() {
        byte[] raw = new byte[300];
        Arrays.fill(raw, 7, 40, (byte) 9);
        assertEquals(GridCodec.encode(raw), GridCodec.encode(raw.clone()),
            "a save/load/save round trip must not rewrite the JSON");
    }

    @Test
    void rejectsDataOfTheWrongSize() {
        String text = GridCodec.encode(new byte[100]);
        assertTrue(GridCodec.isValid(text, 100));
        assertFalse(GridCodec.isValid(text, 101));
        assertThrows(IllegalArgumentException.class, () -> GridCodec.decode(text, 101),
            "a short grid must fail loudly, not render a different marking");
    }

    @Test
    void rejectsMissingOrCorruptText() {
        assertThrows(IllegalArgumentException.class, () -> GridCodec.decode(null, 10));
        assertThrows(IllegalArgumentException.class, () -> GridCodec.decode("", 10));
        assertThrows(IllegalArgumentException.class, () -> GridCodec.decode("not base64 !!", 10));
        assertThrows(IllegalArgumentException.class, () -> GridCodec.decode("AAAA", 10),
            "valid Base64 that is not a zlib stream must be rejected");
    }
}
