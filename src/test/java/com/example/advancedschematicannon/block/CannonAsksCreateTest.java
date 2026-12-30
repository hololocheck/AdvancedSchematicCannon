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
 * schematic, nothing comes along that is in the block, the cell costs what the block says it costs, and the block is told
 * that it has been set down.
 *
 * <p>Until 2026-12-25 it did none of the four. In a turned schematic a curved track kept the direction it had where it
 * was copied and led to the wrong cell; a chest came with all that the file has in it; a block without an item was set for
 * nothing, and a structure whose foot answers for all of it (a catenary mast) could be broken for materials nobody had
 * paid.</p>
 *
 * <p>This repo's unit-test classpath has neither Minecraft nor Create (see CannonOwnershipTest), so this reads the
 * source; {@link CannonCostTest} and {@link CannonKeepsTest} call the rules themselves. The functions that a loss of material or a wrong copy can come
 * from stand in here whole: whoever changes one changes it here too, and has a real client build something with it, for
 * what Create answers and what stands in the world afterwards no test here can say.</p>
 */
class CannonAsksCreateTest {

    private static final String BLOCK_ENTITY = "block/EMCSchematicCannonBlockEntity.java";
    private static final String BRIDGE = "integration/CreateBridge.java";
    private static final String AE2 = "integration/AE2Integration.java";
    private static final String NEEDED = "block/NeededItem.java";
    private static final String SCREEN = "gui/EMCSchematicCannonScreenV2.java";

    /** What has to be found in a file: code as it stands there but for its comments and how it is laid out; "..." is anything between. */
    private record Wire(String what, String file, String code) {
    }

