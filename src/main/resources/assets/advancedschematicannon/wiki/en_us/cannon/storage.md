---
title: Materials and EMC
id: cannon/storage
tags: [ae2, projecte]
---

# Materials and EMC

[[TOC]]

## Where the materials come from

Turn the wheel over the box right of the power gauge to choose.

![](bws:advancedschematicannon:wiki/screens/emc-schematic-cannon__storage__en_us.png)

| It reads | Where from |
|---|---|
| From AE2 & Chests | The AE2 network, and chests and the like next to the cannon |
| From AE2 Only | The AE2 network |
| From Chests Only | Chests and the like next to the cannon |

Without AE2 installed it stays at From Chests Only.

## AE2

Connect an AE2 cable to the cannon to give it both power and materials.

It asks AE2 to craft a missing material, which needs a pattern for it in AE2. The cannon waits at that block until the material is made. With [Skip Missing Blocks](schematic-mode.md#switches) on, it goes on to the next block instead.

## EMC

The EMC Schematic Cannon can use ProjectE's EMC.

- While **EMC Usage** is on, materials that have an EMC value and are not in the chests or AE2 are paid for with the owner's EMC. It starts on.
- Items with an EMC value in the fuel slot turn into the owner's EMC while the owner is on the server.
- **Ctrl + left click** an item in your inventory to put it into the fuel slot.
