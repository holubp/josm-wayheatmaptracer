package org.openstreetmap.josm.plugins.wayheatmaptracer.service.review;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.wayheatmaptracer.tile.CancellationToken;

/** Exercises the native measured-edge boundary without depending on raster thinning. */
class DirectTerminalSpanTest {
    private static Class<?> nested(String name) throws Exception {
        return Class.forName(HighwayGapDetector.class.getName() + "$" + name);
    }

    private static Object make(String name, Class<?>[] types, Object... args) throws Exception {
        Constructor<?> c = nested(name).getDeclaredConstructor(types);
        c.setAccessible(true);
        return c.newInstance(args);
    }

    private static List<String> run(boolean reverse, boolean shortRoad, boolean interiorGap,
            boolean alternative, boolean allDirect) throws Exception {
        Class<?> point = nested("RidgePoint"), roadType = nested("Road"), hit = nested("RoadHit");
        Object road = make("Road", new Class<?>[] {double.class, double.class, double.class, double.class},
                shortRoad ? 0.5 : -10., 0., shortRoad ? 4.5 : 20., 0.);
        List<Object> roads = new ArrayList<>();
        roads.add(road);
        if (alternative) roads.add(make("Road", new Class<?>[] {double.class, double.class, double.class, double.class},
                2., -10., 2., 10.));
        Object work = make("ComparisonWork", new Class<?>[] {CancellationToken.class}, new CancellationToken());
        Object index = make("RoadIndex", new Class<?>[] {List.class, nested("ComparisonWork")}, roads, work);
        List<Object> points = new ArrayList<>();
        for (int i = 0; i <= 5; i++) {
            double x = reverse ? 7.75 - i * 1.55 : i * 1.55;
            points.add(make("RidgePoint", new Class<?>[] {nested("Pixel"), double.class, double.class,
                    double.class, double.class, double.class}, null, x, 1., reverse ? -1. : 1., 0., 1.));
        }
        List<Object> edges = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            double x = reverse ? 7.75 - (i + .5) * 1.55 : (i + .5) * 1.55;
            boolean direct = allDirect || (i != (reverse ? 0 : 4) && (!interiorGap || i != 2));
            Object match = make("RoadHit", new Class<?>[] {roadType, double.class, double.class,
                    double.class, double.class, double.class}, road, x, 0., 1., 0., 1.);
            edges.add(make("RidgeEdge", new Class<?>[] {point, point, double.class, double.class, double.class,
                    double.class, double.class, double.class, boolean.class, hit, double.class,
                    int.class, hit, nested("RoadProof")},
                    points.get(i), points.get(i + 1), x, 1., reverse ? -1. : 1., 0., 1.55, 1.,
                    direct, match, .5, i + 1, match, null));
        }
        Class<?> evidence = nested("Evidence");
        Object labels = Array.newInstance(evidence, 5);
        Object missing = evidence.getEnumConstants()[1];
        for (int i = 0; i < 5; i++) Array.set(labels, i, missing);
        Method recover = HighwayGapDetector.class.getDeclaredMethod("recoverDirectTerminalSpan", List.class,
                labels.getClass(), nested("RoadIndex"), ReviewScanOptions.class);
        recover.setAccessible(true);
        recover.invoke(null, edges, labels, index, new ReviewScanOptions(5, 7));
        List<String> result = new ArrayList<>();
        for (int i = 0; i < 5; i++) result.add(Array.get(labels, i).toString());
        return result;
    }

    @Test void boundedDirectSpanIsExplainedWithoutChangingItsLinkedTail() throws Exception {
        assertEquals(List.of("EXPLAINED", "EXPLAINED", "EXPLAINED", "EXPLAINED", "MISSING"),
                run(false, false, false, false, false));
        assertEquals(List.of("MISSING", "EXPLAINED", "EXPLAINED", "EXPLAINED", "EXPLAINED"),
                run(true, false, false, false, false));
    }

    @Test void roadEndsInteriorGapsAndAmbiguityRemainUnchanged() throws Exception {
        var missing = List.of("MISSING", "MISSING", "MISSING", "MISSING", "MISSING");
        assertEquals(missing, run(false, true, false, false, false));
        assertEquals(missing, run(false, false, true, false, false));
        assertEquals(missing, run(false, false, false, true, false));
        assertEquals(missing, run(false, false, false, false, true));
    }
}
