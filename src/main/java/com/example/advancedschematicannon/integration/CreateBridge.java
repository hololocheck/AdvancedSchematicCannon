package com.example.advancedschematicannon.integration;

import com.example.advancedschematicannon.AdvancedSchematicCannon;
import com.example.advancedschematicannon.block.NeededItem;
import com.simibubi.create.api.contraption.transformable.MovedBlockTransformerRegistries;
import com.simibubi.create.api.contraption.transformable.TransformableBlockEntity;
import com.simibubi.create.api.schematic.requirement.SchematicRequirementRegistries;
import com.simibubi.create.api.schematic.requirement.SpecialBlockItemRequirement;
import com.simibubi.create.api.schematic.state.SchematicStateFilter;
import com.simibubi.create.api.schematic.state.SchematicStateFilterRegistry;
import com.simibubi.create.content.contraptions.StructureTransform;
import com.simibubi.create.content.contraptions.bearing.MechanicalBearingBlockEntity;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.content.kinetics.belt.BeltBlock;
import com.simibubi.create.content.schematics.requirement.ItemRequirement;
import com.simibubi.create.foundation.utility.BlockHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractBannerBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What Create's own cannon asks the blocks of a schematic, for this one to ask as well: what a cell costs, what of its
 * block entity comes along, how that turns with the schematic, and which blocks finish themselves once they have been
 * set down.
 *
 * <p>Create's schematic rules are named in this class alone, and every way into it asks first whether there is a Create,
 * as ProjectEBridge does for ProjectE: without one a cell costs its block's own item, or nothing when there is none,
 * nothing turns, and only what {@link com.example.advancedschematicannon.block.CannonKeeps} names comes along.</p>
 */
public final class CreateBridge {

    private static final boolean LOADED = computeLoaded();
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    /** What turns a block, by where that stood when the schematic was made. */
    private static final Set<String> DRIVE = Set.of("Speed", "Source", "Network", "Sequence", "NeedsSpeedUpdate");

    /** That a bearing carries something round, which is no block of the schematic: it would never take up what is before it. */
    private static final Set<String> CARRIES = Set.of("Running", "Angle", "SequencedAngleLimit", "LastException", "LastGenerated");

    /** The mods with a block that finishes itself. */
    private static @Nullable Set<String> finishing;

    private CreateBridge() {
    }

