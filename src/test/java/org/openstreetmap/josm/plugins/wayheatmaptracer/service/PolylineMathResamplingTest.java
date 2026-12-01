package org.openstreetmap.josm.plugins.wayheatmaptracer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.EastNorth;

class PolylineMathResamplingTest {
    @Test
    void countResamplingReadsSourceLinearly() {
        int size = 1_024;
        var points = new CountingLine(size);
        var result = PolylineMath.resampleByCount(points, size);

        assertEquals(size, result.size());
        assertEquals(new EastNorth(size - 1, 0), result.get(size - 1));
        assertTrue(points.reads <= 2 * size, "Source reads: " + points.reads);
    }

    @Test
    void spacingResamplingReadsEachSourcePointAtMostTwice() {
        int size = 1_024;
        var points = new CountingLine(size);
        var result = PolylineMath.resampleBySpacing(points, 1.0);

        assertEquals(size, result.size());
        assertEquals(new EastNorth(size - 1, 0), result.get(size - 1));
        assertTrue(points.reads <= 2 * size, "Source reads: " + points.reads);
    }

    @Test
    void preservesRawCoordinateBitsForRepeatedClosedAndBreakpointPaths() {
        var start = new EastNorth(-0.0, -0.0);
        var breakpoint = new EastNorth(-0.0, 3.0);
        var end = new EastNorth(-0.0, 6.0);
        var large = new EastNorth(12_000_000.123456789, -12_000_000.987654321);

        for (var points : List.of(
            List.of(start, start, breakpoint, breakpoint, end, end),
            List.of(start, breakpoint, end, breakpoint, start),
            List.of(large, new EastNorth(large.east() + 0.00001, large.north()), start, large),
            List.of(new EastNorth(1.0e150, 0.0), new EastNorth(1.0, 0.0), new EastNorth(1.0, 1.0))
        )) {
            assertMatchesOriginal(points);
        }
    }

    @Test
    void preservesRawCoordinateBitsForSeededPaths() {
        var random = new Random(0x5eed);
        for (int path = 0; path < 48; path++) {
            // Exercise both indexed and sequential List implementations.
            List<EastNorth> points = path % 2 == 0 ? new ArrayList<>() : new LinkedList<>();
            EastNorth point = new EastNorth(1.0e7, -1.0e7);
            points.add(point);
            for (int i = 0; i < path + 1; i++) {
                if (random.nextInt(5) != 0) {
                    point = new EastNorth(
                        point.east() + random.nextDouble() * 40 - 20,
                        point.north() + random.nextDouble() * 40 - 20
                    );
                }
                points.add(point);
            }
            assertMatchesOriginal(points);
        }
    }

    @Test
    void preservesNonFiniteTargetsAndRoundedPastEndFallback() {
        var start = new EastNorth(0.0, 0.0);
        var last = new EastNorth(2.0, -0.0);
        for (var points : List.of(
            List.of(start, new EastNorth(Double.NaN, 1.0), last),
            List.of(start, new EastNorth(Double.POSITIVE_INFINITY, 1.0)),
            List.of(start, new EastNorth(Double.MAX_VALUE, 1.0), last)
        )) {
            assertMatchesOriginal(points);
        }

        // Multiplication before division rounds 0.1 * 3 / 3 above 0.1.
        var roundedEnd = new EastNorth(0.1, -0.0);
        var points = List.of(start, roundedEnd);
        var result = PolylineMath.resampleByCount(points, 4);
        assertSame(roundedEnd, result.get(3));
        assertRawBitsEqual(originalByCount(points, 4), result);
    }

