# Crafters: how a trade is added

A trade is one kind of building with one worker who makes things when somebody asks for them. A colony can have several of them, each with its own
recipes: two that know the same share the work, and only one of them asks for the material of a thing that is missing. All that trades share lies in
`src/main/kotlin/graycolonycraft/craft/`; a new one needs a table and one line.

## What a new trade needs

1. A `Trade` in its own file: the type of its building, the job, the block at which it works, and its recipes.
   `Recipe(product, makes, needs, atOnce)`: each `Need` is a number and the kinds that will do, the one to be asked for first in front.
   One product has one recipe, over all trades. `from` is the level at which it can be taught. `precious` names what the owner would miss, as diamonds:
   nobody proposes such a recipe, its material is not asked for, and its page says what it uses up.
   A trade that makes tools of any kind (the smith, and the Sawmill with rods and bows) overrides `recipesFor` (which recipes will do, the first in front), and `inTurn` when something goes before the rest.
   One with several blocks to work at overrides `stationsFor`: the block that fits a product, as the stonecutter for stairs. Without it the block of the trade is used.
2. A feature: `object XFeature : TradeFeature(X, X_LEVELS, Material.Y)`. The last one is what the block of the building is made with, eight of it.
3. Its line in `Features.standard`, only when somebody can work there.
4. In `RecipesTest`: the trade in the list `trades`, its rows in `src/test/resources/game_recipes.tsv`, and what it makes out of the list `NOBODY`.

Who knows all its recipes from the start sets `knowsAll`, as the Crusher does: then nothing is taught, and there is no page and no call for that. `atOnce`, `load`,
`ticksFor`, `act` and `sound` say how a step goes when it is another one than at a table. What a trade makes that the game has no recipe for stands in `RecipesTest` as a
list of its own.

Requests, promises, teaching, the page, hints, the board, asking for material, stop and restart come by themselves.

A worker who fetches and puts away like a `Crafter`, but makes things in another way, extends it, as `smelt/Smelter.kt` does: it overrides `goOn` and
`mayBegin`, with the duties that stand at `Crafter`. One who does not even do that overrides `TradeFeature.newWorker` too, and gets the same `Desk`, which tells it what
to do next as a `Task` and knows the hands of its hut. All that `Crafter` does with it, the other one has to do too:

1. Something in the hands and no `task`, as after a start of the server: put it into the chest first.
2. Call `look` at each look of the worker until it is true. Then leave it for some seconds (two without a task, five with one), or it takes the turns of others.
   Do it while it works too: only so is what it lacks asked for. With empty hands and no `task`, call `begin` while `hasNext`; that sets `task`, or not.
3. Ask `isStillRight` at each look. When it is false, or `timesLeft` is 0, make nothing more: put all into the chest, also the material that is left.
4. Ask `isItsTurn` before `Goods.toUseUp`, and take only out of what that gives, in the same tick: what it gave before the way there does not count any more. Take `takes` times `times`, less what is in the hands. Is less there, lower `task.times`.
   When it lies in another hut, ask `Stores.carrier` first and wait (`awaits`) while a courier brings it.
5. Before each step look whether the block at which it works still stands in the hut; when it is gone, wait and tell the owner. Then ask `timesLeft`, right before material is used up. Null: not its turn, ask again at the next look. It takes off what is made and in the hands, and
   `inTheMaking`: how many of the product will still come out of what is used up already, as in an oven. 0 for who makes a step in one go.
6. In the tick in which material is used up, lower `task.times` by as many. In the tick in which the product comes, put it into the hands with `addKnown`.
7. Call `Wanted.goesOn` while it waits for its turn or works, or its word ends after two minutes. Not while it waits for something that may never come.
8. Put away through `Desk.putAway`: that takes what has come off the list, ends the word and the task.
9. With nothing to do, say why (`Waits`), and tell the owner once in one sentence when something has to be taught, as `Crafter.waitForMore` does.

### What is over

With nothing wanted a `Crafter` asks `usesUp` whether there is something to do all the same. `crusher/Grinder.kt` does that for what the colony has too much of:

- `Goods.Tally.free` with `Purpose.SURPLUS` says how much is over, and `above` how much stays in any case: the larger of `above` and all that is spoken for.
- `Desk.useUp` makes a `Task` of it with a word that no request counts on (`Wanted.promiseUnasked`). When it takes, the same is asked again, so two of them never go
  below the number together.
- `Desk.canMakeWanted` and `Desk.wanted` say that somebody wants something now. Then that load ends.
- `UseUp` and `UseUpPage` in `craft/` are what the owner sets for it and the page for that. Each kind of building adds its own buttons.

A Composter takes only what is over, also for what somebody asks for: its `recipesFor` is empty, so the list is never planned for it and nobody is asked for seeds or
saplings. `composter/Gardener.kt` looks for wishes itself and hands them to `Desk.useUp`. How full a composter is stands in the world alone, and is read at each step.

## Who does what

| Part | What it knows |
| --- | --- |
| `Trade`, `Recipe`, `Need` | The table |
| `Demand` | What is wanted, one list for a colony and all trades, worked out once a second at most; who could make it; whose turn it is |
| `Desk` | One for each hut: goes through the list, gives the next `Task`, and asks for what is lacking |
| `Crafter` | The way: fetch, make step by step, put away |
| `Lessons` | What is taught, its page, and what the owner reads when something wanted is not taught |

## Rules that hold it together

- Only what somebody asks for is made. What is over stays in the hut, where everybody can have it.
- What a trade lacks is itself a request. So planks for stairs come out of the same list, and a trade may work for another one. That goes in one
  direction only; a test sees to it, and holds the longest way, seven steps from cobblestone to stairs of bricks.
- `Running.requests` must never ask `Demand`, `Goods.free` or `Wanted`: they ask it.
- The word for a task (`Promise`) is given before anything is fetched. While it is on, what the task still has to fetch stays in the hut.
- To work out what is wanted costs milliseconds. Whoever calls `Wanted.promise` or `Wanted.stillWanted`, or looks at the free material, asks `Demand.turn` first (`begin`, `look` and `timesLeft` do it themselves): one
  of these in a tick for a colony, in the order in which they asked. For the steps between, `Wanted.goesOn` is enough.
- A look counts how much of one material is free in one turn. So with many materials it takes some seconds; at work a crafter goes on meanwhile.
- A crafter gives its material back when an order of the builder, or a hut that runs short while a courier brings things, has come to lack it. Not for what a
  feature only asks for: `Goods` holds that for two minutes, then the crafter could fetch the same again, for ever.
- In a step the material goes out of the hands and the product comes into them in one go. No event is called for it: the game has none for this.