    private static boolean computeLoaded() {
        try {
            return ModList.get() != null && ModList.get().isLoaded("create");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * What a cell costs by Create's rule.
     *
     * @param items   how many of what; null when Create's cannon does not set the cell
     * @param refused that is what the block, its block entity or a mod for them says, not the rule for all without an item
     */
    public record Cost(@Nullable Map<NeededItem, Integer> items, boolean refused) {
    }

    /**
     * What a cell costs, or null when there is no Create or the asking fails.
     *
     * @param be what the cell's block entity will hold; it need not be in the world
     */
    public static @Nullable Cost cost(BlockState state, @Nullable BlockEntity be) {
        if (!LOADED) return null;
        try {
            ItemRequirement needed = ItemRequirement.of(state, be);
            if (needed.isInvalid()) {
                return new Cost(null, state.getBlock().asItem() != Items.AIR || namesItsCost(state.getBlock()));
            }
            Map<NeededItem, Integer> items = new LinkedHashMap<>();
            for (ItemRequirement.StackRequirement need : needed.getRequiredItems()) {
                // The other usage wears a tool out, which only entities ask for (Super Glue).
                if (need.usage != ItemRequirement.ItemUseType.CONSUME || need.stack.isEmpty()) continue;
                // Of a banner Create wants one with the pattern on it. Here any will do.
                boolean certain = need instanceof ItemRequirement.StrictNbtStackRequirement && !(state.getBlock() instanceof AbstractBannerBlock);
                items.merge(certain ? NeededItem.like(need.stack) : NeededItem.any(need.stack.getItem()), need.stack.getCount(), Integer::sum);
            }
            // Create's cannon asks the lower half of a plant alone, for all of it; this one pays for each half.
            if (state.getBlock() instanceof DoublePlantBlock) items.replaceAll((item, count) -> (count + 1) / 2);
            return new Cost(items, false);
        } catch (Throwable t) {
            report("what costs", state.getBlock(), t);
            return null;
        }
    }

    /**
     * What Create's cannon would set of all that a block entity holds: what a player has set on it, and no item but what
     * hangs on a placard, which {@link #cost} names. Null when that is nothing.
     *
     * <p>Nor what drives it: Create tells a block that it has been moved before it reads this, and then that is passed
     * over. Until 2026-12-30 a copied bearing was driven by the shaft at the first one, wherever it stood, and drove others.</p>
     *
     * @param be as for {@link #cost}, but it knows its level
     */
    public static @Nullable CompoundTag safeData(BlockEntity be) {
        if (!LOADED) return null;
        try {
            CompoundTag data = BlockHelper.prepareBlockEntityData(be.getLevel(), be.getBlockState(), be);
            if (data != null && be instanceof KineticBlockEntity) DRIVE.forEach(data::remove);
            if (data != null && be instanceof MechanicalBearingBlockEntity) CARRIES.forEach(data::remove);
            return data;
        } catch (Throwable t) {
            report("what comes along with", be.getBlockState().getBlock(), t);
            return null;
        }
    }

    /** A block state that no longer says there is something in the block, where a mod has given Create a rule for that. */
    public static BlockState emptied(BlockState state) {
        if (!LOADED) return state;
        try {
            SchematicStateFilterRegistry.StateFilter rule = SchematicStateFilterRegistry.REGISTRY.get(state.getBlock());
            if (rule != null) return rule.filterStates(null, state);
            return state.getBlock() instanceof SchematicStateFilter block ? block.filterStates(null, state) : state;
        } catch (Throwable t) {
            report("what is in", state.getBlock(), t);
            return state;
        }
    }

    /** Whether it is a cell of a belt. */
    public static boolean isBelt(BlockState state) {
        if (!LOADED) return false;
        try {
            return state.getBlock() instanceof BeltBlock;
        } catch (Throwable t) {
            report("whether a belt is", state.getBlock(), t);
            return false;
        }
    }

    /** Where the cell after this one is on its belt, or the one before it; null at that end of the belt. */
    public static @Nullable BlockPos nextOnBelt(BlockState state, BlockPos pos, boolean forward) {
        if (!LOADED) return null;
        try {
            return BeltBlock.nextSegmentPosition(state, pos, forward);
        } catch (Throwable t) {
            report("what is next on", state.getBlock(), t);
            return null;
        }
    }

    /** Whether what the block entity of such a block holds turns with its schematic. */
    public static boolean turns(BlockState state) {
        if (!LOADED || !(state.getBlock() instanceof EntityBlock block)) return false;
        try {
            return turnsItself(block.newBlockEntity(BlockPos.ZERO, state));
        } catch (Throwable t) {
            report("how to turn", state.getBlock(), t);
            return false;
        }
    }

    /**
     * What a block entity holds, turned as its schematic is: mirrored first, as the cells are. Null when that fails.
     *
     * @param be a copy that knows its level and is not in the world: it is turned
     */
    public static @Nullable CompoundTag turned(BlockEntity be, Rotation rotation, Mirror mirror) {
        if (!LOADED) return null;
        try {
            new StructureTransform(BlockPos.ZERO, Direction.Axis.Y, rotation, mirror).apply(be);
            return be.saveWithFullMetadata(be.getLevel().registryAccess());
        } catch (Throwable t) {
            report("how to turn", be.getBlockState().getBlock(), t);
            return null;
        }
    }

    /**
     * Whether a block has to be told that it has been set down, as Create's cannon tells every block. It is one that is
     * made for being built from a schematic: it names its cost, and its block entity turns itself. A track looks for the
     * other end of its curves then, a catenary mast sets its parts.
     */
    public static boolean finishesItself(BlockState state) {
        if (!LOADED) return false;
        try {
            return namesItsCost(state.getBlock()) && turns(state);
        } catch (Throwable t) {
            report("whether there is more to", state.getBlock(), t);
            return false;
        }
    }

    /**
     * Whether a block without an item can be a part that such a block sets: it is of a mod that has one, and what its
     * block entity holds, which is where the rest of it stands, nobody turns.
     */
    public static boolean isPart(BlockEntity be) {
        if (!LOADED || turns(be.getBlockState())) return false;
        if (finishing == null) {
            Set<String> mods = new HashSet<>();
            for (Block block : BuiltInRegistries.BLOCK) {
                if (finishesItself(block.defaultBlockState())) mods.add(modOf(block));
            }
            finishing = mods;
        }
        return finishing.contains(modOf(be.getBlockState().getBlock()));
    }

    private static String modOf(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).getNamespace();
    }

    private static boolean namesItsCost(Block block) {
        return block instanceof SpecialBlockItemRequirement || SchematicRequirementRegistries.BLOCKS.get(block) != null;
    }

    private static boolean turnsItself(@Nullable BlockEntity be) {
        return be instanceof TransformableBlockEntity
                || be != null && MovedBlockTransformerRegistries.BLOCK_ENTITY_TRANSFORMERS.get(be.getType()) != null;
    }

    /** Once for each block: a cell that waits for its material is asked again and again. */
    private static void report(String what, Block block, Throwable t) {
        if (REPORTED.add(what + block)) {
            AdvancedSchematicCannon.LOGGER.warn("[Create] could not find out {} {}", what, BuiltInRegistries.BLOCK.getKey(block), t);
        }
    }
}
