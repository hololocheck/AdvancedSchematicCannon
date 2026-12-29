package com.example.advancedschematicannon.block;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Which cells of a schematic are one belt: the decision alone, on plain places, so a test holds it without Minecraft (see
 * CannonReplaceRule). The block entity knows the cells, and Create which cell is next to which on a belt.
 *
 * <p>Each cell of Create's belts knows the head of its belt by the place it has in the world, and hands what is put on it to
 * that. In a schematic that is a place where the belt was copied. Until 2026-12-30 the cannon took it over: a copied belt
 * turned, and moved nothing. Create's own cannon does not copy it either, it lays the belt anew.</p>
 *
 * <p>So this goes by how the cells stand, not by what the file says of them. Then it does not matter where the file comes
 * from (a copy of such a copy names a head that is not in it), nor that an upright belt has its other end for a head once it
 * has turned. Of a belt that is cut off by the edge of the schematic, the cells that are there are a belt of their own;
 * none ever names one that is outside.</p>
 */
public final class CannonBelts {

    private CannonBelts() {
    }

    /** What a cell knows of its belt: where the head is, how many cells it is behind that, and how many there are. */
    public record Place<P>(P head, int index, int length) {
    }

    /**
     * @param cells where there is a belt
     * @param next  the cell after one of these on its belt (true) or before it; null at that end of the belt
     */
    public static <P> Map<P, Place<P>> places(Set<P> cells, BiFunction<P, Boolean, P> next) {
        Map<P, Place<P>> places = new HashMap<>();
        for (P head : cells) {
            if (joined(cells, next, head, false) != null) continue;
            List<P> belt = new ArrayList<>();
            for (P at = head; at != null; at = joined(cells, next, at, true)) belt.add(at);
            for (int i = 0; i < belt.size(); i++) places.put(belt.get(i), new Place<>(head, i, belt.size()));
        }
        return places;
    }

    /** The same cells in the same order, but for the head of each belt: that comes before the first other cell of it. */
    public static <C, P> List<C> headsFirst(List<C> cells, Function<C, P> at, Map<P, Place<P>> places) {
        Map<P, C> heads = new HashMap<>();
        for (C cell : cells) {
            Place<P> place = places.get(at.apply(cell));
            if (place != null && place.index() == 0) heads.put(place.head(), cell);
        }
        List<C> ordered = new ArrayList<>(cells.size());
        for (C cell : cells) {
            Place<P> place = places.get(at.apply(cell));
            C head = place == null ? null : heads.remove(place.head());
            if (head != null) ordered.add(head);
            if (place == null || place.index() != 0) ordered.add(cell);
        }
        return ordered;
    }

    /** The cell next to one on its belt, when there is one and it says the same of this one. */
    private static <P> P joined(Set<P> cells, BiFunction<P, Boolean, P> next, P at, boolean forward) {
        P there = next.apply(at, forward);
        return there != null && cells.contains(there) && Objects.equals(next.apply(there, !forward), at) ? there : null;
    }
}
