package com.example.advancedschematicannon.block;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a cannon has read is the schematic's that lies in its slot now. One click swaps the slot without emptying it, so
 * the cannon never saw it empty: with an unreadable schematic swapped in (its file is not on the server, or it is the
 * empty one a finished job hands back) the placements, the block list and the preview box stayed the ones of the
 * schematic before it, and a start built that one.
 *
 * <p>This repo's unit-test classpath has no Minecraft (see CannonOwnershipTest), so the block entity cannot run here.
 * What is held, read from the source: reading a schematic forgets first, before anything can fail; a changed slot is
 * marked, and read in every state but a running or paused job's, whose change waits for the job's end; it forgets for
 * whatever is not a schematic too, and a range board then shows its own box; a start reads a slot that changed since the
 * last tick; a world saved with a slot not read since its change, or before the cannon forgot, is read again; and a job
 * that ends without reuse blanks its own schematic alone, not one put into the slot meanwhile. Not held here: what the world and the screen then show - the real client's.
 */
class CannonForgetsSchematicTest {

    private static final String BLOCK_ENTITY =
            "src/main/java/com/example/advancedschematicannon/block/EMCSchematicCannonBlockEntity.java";

    private static final String FORGET = "private void forgetLoaded(";
    private static final String PARSE = "private boolean parseAndLoadSchematic(";
    private static final String READ = "private void readChangedSlot(";
    private static final String MARK = "protected void onContentsChanged(";
    private static final String TICK = "public void serverTick(";
    private static final String START = "public void startPlacement(";
    private static final String SAVE = "protected void saveAdditional(";
    private static final String LOAD = "protected void loadAdditional(";

    private static final String BOARD = "com.example.advancedschematicannon.item.RangeBoardItem.";
    private static final String BLANKS = "itemHandler.setStackInSlot(SLOT_SCHEMATIC, ItemStack.EMPTY);";
    private static final String ASKS = "if (!tag.getBoolean(\"SlotRead\")) schematicSlotChanged = true;";

    /** Everything a read fills in, and the state a slot that was emptied ends in; then it is saved and shown. */
    private static final List<String> FORGOTTEN = List.of(
            "pendingPlacements.clear();", "blockSummary.clear();", "removeSummary.clear();",
            "totalBlocks = 0;", "placedBlocks = 0;", "fillerPos1 = null;", "fillerPos2 = null;",
            "missingBlockName = \"\";", "totalEmcUsed = 0;", "state = State.IDLE;", "setChanged();", "syncToClient();");

    @Test
    @DisplayName("forgetting leaves nothing that was read, and tells the client")
    void nothingIsLeft() throws IOException {
        assertNull(problem(FORGET, body(code(), FORGET)));
    }

    @Test
    @DisplayName("reading a schematic forgets the one before it, before anything can fail")
    void readingForgetsFirst() throws IOException {
        assertNull(problem(PARSE, body(code(), PARSE)));
    }

    @Test
    @DisplayName("a changed slot is read whatever the state, once no job runs or is paused, and what is no schematic forgets too")
    void aChangedSlotIsRead() throws IOException {
        assertNull(problem(MARK, body(code(), MARK)));
        assertNull(problem(READ, body(code(), READ)));
        assertNull(problem(TICK, body(code(), TICK)));
    }

    @Test
    @DisplayName("a start reads a slot that changed since the last tick, before it looks at what is loaded")
    void aStartReadsTheSlot() throws IOException {
        assertNull(problem(START, body(code(), START)));
    }

    @Test
    @DisplayName("a job that ends without reuse blanks its own schematic, never one put into the slot during the job")
    void aJobBlanksItsOwnAlone() throws IOException {
        assertNull(problem(TICK, body(code(), TICK)));
    }

    @Test
    @DisplayName("a world saved before the slot was read, or before the cannon forgot, is read again")
    void anUnreadSlotIsSaved() throws IOException {
        assertNull(problem(SAVE, body(code(), SAVE)));
        assertNull(problem(LOAD, body(code(), LOAD)));
    }

