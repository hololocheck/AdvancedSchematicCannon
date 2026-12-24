package com.example.advancedschematicannon.block;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A Create schematic nobody has placed is not built. Create makes one with the anchor 0, 0, 0 and the flag "deployed"
 * false ({@code SchematicItem.create}) and sets both when a player places it ({@code SchematicSyncPacket}); its own
 * cannon refuses one whose flag is not true ({@code SchematicannonBlockEntity.initializePrinter}). This mod's cannons
 * read the anchor alone, so the job ran at the world's origin.
 *
 * <p>This repo's unit-test classpath has no Minecraft (see CannonOwnershipTest), so the block entity cannot run here.
 * What is held, read from the source: the question is the flag's and never the anchor's (one placed at 0, 0, 0 on
 * purpose is placed), one without a file is not asked to be placed, a start asks it before anything else can begin the
 * job and leaves without running, neither reading the item nor loading an older world keeps a placement of such a
 * schematic, and the screen's line says what to do. Not held here: that Create's flag
 * means this, and what the world and the screen then show - the real client's.
 */
class CannonUnplacedSchematicTest {

    private static final String BLOCK_ENTITY =
            "src/main/java/com/example/advancedschematicannon/block/EMCSchematicCannonBlockEntity.java";
    private static final String SCREEN =
            "src/main/java/com/example/advancedschematicannon/gui/EMCSchematicCannonScreenV2.java";

    private static final String QUESTION = "public boolean hasUnplacedSchematic(";
    private static final String START = "public void startPlacement(";
    private static final String PARSE = "private boolean parseAndLoadSchematic(";
    private static final String DROP = "private void dropPlacements(";
    private static final String LOAD = "protected void loadAdditional(";
    private static final String LINE = "private String missingText(";

    private static final String ASKED = "isSchematicItem(schematic) && getSchematicFileName(schematic) != null && "
            + "!schematic.getOrDefault(com.simibubi.create.AllDataComponents.SCHEMATIC_DEPLOYED, false)";
    private static final String KEY = "gui.advancedschematicannon.schematic_unplaced";

    @Test
    @DisplayName("the question is Create's deployed flag of the schematic in the slot, and never the anchor")
    void theFlagIsAsked() throws IOException {
        assertNull(questionProblem(body(code(BLOCK_ENTITY), QUESTION)));
    }

    @Test
    @DisplayName("a start asks it first and leaves in the error state, with nothing left to run")
    void aStartRefuses() throws IOException {
        assertNull(startProblem(body(code(BLOCK_ENTITY), START)));
    }

    @Test
    @DisplayName("reading an unplaced schematic keeps its block list and drops its placements and preview box")
    void readingKeepsNoPlacement() throws IOException {
        String source = code(BLOCK_ENTITY);
        assertNull(parseProblem(body(source, PARSE)));
        String drop = body(source, DROP);
        for (String gone : List.of("pendingPlacements.clear();", "fillerPos1 = null;", "fillerPos2 = null;")) {
            assertTrue(drop.contains(gone), "dropPlacements leaves out: " + gone);
        }
    }

    @Test
    @DisplayName("a world saved before the cannon asked: loading drops them too, but not those of a job that runs or is paused")
    void loadingKeepsNoPlacement() throws IOException {
        assertNull(loadProblem(body(code(BLOCK_ENTITY), LOAD)));
    }

    @Test
    @DisplayName("the screen's red line tells the player to place it, in every language, unless a job runs or waits")
    void theScreenSaysWhatToDo() throws IOException {
        assertNull(lineProblem(body(code(SCREEN), LINE)));
        for (String lang : List.of("ja_jp", "en_us", "zh_cn", "zh_hk", "zh_tw")) {
            JsonObject texts = JsonParser.parseString(Files.readString(Path.of(
                    "src/main/resources/assets/advancedschematicannon/lang/" + lang + ".json"),
                    StandardCharsets.UTF_8)).getAsJsonObject();
            assertNotNull(texts.get(KEY), KEY + " in " + lang);
            assertNotEquals("", texts.get(KEY).getAsString().trim(), KEY + " in " + lang);
        }
    }

