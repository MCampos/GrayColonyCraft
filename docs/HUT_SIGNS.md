# Signs beside the doors

Every finished building in which somebody works has a sign outside, see the package `hutsign`. A new kind of building gets one by itself as soon as
its feature names a workplace. What a feature can add:

- `Running.menuOf(building)`: pictures for this building alone, as the recipes of a trade. The page of the building shows them, and the page of the
  Town Hall should use the same ones.
- `Running.callsOf(building)`: what waits for the owner there, as damage. It is on the sign and the page. When it has been there for two looks the
  news tell of it, and when it is over they say so, with `Call.over` or with the matter itself.
- What no look can find, such as an order to the guards, a feature writes itself, by `KeepsNews`.
- `Running.workOf(colonist)`: what the worker does. Its `brief` is what the sign says when the whole state is too long.

All else is found by comparing: levels, who works there, their skills, recipes. The last state and 20 news are in the data of the chunk in which the
building begins, so they need no step of the database.

A place for the sign is found in the design (`Blueprint.signPlaces`): on an outer wall of whole blocks, where a player can stand below it, never right
before a door or gate, and as near to the door as possible. In the world only an empty block will do. The sign carries a mark in its own data. A sign
without the mark belongs to somebody and is never touched.

## The Warehouse

Nobody works there, and it has a sign all the same: how many slots are used and how many are free, from `KnowsRoom`. Its page shows the same for each
`Group` of things, and from level 3 on a button that sorts the chests.

- `Group.of(type)` goes by the lists of the game, so a new item finds its group by itself.
- `World.stopsFor` shares out what a courier brings: onto stacks of the same, to the same, to its group, then where there is most room. It reads each slot
  once for a whole load, and moves nothing that lies there.
- `Sorting` lays everything out anew in one tick. It counts before and after, and puts everything back when that is not the same.

The button "Keep in store" opens `StockPage`, one list for the whole colony. `Minimum` compares it with what lies in all Warehouses together:

- What is lacking stands last in `Wanted`, as a `Request` with `isForStore`. It calls nobody and turns no sign red.
- `Purpose` says how much somebody leaves to others. `NEED` may take what is kept in store, `STORE` never takes one kind below its number to make another,
  and `SURPLUS` only gets what nobody wants: `Goods.over` says how much that is, and `Goods.toUseUp` with `SURPLUS` gives it.
- No courier is sent for it. What is made lies over in its hut, and comes to a Warehouse as everything that is over does.

Nobody may remember in which slot of a Warehouse something lies, nor rely on the chest in which he has seen it: look again on arrival.
