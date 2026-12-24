package com.example.advancedschematicannon.block;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * That the cannon does for a schematic's cell what Create's own does: what the block entity holds turns with the
 * schematic, the cell costs what the block says it costs, and the block is told that it has been set down.
 *
 * <p>Until 2026-12-25 it did none of the three. In a turned schematic a curved track kept the direction it had where it
 * was copied and led to the wrong cell; a block without an item was set for nothing, and a structure whose foot answers
 * for all of it (a catenary mast) could be broken for materials nobody had paid.</p>
 *
 * <p>This repo's unit-test classpath has neither Minecraft nor Create (see CannonOwnershipTest), so this reads the
 * source; {@link CannonCostTest} calls the rule itself. The functions that a loss of material or a wrong copy can come
 * from stand in here whole: whoever changes one changes it here too, and has a real client build something with it, for
 * what Create answers and what stands in the world afterwards no test here can say.</p>
 */
class CannonAsksCreateTest {

    private static final String BLOCK_ENTITY = "block/EMCSchematicCannonBlockEntity.java";
    private static final String BRIDGE = "integration/CreateBridge.java";
    private static final String AE2 = "integration/AE2Integration.java";

    /** What has to be found in a file: code as it stands there but for its comments and how it is laid out; "..." is anything between. */
    private record Wire(String what, String file, String code) {
    }