    /** One way to break the rule, applied to the real body of {@code method}, which must then be found out. */
    private record Mutant(String what, String method, String needle, String replacement) {
    }

    @Test
    @DisplayName("the scan itself: each way of breaking the real source is found")
    void eachMutantOfTheRealSourceIsFound() throws IOException {
        List<Mutant> mutants = new ArrayList<>(List.of(
                new Mutant("reading does not forget", PARSE, "forgetLoaded(); ", ""),
                new Mutant("reading forgets only what it can read", PARSE, "forgetLoaded(); try {", "try {"),
                new Mutant("reading forgets once the file is found", PARSE,
                        "forgetLoaded(); try {", "try { if (getSchematicFileName(schematicStack) == null) return false; forgetLoaded();"),
                new Mutant("a schematic is read in the idle state alone", READ,
                        "parseAndLoadSchematic();", "if (state == State.IDLE) parseAndLoadSchematic();"),
                new Mutant("not in the error state", READ, "parseAndLoadSchematic();",
                        "if (state != State.ERROR) parseAndLoadSchematic();"),
                new Mutant("a job's change is lost", READ,
                        "if (!schematicSlotChanged || state == State.RUNNING || state == State.PAUSED) return; schematicSlotChanged = false;",
                        "if (!schematicSlotChanged) return; schematicSlotChanged = false; if (state == State.RUNNING || state == State.PAUSED) return;"),
                new Mutant("a paused job's slot is read", READ, " || state == State.PAUSED", ""),
                new Mutant("a running job's slot is read", READ, " || state == State.RUNNING", ""),
                new Mutant("a range board keeps what was before it", READ, "forgetLoaded();", ""),
                new Mutant("a range board's first corner is not read", READ, "fillerPos1 = " + BOARD + "getPos1(schematicStack);", ""),
                new Mutant("a range board's second corner is not read", READ, "fillerPos2 = " + BOARD + "getPos2(schematicStack);", ""),
                new Mutant("a range board's box is not shown", READ, "syncToClient();", ""),
                new Mutant("a changed slot is not marked", MARK, "schematicSlotChanged = true;", ""),
                new Mutant("another slot is marked", MARK, "slot == SLOT_SCHEMATIC", "slot == SLOT_OUTPUT"),
                new Mutant("a slot that did not change is read", READ, "!schematicSlotChanged || ", ""),
                new Mutant("a changed slot is read for ever", READ, "schematicSlotChanged = false;", ""),
                new Mutant("the tick does not read the slot", TICK, "readChangedSlot();", ""),
                new Mutant("the tick reads it for a job alone", TICK, "readChangedSlot();",
                        "if (state == State.RUNNING) readChangedSlot();"),
                new Mutant("a schematic put in during the job is blanked", TICK, "else if (!schematicSlotChanged) {", "else {"),
                new Mutant("only one put in during the job is blanked", TICK, "(!schematicSlotChanged) {", "(schematicSlotChanged) {"),
                new Mutant("the job's own is not blanked", TICK, BLANKS, ""),
                new Mutant("the job's own is not handed back", TICK, "itemHandler.setStackInSlot(SLOT_OUTPUT, emptySchematic);", ""),
                new Mutant("reuse blanks too", TICK, "if (reuseSchematic) { }", "if (reuseSchematic) { " + BLANKS + " }"),
                new Mutant("a start does not read it", START, "readChangedSlot();", ""),
                new Mutant("a start reads it for a job too", START,
                        "if (state == State.RUNNING || state == State.PAUSED) return; readChangedSlot();",
                        "readChangedSlot(); if (state == State.RUNNING || state == State.PAUSED) return;"),
                new Mutant("a save says it is always read", SAVE, "\"SlotRead\", !schematicSlotChanged", "\"SlotRead\", true"),
                new Mutant("a save says nothing", SAVE, "tag.putBoolean(\"SlotRead\", !schematicSlotChanged);", ""),
                new Mutant("a load does not ask", LOAD, ASKS, ""),
                new Mutant("a load reads what is read", LOAD, "if (!tag.getBoolean(\"SlotRead\")) ", ""),
                new Mutant("a load loses a job's change", LOAD, ASKS,
                        "if (state != State.RUNNING && !tag.getBoolean(\"SlotRead\")) schematicSlotChanged = true;")));
        for (String gone : FORGOTTEN) {
            mutants.add(new Mutant("forgetting leaves out " + gone, FORGET, gone, ""));
        }
        for (Mutant m : mutants) {
            String body = body(code(), m.method());
            assertNull(problem(m.method(), body), "the real source: " + m.method());
            int at = body.indexOf(m.needle());
            assertTrue(at >= 0, "mutant did not apply: " + m);
            String mutated = body.substring(0, at) + m.replacement() + body.substring(at + m.needle().length());
            assertEquals(m.method(), problem(m.method(), mutated), "mutant " + m);
        }
    }

