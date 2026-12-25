---
title: Schematic mode
id: cannon/schematic-mode
tags: [mode]
---

# Schematic mode

Builds a Create schematic.

[[TOC]]

## Replace modes

Choose what happens to blocks that already stand where it builds. Press the mode button to show them.

![](bws:advancedschematicannon:wiki/screens/emc-schematic-cannon__options__en_us.png)

| Replace mode | What it does |
|---|---|
| Don't Replace Solid Blocks | Places only into empty spots and over plants such as grass |
| Replace Solid with Solid | Places into empty spots, and replaces a solid block only with a solid block |
| Replace Solid with Any | Replaces everything to match the schematic, and clears blocks where the schematic has air |
| Replace Solid with Air | Clears blocks where the schematic has air, and places only into empty spots |

It starts at Replace Solid with Any.

## Skip and protect {#switches}

| Switch | When it is on |
|---|---|
| Skip Missing Blocks | Blocks without material are skipped. When it is off, the cannon waits for the material |
| Protect Block Entities | Chests and the like are left where they stand |

Both work in [Filler Mode](filler-mode.md) too. Set them in Schematic Mode.

## Contents and settings {#contents}

What is inside chests and machines (items, fluids, energy) is not copied. The name of a block is, and so are the settings of a machine, except in some mods.