    private static final List<Wire> WIRED = List.of(
            // What a cell's block entity holds is turned when the schematic is read, and once.
            new Wire("what a block entity holds turns where its cell does", BLOCK_ENTITY, """
                    blockNbt = rotateDirectionalNbt(blockNbt, rotation, mirror);
                    blockNbt = turned(new BlockPlacement(absolutePos, blockState, blockNbt), rotation, mirror);"""),
            new Wire("a copy turns, and the cell gets what that holds", BLOCK_ENTITY, """
                    CompoundTag turned(BlockPlacement cell, Rotation rotation, Mirror mirror) {
                        if (!(level instanceof ServerLevel serverLevel) || !CreateBridge.turns(cell.state())) return cell.nbt();
                        BlockEntity be = unplaced(serverLevel, cell);
                        CompoundTag turned = be == null ? null : CreateBridge.turned(be, rotation, mirror);
                        return turned == null ? cell.nbt() : turned;"""),
            new Wire("the copy is one that is not in the world, and holds what the cell holds", BLOCK_ENTITY, """
                    BlockEntity unplaced(ServerLevel serverLevel, BlockPlacement cell) {
                        if (!(cell.state().getBlock() instanceof EntityBlock block)) return null;
                        try {
                            BlockEntity be = block.newBlockEntity(cell.pos(), cell.state());
                            if (be == null) return null;
                            if (cell.nbt() != null) read(be, cell.pos(), cell.nbt(), cell.state(), serverLevel);
                            be.setLevel(serverLevel);
                            return be;"""),
            new Wire("what stands in the world is given that as it is", BLOCK_ENTITY, """
                    BlockEntity be = serverLevel.getBlockEntity(pos);
                    if (be == null) return;
                    try {
                        read(be, pos, nbt, targetState, serverLevel);
                        be.setChanged();"""),
            new Wire("all of it", BLOCK_ENTITY, """
                    CompoundTag restored = nbt.copy();
                    restored.putInt("x", pos.getX());
                    restored.putInt("y", pos.getY());
                    restored.putInt("z", pos.getZ());
                    fixOrientationNbt(restored, targetState);
                    be.loadWithComponents(restored, serverLevel.registryAccess());"""),
            new Wire("a job that is taken in now has been turned", BLOCK_ENTITY,
                    "private boolean placementsTurned = true;"),
            new Wire("one that an older version has saved does not say so", BLOCK_ENTITY, """
                    tag.putBoolean("PlacementsTurned", placementsTurned); ...
                    placementsTurned = tag.getBoolean("PlacementsTurned");"""),
            new Wire("and turns, once, before its next cell", BLOCK_ENTITY, """
                    void serverTick() { ...
                    if (!placementsTurned) {
                        placementsTurned = true;
                        turnOldJob();
                    } ...
                    pendingPlacements.iterator()"""),
            new Wire("as its schematic is, with a price for each cell", BLOCK_ENTITY, """
                    void turnOldJob() {
                        if (fillerJob || pendingPlacements.isEmpty()) return;
                        ItemStack schematic = itemHandler.getStackInSlot(SLOT_SCHEMATIC);
                        Rotation rotation = getSchematicRotation(schematic);
                        Mirror mirror = getSchematicMirror(schematic);
                        List<BlockPlacement> cells = new ArrayList<>(pendingPlacements);
                        if (rotation != Rotation.NONE || mirror != Mirror.NONE) {
                            cells.replaceAll(p -> p.nbt() == null ? p : new BlockPlacement(p.pos(), p.state(), turned(p, rotation, mirror)));
                        }
                        queue(cells);
                        setChanged();
                        syncToClient();"""),
            // What a cell costs.
            new Wire("every cell of a job is asked for its price before anything is taken or set", BLOCK_ENTITY,
                    "CellCost cost = costOf(placement); ... mayPlace( ... setBlock("),
            new Wire("a cell that waits keeps its price: what breaking it gives can be a matter of luck", BLOCK_ENTITY, """
                    if (cell != pricedCell) {
                        pricedCost = price(cell);
                        pricedCell = cell;
                    }
                    return pricedCost;"""),
            new Wire("a filler's block and an AE2 cable bus cost what they did", BLOCK_ENTITY, """
                    CellCost price(BlockPlacement cell) {
                        BlockState target = cell.state();
                        if (fillerJob || target.isAir() || !(level instanceof ServerLevel serverLevel)
                                || CABLE_BUS_ID.equals(BuiltInRegistries.BLOCK.getKey(target.getBlock()))) {
                            return CellCost.OWN_ITEM;"""),
            new Wire("Create is asked with what the cell holds; without its answer a cell costs its own item, as it did", BLOCK_ENTITY, """
                    BlockEntity be = unplaced(serverLevel, cell);
                    CreateBridge.Cost cost = CreateBridge.cost(target, be);
                    if (cost == null) return CellCost.OWN_ITEM;"""),
            new Wire("the price is the one the rule says", BLOCK_ENTITY, """
                    ItemStack own = getItemForBlock(target);
                    Map<Item, Integer> drops = cost.items() == null && own.isEmpty() ? drops(serverLevel, cell, be) : Map.of();
                    boolean part = be != null && drops.isEmpty() && holdsData(cell.nbt()) && CreateBridge.isPart(be);
                    CannonCost.Kind kind = CannonCost.kind(cost.items() != null, cost.refused(), !own.isEmpty(), part);
                    Map<Item, Integer> items = switch (kind) {
                        case LISTED -> cost.items();
                        case DROPS -> drops;
                        case OWN_ITEM, LEFT_OUT -> Map.of();
                    };
                    return items.equals(Map.of(own.getItem(), 1)) ? CellCost.OWN_ITEM : new CellCost(kind, items);"""),
            new Wire("a block without data is no part", BLOCK_ENTITY,
                    "return nbt != null && !Set.of(\"id\", \"x\", \"y\", \"z\").containsAll(nbt.getAllKeys());"),
            new Wire("what breaking a block gives is all that its loot has", BLOCK_ENTITY, """
                    for (ItemStack stack : Block.getDrops(cell.state(), serverLevel, cell.pos(), be)) {
                        if (!stack.isEmpty()) items.merge(stack.getItem(), stack.getCount(), Integer::sum);
                    } ...
                    return items;"""),
            // The list on the screen, and what is left out.
            new Wire("the list has what the cells cost, and room for what is left out is made before what that belongs to is set", BLOCK_ENTITY, """
                    void queue(List<BlockPlacement> placements) {
                        pendingPlacements.clear();
                        blockSummary.clear();
                        List<BlockPlacement> rest = new ArrayList<>();
                        for (BlockPlacement p : placements) {
                            CellCost cost = costOf(p);
                            (cost.kind() == CannonCost.Kind.LEFT_OUT ? pendingPlacements : rest).add(p);
                            cost.items().forEach((item, n) -> blockSummary.merge(BuiltInRegistries.ITEM.getKey(item).toString(), n, Integer::sum));
                            if (cost.kind() != CannonCost.Kind.OWN_ITEM) continue; ...
                        pendingPlacements.addAll(rest);"""),
            new Wire("a new job is taken in like that, once it is known whose it is", BLOCK_ENTITY, """
                    void loadPlacements(List<BlockPlacement> placements, boolean fillerJob) {
                        this.fillerJob = fillerJob; ...
                        queue(placements);
                        setChanged();
                        syncToClient();"""),
            new Wire("a cell that is done with goes from the list with all that it costs", BLOCK_ENTITY, """
                    void updateSummaryCount(BlockState targetState, @Nullable CompoundTag nbt, CellCost cost) {
                        cost.items().forEach((item, n) -> blockSummary.computeIfPresent(
                                BuiltInRegistries.ITEM.getKey(item).toString(), (k, v) -> v > n ? v - n : null));
                        if (targetState.isAir() || cost.kind() != CannonCost.Kind.OWN_ITEM) return;"""),
            new Wire("one that is passed over, one that is set", BLOCK_ENTITY, """
                    if (!canPlace) { it.remove(); placedBlocks++; updateSummaryCount(originalState, placement.nbt(), cost); continue; }
                    if (skipTileEntities && existingState.hasBlockEntity()) { it.remove(); placedBlocks++; updateSummaryCount(originalState, placement.nbt(), cost); continue; } ...
                    if (skipMissing) { it.remove(); placedBlocks++; updateSummaryCount(originalState, placement.nbt(), cost); ...
                    } else { updateSummaryCount(originalState, null, cost); }"""),
            new Wire("what is left out is not set, only room for it is made; what stands there already is it", BLOCK_ENTITY, """
                    if (cost.kind() == CannonCost.Kind.LEFT_OUT) {
                        if (existingState.isAir() || existingState.is(originalState.getBlock())) {
                            it.remove();
                            placedBlocks++;
                            continue;
                        }
                        targetState = Blocks.AIR.defaultBlockState(); ... setBlock("""),
            // How it is paid.
            new Wire("what costs more than its own item is paid for; what is missing is named, and AE2 asked to craft it", BLOCK_ENTITY, """
                    } else if (cost.kind() != CannonCost.Kind.OWN_ITEM) {
                        long emcBefore = cachedPlayerEmc;
                        Item missing = pay(cost.items(), owner);
                        materialsAcquired = missing == null;
                        materialSource = "listed";
                        emcSyncNeeded |= cachedPlayerEmc != emcBefore;
                        if (!materialsAcquired) {
                            missingBlockName = BuiltInRegistries.ITEM.getKey(missing).toString();
                            tryRequestAutoCraft(missing, Math.max(cost.items().get(missing), blockSummary.getOrDefault(missingBlockName, 0)));"""),
            new Wire("unless only chests are to be asked", BLOCK_ENTITY, """
                    void tryRequestAutoCraft(Item item, long amount) {
                        if (!ae2Available || storageMode == StorageMode.CHEST_ONLY) return;
                        AE2Integration.tryAutoCraft(ae2GridNodeManager, new ItemStack(item), level, worldPosition, amount);"""),
            new Wire("a cell that waits only counts, and EMC only when it is switched on", BLOCK_ENTITY, """
                    Item pay(Map<Item, Integer> cost, ServerPlayer owner) {
                        ToLongFunction<Item> emcEach = item -> isUseEmc() ? getEmcValue(new ItemStack(item)) : 0L;
                        long emcThere = Math.max(internalEmcBuffer, cachedPlayerEmc);
                        CannonCost.Rest<Item> rest = CannonCost.take(cost, (item, count) -> takeFromInventory(item, count, null),
                                (item, count) -> takeFromAE2(item, count, null), emcEach, emcThere);
                        if (rest.missing() != null) return rest.missing();"""),
            new Wire("then all of it is taken, and goes back when it is not enough", BLOCK_ENTITY, """
                    List<ItemStack> taken = new ArrayList<>();
                    rest = CannonCost.take(cost, (item, count) -> takeFromInventory(item, count, taken),
                            (item, count) -> takeFromAE2(item, count, taken), emcEach, emcThere);
                    if (rest.missing() != null) {
                        giveBack(taken);
                        return rest.missing();
                    }"""),
            new Wire("and when there is not the EMC for the rest", BLOCK_ENTITY, """
                    if (rest.emc() > 0) {
                        if (internalEmcBuffer >= rest.emc()) {
                            internalEmcBuffer -= rest.emc();
                        } else if (!consumeEmc(owner, rest.emc())) {
                            giveBack(taken);
                            return cost.keySet().iterator().next();
                        }
                        totalEmcUsed += rest.emc();
                    }
                    return null;"""),
            new Wire("a chest is asked for the item alone; one that is counted keeps it, and what comes out is remembered", BLOCK_ENTITY, """
                    int takeFromInventory(Item item, int count, @Nullable List<ItemStack> taken) {
                        int got = 0;
                        for (IItemHandler handler : cachedInventoryHandlers) {
                            for (int slot = 0; slot < handler.getSlots() && got < count; slot++) {
                                ItemStack there = handler.getStackInSlot(slot);
                                if (!there.is(item) || handler.extractItem(slot, 1, true).isEmpty()) continue;
                                if (taken == null) {
                                    got += Math.min(count - got, there.getCount());
                                    continue;
                                }
                                ItemStack out;
                                while (got < count && !(out = handler.extractItem(slot, count - got, false)).isEmpty()) {
                                    got += out.getCount();
                                    taken.add(out);
                                }
                            }
                        }
                        return got;"""),
            new Wire("AE2 alike, but not when only chests are to be asked", BLOCK_ENTITY, """
                    int takeFromAE2(Item item, int count, @Nullable List<ItemStack> taken) {
                        if (count == 0 || !ae2Available || storageMode == StorageMode.CHEST_ONLY) return 0;
                        int got = AE2Integration.extractItems(ae2GridNodeManager, new ItemStack(item), count, taken == null, level, worldPosition);
                        if (got > 0 && taken != null) taken.add(new ItemStack(item, got));
                        return got;"""),
            new Wire("which does as it is told", AE2,
                    "return extractItemsInternal(gridNodeManager, needed, count, simulate, level, cannonPos);"),
            new Wire("the cannon's own network and those beside it, each once", AE2, """
                    var own = getActiveGrid(gridNodeManager);
                    if (own != null) grids.put(own, getActionSource(gridNodeManager));
                    for (Direction dir : Direction.values()) {
                        var host = level.getCapability(
                                appeng.api.AECapabilities.IN_WORLD_GRID_NODE_HOST, cannonPos.relative(dir));
                        var node = host == null ? null : host.getGridNode(dir.getOpposite());
                        var grid = node == null ? null : node.getGrid();
                        if (grid != null) grids.putIfAbsent(grid, appeng.api.networking.security.IActionSource.empty());"""),
            new Wire("which give nothing when they are only asked, and else no more than that", AE2, """
                    var mode = simulate ? appeng.api.config.Actionable.SIMULATE : appeng.api.config.Actionable.MODULATE;
                    long got = 0;
                    for (var grid : grids.entrySet()) {
                        var storage = grid.getKey().getService(appeng.api.networking.storage.IStorageService.class);
                        if (storage == null || key == null || got >= count) continue;
                        got += storage.getInventory().extract(key, count - got, mode, grid.getValue());
                    }
                    return (int) got;"""),
            new Wire("what goes back is in a chest again, in AE2 or on the ground", BLOCK_ENTITY, """
                    void giveBack(List<ItemStack> taken) {
                        for (ItemStack stack : taken) {
                            for (IItemHandler handler : cachedInventoryHandlers) stack = ItemHandlerHelper.insertItem(handler, stack, false);
                            while (!stack.isEmpty() && tryInsertToAE2(stack.copyWithCount(1))) stack.shrink(1);
                            if (!stack.isEmpty()) {
                                Containers.dropItemStack(level, worldPosition.getX(), worldPosition.getY(), worldPosition.getZ(), stack);"""),
            // The block is told.
            new Wire("the block is told after its block entity is whole", BLOCK_ENTITY, """
                    restoreBlockEntityNbt(serverLevel, targetPos, placement.nbt(), targetState);
                    serverLevel.sendBlockUpdated(targetPos, targetState, targetState, Block.UPDATE_CLIENTS);
                    serverLevel.updateNeighborsAt(targetPos, targetState.getBlock());
                    setDown(serverLevel, targetPos, targetState);"""),
            new Wire("one that finishes itself, and by what Create's cannon calls", BLOCK_ENTITY, """
                    void setDown(ServerLevel serverLevel, BlockPos pos, BlockState placed) {
                        if (!CreateBridge.finishesItself(placed)) return;
                        try {
                            placed.getBlock().setPlacedBy(serverLevel, pos, placed, null, getItemForBlock(placed));"""),
            // What Create is asked, when there is one.
            new Wire("whether there is one", BRIDGE, """
                    boolean LOADED = computeLoaded(); ...
                    return ModList.get() != null && ModList.get().isLoaded("create");
                    } catch (Throwable t) {
                        return false;"""),
            new Wire("the cost, all of it; what the block itself refuses is not one that merely has no item, and a plant's cost is for both of its halves", BRIDGE, """
                    Cost cost(BlockState state, @Nullable BlockEntity be) {
                        if (!LOADED) return null;
                        try {
                            ItemRequirement needed = ItemRequirement.of(state, be);
                            if (needed.isInvalid()) {
                                return new Cost(null, state.getBlock().asItem() != Items.AIR || namesItsCost(state.getBlock()));
                            }
                            Map<Item, Integer> items = new LinkedHashMap<>();
                            for (ItemRequirement.StackRequirement need : needed.getRequiredItems()) {
                                if (need.usage != ItemRequirement.ItemUseType.CONSUME || need.stack.isEmpty()) continue;
                                items.merge(need.stack.getItem(), need.stack.getCount(), Integer::sum);
                            }
                            if (state.getBlock() instanceof DoublePlantBlock) items.replaceAll((item, count) -> (count + 1) / 2);
                            return new Cost(items, false);
                        } catch (Throwable t) {
                            report("what costs", state.getBlock(), t);
                            return null;"""),
            new Wire("whether the block entity turns, or a mod turns it", BRIDGE, """
                    boolean turns(BlockState state) {
                        if (!LOADED || !(state.getBlock() instanceof EntityBlock block)) return false;
                        try {
                            return turnsItself(block.newBlockEntity(BlockPos.ZERO, state));
                        } catch (Throwable t) {
                            report("how to turn", state.getBlock(), t);
                            return false; ...
                    return be instanceof TransformableBlockEntity
                            || be != null && MovedBlockTransformerRegistries.BLOCK_ENTITY_TRANSFORMERS.get(be.getType()) != null;"""),
            new Wire("to turn the copy; what that holds then is what the cell gets", BRIDGE, """
                    CompoundTag turned(BlockEntity be, Rotation rotation, Mirror mirror) {
                        if (!LOADED) return null;
                        try {
                            new StructureTransform(BlockPos.ZERO, Direction.Axis.Y, rotation, mirror).apply(be);
                            return be.saveWithFullMetadata(be.getLevel().registryAccess());
                        } catch (Throwable t) {
                            report("how to turn", be.getBlockState().getBlock(), t);
                            return null;"""),
            new Wire("whether the block finishes itself: it names its cost and turns", BRIDGE, """
                    boolean finishesItself(BlockState state) {
                        if (!LOADED) return false;
                        try {
                            return namesItsCost(state.getBlock()) && turns(state);
                        } catch (Throwable t) {
                            report("whether there is more to", state.getBlock(), t);
                            return false; ...
                    return block instanceof SpecialBlockItemRequirement || SchematicRequirementRegistries.BLOCKS.get(block) != null;"""),
            new Wire("a part is of a mod that has such a block, and does not turn", BRIDGE, """
                    boolean isPart(BlockEntity be) {
                        if (!LOADED || turns(be.getBlockState())) return false;
                        if (finishing == null) {
                            Set<String> mods = new HashSet<>();
                            for (Block block : BuiltInRegistries.BLOCK) {
                                if (finishesItself(block.defaultBlockState())) mods.add(modOf(block));
                            }
                            finishing = mods;
                        }
                        return finishing.contains(modOf(be.getBlockState().getBlock())); ...
                    return BuiltInRegistries.BLOCK.getKey(block).getNamespace();"""));