    private static final List<Wire> WIRED = List.of(
            // What a cell's block entity holds is turned when the schematic is read, and once.
            new Wire("what a block entity holds turns where its cell does", BLOCK_ENTITY, """
                    blockNbt = rotateDirectionalNbt(blockNbt, rotation, mirror);
                    blockNbt = turned(new BlockPlacement(absolutePos, blockState, blockNbt), rotation, mirror);"""),
            new Wire("the parts on an AE2 cable change sides, each with its facade", BLOCK_ENTITY, """
                    CompoundTag rotateDirectionalNbt(CompoundTag nbt, Rotation rotation, Mirror mirror) {
                        CompoundTag result = nbt.copy();
                        for (Direction side : DIRECTIONS) {
                            for (String key : sideKeys(side)) {
                                if (nbt.contains(key, Tag.TAG_COMPOUND)) result.remove(key);
                            }
                        }
                        for (Direction side : DIRECTIONS) {
                            List<String> from = sideKeys(side);
                            List<String> to = sideKeys(rotateFacingDirection(mirrorFacingDirection(side, mirror), rotation));
                            for (int i = 0; i < from.size(); i++) {
                                if (nbt.contains(from.get(i), Tag.TAG_COMPOUND)) result.put(to.get(i), nbt.getCompound(from.get(i)).copy());
                            }
                        }
                        return result; ...
                    List<String> sideKeys(Direction side) {
                        String name = side.getSerializedName();
                        return List.of(name, "facade" + Character.toUpperCase(name.charAt(0)) + name.substring(1));"""),
            new Wire("a copy turns, and the cell gets what that holds", BLOCK_ENTITY, """
                    CompoundTag turned(BlockPlacement cell, Rotation rotation, Mirror mirror) {
                        if (!(level instanceof ServerLevel serverLevel) || !CreateBridge.turns(cell.state())) return cell.nbt();
                        BlockEntity be = unplaced(serverLevel, cell);
                        CompoundTag turned = be == null ? null : CreateBridge.turned(be, rotation, mirror);
                        return turned == null ? cell.nbt() : turned;"""),
            new Wire("the copy is one that is not in the world, and holds what the cell holds", BLOCK_ENTITY, """
                    BlockEntity unplaced(ServerLevel serverLevel, BlockPlacement cell) {
                        if (!(cell.state().getBlock() instanceof EntityBlock block)) return null;
                        if (BuiltInRegistries.BLOCK.getKey(cell.state().getBlock()).getNamespace().equals("enderio")) return null;
                        try {
                            BlockEntity be = block.newBlockEntity(cell.pos(), cell.state());
                            if (be == null) return null;
                            if (cell.nbt() != null) read(be, cell.pos(), cell.nbt(), cell.state(), serverLevel);
                            be.setLevel(serverLevel);
                            return be;"""),
            new Wire("what stands in the world is given that on top of what it holds", BLOCK_ENTITY, """
                    BlockEntity be = serverLevel.getBlockEntity(pos);
                    if (be == null || !holdsData(nbt)) return;
                    try {
                        read(be, pos, be.saveWithFullMetadata(serverLevel.registryAccess()).merge(nbt), targetState, serverLevel);
                        if (BuiltInRegistries.BLOCK.getKey(targetState.getBlock()).toString().equals("enderio:conduit")) {
                            be.setLevel(serverLevel);
                            be.onLoad();
                        }
                        be.setChanged();"""),
            new Wire("all of it", BLOCK_ENTITY, """
                    CompoundTag restored = nbt.copy();
                    restored.putInt("x", pos.getX());
                    restored.putInt("y", pos.getY());
                    restored.putInt("z", pos.getZ());
                    fixOrientationNbt(restored, targetState);
                    be.loadWithComponents(restored, serverLevel.registryAccess());"""),
            // Nothing that is in a block comes along.
            new Wire("a cell is emptied when the schematic is read, after it has turned", BLOCK_ENTITY, """
                    blockNbt = turned(new BlockPlacement(absolutePos, blockState, blockNbt), rotation, mirror); }
                    result.add(emptied(new BlockPlacement(absolutePos, blockState, blockNbt))); }"""),
            // The cells of a belt know each other by their places in the world.
            new Wire("the belts of a schematic are belts of their own, once all of its cells are read", BLOCK_ENTITY, """
                    result.add(emptied(new BlockPlacement(absolutePos, blockState, blockNbt))); }
                    joinBelts(result); ...
                    return result;"""),
            new Wire("a cell of one gets its head, its number and the length, whatever the file says", BLOCK_ENTITY, """
                    void joinBelts(List<BlockPlacement> cells) {
                        Map<BlockPos, BlockState> belts = new HashMap<>();
                        for (BlockPlacement cell : cells) {
                            if (CreateBridge.isBelt(cell.state())) belts.put(cell.pos(), cell.state());
                        }
                        Map<BlockPos, CannonBelts.Place<BlockPos>> places = CannonBelts.places(belts.keySet(),
                                (pos, forward) -> CreateBridge.nextOnBelt(belts.get(pos), pos, forward));
                        cells.replaceAll(cell -> !places.containsKey(cell.pos()) ? cell
                                : new BlockPlacement(cell.pos(), cell.state(), ofBelt(cell.nbt(), places.get(cell.pos()))));
                        List<BlockPlacement> headsFirst = CannonBelts.headsFirst(cells, BlockPlacement::pos, places);
                        cells.clear();
                        cells.addAll(headsFirst);"""),
            new Wire("which are these four, on top of what it holds", BLOCK_ENTITY, """
                    CompoundTag ofBelt(@Nullable CompoundTag nbt, CannonBelts.Place<BlockPos> place) {
                        CompoundTag held = nbt == null ? new CompoundTag() : nbt.copy();
                        held.put("Controller", NbtUtils.writeBlockPos(place.head()));
                        held.putBoolean("IsController", place.index() == 0);
                        held.putInt("Index", place.index());
                        held.putInt("Length", place.length());
                        return held;"""),
            new Wire("the data for its block entity and its block state", BLOCK_ENTITY, """
                    BlockPlacement emptied(BlockPlacement cell) {
                        return new BlockPlacement(cell.pos(), emptied(cell.state()), cell.nbt() == null ? null : kept(cell)); }"""),
            new Wire("a block that no longer has a thing does not say it has, and what is no block entity is empty as well", BLOCK_ENTITY, """
                    BlockState emptied(BlockState state) {
                        for (Property<?> full : saysFull(state)) state = with(state, full, state.getBlock().defaultBlockState());
                        if (state.is(Blocks.LAVA_CAULDRON) || state.is(Blocks.POWDER_SNOW_CAULDRON)) return Blocks.CAULDRON.defaultBlockState();
                        return CreateBridge.emptied(state);"""),
            new Wire("by these a block says it", BLOCK_ENTITY, """
                    List<Property<?>> saysFull(BlockState state) {
                        return state.getProperties().stream().filter(property -> switch (property.getName()) {
                            case "has_record", "has_book", "honey_level", "fullness" -> true;
                            case "lit" -> state.getBlock() instanceof AbstractFurnaceBlock;
                            case "level" -> state.hasBlockEntity() || state.is(Blocks.COMPOSTER);
                            default -> property.getName().matches("has_bottle_\\\\d|slot_\\\\d_occupied");
                        }).toList(); } ...
                    BlockState with(BlockState state, Property<T> property, BlockState as) {
                        return state.setValue(property, as.getValue(property));"""),
            new Wire("one that stands there already goes on saying what is in it", BLOCK_ENTITY, """
                    void serverTick() { ...
                    CompoundTag nbt = withItsHead(serverLevel, targetPos, targetState, placement.nbt());
                    if (!existingState.is(targetState.getBlock()) && emptied(existingState).is(targetState.getBlock())) targetState = existingState;
                    if (existingState.is(targetState.getBlock())) {
                        for (Property<?> full : saysFull(targetState)) targetState = with(targetState, full, existingState);
                        nbt = forStanding(serverLevel, targetPos, targetState, nbt);
                    }
                    if (nbt != null && !targetState.isAir()) {
                        serverLevel.setBlock(targetPos, targetState, Block.UPDATE_KNOWN_SHAPE);"""),
            new Wire("a cell of a belt names a head that is one, or itself", BLOCK_ENTITY, """
                    CompoundTag withItsHead(ServerLevel serverLevel, BlockPos pos, BlockState target, @Nullable CompoundTag nbt) {
                        if (nbt == null || !CreateBridge.isBelt(target) || nbt.getBoolean("IsController")) return nbt;
                        BlockEntity head = serverLevel.getBlockEntity(NbtUtils.readBlockPos(nbt, "Controller").orElse(pos));
                        if (head != null && CreateBridge.isBelt(head.getBlockState())
                                && alikeBut(Set.of("casing", "waterlogged", "part"), head.getBlockState(), target)) {
                            CompoundTag stands = head.saveWithFullMetadata(serverLevel.registryAccess());
                            if (stands.getBoolean("IsController") && stands.getInt("Length") == nbt.getInt("Length")) return nbt;
                        }
                        return ofBelt(nbt, new CannonBelts.Place<>(pos, 0, 1));"""),
            new Wire("a belt that another one takes a cell of is none any more, and its other cells are belts of their own", BLOCK_ENTITY, """
                    void takeApart(ServerLevel serverLevel, BlockPos pos, CompoundTag cell) {
                        BlockPos head = NbtUtils.readBlockPos(cell, "Controller").orElse(pos);
                        BlockEntity first = serverLevel.getBlockEntity(head);
                        if (first == null || !CreateBridge.isBelt(first.getBlockState())) return;
                        CompoundTag belt = first.saveWithFullMetadata(serverLevel.registryAccess());
                        BlockPos next = CreateBridge.nextOnBelt(first.getBlockState(), head, true);
                        BlockPos step = next == null ? BlockPos.ZERO : next.subtract(head);
                        if (!belt.getBoolean("IsController") || belt.getInt("Length") != cell.getInt("Length")
                                || !head.offset(step.multiply(cell.getInt("Index"))).equals(pos)) return;
                        for (Tag lies : belt.getCompound("Inventory").getList("Items", Tag.TAG_COMPOUND)) {
                            Containers.dropItemStack(serverLevel, pos.getX(), pos.getY(), pos.getZ(),
                                    ItemStack.parseOptional(serverLevel.registryAccess(), ((CompoundTag) lies).getCompound("Item")));
                        }
                        for (int i = 0; i < belt.getInt("Length"); i++) {
                            BlockPos at = head.offset(step.multiply(i));
                            BlockEntity be = at.equals(pos) ? null : serverLevel.getBlockEntity(at);
                            if (be == null || !CreateBridge.isBelt(be.getBlockState())) continue;
                            CompoundTag stands = be.saveWithFullMetadata(serverLevel.registryAccess());
                            if (!NbtUtils.writeBlockPos(head).equals(stands.get("Controller"))) continue;
                            be = anew(serverLevel, be);
                            if (be == null) continue;
                            be.loadWithComponents(ofBelt(kept("create", stands), new CannonBelts.Place<>(at, 0, 1)), serverLevel.registryAccess());
                            be.setChanged();
                            serverLevel.sendBlockUpdated(at, be.getBlockState(), be.getBlockState(), Block.UPDATE_CLIENTS);
                        }"""),
            new Wire("and get a block entity that ticks", BLOCK_ENTITY, """
                    BlockEntity anew(ServerLevel serverLevel, BlockEntity be) {
                        BlockState state = be.getBlockState();
                        BlockEntity anew = state.getBlock() instanceof EntityBlock block ? block.newBlockEntity(be.getBlockPos(), state) : null;
                        if (anew != null) serverLevel.setBlockEntity(anew);
                        return anew;"""),
            new Wire("two belts are told apart by all that their blocks say, but for these", BLOCK_ENTITY, """
                    boolean alikeBut(Set<String> but, BlockState state, BlockState other) {
                        return state.getProperties().stream().allMatch(property ->
                                but.contains(property.getName()) || state.getValue(property).equals(other.getValue(property)));"""),
            new Wire("what hangs on a placard or runs through a bundle stays when it is the same, and falls out when it is not", BLOCK_ENTITY, """
                    CompoundTag forStanding(ServerLevel serverLevel, BlockPos pos, BlockState target, @Nullable CompoundTag nbt) {
                        BlockEntity be = serverLevel.getBlockEntity(pos);
                        if (be == null || nbt == null) return nbt;
                        if (CreateBridge.isBelt(target)) {
                            CompoundTag stands = be.saveWithFullMetadata(serverLevel.registryAccess());
                            BlockState was = be.getBlockState();
                            boolean ofThisBelt = alikeBut(Set.of("casing", "waterlogged", "part"), was, target)
                                    && stands.getInt("Length") == nbt.getInt("Length") && Objects.equals(stands.get("Controller"), nbt.get("Controller"));
                            if (ofThisBelt && alikeBut(Set.of("casing", "waterlogged"), was, target)) return nbt;
                            if (!ofThisBelt || stands.getBoolean("IsController")) takeApart(serverLevel, pos, stands);
                            anew(serverLevel, be);
                            return kept("create", stands).merge(nbt);
                        }
                        String held = switch (BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()).toString()) {
                            case "create:placard" -> "Item";
                            case "enderio:conduit" -> "Conduits";
                            default -> null;
                        };
                        if (held == null || !nbt.contains(held) || nbt.get(held).equals(new CompoundTag())) return nbt;
                        if (nbt.get(held).equals(be.saveWithFullMetadata(serverLevel.registryAccess()).get(held))) return null;
                        serverLevel.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_KNOWN_SHAPE);
                        return nbt;"""),
            new Wire("what comes along is what the rule names and what Create would set, and Create's word is the last", BLOCK_ENTITY, """
                    CompoundTag kept(BlockPlacement cell) {
                        CompoundTag kept = kept(BuiltInRegistries.BLOCK.getKey(cell.state().getBlock()).getNamespace(), cell.nbt());
                        BlockEntity be = level instanceof ServerLevel serverLevel ? unplaced(serverLevel, cell) : null;
                        CompoundTag safe = be == null ? null : CreateBridge.safeData(be);
                        return safe == null ? kept : kept.merge(safe);"""),
            new Wire("each value is asked for", BLOCK_ENTITY, """
                    CompoundTag kept(String mod, CompoundTag held) {
                        CompoundTag kept = new CompoundTag();
                        for (String key : held.getAllKeys()) {
                            Tag value = held.get(key);
                            switch (CannonKeeps.keeps(mod, key)) {
                                case YES -> kept.put(key, value);
                                case UNLESS_ITEM -> {
                                    if (!holdsItem(value)) kept.put(key, value);
                                }
                                case PARTS -> kept.put(key, keptOfParts(mod, value));
                                case NO -> {
                                }
                            }
                        }
                        return kept;"""),
            new Wire("and those of a part", BLOCK_ENTITY, """
                    Tag keptOfParts(String mod, Tag parts) {
                        if (parts instanceof CompoundTag part) return kept(mod, part);
                        if (!(parts instanceof ListTag list)) return parts;
                        ListTag kept = new ListTag();
                        for (Tag part : list) kept.add(keptOfParts(mod, part));
                        return kept;"""),
            new Wire("an item is known by its id, however deep it is", BLOCK_ENTITY, """
                    boolean holdsItem(Tag value) {
                        if (value instanceof ListTag list) return list.stream().anyMatch(EMCSchematicCannonBlockEntity::holdsItem);
                        if (!(value instanceof CompoundTag held)) return false;
                        ResourceLocation id = ResourceLocation.tryParse(held.getString("id"));
                        return id != null && BuiltInRegistries.ITEM.containsKey(id)
                                || held.getAllKeys().stream().anyMatch(key -> holdsItem(held.get(key)));"""),
            // A job that an older version has saved.
            new Wire("a job that is taken in now has been turned and emptied", BLOCK_ENTITY, """
                    private boolean placementsTurned = true;
                    private boolean placementsJoined = true;"""),
            new Wire("one that an older version has saved does not say so", BLOCK_ENTITY, """
                    tag.putBoolean("PlacementsTurned", placementsTurned);
                    tag.putBoolean("PlacementsJoined", placementsJoined); ...
                    placementsTurned = tag.getBoolean("PlacementsTurned");
                    placementsJoined = tag.getBoolean("PlacementsJoined");"""),
            new Wire("and is taken over, once, before its next cell; whether it has turned already it can say", BLOCK_ENTITY, """
                    void serverTick() { ...
                    if (!placementsJoined) {
                        boolean turned = placementsTurned;
                        placementsTurned = placementsJoined = true;
                        takeOverOldJob(turned);
                    } ...
                    pendingPlacements.iterator()"""),
            new Wire("turned as its schematic is, emptied, with a price for each cell", BLOCK_ENTITY, """
                    void takeOverOldJob(boolean turned) {
                        if (fillerJob || pendingPlacements.isEmpty()) return;
                        ItemStack schematic = itemHandler.getStackInSlot(SLOT_SCHEMATIC);
                        Rotation rotation = getSchematicRotation(schematic);
                        Mirror mirror = getSchematicMirror(schematic);
                        List<BlockPlacement> cells = new ArrayList<>(pendingPlacements);
                        if (!turned && (rotation != Rotation.NONE || mirror != Mirror.NONE)) {
                            cells.replaceAll(p -> p.nbt() == null ? p : new BlockPlacement(p.pos(), p.state(), turned(p, rotation, mirror)));
                        }
                        cells.replaceAll(this::emptied);
                        joinBelts(cells);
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
            new Wire("a filler's block costs what it did, one that is put together costs its parts, and there is none without a part", BLOCK_ENTITY, """
                    CellCost price(BlockPlacement cell) {
                        BlockState target = cell.state();
                        if (fillerJob || target.isAir() || !(level instanceof ServerLevel serverLevel)) return CellCost.OWN_ITEM;
                        List<String> parts = partsOf(cell);
                        if (parts != null) {
                            Map<NeededItem, Integer> each = new LinkedHashMap<>();
                            for (String part : parts) {
                                NeededItem item = NeededItem.named(part, serverLevel.registryAccess());
                                if (item != null) each.merge(item, 1, Integer::sum);
                                else if (part.startsWith("enderio:")) return new CellCost(CannonCost.Kind.LEFT_OUT, Map.of());
                            }
                            return new CellCost(each.isEmpty() ? CannonCost.Kind.LEFT_OUT : CannonCost.Kind.LISTED, each);
                        }"""),
            new Wire("an AE2 cable's are the cable, what is on its sides and their facades; a conduit bundle's are its conduits", BLOCK_ENTITY, """
                    List<String> partsOf(BlockPlacement cell) {
                        CompoundTag held = cell.nbt() == null ? new CompoundTag() : cell.nbt();
                        List<String> parts = new ArrayList<>();
                        switch (BuiltInRegistries.BLOCK.getKey(cell.state().getBlock()).toString()) {
                            case "ae2:cable_bus" -> {
                                if (held.contains("cable", Tag.TAG_COMPOUND)) parts.add(held.getCompound("cable").getString("id"));
                                for (Direction side : DIRECTIONS) {
                                    List<String> keys = sideKeys(side);
                                    if (held.contains(keys.get(0), Tag.TAG_COMPOUND)) parts.add(held.getCompound(keys.get(0)).getString("id"));
                                    if (held.contains(keys.get(1), Tag.TAG_COMPOUND)) {
                                        ItemStack of = getItemForBlock(readBlockStateSafe(held.getCompound(keys.get(1))));
                                        if (!of.isEmpty()) parts.add(madeOf("ae2:facade", "ae2:facade_item", BuiltInRegistries.ITEM.getKey(of.getItem()).toString()));
                                    }
                                }
                            }
                            case "enderio:conduit" -> {
                                for (Tag conduit : held.getList("Conduits", Tag.TAG_STRING)) parts.add(madeOf("enderio:conduit", "enderio:conduit", conduit.getAsString()));
                            }
                            default -> {
                                return null;
                            }
                        }
                        return parts;"""),
            new Wire("each is asked for by the name of what it is made of", BLOCK_ENTITY, """
                    String madeOf(String item, String component, String what) {
                        return item + "[" + component + "=" + StringTag.valueOf(what) + "]";"""),
            new Wire("Create is asked with what the cell holds; without its answer a cell costs its own item, as it did", BLOCK_ENTITY, """
                    BlockEntity be = unplaced(serverLevel, cell);
                    CreateBridge.Cost cost = CreateBridge.cost(target, be);
                    if (cost == null) return CellCost.OWN_ITEM;"""),
            new Wire("the price is the one the rule says", BLOCK_ENTITY, """
                    ItemStack own = getItemForBlock(target);
                    Map<NeededItem, Integer> drops = cost.items() == null && own.isEmpty() ? drops(serverLevel, cell, be) : Map.of();
                    boolean part = be != null && drops.isEmpty() && holdsData(cell.nbt()) && CreateBridge.isPart(be);
                    CannonCost.Kind kind = CannonCost.kind(cost.items() != null, cost.refused(), !own.isEmpty(), part);
                    Map<NeededItem, Integer> items = switch (kind) {
                        case LISTED -> cost.items();
                        case DROPS -> drops;
                        case OWN_ITEM, LEFT_OUT -> Map.of();
                    };
                    return items.equals(Map.of(NeededItem.any(own.getItem()), 1)) ? CellCost.OWN_ITEM : new CellCost(kind, items);"""),
            new Wire("a block without data is no part", BLOCK_ENTITY,
                    "return nbt != null && !Set.of(\"id\", \"x\", \"y\", \"z\").containsAll(nbt.getAllKeys());"),
            new Wire("what breaking a block gives is all that its loot has", BLOCK_ENTITY, """
                    for (ItemStack stack : Block.getDrops(cell.state(), serverLevel, cell.pos(), be)) {
                        if (!stack.isEmpty()) items.merge(NeededItem.any(stack.getItem()), stack.getCount(), Integer::sum);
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
                            cost.items().forEach((item, n) -> blockSummary.merge(item.name(level.registryAccess()), n, Integer::sum));
                            if (cost.kind() != CannonCost.Kind.OWN_ITEM) continue; ...
                        pendingPlacements.addAll(rest);"""),
            new Wire("a new job is taken in like that, once it is known whose it is, and is not an old one", BLOCK_ENTITY, """
                    void loadPlacements(List<BlockPlacement> placements, boolean fillerJob) {
                        this.fillerJob = fillerJob;
                        placementsTurned = placementsJoined = true; ...
                        queue(placements);
                        setChanged();
                        syncToClient();"""),
            new Wire("a cell that is done with goes from the list with all that it costs", BLOCK_ENTITY, """
                    void updateSummaryCount(BlockState targetState, CellCost cost) {
                        cost.items().forEach((item, n) -> blockSummary.computeIfPresent(
                                item.name(level.registryAccess()), (k, v) -> v > n ? v - n : null));
                        if (targetState.isAir() || cost.kind() != CannonCost.Kind.OWN_ITEM) return;"""),
            new Wire("one that is passed over, one that is set", BLOCK_ENTITY, """
                    if (!canPlace) { it.remove(); placedBlocks++; updateSummaryCount(originalState, cost); continue; }
                    if (skipTileEntities && existingState.hasBlockEntity()) { it.remove(); placedBlocks++; updateSummaryCount(originalState, cost); continue; } ...
                    if (skipMissing) { it.remove(); placedBlocks++; updateSummaryCount(originalState, cost); ...
                    placedBlocks++; blocksThisTick++; it.remove(); updateSummaryCount(originalState, cost); }"""),
            new Wire("an item that is made of something has the name the game's commands have for that, when it is the same after a restart", NEEDED, """
                    String name(HolderLookup.Provider registries) {
                        String id = BuiltInRegistries.ITEM.getKey(item).toString();
                        if (made == null || made.size() != 1) return id;
                        String whole = new ItemInput(BuiltInRegistries.ITEM.wrapAsHolder(item), made).serialize(registries);
                        return whole.length() > LONGEST_NAME ? id : whole;"""),
            new Wire("and is found by it again", NEEDED, """
                    NeededItem named(String name, HolderLookup.Provider registries) {
                        try {
                            ItemParser.ItemResult found = new ItemParser(registries).parse(new StringReader(name));
                            ItemStack stack = new ItemStack(found.item(), 1, found.components());
                            if (stack.isEmpty()) return null;
                            return stack.getComponentsPatch().isEmpty() ? any(stack.getItem()) : like(stack);
                        } catch (Exception e) {
                            return null;"""),
            new Wire("the screen shows that item, not one of its kind", SCREEN, """
                    ItemStack itemFromRegistryName(String registryName) {
                        if (registryName.contains("[")) return madeItems.computeIfAbsent(registryName, this::madeItem); ...
                    ItemStack madeItem(String name) {
                        NeededItem item = NeededItem.named(name, minecraft.level.registryAccess());
                        return item == null ? ItemStack.EMPTY : item.stack(1);"""),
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
                    if (cost.kind() != CannonCost.Kind.OWN_ITEM) {
                        long emcBefore = cachedPlayerEmc;
                        NeededItem missing = pay(cost.items(), owner);
                        materialsAcquired = missing == null;
                        materialSource = "listed";
                        emcSyncNeeded |= cachedPlayerEmc != emcBefore;
                        if (!materialsAcquired) {
                            missingBlockName = missing.name(serverLevel.registryAccess());
                            tryRequestAutoCraft(missing, Math.max(cost.items().get(missing), blockSummary.getOrDefault(missingBlockName, 0)));"""),
            new Wire("unless only chests are to be asked", BLOCK_ENTITY, """
                    void tryRequestAutoCraft(NeededItem item, long amount) {
                        if (!ae2Available || storageMode == StorageMode.CHEST_ONLY) return;
                        AE2Integration.tryAutoCraft(ae2GridNodeManager, item.stack(1), level, worldPosition, amount);"""),
            new Wire("any one of its kind will do, or one that is the same to its last component", NEEDED, """
                    NeededItem any(Item item) { return new NeededItem(item, null); }
                    public static NeededItem like(ItemStack stack) { return new NeededItem(stack.getItem(), stack.getComponentsPatch()); }
                    public boolean is(ItemStack there) { return there.is(item) && (made == null || made.equals(there.getComponentsPatch())); }
                    public ItemStack stack(int count) {
                        ItemStack stack = new ItemStack(item, count);
                        if (made != null) stack.applyComponents(made);
                        return stack; }"""),
            new Wire("a cell that waits only counts, and EMC only when it is switched on, for what is not made of something", BLOCK_ENTITY, """
                    NeededItem pay(Map<NeededItem, Integer> cost, ServerPlayer owner) {
                        ToLongFunction<NeededItem> emcEach = item -> isUseEmc() && (item.made() == null || item.made().isEmpty()) ? getEmcValue(item.stack(1)) : 0L;
                        long emcThere = Math.max(internalEmcBuffer, cachedPlayerEmc);
                        CannonCost.Rest<NeededItem> rest = CannonCost.take(cost, (item, count) -> takeFromInventory(item, count, null),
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
                    int takeFromInventory(NeededItem item, int count, @Nullable List<ItemStack> taken) {
                        int got = 0;
                        for (IItemHandler handler : cachedInventoryHandlers) {
                            for (int slot = 0; slot < handler.getSlots() && got < count; slot++) {
                                ItemStack there = handler.getStackInSlot(slot);
                                if (!item.is(there) || handler.extractItem(slot, 1, true).isEmpty()) continue;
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
                    int takeFromAE2(NeededItem item, int count, @Nullable List<ItemStack> taken) {
                        if (count == 0 || !ae2Available || storageMode == StorageMode.CHEST_ONLY) return 0;
                        int got = AE2Integration.extractItems(ae2GridNodeManager, item.stack(1), count, taken == null, level, worldPosition);
                        if (got > 0 && taken != null) taken.add(item.stack(got));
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
                    restoreBlockEntityNbt(serverLevel, targetPos, nbt, targetState);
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
                            Map<NeededItem, Integer> items = new LinkedHashMap<>();
                            for (ItemRequirement.StackRequirement need : needed.getRequiredItems()) {
                                if (need.usage != ItemRequirement.ItemUseType.CONSUME || need.stack.isEmpty()) continue;
                                boolean certain = need instanceof ItemRequirement.StrictNbtStackRequirement && !(state.getBlock() instanceof AbstractBannerBlock);
                                items.merge(certain ? NeededItem.like(need.stack) : NeededItem.any(need.stack.getItem()), need.stack.getCount(), Integer::sum);
                            }
                            if (state.getBlock() instanceof DoublePlantBlock) items.replaceAll((item, count) -> (count + 1) / 2);
                            return new Cost(items, false);
                        } catch (Throwable t) {
                            report("what costs", state.getBlock(), t);
                            return null;"""),
            new Wire("what drives a block where it was copied", BRIDGE,
                    "Set<String> DRIVE = Set.of(\"Speed\", \"Source\", \"Network\", \"Sequence\", \"NeedsSpeedUpdate\");"),
            new Wire("and what a bearing carried there", BRIDGE,
                    "Set<String> CARRIES = Set.of(\"Running\", \"Angle\", \"SequencedAngleLimit\", \"LastException\", \"LastGenerated\");"),
            new Wire("what comes along, by all that Create's cannon asks, but not what drives it", BRIDGE, """
                    CompoundTag safeData(BlockEntity be) {
                        if (!LOADED) return null;
                        try {
                            CompoundTag data = BlockHelper.prepareBlockEntityData(be.getLevel(), be.getBlockState(), be);
                            if (data != null && be instanceof KineticBlockEntity) DRIVE.forEach(data::remove);
                            if (data != null && be instanceof MechanicalBearingBlockEntity) CARRIES.forEach(data::remove);
                            return data;
                        } catch (Throwable t) {
                            report("what comes along with", be.getBlockState().getBlock(), t);
                            return null;"""),
            new Wire("the block state that a mod has for an empty block, whichever way it has told Create", BRIDGE, """
                    BlockState emptied(BlockState state) {
                        if (!LOADED) return state;
                        try {
                            SchematicStateFilterRegistry.StateFilter rule = SchematicStateFilterRegistry.REGISTRY.get(state.getBlock());
                            if (rule != null) return rule.filterStates(null, state);
                            return state.getBlock() instanceof SchematicStateFilter block ? block.filterStates(null, state) : state;
                        } catch (Throwable t) {
                            report("what is in", state.getBlock(), t);
                            return state;"""),
            new Wire("what is a belt, and which cell is next on it, by Create's own word", BRIDGE, """
                    boolean isBelt(BlockState state) {
                        if (!LOADED) return false;
                        try {
                            return state.getBlock() instanceof BeltBlock;
                        } catch (Throwable t) {
                            report("whether a belt is", state.getBlock(), t);
                            return false;
                        }
                    }
                    public static @Nullable BlockPos nextOnBelt(BlockState state, BlockPos pos, boolean forward) {
                        if (!LOADED) return null;
                        try {
                            return BeltBlock.nextSegmentPosition(state, pos, forward);
                        } catch (Throwable t) {
                            report("what is next on", state.getBlock(), t);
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
        // The branch that remains is for air and a filler's block.
        String s = source(BLOCK_ENTITY), free = "materialSource = \"free\";";
        assertEquals(s.indexOf(free), s.lastIndexOf(free), "one place sets a block for nothing");
        assertTrue(found(s, "if (cost.kind() != CannonCost.Kind.OWN_ITEM) { ... } else { ... " + free),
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
        Pattern rules = Pattern.compile("ItemRequirement|SchematicRequirementRegistries|SchematicStateFilter|StructureTransform|TransformableBlock|MovedBlockTransformer|BlockHelper|BeltBlock|KineticBlock|BearingBlock");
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
        assertEquals(9, ways, "the ways into it");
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
            new Mutant("a facade stays where its part was", BLOCK_ENTITY, "return List.of(name, \"facade\" + Character.toUpperCase(name.charAt(0)) + name.substring(1));", "return List.of(name, \"facade\");"),
            new Mutant("a part is on both sides", BLOCK_ENTITY, "if (nbt.contains(key, Tag.TAG_COMPOUND)) result.remove(key);", ""),
            new Mutant("the parts are only mirrored", BLOCK_ENTITY, "sideKeys(rotateFacingDirection(mirrorFacingDirection(side, mirror), rotation))", "sideKeys(mirrorFacingDirection(side, mirror))"),
            new Mutant("a chest comes with what the file has in it", BLOCK_ENTITY,
                    "result.add(emptied(new BlockPlacement(absolutePos, blockState, blockNbt)));", "result.add(new BlockPlacement(absolutePos, blockState, blockNbt));"),
            new Mutant("a copied belt names the head of the first one", BLOCK_ENTITY, "joinBelts(result);", ""),
            new Mutant("only a belt's length is its own", BLOCK_ENTITY, "held.put(\"Controller\", NbtUtils.writeBlockPos(place.head()));", ""),
            new Mutant("each cell is a belt", BLOCK_ENTITY, "NbtUtils.writeBlockPos(place.head())", "NbtUtils.writeBlockPos(BlockPos.ZERO)"),
            new Mutant("the head is the one that the file says", BLOCK_ENTITY, "held.putBoolean(\"IsController\", place.index() == 0);", ""),
            new Mutant("a thing on an upright belt that has turned comes in at its other end", BLOCK_ENTITY, "held.putInt(\"Index\", place.index());", ""),
            new Mutant("a belt that is cut off is as long as it was", BLOCK_ENTITY, "held.putInt(\"Length\", place.length());", ""),
            new Mutant("a belt loses its casing", BLOCK_ENTITY, "nbt == null ? new CompoundTag() : nbt.copy();", "new CompoundTag();"),
            new Mutant("a cell that was of another belt goes on handing things to that one", BLOCK_ENTITY, "\n            anew(serverLevel, be);", ""),
            new Mutant("a cell that is set anew never ticks", BLOCK_ENTITY, "serverLevel.setBlockEntity(anew);", "serverLevel.removeBlockEntity(be.getBlockPos());"),
            new Mutant("what lies on a belt that is built over itself is gone", BLOCK_ENTITY,
                    "if (ofThisBelt && alikeBut(Set.of(\"casing\", \"waterlogged\"), was, target)) return nbt;", ""),
            new Mutant("a belt that ran another way turns by what drove that", BLOCK_ENTITY,
                    "boolean ofThisBelt = alikeBut(Set.of(\"casing\", \"waterlogged\", \"part\"), was, target)", "boolean ofThisBelt = true"),
            new Mutant("a shaft that is new in a belt does not drive it", BLOCK_ENTITY,
                    "if (ofThisBelt && alikeBut(Set.of(\"casing\", \"waterlogged\"), was, target)) return nbt;", "if (ofThisBelt) return nbt;"),
            new Mutant("a belt with a shaft through it falls apart when it is built over itself", BLOCK_ENTITY,
                    "if (!ofThisBelt || stands.getBoolean(\"IsController\")) takeApart", "takeApart"),
            new Mutant("a head that is set anew leaves the others with the old one's list", BLOCK_ENTITY,
                    "if (!ofThisBelt || stands.getBoolean(\"IsController\")) takeApart", "if (!ofThisBelt) takeApart"),
            new Mutant("a belt that got shorter falls apart for a cell it no longer has", BLOCK_ENTITY,
                    " || belt.getInt(\"Length\") != cell.getInt(\"Length\")\n                ", ""),
            new Mutant("the head of another belt stays", BLOCK_ENTITY,
                    " && Objects.equals(stands.get(\"Controller\"), nbt.get(\"Controller\"));", ";"),
            new Mutant("a cell names a head that was skipped", BLOCK_ENTITY, "withItsHead(serverLevel, targetPos, targetState, placement.nbt());", "placement.nbt();"),
            new Mutant("two cells ask each other for ever", BLOCK_ENTITY,
                    "if (stands.getBoolean(\"IsController\") && stands.getInt(\"Length\") == nbt.getInt(\"Length\")) return nbt;", "return nbt;"),
            new Mutant("a cell joins a longer belt that stands where its head was to be", BLOCK_ENTITY, " && stands.getInt(\"Length\") == nbt.getInt(\"Length\")) return nbt;", ") return nbt;"),
            new Mutant("or one that runs another way", BLOCK_ENTITY, "\n                && alikeBut(Set.of(\"casing\", \"waterlogged\", \"part\"), head.getBlockState(), target)) {", ") {"),
            new Mutant("a hopper on the rest of a belt feeds nothing", BLOCK_ENTITY,
                    "if (!ofThisBelt || stands.getBoolean(\"IsController\")) takeApart(serverLevel, pos, stands);", ""),
            new Mutant("and that changes nothing", BLOCK_ENTITY,
                    "be = anew(serverLevel, be);", ""),
            new Mutant("the rest of a belt feeds the one that stands where its head was", BLOCK_ENTITY, "ofBelt(kept(\"create\", stands), new CannonBelts.Place<>(at, 0, 1))", "kept(\"create\", stands)"),
            new Mutant("a belt that gets shorter keeps what lies behind its end", BLOCK_ENTITY, "\n                    && stands.getInt(\"Length\") == nbt.getInt(\"Length\") && Objects", " && Objects"),
            new Mutant("a belt that is only named is taken apart as well", BLOCK_ENTITY,
                    "\n                || !head.offset(step.multiply(cell.getInt(\"Index\"))).equals(pos)) return;", ") return;"),
            new Mutant("one whose head is another belt's is taken apart", BLOCK_ENTITY,
                    "!belt.getBoolean(\"IsController\") || ", ""),
            new Mutant("the cell that is taken is left to itself", BLOCK_ENTITY,
                    "at.equals(pos) ? null : serverLevel.getBlockEntity(at);", "serverLevel.getBlockEntity(at);"),
            new Mutant("the head that is left keeps its length", BLOCK_ENTITY,
                    "for (int i = 0; i < belt.getInt(\"Length\"); i++) {", "for (int i = 1; i < belt.getInt(\"Length\"); i++) {"),
            new Mutant("the players see the old belt", BLOCK_ENTITY,
                    "serverLevel.sendBlockUpdated(at, be.getBlockState(), be.getBlockState(), Block.UPDATE_CLIENTS);", ""),
            new Mutant("it is not saved", BLOCK_ENTITY,
                    "be.setChanged();\n            serverLevel.sendBlockUpdated(at", "serverLevel.sendBlockUpdated(at"),
            new Mutant("another belt behind it is touched", BLOCK_ENTITY, "if (!NbtUtils.writeBlockPos(head).equals(stands.get(\"Controller\"))) continue;", ""),
            new Mutant("those behind a cell that is of another belt by now are not reached", BLOCK_ENTITY, "equals(stands.get(\"Controller\"))) continue;", "equals(stands.get(\"Controller\"))) return;"),
            new Mutant("no cell names a head", BLOCK_ENTITY, "|| nbt.getBoolean(\"IsController\")) return nbt;", "|| nbt.getBoolean(\"IsController\")) return nbt; if (true) return ofBelt(nbt, new CannonBelts.Place<>(pos, 0, 1));"),
            new Mutant("the head comes when the file has it", BLOCK_ENTITY, "cells.addAll(headsFirst);", "cells.addAll(List.copyOf(cells));"),
            new Mutant("a belt with a casing is another one", BLOCK_ENTITY, "but.contains(property.getName()) || ", ""),
            new Mutant("a belt loses the colour that a player gave it", BLOCK_ENTITY, "return kept(\"create\", stands).merge(nbt);", "return nbt;"),
            new Mutant("what lay on the belt that stood there is gone", BLOCK_ENTITY,
                    "ItemStack.parseOptional(serverLevel.registryAccess(), ((CompoundTag) lies).getCompound(\"Item\")));", "ItemStack.EMPTY);"),
            new Mutant("a job of an older version has belts of others", BLOCK_ENTITY, "joinBelts(cells);", ""),
            new Mutant("a copied bearing takes nothing up", BRIDGE, "if (data != null && be instanceof MechanicalBearingBlockEntity) CARRIES.forEach(data::remove);", ""),
            new Mutant("it says that it has", BRIDGE, "\"Running\", ", ""),
            new Mutant("nothing is a belt", BRIDGE, "return state.getBlock() instanceof BeltBlock;", "return false;"),
            new Mutant("a belt runs one way only", BRIDGE, "BeltBlock.nextSegmentPosition(state, pos, forward);", "BeltBlock.nextSegmentPosition(state, pos, true);"),
            new Mutant("it is asked for belts though Create is not there", BRIDGE, "isBelt(BlockState state) {\n        if (!LOADED) return false;", "isBelt(BlockState state) {"),
            new Mutant("and for the cells of one", BRIDGE, "nextOnBelt(BlockState state, BlockPos pos, boolean forward) {\n        if (!LOADED) return null;", "nextOnBelt(BlockState state, BlockPos pos, boolean forward) {"),
            new Mutant("only the block states are emptied", BLOCK_ENTITY, "cell.nbt() == null ? null : kept(cell));", "cell.nbt());"),
            new Mutant("only the data is emptied", BLOCK_ENTITY, "new BlockPlacement(cell.pos(), emptied(cell.state()),", "new BlockPlacement(cell.pos(), cell.state(),"),
            new Mutant("a block says that it has what it no longer has", BLOCK_ENTITY, "for (Property<?> full : saysFull(state)) state = with(state, full, state.getBlock().defaultBlockState());", ""),
            new Mutant("a jukebox says it has a record", BLOCK_ENTITY, "case \"has_record\", ", "case "),
            new Mutant("a lectern says it has a book", BLOCK_ENTITY, "\"has_book\", ", ""),
            new Mutant("a shelf says it has books", BLOCK_ENTITY, "|slot_\\\\d_occupied", ""),
            new Mutant("a brewing stand says it has bottles", BLOCK_ENTITY, "has_bottle_\\\\d|", ""),
            new Mutant("a furnace burns without fuel", BLOCK_ENTITY, "case \"lit\" -> state.getBlock() instanceof AbstractFurnaceBlock;", ""),
            new Mutant("there is bone meal in a composter", BLOCK_ENTITY, "state.hasBlockEntity() || state.is(Blocks.COMPOSTER);", "state.hasBlockEntity();"),
            new Mutant("there is lava in a cauldron", BLOCK_ENTITY, "state.is(Blocks.LAVA_CAULDRON) || state.is(Blocks.POWDER_SNOW_CAULDRON)", "state.is(Blocks.POWDER_SNOW_CAULDRON)"),
            new Mutant("there is snow in a cauldron", BLOCK_ENTITY, "state.is(Blocks.LAVA_CAULDRON) || state.is(Blocks.POWDER_SNOW_CAULDRON)", "state.is(Blocks.LAVA_CAULDRON)"),
            new Mutant("there is honey in a hive", BLOCK_ENTITY, "\"honey_level\", ", ""),
            new Mutant("an energy cell looks charged", BLOCK_ENTITY, ", \"fullness\"", ""),
            new Mutant("another mod's cauldron looks full", BLOCK_ENTITY, "state.hasBlockEntity() || state.is(Blocks.COMPOSTER);", "state.is(Blocks.COMPOSTER);"),
            new Mutant("a light loses its level", BLOCK_ENTITY, "state.hasBlockEntity() || state.is(Blocks.COMPOSTER);", "true;"),
            new Mutant("a jukebox with a player's record says it has none", BLOCK_ENTITY,
                    "for (Property<?> full : saysFull(targetState)) targetState = with(targetState, full, existingState);", ""),
            new Mutant("the lava that a player has put into a cauldron is gone", BLOCK_ENTITY,
                    "if (!existingState.is(targetState.getBlock()) && emptied(existingState).is(targetState.getBlock())) targetState = existingState;", ""),
            new Mutant("and one that takes another block's place says what that said", BLOCK_ENTITY, "if (existingState.is(targetState.getBlock())) {", "{"),
            new Mutant("a bundle that stands there loses its filters", BLOCK_ENTITY, "nbt = forStanding(serverLevel, targetPos, targetState, nbt);", ""),
            new Mutant("and one with the same conduits all the same", BLOCK_ENTITY, "get(held))) return null;", "get(held))) return nbt;"),
            new Mutant("what hangs on a placard is mixed with what is to hang there", BLOCK_ENTITY, "case \"create:placard\" -> \"Item\";", ""),
            new Mutant("the nodes of a player's conduits stay behind", BLOCK_ENTITY, "case \"enderio:conduit\" -> \"Conduits\";", ""),
            new Mutant("an empty placard takes down what hangs there", BLOCK_ENTITY, " || nbt.get(held).equals(new CompoundTag())) return nbt;", ") return nbt;"),
            new Mutant("the same conduits fall out", BLOCK_ENTITY, "if (nbt.get(held).equals(be.saveWithFullMetadata(serverLevel.registryAccess()).get(held))) return null;", ""),
            new Mutant("others are laid over them", BLOCK_ENTITY, "serverLevel.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_KNOWN_SHAPE);", ""),
            new Mutant("a bundle with a conduit that nobody knows is set", BLOCK_ENTITY, "else if (part.startsWith(\"enderio:\")) return new CellCost(CannonCost.Kind.LEFT_OUT, Map.of());", ""),
            new Mutant("no mod is asked for its empty block", BLOCK_ENTITY, "return CreateBridge.emptied(state);", "return state;"),
            new Mutant("the rule is asked for another mod", BLOCK_ENTITY, "getKey(cell.state().getBlock()).getNamespace(), cell.nbt());", "getKey(cell.state().getBlock()).getPath(), cell.nbt());"),
            new Mutant("Create is not asked what comes along", BLOCK_ENTITY, "be == null ? null : CreateBridge.safeData(be);", "null;"),
            new Mutant("only what Create sets comes along", BLOCK_ENTITY, "return safe == null ? kept : kept.merge(safe);", "return safe == null ? kept : safe;"),
            new Mutant("what is an item comes along", BLOCK_ENTITY, "if (!holdsItem(value)) kept.put(key, value);", "kept.put(key, value);"),
            new Mutant("what a part holds comes along", BLOCK_ENTITY, "case PARTS -> kept.put(key, keptOfParts(mod, value));", "case PARTS -> kept.put(key, value);"),
            new Mutant("a part of a list keeps all", BLOCK_ENTITY, "for (Tag part : list) kept.add(keptOfParts(mod, part));", "kept.addAll(list);"),
            new Mutant("an item in a list is none", BLOCK_ENTITY, "return list.stream().anyMatch(EMCSchematicCannonBlockEntity::holdsItem);", "return false;"),
            new Mutant("nor one that is deeper", BLOCK_ENTITY, "|| held.getAllKeys().stream().anyMatch(key -> holdsItem(held.get(key)));", ";"),
            new Mutant("what stood there loses what is in it", BLOCK_ENTITY,
                    "be.saveWithFullMetadata(serverLevel.registryAccess()).merge(nbt)", "nbt"),
            new Mutant("the conduits of a bundle have no nodes", BLOCK_ENTITY,
                    "be.setLevel(serverLevel);\n                be.onLoad();", "be.onLoad();"),
            new Mutant("the conduits of a bundle are not joined with those next to it", BLOCK_ENTITY, "be.onLoad();", ""),
            new Mutant("a bundle that is only looked at is in the world's networks", BLOCK_ENTITY,
                    "if (BuiltInRegistries.BLOCK.getKey(cell.state().getBlock()).getNamespace().equals(\"enderio\")) return null;", ""),
            new Mutant("and when there is nothing to set on it", BLOCK_ENTITY, "if (be == null || !holdsData(nbt)) return;", "if (be == null) return;"),
            new Mutant("an old job goes on as it was saved", BLOCK_ENTITY, "takeOverOldJob(turned);\n", ""),
            new Mutant("an old job comes with what is in its chests", BLOCK_ENTITY, "cells.replaceAll(this::emptied);", ""),
            new Mutant("a job that has turned turns again", BLOCK_ENTITY, "if (!turned && (rotation", "if ((rotation"),
            new Mutant("and one that has not is taken for one that has", BLOCK_ENTITY,
                    "boolean turned = placementsTurned;\n            placementsTurned = placementsJoined = true;",
                    "placementsTurned = placementsJoined = true;\n            boolean turned = placementsTurned;"),
            new Mutant("a job that starts before the first tick turns twice", BLOCK_ENTITY,
                    "placementsTurned = placementsJoined = true;\n        totalBlocks", "totalBlocks"),
            new Mutant("a job is taken for emptied whoever has saved it", BLOCK_ENTITY,
                    "placementsJoined = tag.getBoolean(\"PlacementsJoined\");", ""),
            new Mutant("a job is priced each time the world is opened", BLOCK_ENTITY, "tag.putBoolean(\"PlacementsJoined\", placementsJoined);", ""),
            new Mutant("a job is taken for turned whoever has saved it", BLOCK_ENTITY,
                    "placementsTurned = tag.getBoolean(\"PlacementsTurned\");", ""),
            new Mutant("a job turns each time the world is opened", BLOCK_ENTITY, "tag.putBoolean(\"PlacementsTurned\", placementsTurned);", ""),
            new Mutant("a line that has become a comment counts", BLOCK_ENTITY,
                    "tag.putBoolean(\"PlacementsTurned\", placementsTurned);", "// tag.putBoolean(\"PlacementsTurned\", placementsTurned);"),
            new Mutant("every new job turns twice", BLOCK_ENTITY, "private boolean placementsTurned = true;", "private boolean placementsTurned;"),
            new Mutant("only a filler's old job turns", BLOCK_ENTITY, "if (fillerJob || pendingPlacements.isEmpty()) return;", "if (!fillerJob || pendingPlacements.isEmpty()) return;"),
            new Mutant("an old job turns only when it is mirrored as well", BLOCK_ENTITY,
                    "(rotation != Rotation.NONE || mirror != Mirror.NONE)) {\n            cells", "(rotation != Rotation.NONE && mirror != Mirror.NONE)) {\n            cells"),
            new Mutant("of an old job the cells without data turn", BLOCK_ENTITY, "p.nbt() == null ? p :", "p.nbt() != null ? p :"),
            new Mutant("an old job has its cells twice", BLOCK_ENTITY, "pendingPlacements.clear();\n        blockSummary.clear();\n        List<BlockPlacement> rest", "blockSummary.clear();\n        List<BlockPlacement> rest"),
            new Mutant("an old job is only priced", BLOCK_ENTITY, "turned(p, rotation, mirror)", "p.nbt()"),
            new Mutant("an old job is only turned", BLOCK_ENTITY, "queue(cells);", ""),
            new Mutant("nobody is told of an old job's new list", BLOCK_ENTITY, "queue(cells);\n        setChanged();\n        syncToClient();", "queue(cells);"),
            new Mutant("an old job is taken for one that is not turned", BLOCK_ENTITY, "Rotation rotation = getSchematicRotation(schematic);", "Rotation rotation = Rotation.NONE;"),
            new Mutant("it turns once more in the world", BLOCK_ENTITY,
                    ".merge(nbt), targetState, serverLevel);", ".merge(nbt), targetState, serverLevel); CreateBridge.turned(be, Rotation.NONE, Mirror.NONE);"),
            new Mutant("there is no cannon without Create", BLOCK_ENTITY, "if (cost == null) return CellCost.OWN_ITEM;", ""),
            new Mutant("Create does not hear what the cell holds", BLOCK_ENTITY, "CreateBridge.cost(target, be)", "CreateBridge.cost(target, null)"),
            new Mutant("a cell gets cheaper by waiting", BLOCK_ENTITY, "if (cell != pricedCell) {", "if (true) {"),
            new Mutant("a filler pays as a schematic does", BLOCK_ENTITY, "if (fillerJob || target.isAir() ||", "if (target.isAir() ||"),
            new Mutant("a cable is paid as one block", BLOCK_ENTITY, "if (parts != null) {", "if (false) {"),
            new Mutant("a cable without a part is set for nothing", BLOCK_ENTITY, "each.isEmpty() ? CannonCost.Kind.LEFT_OUT : CannonCost.Kind.LISTED", "CannonCost.Kind.LISTED"),
            new Mutant("two of a part cost one", BLOCK_ENTITY, "if (item != null) each.merge(item, 1, Integer::sum);", "if (item != null) each.put(item, 1);"),
            new Mutant("the cable itself is free", BLOCK_ENTITY, "if (held.contains(\"cable\", Tag.TAG_COMPOUND)) parts.add(held.getCompound(\"cable\").getString(\"id\"));", ""),
            new Mutant("what is on its sides is free", BLOCK_ENTITY, "parts.add(held.getCompound(keys.get(0)).getString(\"id\"));", ";"),
            new Mutant("its facades are free", BLOCK_ENTITY, "if (!of.isEmpty()) parts.add(madeOf(", "if (false) parts.add(madeOf("),
            new Mutant("a bundle's conduits are free", BLOCK_ENTITY, "parts.add(madeOf(\"enderio:conduit\", \"enderio:conduit\", conduit.getAsString()));", ";"),
            new Mutant("any facade will do", BLOCK_ENTITY, "return item + \"[\" + component + \"=\" + StringTag.valueOf(what) + \"]\";", "return item;"),
            new Mutant("a block without an item is free again", BLOCK_ENTITY, "case DROPS -> drops;", "case DROPS -> Map.of();"),
            new Mutant("and so is one whose drops nobody reads", BLOCK_ENTITY, "items.merge(NeededItem.any(stack.getItem()), stack.getCount(), Integer::sum);", ";"),
            new Mutant("two slabs cost one", BLOCK_ENTITY, "items.equals(Map.of(NeededItem.any(own.getItem()), 1))", "items.containsKey(NeededItem.any(own.getItem()))"),
            new Mutant("nothing is a part", BLOCK_ENTITY, "&& CreateBridge.isPart(be);", "&& false;"),
            new Mutant("a part is known by having no data", BLOCK_ENTITY, "!Set.of(\"id\", \"x\", \"y\", \"z\")", "Set.of(\"id\", \"x\", \"y\", \"z\")"),
            new Mutant("the list has one of each", BLOCK_ENTITY, "blockSummary.merge(item.name(level.registryAccess()), n, Integer::sum)", "blockSummary.merge(item.name(level.registryAccess()), 1, Integer::sum)"),
            new Mutant("a facade is a facade in the list, whatever it is of", NEEDED, "if (made == null || made.size() != 1) return id;", "if (made != null) return id;"),
            new Mutant("what is in the list goes by another name after a restart", NEEDED, "made == null || made.size() != 1", "made == null"),
            new Mutant("the list has whole books", NEEDED, "return whole.length() > LONGEST_NAME ? id : whole;", "return whole;"),
            new Mutant("a facade is found by its name as any facade", NEEDED, "return stack.getComponentsPatch().isEmpty() ? any(stack.getItem()) : like(stack);", "return any(stack.getItem());"),
            new Mutant("a plain cable has to be as new", NEEDED, "return stack.getComponentsPatch().isEmpty() ? any(stack.getItem()) : like(stack);", "return like(stack);"),
            new Mutant("the screen shows a word for a facade", SCREEN, "if (registryName.contains(\"[\")) return madeItems.computeIfAbsent(registryName, this::madeItem);", ""),
            new Mutant("the screen shows any facade", SCREEN, "return item == null ? ItemStack.EMPTY : item.stack(1);", "return item == null ? ItemStack.EMPTY : new ItemStack(item.item());"),
            new Mutant("the list stays as it was", BLOCK_ENTITY, "v > n ? v - n : null", "v"),
            new Mutant("the list has the block as well", BLOCK_ENTITY, "if (cost.kind() != CannonCost.Kind.OWN_ITEM) continue;", ""),
            new Mutant("the list keeps what has been set", BLOCK_ENTITY, "it.remove();\n            updateSummaryCount(originalState, cost);", "it.remove();"),
            new Mutant("the list keeps what may not be set", BLOCK_ENTITY,
                    "if (!canPlace) {\n                it.remove();\n                placedBlocks++;\n                updateSummaryCount(originalState, cost);", "if (!canPlace) {\n                it.remove();\n                placedBlocks++;"),
            new Mutant("the list keeps what a protected block stands in the way of", BLOCK_ENTITY,
                    "existingState.hasBlockEntity()) {\n                it.remove();\n                placedBlocks++;\n                updateSummaryCount(originalState, cost);", "existingState.hasBlockEntity()) {\n                it.remove();\n                placedBlocks++;"),
            new Mutant("the list keeps what is skipped for want of it", BLOCK_ENTITY,
                    "updateSummaryCount(originalState, cost);\n                    missingBlockName = \"\";", "missingBlockName = \"\";"),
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
            new Mutant("nobody pays", BLOCK_ENTITY, "NeededItem missing = pay(cost.items(), owner);", "NeededItem missing = null;"),
            new Mutant("AE2 crafts none of it", BLOCK_ENTITY, "tryRequestAutoCraft(missing, Math.max(", "Math.addExact(0, Math.max("),
            new Mutant("EMC is taken though it is switched off", BLOCK_ENTITY, "isUseEmc() && (item.made() == null", "(item.made() == null"),
            new Mutant("EMC buys an enchanted sword for the price of a sword", BLOCK_ENTITY, "isUseEmc() && (item.made() == null || item.made().isEmpty()) ?", "isUseEmc() ?"),
            new Mutant("a plain diamond on a placard is not for EMC", BLOCK_ENTITY, "(item.made() == null || item.made().isEmpty())", "item.made() == null"),
            new Mutant("a cell that waits takes", BLOCK_ENTITY, "takeFromInventory(item, count, null)", "takeFromInventory(item, count, new ArrayList<>())"),
            new Mutant("the chests are only counted", BLOCK_ENTITY, "takeFromInventory(item, count, taken)", "takeFromInventory(item, count, null)"),
            new Mutant("AE2 is only counted", BLOCK_ENTITY, "takeFromAE2(item, count, taken)", "takeFromAE2(item, count, null)"),
            new Mutant("what has come is kept when the rest is missing", BLOCK_ENTITY,
                    "if (rest.missing() != null) {\n            giveBack(taken);", "if (rest.missing() != null) {"),
            new Mutant("and when the EMC for it is", BLOCK_ENTITY,
                    "consumeEmc(owner, rest.emc())) {\n                giveBack(taken);", "consumeEmc(owner, rest.emc())) {"),
            new Mutant("a cell is set though the EMC for it is missing", BLOCK_ENTITY, "return cost.keySet().iterator().next();", "return null;"),
            new Mutant("an empty chest is enough", BLOCK_ENTITY, "        }\n        return got;", "        }\n        return count;"),
            new Mutant("an AE2 without it is enough", BLOCK_ENTITY, "taken.add(item.stack(got));\n        return got;", "taken.add(item.stack(got));\n        return count;"),
            new Mutant("the cannon's own EMC is never used up", BLOCK_ENTITY, "internalEmcBuffer -= rest.emc();", ""),
            new Mutant("anything in a chest will do", BLOCK_ENTITY, "if (!item.is(there) || handler.extractItem(slot, 1, true).isEmpty()) continue;", ""),
            new Mutant("any sword will do for the one on a placard", NEEDED, "return there.is(item) && (made == null || made.equals(there.getComponentsPatch()));", "return there.is(item);"),
            new Mutant("a renamed block is not one of its kind", NEEDED, "made == null || made.equals(", "made != null && made.equals("),
            new Mutant("AE2 is asked for a plain one, and gives that back", NEEDED, "if (made != null) stack.applyComponents(made);", ""),
            new Mutant("AE2 is asked though only chests are to be", BLOCK_ENTITY, "if (count == 0 || !ae2Available || storageMode == StorageMode.CHEST_ONLY) return 0;", ""),
            new Mutant("the cannon's own network is not asked", AE2, "if (own != null) grids.put(own, getActionSource(gridNodeManager));", ""),
            new Mutant("counting empties the chests", BLOCK_ENTITY, "if (taken == null) {", "if (false) {"),
            new Mutant("counting empties AE2", BLOCK_ENTITY, "count, taken == null, level", "count, false, level"),
            new Mutant("and so does what passes that on", AE2, "needed, count, simulate, level, cannonPos);", "needed, count, false, level, cannonPos);"),
            new Mutant("and so does AE2 itself", AE2, "simulate ? appeng.api.config.Actionable.SIMULATE : appeng.api.config.Actionable.MODULATE", "appeng.api.config.Actionable.MODULATE"),
            new Mutant("each network gives all of it", AE2, "extract(key, count - got, mode", "extract(key, count, mode"),
            new Mutant("what a chest gave is forgotten", BLOCK_ENTITY, "taken.add(out);", ""),
            new Mutant("what AE2 gave is forgotten", BLOCK_ENTITY, "if (got > 0 && taken != null) taken.add(item.stack(got));", ""),
            new Mutant("nothing goes back into a chest", BLOCK_ENTITY,
                    "for (IItemHandler handler : cachedInventoryHandlers) stack = ItemHandlerHelper.insertItem(handler, stack, false);", ""),
            new Mutant("what fits nowhere is lost", BLOCK_ENTITY,
                    "if (!stack.isEmpty()) {\n                Containers.dropItemStack(level, worldPosition.getX(), worldPosition.getY(), worldPosition.getZ(), stack);", "if (!stack.isEmpty()) {"),
            new Mutant("the block is not told", BLOCK_ENTITY, "setDown(serverLevel, targetPos, targetState);", ""),
            new Mutant("the block is told nothing", BLOCK_ENTITY, "placed.getBlock().setPlacedBy(serverLevel, pos, placed, null, getItemForBlock(placed));", ""),
            new Mutant("every block is told", BLOCK_ENTITY, "if (!CreateBridge.finishesItself(placed)) return;", ""),
            new Mutant("its neighbours are not told", BLOCK_ENTITY,
                    "serverLevel.updateNeighborsAt(targetPos, targetState.getBlock());", ""),
            new Mutant("Create is there whatever is installed", BRIDGE, "return ModList.get() != null && ModList.get().isLoaded(\"create\");", "return true;"),
            new Mutant("Create is asked for a cost though it is not there", BRIDGE,
                    "cost(BlockState state, @Nullable BlockEntity be) {\n        if (!LOADED) return null;", "cost(BlockState state, @Nullable BlockEntity be) {"),
            new Mutant("Create is asked what comes along though it is not there", BRIDGE,
                    "safeData(BlockEntity be) {\n        if (!LOADED) return null;", "safeData(BlockEntity be) {"),
            new Mutant("Create is asked to turn it though it is not there", BRIDGE,
                    "turned(BlockEntity be, Rotation rotation, Mirror mirror) {\n        if (!LOADED) return null;", "turned(BlockEntity be, Rotation rotation, Mirror mirror) {"),
            new Mutant("a mod is asked for its empty block though Create is not there", BRIDGE, "if (!LOADED) return state;", ""),
            new Mutant("it is asked whether a block turns though Create is not there", BRIDGE, "if (!LOADED || !(state.getBlock() instanceof EntityBlock block)) return false;", "if (!(state.getBlock() instanceof EntityBlock block)) return false;"),
            new Mutant("it is asked whether a block finishes itself though Create is not there", BRIDGE, "finishesItself(BlockState state) {\n        if (!LOADED) return false;", "finishesItself(BlockState state) {"),
            new Mutant("it is asked for a part though Create is not there", BRIDGE, "if (!LOADED || turns(be.getBlockState())) return false;", "if (turns(be.getBlockState())) return false;"),
            new Mutant("a placard costs any sword", BRIDGE, "certain ? NeededItem.like(need.stack) : NeededItem.any(need.stack.getItem())", "NeededItem.any(need.stack.getItem())"),
            new Mutant("a banner costs one with its pattern", BRIDGE, " && !(state.getBlock() instanceof AbstractBannerBlock);", ";"),
            new Mutant("a placard on a placard may be any", BRIDGE, "!(state.getBlock() instanceof AbstractBannerBlock);", "!need.stack.is(state.getBlock().asItem());"),
            new Mutant("Create says nothing comes along", BRIDGE, "CompoundTag data = BlockHelper.prepareBlockEntityData(be.getLevel(), be.getBlockState(), be);", "CompoundTag data = null;"),
            new Mutant("a copied bearing is driven by what drives the first one", BRIDGE, "if (data != null && be instanceof KineticBlockEntity) DRIVE.forEach(data::remove);", ""),
            new Mutant("it is, by its place alone", BRIDGE, "\"Source\", ", ""),
            new Mutant("it keeps turning by itself", BRIDGE, "\"Speed\", ", ""),
            new Mutant("two motors are in one network", BRIDGE, "\"Network\", ", ""),
            new Mutant("a block's own rule for its empty state is not heard", BRIDGE, "return state.getBlock() instanceof SchematicStateFilter block ? block.filterStates(null, state) : state;", "return state;"),
            new Mutant("nor the one that is registered for it", BRIDGE, "if (rule != null) return rule.filterStates(null, state);", ""),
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
            // Once: a second place would go red for the first.
            assertEquals(1, source.split(Pattern.quote(m.of()), -1).length - 1, "the source has what this mutant changes: " + m.what());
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
