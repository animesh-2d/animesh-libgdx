package com.jb.rts.mesh.pattern.bake;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlowSolveTest {

    @Test
    void aConstantFieldSolvesToACoordinateGrowingAlongIt() {
        int size = 32;
        byte[] angles = new byte[size * size];
        byte[] confidence = new byte[size * size];
        for (int i = 0; i < angles.length; i++) {
            angles[i] = 0;          // 0 degrees = +x
            confidence[i] = (byte) 255;
        }
        FlowSolve.Result result = FlowSolve.solve(size, size, angles, confidence, 0.5);
        assertTrue(result.maxV() > result.minV(), "v integrates along the field (+x)");
        assertTrue(result.maxU() > result.minU(), "u integrates perpendicular to it (+y)");
        float leftV = result.coordV()[16 * size + 1];
        float rightV = result.coordV()[16 * size + size - 2];
        assertTrue(rightV > leftV, "v must increase along +x, was " + leftV + " -> " + rightV);
        float bottomU = result.coordU()[1 * size + 16];
        float topU = result.coordU()[(size - 2) * size + 16];
        assertTrue(topU > bottomU, "u must increase along +y, was " + bottomU + " -> " + topU);
        // Mean gradient is normalised to one texel step: 30 steps * unitsPerTexel.
        double span = rightV - leftV;
        assertTrue(span > 10 && span < 25, "v span across 30 texels was " + span);
    }

    @Test
    void aZeroConfidenceFieldHasNoCoordinates() {
        int size = 16;
        FlowSolve.Result result = FlowSolve.solve(size, size, new byte[size * size],
            new byte[size * size], 1.0);
        assertTrue(result.isFlat());
        for (float value : result.coordU()) assertEquals(0f, value, 0f);
        for (float value : result.coordV()) assertEquals(0f, value, 0f);
    }

    @Test
    void onlyCoveredTexelsGetCoordinates() {
        int size = 16;
        byte[] angles = new byte[size * size];
        byte[] confidence = new byte[size * size];
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                confidence[y * size + x] = (byte) 255;
            }
        }
        FlowSolve.Result result = FlowSolve.solve(size, size, angles, confidence, 1.0);
        assertEquals(0f, result.coordU()[12 * size + 12], 0f, "an uncovered texel stays zero");
        assertTrue(result.coordU()[4 * size + 4] != 0f, "a covered texel gets a coordinate");
    }

    @Test
    void rejectsArraysOfTheWrongLength() {
        assertThrows(IllegalArgumentException.class,
            () -> FlowSolve.solve(16, 16, new byte[10], new byte[256], 1.0));
        assertThrows(IllegalArgumentException.class,
            () -> FlowSolve.solve(16, 16, null, new byte[256], 1.0));
    }
}
