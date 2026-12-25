package com.example.advancedschematicannon.block;

import com.mojang.brigadier.StringReader;
import net.minecraft.commands.arguments.item.ItemInput;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * An item that a cell costs. Any one of its kind will do, whatever a player has done to it, unless the cell is for one in
 * particular, and then it is that to its last component: a facade or a conduit says in a component what it is made of, and
 * on a placard hangs one certain sword.
 *
 * @param made the components it has to have; null when any one of its kind will do
 */
public record NeededItem(Item item, @Nullable DataComponentPatch made) {

    /** A longer one is no name any more: a written book would have all its pages in it. */
    private static final int LONGEST_NAME = 200;

    public static NeededItem any(Item item) {
        return new NeededItem(item, null);
    }

    public static NeededItem like(ItemStack stack) {
        return new NeededItem(stack.getItem(), stack.getComponentsPatch());
    }

    public boolean is(ItemStack there) {
        return there.is(item) && (made == null || made.equals(there.getComponentsPatch()));
    }

    public ItemStack stack(int count) {
        ItemStack stack = new ItemStack(item, count);
        if (made != null) stack.applyComponents(made);
        return stack;
    }

    /**
     * What the list of a job calls it: its id, and with it what it is made of, as the game's commands write that. That is
     * one component; several come in another order after a restart, and the list is saved.
     */
    public String name(HolderLookup.Provider registries) {
        String id = BuiltInRegistries.ITEM.getKey(item).toString();
        if (made == null || made.size() != 1) return id;
        String whole = new ItemInput(BuiltInRegistries.ITEM.wrapAsHolder(item), made).serialize(registries);
        return whole.length() > LONGEST_NAME ? id : whole;
    }

    /** What has such a name: any one of the kind when that is only an id. Null when there is nothing of that name. */
    @Nullable
    public static NeededItem named(String name, HolderLookup.Provider registries) {
        try {
            ItemParser.ItemResult found = new ItemParser(registries).parse(new StringReader(name));
            ItemStack stack = new ItemStack(found.item(), 1, found.components());
            if (stack.isEmpty()) return null;
            return stack.getComponentsPatch().isEmpty() ? any(stack.getItem()) : like(stack);
        } catch (Exception e) {
            return null;
        }
    }
}