    @Test
    void preservesShortInputsAndCopiesZeroTotalLength() {
        List<EastNorth> empty = new ArrayList<>();
        var first = new EastNorth(-0.0, -0.0);
        var singleton = new ArrayList<>(List.of(first));
        var zeroTotal = List.of(first, new EastNorth(0.0, 0.0), first);

        assertSame(empty, PolylineMath.resampleBySpacing(empty, 1.0));
        assertSame(singleton, PolylineMath.resampleBySpacing(singleton, 1.0));
        assertRawBitsEqual(List.of(), PolylineMath.resampleByCount(empty, 5));
        assertSame(first, PolylineMath.resampleByCount(singleton, 5).get(0));
        assertRawBitsEqual(List.of(first), PolylineMath.resampleByCount(zeroTotal, 0));
        assertRawBitsEqual(List.of(first), PolylineMath.resampleByCount(zeroTotal, 1));

        var byCount = PolylineMath.resampleByCount(zeroTotal, 9);
        var bySpacing = PolylineMath.resampleBySpacing(zeroTotal, 1.0);
        assertNotSame(zeroTotal, byCount);
        assertNotSame(zeroTotal, bySpacing);
        assertRawBitsEqual(zeroTotal, byCount);
        assertRawBitsEqual(zeroTotal, bySpacing);
    }

    private static void assertMatchesOriginal(List<EastNorth> points) {
        for (int count : new int[]{2, 3, 4, 17, 256}) {
            assertRawBitsEqual(originalByCount(points, count), PolylineMath.resampleByCount(points, count));
        }
        for (double spacing : new double[]{0.0, 4.0, 11.25, 800.0, Double.NaN, Double.POSITIVE_INFINITY}) {
            int count = Math.max(2, (int) Math.round(originalLength(points) / Math.max(1.0, spacing)) + 1);
            // The very large coordinate case is useful for count parity. Avoid huge spacing outputs.
            if (count < 10_000) {
                assertRawBitsEqual(originalByCount(points, count), PolylineMath.resampleBySpacing(points, spacing));
            }
        }
    }

    private static void assertRawBitsEqual(List<EastNorth> expected, List<EastNorth> actual) {
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(Double.doubleToRawLongBits(expected.get(i).east()),
                Double.doubleToRawLongBits(actual.get(i).east()), "easting at sample " + i);
            assertEquals(Double.doubleToRawLongBits(expected.get(i).north()),
                Double.doubleToRawLongBits(actual.get(i).north()), "northing at sample " + i);
        }
    }

    // RC21 resampling oracle, retaining the original independent walk for each target.
    private static List<EastNorth> originalByCount(List<EastNorth> polyline, int count) {
        double total = originalLength(polyline);
        var result = new ArrayList<EastNorth>(count);
        for (int i = 0; i < count; i++) {
            result.add(originalInterpolate(polyline, total * i / (count - 1.0)));
        }
        return result;
    }

    private static double originalLength(List<EastNorth> polyline) {
        double total = 0.0;
        for (int i = 1; i < polyline.size(); i++) {
            total += polyline.get(i - 1).distance(polyline.get(i));
        }
        return total;
    }

    private static EastNorth originalInterpolate(List<EastNorth> polyline, double targetDistance) {
        double walked = 0.0;
        for (int i = 1; i < polyline.size(); i++) {
            EastNorth start = polyline.get(i - 1);
            EastNorth end = polyline.get(i);
            double segment = start.distance(end);
            if (walked + segment >= targetDistance) {
                double factor = segment == 0.0 ? 0.0 : (targetDistance - walked) / segment;
                return new EastNorth(
                    start.east() + (end.east() - start.east()) * factor,
                    start.north() + (end.north() - start.north()) * factor
                );
            }
            walked += segment;
        }
        return polyline.get(polyline.size() - 1);
    }

    private static final class CountingLine extends AbstractList<EastNorth> {
        private final int size;
        private int reads;

        CountingLine(int size) {
            this.size = size;
        }

        @Override
        public EastNorth get(int index) {
            java.util.Objects.checkIndex(index, size);
            reads++;
            return new EastNorth(index, 0);
        }

        @Override
        public int size() {
            return size;
        }
    }
}
