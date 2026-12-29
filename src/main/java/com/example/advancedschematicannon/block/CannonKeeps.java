package com.example.advancedschematicannon.block;

import java.util.Map;
import java.util.Set;

/**
 * Which values of a block entity the cannon takes over from a schematic, beside those that Create's own cannon would:
 * the decision alone, on names, so a test holds it without Minecraft (see CannonReplaceRule). The block entity goes
 * through the data.
 *
 * <p>The rule, as the user chose it on 2026-12-25: what a player has set on a block comes along, and nothing that is in
 * it. What is in a file has cost nobody anything, and a file can say what it likes. Until then all of it was set with the
 * block, so a chest came with what the file has in it.</p>
 *
 * <p>A name that is not listed here stays behind, and so does all that a mod saves which is not: a value can only be known
 * for a setting by whoever knows the mod. Such a mod, or a data pack for it, can answer as Create's schematics have it
 * ({@code create:safe_nbt}, {@code PartialSafeNBT}), which this cannon asks first.</p>
 */
public final class CannonKeeps {

    /** What every block entity may have: which one it is (a part of an AE2 cable says so as well), and its name. */
    private static final Set<String> OF_ALL = Set.of("id", "CustomName");

    /** By mod. The {@code #} is a number, for what a block has one of for each of its lines. */
    private static final Map<String, Set<String>> SETTINGS = Map.of(
            "minecraft", Set.of(
                    "OutputSignal", "disabled_slots", "primary_effect", "secondary_effect",
                    "profile", "note_block_sound", "custom_name"),
            // Belts, tanks and vaults hold each other by the first seven. A belt that does not know its length takes its chain
            // for a broken one and breaks it; which chain it is of, CannonBelts says. Tanks and vaults find themselves anew
            // where they stand, by LastKnownPos.
            "create", Set.of(
                    "Controller", "IsController", "LastKnownPos", "Size", "Height", "Length", "Index",
                    "Casing", "Covered", "Dye", "Window",
                    "XSize", "YSize", "Display#", "CustomLine#", "GlowingLine#", "Dye#",
                    "RawCustomText", "CustomText", "CustomTextIndex", "ShortName", "LongName", "Disabled",
                    "AddressFilter", "AcceptsPackages", "Target", "PlacedYaw", "Goggles", "TrainHat", "Options", "BogeyData"),
            "ae2", Set.of(
                    "cable", "down", "up", "north", "south", "west", "east",
                    "facadeDown", "facadeUp", "facadeNorth", "facadeSouth", "facadeWest", "facadeEast", "hasRedstone",
                    "access", "auto_export", "blocking_mode", "condenser_output", "copy_mode", "craft_only",
                    "craft_via_redstone", "crafting_scheduling_mode", "filter_on_extract", "fullness_mode", "fuzzy_mode",
                    "inscriber_buffer_size", "inscriber_input_capacity", "inscriber_separate_sides", "io_direction",
                    "level_emitter_mode", "lock_crafting_mode", "operation_mode", "overlay_mode", "pattern_access_terminal",
                    "place_block", "power_units", "redstone_controlled", "redstone_emitter", "scheduling_mode",
                    "search_tooltips", "show_pattern_providers", "sort_by", "sort_direction", "storage_filter",
                    "terminal_style", "view_mode",
                    "customName", "config", "priority", "configuredItem", "isLocked", "spin", "paintedColor", "reportingValue",
                    "output", "freq", "pushDirection", "mode", "substitute", "substituteFluids", "stonecuttingRecipeId",
                    "encodedInputs", "encodedOutputs", "dots"),
            "mekanism", Set.of(
                    "control_type", "component_config", "component_ejector", "component_security", "active_state",
                    "dumping", "edit_mode", "color", "eject", "round_robin", "single_item", "filters", "sorting", "min", "max",
                    "time", "output_mode", "radius", "pull", "silk_touch", "inverse", "replace_target", "inverse_replace",
                    "stabilizer_chunks_to_load", "dump_left", "dump_right", "mode", "insert_into_frequency", "auto", "amount",
                    "fuzzy", "stock_control", "energy_usage", "connection", "redstone"),
            "mekanismgenerators", Set.of(
                    "control_type", "component_config", "component_ejector", "component_security", "active_state",
                    "logic_type", "active_cooled"),
            "enderio", Set.of(
                    "RedstoneControl", "IOConfig", "ActionRange", "Mode", "displaymodes", "IsRangeVisible", "Paint", "Paint2",
                    "Conduits", "Connections", "Side", "Status", "Config"),
            "spatialaudiosystem", Set.of(
                    "scheduleMode", "normalLoop", "redstoneEnabled", "redstoneRules", "showRange", "attenuationMode",
                    "attenuationRange", "PrivateMode", "DeviceName", "OwnerUUID", "OwnerName"),
            "xenophora", Set.of("Name", "Light", "Io", "Owner", "OwnerName", "OwnerOnly"),
            "advancedschematicannon", Set.of(
                    "ReplaceMode", "SkipMissing", "SkipTileEntities", "UseEmc", "StorageMode", "ReuseSchematic",
                    "BlocksPerTick", "PreviewVisible", "FillerMode", "FillerModule"));

    /** A mod of which all comes along but this, and what holds an item: its blocks save more than can be listed. */
    private static final Map<String, Set<String>> ALL_BUT = Map.of(
            "trainsystemutilities", Set.of("Energy", "components", "neoforge:attachments", "NeoForgeData"));

    /** Values that are parts with settings of their own, on the sides of an AE2 cable and of an EnderIO conduit. */
    private static final Map<String, Set<String>> PARTS = Map.of(
            "ae2", Set.of("cable", "down", "up", "north", "south", "west", "east"),
            "enderio", Set.of("Connections"));

    private CannonKeeps() {
    }

    /** What to do with a value. */
    public enum Answer {
        /** It stays behind. */
        NO,
        /** It comes along. */
        YES,
        /** It comes along unless there is an item in it. */
        UNLESS_ITEM,
        /** It is parts: of each, what this rule says about its values. */
        PARTS
    }

    /**
     * @param mod the namespace of the block
     * @param key what the block entity, or a part of it, calls the value
     */
    public static Answer keeps(String mod, String key) {
        if (PARTS.getOrDefault(mod, Set.of()).contains(key)) return Answer.PARTS;
        if (ALL_BUT.containsKey(mod)) return ALL_BUT.get(mod).contains(key) ? Answer.NO : Answer.UNLESS_ITEM;
        Set<String> settings = SETTINGS.getOrDefault(mod, Set.of());
        return OF_ALL.contains(key) || settings.contains(key) || settings.contains(key.replaceFirst("\\d+$", "#"))
                ? Answer.YES : Answer.NO;
    }
}