    /** The method where the rule is broken in {@code body}, its text, or null. */
    private static String problem(String method, String body) {
        boolean held = switch (method) {
            case FORGET -> FORGOTTEN.stream().allMatch(body::contains) && !body.contains("if (");
            // Behind the two questions that find no schematic in the slot, and before all that can fail.
            case PARSE -> body.contains("getBlockPos()); return false; } forgetLoaded(); try {")
                    && count(body.substring(0, Math.max(body.indexOf("forgetLoaded();"), 0)), "return false;") == 2;
            // A job's change stays marked, so that it is read when the job is over.
            case READ -> body.contains("{ if (!schematicSlotChanged || state == State.RUNNING || state == State.PAUSED) return; "
                    + "schematicSlotChanged = false; "
                    + "ItemStack schematicStack = itemHandler.getStackInSlot(SLOT_SCHEMATIC); "
                    + "if (isSchematicItem(schematicStack)) { parseAndLoadSchematic(); return; } "
                    + "forgetLoaded(); if (isRangeBoardItem(schematicStack)) { "
                    + "if (" + BOARD + "hasRange(schematicStack)) { fillerPos1 = " + BOARD + "getPos1(schematicStack); "
                    + "fillerPos2 = " + BOARD + "getPos2(schematicStack); ")
                    && body.endsWith("} setChanged(); syncToClient(); } } }");
            case MARK -> body.endsWith("{ setChanged(); if (slot == SLOT_SCHEMATIC) { schematicSlotChanged = true; } }");
            // A statement of its own, before the tick leaves a cannon that does not run.
            case TICK -> body.contains("} readChangedSlot(); if (")
                    && body.indexOf("readChangedSlot();") < body.indexOf("if (state != State.RUNNING) return;")
                    // The mark still stands at the job's end: a running job does not read the slot.
                    && body.contains("state = State.FINISHED; currentBlockRegistryName = \"\"; currentTarget = null; "
                    + "if (reuseSchematic) { } else if (!schematicSlotChanged) { "
                    + "ItemStack schematic = itemHandler.getStackInSlot(SLOT_SCHEMATIC); if (!schematic.isEmpty()) { "
                    + "ItemStack emptySchematic = new ItemStack(schematic.getItem()); "
                    + "itemHandler.setStackInSlot(SLOT_OUTPUT, emptySchematic); " + BLANKS + " } }")
                    && count(body, BLANKS) == 1;
            case START -> body.contains(
                    "{ if (state == State.RUNNING || state == State.PAUSED) return; readChangedSlot(); if (fillerMode) {");
            case SAVE -> body.contains("tag.putBoolean(\"SlotRead\", !schematicSlotChanged);");
            case LOAD -> body.contains("} " + ASKS);
            default -> throw new AssertionError(method);
        };
        return held ? null : method;
    }

    private static int count(String text, String part) {
        return text.split(java.util.regex.Pattern.quote(part), -1).length - 1;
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
    private static String code() throws IOException {
        return Files.readString(Path.of(BLOCK_ENTITY), StandardCharsets.UTF_8)
                .replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("//[^\\n]*", " ").replaceAll("\\s+", " ");
    }
}