    @Test
    @DisplayName("every cell of a schematic is turned, priced and told")
    void theBlockEntityIsBoundToCreatesRules() throws IOException {
        List<String> missing = new ArrayList<>();
        for (Wire want : WIRED) {
            if (!found(source(want.file()), want.code())) missing.add(want.what());
        }
        assertEquals(List.of(), missing, "not found in the source");
    }

    @Test
    @DisplayName("nothing is set for free because its block has no item")
    void noFreePathForABlockWithoutAnItem() throws IOException {
        // The branch that remains is for air, a filler's block and an AE2 cable bus with nothing on it.
        String s = source(BLOCK_ENTITY), free = "materialSource = \"free\";";
        assertEquals(s.indexOf(free), s.lastIndexOf(free), "one place sets a block for nothing");
        assertTrue(found(s, "else if (cost.kind() != CannonCost.Kind.OWN_ITEM) { ... } else { ... " + free),
                "and a priced cell does not come to it");
    }

    @Test
    @DisplayName("a mirror flips the axis the positions are flipped on")
    void aMirrorFlipsWhatItMirrors() throws IOException {
        String s = source(BLOCK_ENTITY);
        assertTrue(found(s, "if (mirror == Mirror.FRONT_BACK) relX = -relX; else if (mirror == Mirror.LEFT_RIGHT) relZ = -relZ;"),
                "front to back changes x, left to right z");
        assertTrue(found(s, "Direction mirrorFacingDirection(Direction dir, Mirror mirror) { return mirror.mirror(dir);"),
                "and a direction is Minecraft's own to mirror, which does the same");
    }

