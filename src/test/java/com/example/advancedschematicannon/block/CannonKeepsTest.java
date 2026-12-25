package com.example.advancedschematicannon.block;

import com.example.advancedschematicannon.block.CannonKeeps.Answer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What comes along with a block from a schematic ({@link CannonKeeps}): what a player has set on it, and nothing that is in
 * it, as the user chose on 2026-12-25. Until then a chest came with all that the file has in it, for the price of a chest.
 *
 * <p>The names are those that the mods save under, read from the jars they come in. That the cannon asks for every value of
 * every cell is held by {@link CannonAsksCreateTest}.</p>
 */
class CannonKeepsTest {

    /** A mod and what its blocks, or the parts of one, save under these names. */
    private record Values(String mod, String... keys) {
    }

    @Test
    @DisplayName("what is in a block stays behind: things, what flows, power, experience, and what a block has ready to give")
    void contentsStayBehind() {
        assertAll(Answer.NO, List.of(
                new Values("minecraft", "Items", "RecordItem", "Book", "item", "sherds", "RecipesUsed", "LootTable", "bees",
                        "SpawnData", "SpawnPotentials", "components"),
                new Values("create", "Inventory", "TankContent", "InputItems", "OutputItems", "Compartments", "HeldItem", "components"),
                new Values("ae2", "inv", "cell", "storage", "upgrades", "patterns", "viewCell", "encodedPattern", "blankPattern",
                        "craftingGrid", "internalCurrentPower", "components"),
                new Values("mekanism", "items", "energy_containers", "fluid_tanks", "chemical_tanks", "component_upgrade",
                        "component_frequency", "components"),
                new Values("mekanismgenerators", "items", "energy_containers", "fluid_tanks", "component_upgrade"),
                new Values("enderio", "Items", "Energy", "EnergyStored", "FacadeProvider", "NodeData", "Inventory"),
                new Values("spatialaudiosystem", "inventory", "playlist"),
                new Values("xenophora", "energy", "input", "output", "tanks", "melter", "job"),
                new Values("advancedschematicannon", "Items", "Energy", "Placements", "BlockSummary", "Owner"),
                new Values("trainsystemutilities", "Energy", "components", "neoforge:attachments", "NeoForgeData")));
    }

    @Test
    @DisplayName("what a player has set comes along")
    void settingsComeAlong() {
        assertAll(Answer.YES, List.of(
                new Values("minecraft", "disabled_slots", "primary_effect", "OutputSignal", "profile"),
                new Values("create", "Controller", "LastKnownPos", "Length", "Casing", "RawCustomText", "AddressFilter"),
                new Values("ae2", "priority", "config", "facadeNorth", "hasRedstone", "sort_by", "freq", "customName"),
                new Values("mekanism", "control_type", "component_config", "component_ejector", "filters"),
                new Values("mekanismgenerators", "logic_type", "component_config"),
                new Values("enderio", "RedstoneControl", "IOConfig", "Paint", "Paint2", "Conduits", "Side", "Status", "Config"),
                new Values("spatialaudiosystem", "scheduleMode", "redstoneRules", "attenuationRange"),
                new Values("xenophora", "Name", "Light", "OwnerOnly"),
                new Values("advancedschematicannon", "ReplaceMode", "StorageMode", "FillerModule")));
    }

    @Test
    @DisplayName("one of several lines is known by its name without the number")
    void linesAreNumbered() {
        assertAll(Answer.YES, List.of(new Values("create", "Display0", "CustomLine0", "CustomLine12", "GlowingLine3", "Dye1", "Dye")));
        assertAll(Answer.NO, List.of(new Values("create", "CustomLine", "Inventory0", "Length1", "0")));
    }

    @Test
    @DisplayName("of a mod that nobody here knows, only which block it is and its name")
    void anUnknownModKeepsNothing() {
        assertAll(Answer.YES, List.of(new Values("somebodys", "id", "CustomName")));
        assertAll(Answer.NO, List.of(
                new Values("somebodys", "Items", "Inventory", "Energy", "Owner", "Mode", "components"),
                // A name is a setting in the mod that has it, not in another.
                new Values("somebodys", "priority", "config", "control_type", "cable", "Connections"),
                new Values("create", "priority", "north", "Connections", "RedstoneControl"),
                new Values("minecraft", "config", "Controller", "north")));
    }

    @Test
    @DisplayName("the parts of a cable and of a conduit bundle are gone through one by one")
    void partsAreGoneThrough() {
        assertAll(Answer.PARTS, List.of(
                new Values("ae2", "cable", "down", "up", "north", "south", "west", "east"),
                new Values("enderio", "Connections")));
    }

    @Test
    @DisplayName("of this one mod all comes along that is no item, what a later version adds as well")
    void allButItems() {
        assertAll(Answer.UNLESS_ITEM, List.of(
                new Values("trainsystemutilities", "id", "Master", "X", "MemoryCard", "MonitorLinkCard", "NamedByAVersionToCome")));
    }

    private static void assertAll(Answer want, List<Values> values) {
        List<String> others = new ArrayList<>();
        for (Values of : values) {
            Stream.of(of.keys()).filter(key -> CannonKeeps.keeps(of.mod(), key) != want).forEach(key -> others.add(of.mod() + " " + key));
        }
        assertEquals(List.of(), others, "not " + want);
    }
}
