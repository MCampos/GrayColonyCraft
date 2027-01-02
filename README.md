# GrayColonyCraft

A colony plugin for [Paper](https://papermc.io) servers, inspired by [MineColonies](https://minecolonies.com). Found a colony, place
buildings, and let the people who live there build, farm, mine, cook, craft and guard. Everything runs on the server: players join with an
**unmodified Minecraft client**.

This is an early version. Back up your world before you try it.

## What it does

- **Up to four builders.** Each Builder's Hut has its own builder, and they work at different buildings at the same time. One whose building
  waits for material goes on with the next one that has its material, and comes back later.
- **Buildings are built, not given.** A builder puts them up block by block, out of material that you or your colony bring. Most can be
  upgraded, up to level 5, and come in three styles.
- **People have jobs:** builder, lumberjack, farmer, miner, courier, fisher, cook, guard, sawyer, stonemason, smelter, blacksmith, grinder,
  gardener, teacher and herders. They need a bed and food, and the colony grows.
- **Goods move by themselves.** Couriers carry what is needed between the Warehouses and the huts, and craftspeople make what somebody
  asks for, once you have taught them how.
- **A Crusher** makes gravel out of cobblestone, sand out of gravel and clay out of sand, one out of two each time, and clay balls out of clay
  when somebody needs them. Nobody has to teach its worker. At its
  sign you can let it use up what the colony has too much of, and say how much stays.
- **A Composter** makes bone meal at real composters, out of the seeds, saplings, leaves and plants that are over, and never out of food. You choose the
  kinds. At the signs of a farm and of a Lumberjack's Hut you can let the workers use bone meal on their crops and on the saplings that they have planted.
- **A School** has places for two to ten children. By day they go there by themselves, and a teacher raises their Intelligence, so that they learn
  everything else faster when they are grown up. They write on paper when some is left over, and learn faster with it. The sign of the School says who
  goes there and why nobody learns just now.
- **More than one of a kind:** up to four Warehouses, which all workers use as one store, and several of most other buildings. Two of a
  kind get a number, as in "Sawmill #2".
- **Chest menus and signs** show what goes on, who is hungry and what is missing. Every building where somebody works has a sign of its own
  beside the door. Right-click it for its workers, recipes, settings and news. The sign of a Warehouse says how full it is.
- **Warehouses stay tidy.** Couriers put things of a kind together, and from level 3 on you can sort all chests of a Warehouse at its sign.
- **Keep in store:** at the sign of any Warehouse you choose up to 27 kinds of items and how many of each the colony keeps. Workers make more when
  there is less, after everything that somebody needs.
- **The land of a colony** is protected from other players. It is a square around the Town Hall where the colony was founded, and grows with the level
  of the Town Hall: 176, 208, 240, 272 and 336 blocks long at the levels 1 to 5. A new colony needs at least 200 blocks between its land and that of
  every other one. `/colony border` shows where the land ends.
- **Guard Towers add land:** a finished tower adds the land around it, 16 blocks each way at levels 1 and 2, 32 at levels 3 and 4 and 48 at level 5,
  up to 48 blocks beyond the square. Before you build one, its page says how much it would add there. Land never gets smaller, also when a tower is gone.
- **Friends:** at the Town Hall or with `/colony friends` you add other players. A friend may use doors and chests and change blocks. An officer may do
  nearly everything that you may, and the colony also goes on while only he is there. Somebody hostile may use nothing. You can switch what each rank may do.

## What you need

- Paper 26.3
- Java 25
- [Citizens](https://github.com/CitizensDev/Citizens2), optional: without it nobody is seen at work, but the colony still builds

## Install

There is no download yet. Build the plugin as below, put the jar into the `plugins` folder of your server, and start it. In the game,
`/colony create` tells you how to found a colony.

## Build

```
./gradlew build
```

It needs a JDK 25, runs all tests, and leaves the jar in `build/libs`. How to add a craftsperson of your own is in
[docs/CRAFTERS.md](docs/CRAFTERS.md).

## Notes

- AI is used heavily in the development of this plugin.
- GrayColonyCraft is a project of its own. It is not connected to MineColonies, Mojang or Microsoft, and has no code or designs of
  MineColonies in it.

## License

[GNU General Public License v3.0](LICENSE). The jar contains the Kotlin standard library, which is under the Apache License 2.0.
