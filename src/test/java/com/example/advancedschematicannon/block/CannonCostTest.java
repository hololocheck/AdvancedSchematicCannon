package com.example.advancedschematicannon.block;

import com.example.advancedschematicannon.block.CannonCost.Kind;
import com.example.advancedschematicannon.block.CannonCost.Rest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.ToIntBiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** What a schematic's cell costs and where it is taken from ({@link CannonCost}), on plain values. */
class CannonCostTest {

    /** listed, refused, has an item, is only a part: what it costs. */
    private static final String[] KINDS = {
            // Create's rule lists items: that is the price, whoever has said it.
            "+ + + -  LISTED", "+ + - -  LISTED", "+ - + -  LISTED", "+ - - -  LISTED", "+ - - +  LISTED", "+ + - +  LISTED",
            // The block says that it is not to be set: a mast that has no structure.
            "- + - -  LEFT_OUT", "- + - +  LEFT_OUT", "- + + -  LEFT_OUT",
            // Create's rule knows no item, but this cannon finds one by the block's name.
            "- - + -  OWN_ITEM", "- - + +  OWN_ITEM",
            // No item: a flower in a pot, water; and an arm of a mast, which the foot of it sets.
            "- - - -  DROPS", "- - - +  LEFT_OUT",
    };

    @Test
    @DisplayName("what a cell costs, row by row")
    void kinds() {
        for (String row : KINDS) {
            String[] c = row.split("\\s+");
            Kind kind = CannonCost.kind(c[0].equals("+"), c[1].equals("+"), c[2].equals("+"), c[3].equals("+"));
            assertEquals(Kind.valueOf(c[4]), kind, row);
        }
    }

    /** A place that only says how many of an item it has. */
    private static ToIntBiFunction<String, Integer> counts(Map<String, Integer> there) {
        return (item, n) -> Math.min(n, there.getOrDefault(item, 0));
    }

    /** The same place when they are taken out of it. */
    private static ToIntBiFunction<String, Integer> gives(Map<String, Integer> there) {
        return (item, n) -> {
            int got = counts(there).applyAsInt(item, n);
            there.merge(item, -got, Integer::sum);
            return got;
        };
    }

    private static Rest<String> take(Map<String, Integer> cost, ToIntBiFunction<String, Integer> chests,
                                     ToIntBiFunction<String, Integer> ae2, Map<String, Long> worth, long emc) {
        return CannonCost.take(cost, chests, ae2, k -> worth.getOrDefault(k, 0L), emc);
    }

    private static Map<String, Integer> items(Object... of) {
        Map<String, Integer> items = new LinkedHashMap<>();
        for (int i = 0; i < of.length; i += 2) items.put((String) of[i], (Integer) of[i + 1]);
        return items;
    }

    private static Map<String, Integer> mast() {
        return items("pole", 10, "truss", 4, "insulator", 2);
    }

    @Test
    @DisplayName("the chests first, then AE2, what is left as EMC")
    void theOrder() {
        Map<String, Integer> chests = items("pole", 64, "truss", 1), ae2 = items("pole", 64, "truss", 2, "insulator", 1);
        Rest<String> rest = take(mast(), gives(chests), gives(ae2), Map.of("truss", 100L, "insulator", 7L), 107);
        assertNull(rest.missing());
        assertEquals(items("pole", 54, "truss", 0, "insulator", 0), chests);
        assertEquals(items("pole", 64, "truss", 0, "insulator", 0), ae2);
        assertEquals(107, rest.emc(), "one truss and one insulator");
    }

    @Test
    @DisplayName("one item short: it is named, and nothing after it is asked for")
    void oneShort() {
        for (String item : mast().keySet()) {
            Map<String, Integer> chests = mast();
            chests.merge(item, -1, Integer::sum);
            Rest<String> rest = take(mast(), gives(chests), counts(Map.of()), Map.of(), 1_000_000);
            assertEquals(item, rest.missing());
            assertEquals(0, rest.emc());
            boolean after = false;
            for (String other : mast().keySet()) {
                if (after) assertEquals(mast().get(other), chests.get(other), other + " after " + item);
                after |= other.equals(item);
            }
        }
        assertNull(take(mast(), gives(mast()), counts(Map.of()), Map.of(), 0).missing(), "with all of them there it is paid");
    }

    @Test
    @DisplayName("EMC is counted over the whole cell, not item by item")
    void emcOnce() {
        Map<String, Integer> cost = items("track", 6, "girder", 12);
        ToIntBiFunction<String, Integer> none = counts(Map.of());
        Map<String, Long> worth = Map.of("track", 10L, "girder", 5L);
        assertEquals(120, take(cost, none, none, worth, 120).emc());
        assertEquals("girder", take(cost, none, none, worth, 119).missing(), "enough for each, not for both");
    }

    @Test
    @DisplayName("items that are counted twice are taken once: the rest is EMC")
    void countedByTwoPlaces() {
        // AE2 reads the chest beside the cannon: both say 5, and they are the same 5.
        Map<String, Integer> cost = Map.of("pole", 10), same = items("pole", 5);
        Map<String, Long> worth = Map.of("pole", 10L);
        assertEquals(new Rest<String>(0, null), take(cost, counts(same), counts(same), worth, 0), "counted, there is enough");
        assertEquals(new Rest<String>(50, null), take(cost, gives(same), gives(same), worth, 50));
        same.put("pole", 5);
        assertEquals("pole", take(cost, gives(same), gives(same), worth, 49).missing());
    }

    @Test
    @DisplayName("what the chests have counted twice, AE2 is asked for")
    void countedByTwoSides() {
        // Two sides of the cannon show the same 10, and AE2 has 10 of its own.
        Map<String, Integer> cost = Map.of("pole", 20), chests = items("pole", 10), ae2 = items("pole", 10);
        ToIntBiFunction<String, Integer> twice = (item, n) -> Math.min(n, 2 * chests.get(item));
        assertEquals(new Rest<String>(0, null), take(cost, twice, counts(ae2), Map.of(), 0), "counted, AE2 is not needed");
        assertEquals(new Rest<String>(0, null), take(cost, gives(chests), gives(ae2), Map.of(), 0));
        assertEquals(items("pole", 0), chests);
        assertEquals(items("pole", 0), ae2);
    }

    @Test
    @DisplayName("a worth that would run over is too much, not a gain")
    void noOverflow() {
        ToIntBiFunction<String, Integer> none = counts(Map.of());
        Map<String, Long> worth = Map.of("star", Long.MAX_VALUE / 2);
        assertEquals("star", take(Map.of("star", 3), none, none, worth, Long.MAX_VALUE).missing());
        assertEquals(Long.MAX_VALUE / 2, take(Map.of("star", 1), none, none, worth, Long.MAX_VALUE).emc());
    }

    @Test
    @DisplayName("what costs nothing is paid at once")
    void nothing() {
        assertEquals(new Rest<String>(0, null), take(Map.of(), counts(Map.of()), counts(Map.of()), Map.of(), 0));
    }
}
