# Signs beside the doors

Every finished building in which somebody works has a sign outside, see the package `hutsign`. A new kind of building gets one by itself as soon as
its feature names a workplace. What a feature can add:

- `Running.menuOf(building)`: pictures for this building alone, as the recipes of a trade. The page of the building shows them, and the page of the
  Town Hall should use the same ones.
- `Running.callsOf(building)`: what waits for the owner there, as damage. It is on the sign and the page. When it has been there for two looks the
  news tell of it, and when it is over they say so, with `Call.over` or with the matter itself.
- `Running.workOf(colonist)`: what the worker does. Its `brief` is what the sign says when the whole state is too long.

All else is found by comparing: levels, who works there, their skills, recipes. The last state and 20 news are in the data of the chunk in which the
building begins, so they need no step of the database.

A place for the sign is found in the design (`Blueprint.signPlaces`): on an outer wall of whole blocks, where a player can stand below it, never right
before a door or gate, and as near to the door as possible. In the world only an empty block will do. The sign carries a mark in its own data. A sign
without the mark belongs to somebody and is never touched.
