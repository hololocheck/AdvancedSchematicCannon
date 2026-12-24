package com.example.advancedschematicannon.block;

import java.util.Map;
import java.util.function.ToIntBiFunction;
import java.util.function.ToLongFunction;

/**
 * What a schematic's cell costs and where that is taken from: the two decisions alone, on plain values, so a test holds
 * them without Minecraft (see CannonReplaceRule). The block entity supplies the facts and does the taking.
 *
 * <p>The rule behind both: what is built costs what breaking it gives back, as far as Create's own cannon has it so (of
 * four candles in one cell it asks for one, and so does this one). Until 2026-12-25 every cell cost its block's own item
 * once, and one whose block has no item cost nothing. So a curved track was paid as one track and gave back all the track
 * of its curve, and a structure whose foot answers for the whole of it was built for nothing.</p>
 */
public final class CannonCost {

    private CannonCost() {
    }

    /** What a cell costs. */
    public enum Kind {
        /** The block's own item, once: the rule for nearly every block, and for all a filler sets. */
        OWN_ITEM,
        /** What Create's rule lists for it, which may be nothing. */
        LISTED,
        /** What breaking it gives. For water, fire or a portal that is nothing, and they are set for nothing. */
        DROPS,
        /** It is not set, only room for it is made. */
        LEFT_OUT
    }

    /**
     * @param listed  Create's rule lists items for the cell, or says that it costs none
     * @param refused the block, its block entity or a mod for them says that it is not to be set
     * @param hasItem this cannon knows an item for the block
     * @param part    it is a part of something that sets its parts itself, once it is told that it has been set down
     */
    public static Kind kind(boolean listed, boolean refused, boolean hasItem, boolean part) {
        if (listed) return Kind.LISTED;
        if (refused) return Kind.LEFT_OUT;
        if (hasItem) return Kind.OWN_ITEM;
        return part ? Kind.LEFT_OUT : Kind.DROPS;
    }

    /** What of a cell's cost is left to be paid as EMC; or the first item there is not enough of. */
    public record Rest<K>(long emc, K missing) {
    }

    /**
     * Each item of a cell's cost out of the chests first, then out of AE2, and what is left of it as EMC: the order a
     * single one is taken in. After the first there is not enough of, it asks for no other.
     *
     * @param chests   gives up to so many of an item and says how many it gave, or only counts them. {@code ae2} alike
     * @param emcEach  what one of an item is worth, 0 for one that has no EMC
     * @param emcThere how much EMC there is for the whole cell
     */
    public static <K> Rest<K> take(Map<K, Integer> cost, ToIntBiFunction<K, Integer> chests,
                                   ToIntBiFunction<K, Integer> ae2, ToLongFunction<K> emcEach, long emcThere) {
        long emc = 0;
        for (Map.Entry<K, Integer> need : cost.entrySet()) {
            K item = need.getKey();
            int left = need.getValue();
            left -= chests.applyAsInt(item, left);
            if (left > 0) left -= ae2.applyAsInt(item, left);
            if (left > 0) {
                long each = emcEach.applyAsLong(item);
                // Divided, not multiplied: a worth can be large enough for the product to run over.
                if (each <= 0 || each > (emcThere - emc) / left) return new Rest<>(0, item);
                emc += each * left;
            }
        }
        return new Rest<>(emc, null);
    }
}