    /** One way to break the rule, applied to the real body of {@code method}, and the problem it must be found as. */
    private record Mutant(String what, String file, String method, String needle, String replacement, String foundAs) {
    }

    @Test
    @DisplayName("the scan itself: each way of breaking the real source is found as itself")
    void eachMutantOfTheRealSourceIsFound() throws IOException {
        String refusal = "if (hasUnplacedSchematic()) {";
        List<Mutant> mutants = List.of(
                new Mutant("the opposite flag", BLOCK_ENTITY, QUESTION, "!schematic.getOrDefault", "schematic.getOrDefault",
                        NOT_THE_FLAG),
                new Mutant("a missing flag counts as placed", BLOCK_ENTITY, QUESTION, "SCHEMATIC_DEPLOYED, false",
                        "SCHEMATIC_DEPLOYED, true", NOT_THE_FLAG),
                new Mutant("the anchor instead", BLOCK_ENTITY, QUESTION, ASKED,
                        "BlockPos.ZERO.equals(getSchematicAnchor(schematic))", NOT_THE_FLAG),
                new Mutant("the anchor as well", BLOCK_ENTITY, QUESTION, ASKED,
                        ASKED + " && BlockPos.ZERO.equals(getSchematicAnchor(schematic))", NOT_THE_FLAG),
                new Mutant("an empty one, which has nothing to place, as well", BLOCK_ENTITY, QUESTION,
                        "getSchematicFileName(schematic) != null && ", "", NOT_THE_FLAG),
                new Mutant("another slot", BLOCK_ENTITY, QUESTION, "SLOT_SCHEMATIC", "SLOT_OUTPUT", NOT_THE_FLAG),
                new Mutant("a start does not ask", BLOCK_ENTITY, START, refusal, "if (false) {", NOT_ASKED),
                new Mutant("a start asks only when nothing is loaded", BLOCK_ENTITY, START, refusal,
                        "if (pendingPlacements.isEmpty() && hasUnplacedSchematic()) {", NOT_ASKED),
                new Mutant("a start reads the schematic before it asks", BLOCK_ENTITY, START, refusal,
                        "if (pendingPlacements.isEmpty()) { parseAndLoadSchematic(); } " + refusal, ASKED_LATE),
                new Mutant("a refused start looks idle", BLOCK_ENTITY, START, "state = State.ERROR;", "", NO_ERROR),
                new Mutant("a refused start goes on", BLOCK_ENTITY, START, "return;", "", GOES_ON),
                new Mutant("reading keeps the placements at the origin", BLOCK_ENTITY, PARSE,
                        "if (hasUnplacedSchematic()) dropPlacements();", "", READING_KEEPS),
                new Mutant("reading drops a placed schematic's", BLOCK_ENTITY, PARSE,
                        "if (hasUnplacedSchematic()) dropPlacements();", "dropPlacements();", READING_KEEPS),
                new Mutant("loading keeps them", BLOCK_ENTITY, LOAD, "&& hasUnplacedSchematic()) dropPlacements();", ") { }", LOADING_KEEPS),
                new Mutant("loading drops a running job's", BLOCK_ENTITY, LOAD, "state != State.RUNNING && ", "", LOADING_KEEPS),
                new Mutant("loading drops a paused job's", BLOCK_ENTITY, LOAD, "state != State.PAUSED && ", "", LOADING_KEEPS),
                new Mutant("loading drops a placed schematic's", BLOCK_ENTITY, LOAD, " && hasUnplacedSchematic()", "", LOADING_KEEPS),
                new Mutant("the line does not ask", SCREEN, LINE, "be.hasUnplacedSchematic()", "false", NO_LINE),
                new Mutant("the line stands beside a job", SCREEN, LINE, "!canStop() && ", "", BESIDE_A_JOB));
        for (Mutant m : mutants) {
            String body = body(code(m.file()), m.method());
            // The refusal's own statements stand after its question: the start's earlier return is another rule's.
            int from = m.method().equals(START) && !m.needle().equals(refusal) ? body.indexOf(refusal) : 0;
            int at = body.indexOf(m.needle(), Math.max(from, 0));
            assertTrue(at >= 0, "mutant did not apply: " + m);
            String mutated = body.substring(0, at) + m.replacement() + body.substring(at + m.needle().length());
            String found = switch (m.method()) {
                case QUESTION -> questionProblem(mutated);
                case START -> startProblem(mutated);
                case PARSE -> parseProblem(mutated);
                case LOAD -> loadProblem(mutated);
                default -> lineProblem(mutated);
            };
            assertEquals(m.foundAs(), found, "mutant " + m);
        }
    }