    @Test
    @DisplayName("only the one class that is made for it names Create's schematic rules")
    void createIsNamedInOneClass() throws IOException {
        Pattern rules = Pattern.compile("ItemRequirement|SchematicRequirementRegistries|StructureTransform|TransformableBlock|MovedBlockTransformer");
        List<String> named = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root())) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (rules.matcher(Files.readString(f, StandardCharsets.UTF_8)).find()) {
                    named.add(root().relativize(f).toString().replace('\\', '/'));
                }
            }
        }
        assertEquals(List.of(BRIDGE), named);
        // Every way into it asks first whether there is a Create.
        String bridge = source(BRIDGE);
        Matcher way = Pattern.compile("public static [^;{]*\\) \\{\\s*(.*?;)", Pattern.DOTALL).matcher(bridge);
        int ways = 0;
        while (way.find()) {
            ways++;
            assertTrue(way.group(1).startsWith("if (!LOADED"), "asks first: " + way.group());
        }
        assertEquals(5, ways, "the ways into it");
        assertFalse(bridge.contains("import com.simibubi.create.All"), "nothing of Create is loaded with its registries");
    }

    /** What the test must not pass over: each breaks one thing it holds, in the source as it is. */
    private record Mutant(String what, String file, String of, String into) {
    }

    private static final List<Mutant> MUTANTS = List.of(
            new Mutant("nothing turns", BLOCK_ENTITY, "blockNbt = turned(new BlockPlacement(absolutePos, blockState, blockNbt), rotation, mirror);", ""),
            new Mutant("what stands in the world is what turns", BLOCK_ENTITY,
                    "BlockEntity be = block.newBlockEntity(cell.pos(), cell.state());", "BlockEntity be = serverLevel.getBlockEntity(cell.pos());"),
            new Mutant("the copy holds nothing", BLOCK_ENTITY, "if (cell.nbt() != null) read(be, cell.pos(), cell.nbt(), cell.state(), serverLevel);", ""),
            new Mutant("no block entity is given anything", BLOCK_ENTITY, "be.loadWithComponents(restored, serverLevel.registryAccess());", ""),
            new Mutant("the copy turns for nothing", BLOCK_ENTITY, "return turned == null ? cell.nbt() : turned;", "return cell.nbt();"),
            new Mutant("what turns is passed over", BLOCK_ENTITY, "|| !CreateBridge.turns(cell.state())) return", "|| CreateBridge.turns(cell.state())) return"),
            new Mutant("an old job goes on as it was saved", BLOCK_ENTITY, "turnOldJob();\n", ""),
            new Mutant("a job is taken for turned whoever has saved it", BLOCK_ENTITY,
                    "placementsTurned = tag.getBoolean(\"PlacementsTurned\");", ""),
            new Mutant("a job turns each time the world is opened", BLOCK_ENTITY, "tag.putBoolean(\"PlacementsTurned\", placementsTurned);", ""),
            new Mutant("a line that has become a comment counts", BLOCK_ENTITY,
                    "tag.putBoolean(\"PlacementsTurned\", placementsTurned);", "// tag.putBoolean(\"PlacementsTurned\", placementsTurned);"),
            new Mutant("every new job turns twice", BLOCK_ENTITY, "private boolean placementsTurned = true;", "private boolean placementsTurned;"),
            new Mutant("only a filler's old job turns", BLOCK_ENTITY, "if (fillerJob || pendingPlacements.isEmpty()) return;", "if (!fillerJob || pendingPlacements.isEmpty()) return;"),
            new Mutant("an old job turns only when it is mirrored as well", BLOCK_ENTITY,
                    "rotation != Rotation.NONE || mirror != Mirror.NONE) {\n            cells", "rotation != Rotation.NONE && mirror != Mirror.NONE) {\n            cells"),
            new Mutant("of an old job the cells without data turn", BLOCK_ENTITY, "p.nbt() == null ? p :", "p.nbt() != null ? p :"),
            new Mutant("an old job has its cells twice", BLOCK_ENTITY, "pendingPlacements.clear();\n        blockSummary.clear();\n        List<BlockPlacement> rest", "blockSummary.clear();\n        List<BlockPlacement> rest"),
            new Mutant("an old job is only priced", BLOCK_ENTITY, "turned(p, rotation, mirror)", "p.nbt()"),
            new Mutant("an old job is only turned", BLOCK_ENTITY, "queue(cells);", ""),
            new Mutant("nobody is told of an old job's new list", BLOCK_ENTITY, "queue(cells);\n        setChanged();\n        syncToClient();", "queue(cells);"),
            new Mutant("an old job is taken for one that is not turned", BLOCK_ENTITY, "Rotation rotation = getSchematicRotation(schematic);", "Rotation rotation = Rotation.NONE;"),
            new Mutant("it turns once more in the world", BLOCK_ENTITY,
                    "read(be, pos, nbt, targetState, serverLevel);", "read(be, pos, nbt, targetState, serverLevel); CreateBridge.turned(be, Rotation.NONE, Mirror.NONE);"),
            new Mutant("there is no cannon without Create", BLOCK_ENTITY, "if (cost == null) return CellCost.OWN_ITEM;", ""),
            new Mutant("Create does not hear what the cell holds", BLOCK_ENTITY, "CreateBridge.cost(target, be)", "CreateBridge.cost(target, null)"),
            new Mutant("a cell gets cheaper by waiting", BLOCK_ENTITY, "if (cell != pricedCell) {", "if (true) {"),
            new Mutant("a filler pays as a schematic does", BLOCK_ENTITY, "if (fillerJob || target.isAir() ||", "if (target.isAir() ||"),
            new Mutant("a cable bus is paid as one block", BLOCK_ENTITY, "|| CABLE_BUS_ID.equals(BuiltInRegistries.BLOCK.getKey(target.getBlock()))) {\n            return", ") {\n            return"),
            new Mutant("a block without an item is free again", BLOCK_ENTITY, "case DROPS -> drops;", "case DROPS -> Map.of();"),
            new Mutant("and so is one whose drops nobody reads", BLOCK_ENTITY, "items.merge(stack.getItem(), stack.getCount(), Integer::sum);", ";"),
            new Mutant("two slabs cost one", BLOCK_ENTITY, "items.equals(Map.of(own.getItem(), 1))", "items.containsKey(own.getItem())"),
            new Mutant("nothing is a part", BLOCK_ENTITY, "&& CreateBridge.isPart(be);", "&& false;"),
            new Mutant("a part is known by having no data", BLOCK_ENTITY, "!Set.of(\"id\", \"x\", \"y\", \"z\")", "Set.of(\"id\", \"x\", \"y\", \"z\")"),
            new Mutant("the list has one of each", BLOCK_ENTITY, "BuiltInRegistries.ITEM.getKey(item).toString(), n, Integer::sum)", "BuiltInRegistries.ITEM.getKey(item).toString(), 1, Integer::sum)"),
            new Mutant("the list stays as it was", BLOCK_ENTITY, "v > n ? v - n : null", "v"),
            new Mutant("the list has the block as well", BLOCK_ENTITY, "if (cost.kind() != CannonCost.Kind.OWN_ITEM) continue;", ""),
            new Mutant("the list keeps what has been set", BLOCK_ENTITY, "updateSummaryCount(originalState, null, cost);", ""),
            new Mutant("the list keeps what has been passed over", BLOCK_ENTITY, "updateSummaryCount(originalState, placement.nbt(), cost);\n                continue;", "continue;"),
            new Mutant("a new job has no cells", BLOCK_ENTITY, "queue(placements);", ""),
            new Mutant("a new job is priced as the kind of the one before it", BLOCK_ENTITY,
                    "boolean fillerJob) {\n        this.fillerJob = fillerJob;", "boolean fillerJob) {"),
            new Mutant("what is left out is set", BLOCK_ENTITY, "if (cost.kind() == CannonCost.Kind.LEFT_OUT) {", "if (false) {"),
            new Mutant("a job waits for what it leaves out", BLOCK_ENTITY,
                    "existingState.is(originalState.getBlock())) {\n                    it.remove();", "existingState.is(originalState.getBlock())) {"),
            new Mutant("a part that has been set is taken away", BLOCK_ENTITY,
                    "existingState.isAir() || existingState.is(originalState.getBlock())", "existingState.isAir()"),
            new Mutant("what is left out keeps its place in the queue", BLOCK_ENTITY,
                    "(cost.kind() == CannonCost.Kind.LEFT_OUT ? pendingPlacements : rest).add(p);", "rest.add(p);"),
            new Mutant("nobody pays", BLOCK_ENTITY, "Item missing = pay(cost.items(), owner);", "Item missing = null;"),
            new Mutant("AE2 crafts none of it", BLOCK_ENTITY, "tryRequestAutoCraft(missing, Math.max(", "Math.addExact(0, Math.max("),
            new Mutant("EMC is taken though it is switched off", BLOCK_ENTITY, "isUseEmc() ? getEmcValue(new ItemStack(item)) : 0L", "getEmcValue(new ItemStack(item))"),
            new Mutant("a cell that waits takes", BLOCK_ENTITY, "takeFromInventory(item, count, null)", "takeFromInventory(item, count, new ArrayList<>())"),
            new Mutant("the chests are only counted", BLOCK_ENTITY, "takeFromInventory(item, count, taken)", "takeFromInventory(item, count, null)"),
            new Mutant("AE2 is only counted", BLOCK_ENTITY, "takeFromAE2(item, count, taken)", "takeFromAE2(item, count, null)"),
            new Mutant("what has come is kept when the rest is missing", BLOCK_ENTITY,
                    "if (rest.missing() != null) {\n            giveBack(taken);", "if (rest.missing() != null) {"),
            new Mutant("and when the EMC for it is", BLOCK_ENTITY,
                    "consumeEmc(owner, rest.emc())) {\n                giveBack(taken);", "consumeEmc(owner, rest.emc())) {"),
            new Mutant("a cell is set though the EMC for it is missing", BLOCK_ENTITY, "return cost.keySet().iterator().next();", "return null;"),
            new Mutant("an empty chest is enough", BLOCK_ENTITY, "        }\n        return got;", "        }\n        return count;"),
            new Mutant("an AE2 without it is enough", BLOCK_ENTITY, "taken.add(new ItemStack(item, got));\n        return got;", "taken.add(new ItemStack(item, got));\n        return count;"),
            new Mutant("the cannon's own EMC is never used up", BLOCK_ENTITY, "internalEmcBuffer -= rest.emc();", ""),
            new Mutant("anything in a chest will do", BLOCK_ENTITY, "if (!there.is(item) || handler.extractItem(slot, 1, true).isEmpty()) continue;", ""),
            new Mutant("AE2 is asked though only chests are to be", BLOCK_ENTITY, "if (count == 0 || !ae2Available || storageMode == StorageMode.CHEST_ONLY) return 0;", ""),
            new Mutant("the cannon's own network is not asked", AE2, "if (own != null) grids.put(own, getActionSource(gridNodeManager));", ""),
            new Mutant("counting empties the chests", BLOCK_ENTITY, "if (taken == null) {", "if (false) {"),
            new Mutant("counting empties AE2", BLOCK_ENTITY, "count, taken == null, level", "count, false, level"),
            new Mutant("and so does what passes that on", AE2, "needed, count, simulate, level, cannonPos);", "needed, count, false, level, cannonPos);"),
            new Mutant("and so does AE2 itself", AE2, "simulate ? appeng.api.config.Actionable.SIMULATE : appeng.api.config.Actionable.MODULATE", "appeng.api.config.Actionable.MODULATE"),
            new Mutant("each network gives all of it", AE2, "extract(key, count - got, mode", "extract(key, count, mode"),
            new Mutant("what a chest gave is forgotten", BLOCK_ENTITY, "taken.add(out);", ""),
            new Mutant("what AE2 gave is forgotten", BLOCK_ENTITY, "if (got > 0 && taken != null) taken.add(new ItemStack(item, got));", ""),
            new Mutant("nothing goes back into a chest", BLOCK_ENTITY,
                    "for (IItemHandler handler : cachedInventoryHandlers) stack = ItemHandlerHelper.insertItem(handler, stack, false);", ""),
            new Mutant("what fits nowhere is lost", BLOCK_ENTITY,
                    "Containers.dropItemStack(level, worldPosition.getX(), worldPosition.getY(), worldPosition.getZ(), stack);", ""),
            new Mutant("the block is not told", BLOCK_ENTITY, "setDown(serverLevel, targetPos, targetState);", ""),
            new Mutant("the block is told nothing", BLOCK_ENTITY, "placed.getBlock().setPlacedBy(serverLevel, pos, placed, null, getItemForBlock(placed));", ""),
            new Mutant("every block is told", BLOCK_ENTITY, "if (!CreateBridge.finishesItself(placed)) return;", ""),
            new Mutant("its neighbours are not told", BLOCK_ENTITY,
                    "serverLevel.updateNeighborsAt(targetPos, targetState.getBlock());", ""),
            new Mutant("Create is there whatever is installed", BRIDGE, "return ModList.get() != null && ModList.get().isLoaded(\"create\");", "return true;"),
            new Mutant("Create is asked though it is not there", BRIDGE, "if (!LOADED) return null;", ""),
            new Mutant("a mast costs one of each", BRIDGE, "need.stack.getCount(), Integer::sum", "1, Integer::sum"),
            new Mutant("each half of a plant is paid for both", BRIDGE, "items.replaceAll((item, count) -> (count + 1) / 2);", ";"),
            new Mutant("a mast without its data is a block without an item", BRIDGE, " || namesItsCost(state.getBlock()));", ");"),
            new Mutant("nothing is known to turn", BRIDGE, "return turnsItself(block.newBlockEntity(BlockPos.ZERO, state));", "return false;"),
            new Mutant("nor what turns itself", BRIDGE, "return be instanceof TransformableBlockEntity", "return false"),
            new Mutant("nor what a mod turns", BRIDGE, "MovedBlockTransformerRegistries.BLOCK_ENTITY_TRANSFORMERS.get(be.getType()) != null", "false"),
            new Mutant("all that names its cost finishes itself", BRIDGE, "namesItsCost(state.getBlock()) && turns(state)", "namesItsCost(state.getBlock())"),
            new Mutant("all that turns finishes itself", BRIDGE, "namesItsCost(state.getBlock()) && turns(state)", "turns(state)"),
            new Mutant("a curved track is a part", BRIDGE, "if (!LOADED || turns(be.getBlockState())) return false;", "if (!LOADED) return false;"),
            new Mutant("any mod's block is a part", BRIDGE, "return finishing.contains(modOf(be.getBlockState().getBlock()));", "return true;"),
            new Mutant("a turned schematic is only mirrored", BRIDGE, "rotation, mirror).apply(be)", "Rotation.NONE, mirror).apply(be)"),
            new Mutant("the cell gets what the copy held before", BRIDGE, "return be.saveWithFullMetadata(be.getLevel().registryAccess());", "return null;"));

    @Test
    @DisplayName("each of these changes is seen")
    void theCheckGoesRed() throws IOException {
        List<String> unseen = new ArrayList<>();
        for (Mutant m : MUTANTS) {
            String source = text(m.file());
            assertTrue(source.contains(m.of()), "the source has what this mutant changes: " + m.what());
            String broken = bare(source.replace(m.of(), m.into()));
            boolean whole = WIRED.stream().filter(w -> w.file().equals(m.file())).allMatch(w -> found(broken, w.code()));
            if (whole) unseen.add(m.what());
        }
        assertEquals(List.of(), unseen, "changes this test passes over");
    }

    private static boolean found(String source, String code) {
        String pattern = Stream.of(code.strip().split("\\s+")).map(word -> word.equals("...") ? ".*?" : Pattern.quote(word)).collect(Collectors.joining("\\s*"));
        return Pattern.compile(pattern, Pattern.DOTALL).matcher(source).find();
    }

    private static String source(String file) throws IOException {
        return bare(text(file));
    }

    private static String text(String file) throws IOException {
        Path path = root().resolve(file);
        return Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n") : "";
    }

    /** A source without its comments, a line that has become one included: what they say proves nothing. */
    private static String bare(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
    }

    private static Path root() {
        for (String at : new String[]{"src/main/java", "../src/main/java"}) {
            Path root = Path.of(at, "com/example/advancedschematicannon");
            if (Files.isDirectory(root)) return root;
        }
        throw new AssertionError("no source tree from " + Path.of("").toAbsolutePath());
    }
}
