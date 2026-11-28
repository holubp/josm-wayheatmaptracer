package org.openstreetmap.josm.plugins.wayheatmaptracer.model;

import java.util.HashSet;
import java.util.List;
import org.openstreetmap.josm.plugins.wayheatmaptracer.model.FinalRoutePointId.ExistingWayNodeOccurrence;
import org.openstreetmap.josm.plugins.wayheatmaptracer.service.quality.PostprocessingValidationWork;

/** Identity and range checks for one selected closed way in a detached snapshot. */
public final class ClosedWayOccurrences {
    private ClosedWayOccurrences() { }

    public static boolean canonical(List<PrimitiveKey> keys) {
        if (keys.size() < 4 || !keys.get(0).equals(keys.get(keys.size() - 1))) {
            return false;
        }
        PostprocessingValidationWork.charge(keys.size());
        return new HashSet<>(keys.subList(0, keys.size() - 1)).size() == keys.size() - 1;
    }

    public static boolean ownsClosingPair(List<PrimitiveKey> keys, OccurrenceRange range) {
        return range.firstIndex() == 0 && range.lastIndex() == keys.size() - 1 && canonical(keys);
    }

    public static boolean protectedPair(NetworkSnapshot snapshot, DetachedWay way, OccurrenceRange range) {
        if (!ownsClosingPair(way.nodeKeys(), range)) {
            return false;
        }
        PrimitiveKey seam = way.nodeKeys().get(0);
        return snapshot.closure().protectedExistingNodeKeys().contains(seam)
            && !snapshot.closure().movableExistingNodeKeys().contains(seam)
            && !snapshot.closure().removableExistingNodeKeys().contains(seam);
    }

    public static int proposedLastIndex(DetachedWay source, DetachedWay proposed, OccurrenceRange range,
        PrimitiveKey boundary) {
        if (ownsClosingPair(source.nodeKeys(), range)) {
            return canonical(proposed.nodeKeys()) && proposed.nodeKeys().get(0).equals(boundary)
                && source.nodeKeys().get(0).equals(boundary) ? proposed.nodeKeys().size() - 1 : -1;
        }
        return proposed.nodeKeys().indexOf(boundary);
    }

    /** Verifies a final route's typed layout. Callers must separately prove both coordinates are fixed. */
    public static boolean routePair(List<FinalRoutePointId> identities, List<MetricPoint> points) {
        int last = identities.size() - 1;
        if (last < 3 || points.size() != identities.size()
            || !(identities.get(0) instanceof ExistingWayNodeOccurrence first)
            || !(identities.get(last) instanceof ExistingWayNodeOccurrence closing)
            || first.originalOccurrenceIndex() != 0 || closing.originalOccurrenceIndex() < 3
            || !first.wayKey().equals(closing.wayKey()) || !first.nodeKey().equals(closing.nodeKey())
            || !points.get(0).equals(points.get(last))) {
            return false;
        }
        var seen = new HashSet<PrimitiveKey>();
        seen.add(first.nodeKey());
        int previous = first.originalOccurrenceIndex();
        for (int index = 1; index < last; index++) {
            PostprocessingValidationWork.visit();
            if (identities.get(index) instanceof ExistingWayNodeOccurrence inner) {
                if (!inner.wayKey().equals(first.wayKey()) || !seen.add(inner.nodeKey())
                    || inner.originalOccurrenceIndex() <= previous
                    || inner.originalOccurrenceIndex() >= closing.originalOccurrenceIndex()) {
                    return false;
                }
                previous = inner.originalOccurrenceIndex();
            }
        }
        return true;
    }
}
