package com.example.advancedschematicannon.block;

import com.example.advancedschematicannon.block.CannonBelts.Place;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Which cells of a schematic are one belt, and what each has to know of it ({@link CannonBelts}). Until 2026-12-30 a copied
 * belt kept the place of the first belt's head: it turned, and what lay on it did not move.
 *
 * <p>A cell here is a number on a line, and says which way its belt runs and which of its ends it is, as Create's block
 * state does. That the cannon asks this for every schematic is held by {@link CannonAsksCreateTest}.</p>
 */
class CannonBeltsTest {

    private enum Part {START, MIDDLE, END}

    /** @param way 1 for a belt that runs up the line, -1 for one that runs down */
    private record Cell(Part part, int way) {
    }

    private static final Cell START = new Cell(Part.START, 1), MIDDLE = new Cell(Part.MIDDLE, 1), END = new Cell(Part.END, 1);

    private static Map<Integer, Place<Integer>> places(Map<Integer, Cell> cells) {
        return CannonBelts.places(cells.keySet(), (at, forward) -> {
            Cell cell = cells.get(at);
            if (cell.part() == (forward ? Part.END : Part.START)) return null;
            return at + (forward ? cell.way() : -cell.way());
        });
    }

    private static Map<Integer, Cell> line(int from, Cell... cells) {
        Map<Integer, Cell> line = new LinkedHashMap<>();
        for (Cell cell : cells) line.put(from + line.size(), cell);
        return line;
    }

    @Test
    @DisplayName("every cell of a belt knows its head, its number and how long the belt is")
    void aWholeBelt() {
        assertEquals(Map.of(7, new Place<>(7, 0, 3), 8, new Place<>(7, 1, 3), 9, new Place<>(7, 2, 3)),
                places(line(7, START, MIDDLE, END)));
    }

    @Test
    @DisplayName("the head is where the belt starts, not the first cell of the file nor the lowest")
    void theHeadIsTheStart() {
        Cell start = new Cell(Part.START, -1), middle = new Cell(Part.MIDDLE, -1), end = new Cell(Part.END, -1);
        assertEquals(Map.of(9, new Place<>(9, 0, 3), 8, new Place<>(9, 1, 3), 7, new Place<>(9, 2, 3)),
                places(line(7, end, middle, start)));
    }

    @Test
    @DisplayName("two belts one behind the other stay two")
    void twoBelts() {
        Map<Integer, Place<Integer>> places = places(line(0, START, END, START, MIDDLE, END));
        assertEquals(new Place<>(0, 1, 2), places.get(1));
        assertEquals(new Place<>(2, 0, 3), places.get(2));
        assertEquals(new Place<>(2, 2, 3), places.get(4));
    }

    @Test
    @DisplayName("of a belt whose head is not in the schematic, the cells that are there are one of their own")
    void theHeadIsNotThere() {
        assertEquals(Map.of(3, new Place<>(3, 0, 2), 4, new Place<>(3, 1, 2)), places(line(3, MIDDLE, END)));
    }

    @Test
    @DisplayName("nor does one whose end is not there count cells that are not")
    void theEndIsNotThere() {
        assertEquals(Map.of(3, new Place<>(3, 0, 2), 4, new Place<>(3, 1, 2)), places(line(3, START, MIDDLE)));
        assertEquals(Map.of(3, new Place<>(3, 0, 1)), places(line(3, START)));
    }

    @Test
    @DisplayName("a gap in the middle makes two")
    void aGap() {
        Map<Integer, Cell> cells = new HashMap<>(Map.of(0, START, 1, MIDDLE, 3, MIDDLE, 4, END));
        assertEquals(Map.of(0, new Place<>(0, 0, 2), 1, new Place<>(0, 1, 2), 3, new Place<>(3, 0, 2), 4, new Place<>(3, 1, 2)),
                places(cells));
    }

    @Test
    @DisplayName("a cell that runs into the side of another belt is not of that one")
    void onlyCellsThatNameEachOther() {
        // 1 runs on to 2, where a belt runs the other way: 2 does not come from 1.
        Map<Integer, Place<Integer>> places = places(line(0, START, MIDDLE, new Cell(Part.END, -1), new Cell(Part.START, -1)));
        assertEquals(Map.of(0, new Place<>(0, 0, 2), 1, new Place<>(0, 1, 2), 3, new Place<>(3, 0, 2), 2, new Place<>(3, 1, 2)), places);
    }

    @Test
    @DisplayName("the head of a belt comes before its other cells, and all else stays in its order")
    void headsComeFirst() {
        Cell start = new Cell(Part.START, -1), middle = new Cell(Part.MIDDLE, -1), end = new Cell(Part.END, -1);
        Map<Integer, Place<Integer>> places = places(line(3, end, middle, start, START, END));
        assertEquals(List.of(1, 2, 5, 3, 4, 6, 7, 8), CannonBelts.headsFirst(List.of(1, 2, 3, 4, 5, 6, 7, 8), at -> at, places));
        assertEquals(List.of(2, 1), CannonBelts.headsFirst(List.of(2, 1), at -> at, Map.of()));
    }

    @Test
    @DisplayName("each cell has one place, and a schematic without a belt has none")
    void eachCellOnce() {
        assertEquals(Map.of(), places(Map.of()));
        assertEquals(List.of(5), List.of(places(line(0, START, MIDDLE, MIDDLE, MIDDLE, END)).size()));
    }
}