    private static final String NOT_THE_FLAG = "does not ask the deployed flag of the schematic in the slot, where it has a file, and that alone";
    private static final String NOT_ASKED = "a schematic start does not ask whether the schematic is placed";
    private static final String ASKED_LATE = "a schematic start does something before it asks";
    private static final String NO_ERROR = "a refused start does not show the error state";
    private static final String GOES_ON = "a refused start goes on";
    private static final String READING_KEEPS = "reading does not drop the placements of an unplaced schematic, and of that alone";
    private static final String LOADING_KEEPS = "loading does not drop the placements of an unplaced schematic no job uses, and of that alone";
    private static final String NO_LINE = "the screen does not say that the schematic is not placed";
    private static final String BESIDE_A_JOB = "the line stands while a job runs or is paused";

    private static String questionProblem(String body) {
        return body.endsWith("{ ItemStack schematic = itemHandler.getStackInSlot(SLOT_SCHEMATIC); return " + ASKED + "; }")
                ? null : NOT_THE_FLAG;
    }

    /** The schematic branch of a start: the else of its {@code if (fillerMode)}, whose first statement is the refusal. */
    private static String startProblem(String body) {
        int at = body.indexOf("if (hasUnplacedSchematic()) {");
        if (at < 0) return NOT_ASKED;
        if (!body.substring(0, at).endsWith("} else { ")) return ASKED_LATE;
        String refusal = body(body.substring(at), "if (hasUnplacedSchematic()) {");
        if (!refusal.contains("state = State.ERROR;")) return NO_ERROR;
        if (!refusal.endsWith("return; }")) return GOES_ON;
        return null;
    }

    private static String parseProblem(String body) {
        return body.contains("loadPlacements(placements, false); if (hasUnplacedSchematic()) dropPlacements(); return true;")
                ? null : READING_KEEPS;
    }

    /** Last of all, when the state, the slot, the box and the placements have been read. */
    private static String loadProblem(String body) {
        return body.endsWith("if (state != State.RUNNING && state != State.PAUSED && hasUnplacedSchematic()) dropPlacements(); }")
                ? null : LOADING_KEEPS;
    }

    private static String lineProblem(String body) {
        if (!body.contains("be.hasUnplacedSchematic()") || !body.contains('"' + KEY + '"')) return NO_LINE;
        if (!body.contains("if (!canStop() && be != null && be.hasUnplacedSchematic()) {")) return BESIDE_A_JOB;
        return null;
    }

    /** The method's text from {@code head} to its closing brace. */
    private static String body(String source, String head) {
        int at = source.indexOf(head);
        assertTrue(at >= 0, "no " + head);
        int depth = 0;
        for (int i = source.indexOf('{', at); i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            if (c == '}' && --depth == 0) return source.substring(at, i + 1);
        }
        throw new AssertionError("unbalanced " + head);
    }

    /** The source without comments, whitespace collapsed. */
    private static String code(String file) throws IOException {
        return Files.readString(Path.of(file), StandardCharsets.UTF_8)
                .replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*", " ").replaceAll("\\s+", " ");
    }
}
