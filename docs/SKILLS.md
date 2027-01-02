# Skills: how colonists learn

Every colonist has eleven skills with levels from 1 to 99. All of it lies in `src/main/kotlin/graycolonycraft/skill/`, and every number in
`Numbers.kt`.

## What you call

`ColonyService.skills` is the only way in, on the server thread:

```kotlin
colonies.skills.learns(who, Act.BLOCK_PLACED)       // it has done this once
colonies.skills.learns(who, Act.PIECE_MADE, times = 3)
colonies.skills.levelOf(who, Skill.STRENGTH)        // 1 to 99
colonies.skills.neededBy(who)                       // the main and the second skill of its job, or null
```

- Call `learns` when something is really done, in the tick in which it happens. Not for waiting, not for what was refused, undone or in vain. Placing
  and breaking the same block must teach nothing: only what the work itself asks for counts.
- You name the act, not the skill: the job of the colonist, and for herders the hut, says which skills learn.
- A new kind of work gets its own line in `Act`, with its points. Steady work should give about 2 points in a minute.
- Some acts have a limit for each minute, `Act.most`: those that come many at once, as the pieces out of an oven, and those of which somebody could
  arrange as many as he likes, as the blows at monsters out of a spawner.
- What is learnt counts at once. It is stored with the hunger, about once a minute, and when the server stops.

Workers do not call it themselves. A `Labourer` says `learns(Act.X)`, for the colonist who has its post. The builder's jobs say `builder.learns(Act.X)`.

What is done again and again at the same place teaches once: a job of the builder remembers its steps, the farmer for five minutes where it has sown,
the herder whom it has fed (`Lately`). The miner learns nothing by cobblestone that miners have put there, and the courier nothing by what goes back to
where the same kind was brought from within a day, nor by what it only puts away.

## What happens then

- The main skill of the job gets all points, the second one half of them. Each has a partner that learns a little with it, and an opposite that forgets
  a little.
- A higher hut, a higher home and Intelligence make everything faster to learn. Everybody has one gift, which learns faster, and one weakness.
- The home sets a limit: (its level + 1) x 10, and none with a home of the last level. Nobody loses a level by that.
- With an empty stomach nobody learns.

## What a level does

`workFactorAt(level)` goes from 1.04 to 2, for the main skill. Together with food and happiness it is the speed of a worker (`Person.speed`), at most
2.5. The builder places by his main skill and takes blocks away by the second one (`Person.diggingSpeed`). A courier walks faster instead, by at most
30 % (`walkFactorAt`, `Person.walkingSpeed`): the last block before its goal, and a second try after a way that has failed, it goes at the usual pace.

Tools last 1 % longer for each level of the main skill, from level 2 on: 1.2 times as long at level 20, 1.99 times at 99 (`lastingFactorAt`). Now and then
a use costs nothing, on top of what Unbreaking saves (`ItemStack.worn`). For a guard the skill of the weapon in its hand counts. Armour wears as ever.

## Who works where

- A free post goes to whoever suits it best of those without work: the main skill decides, then the second one, then who came first. Who has a post
  keeps it.
- `Trades.kt` knows the trades, two for a guard and one for each hut of the herders. Stars, from one to five, go by the main skill; the table is in
  `Numbers.kt`.
- The page "Who works where" shows for each post who suits it best, warns of beginners, and proposes one exchange when it is clearly better. Nobody is
  moved without a click.

## What the owner sees

- "People" at the Town Hall shows everybody, and a click opens a page for one of them, see `PeoplePages.kt`. `PeoplePages.tool` shows
  which tool somebody uses, and from which level on the next better kind.
- A right click of the owner on a colonist opens the same page, see `Talks.kt`. It also shows what the colonist carries, as pictures: nothing can be taken
  out or put in. While a page of it is open it stands still, for a minute at most, unless it is in danger, and then goes on where it was. Everybody
  who moves a person asks `Person.isHeld` first, and no patience runs out meanwhile.
- `NewLevels.kt` shows a new level at the colonist. In the chat the owner reads of each tenth one, at most once a minute.
- `/colony info` names the best at each trade. On the Status Board they have a star, and a click on the sign of a worker names the best one.

## New people

- The first people of a colony, and who comes because there are too few, have from 1 to 9 in each skill.
- A child has that and 25 to 49 levels more (`Skills.ofChild`). Seven of ten go to the two best skills of each of its parents, the others anywhere. The
  parents are two grown people of a home with a free bed, where the child then lives, or else any two of the colony. Who they were is not stored.
- A traveler (`Traveler`) has more the higher the Town Hall is, half of it in one skill that is the main one of a trade. The price goes by that best skill,
  see `Price`. All of it comes out of one number, which is a setting of the Town Hall while somebody waits: so the same one is there after a restart.
- `colonies.skills.teach(child, skill, points)` is for what a child learns without work.

## Colonies from before

Who had a job when the skills came begins at level 20 in its main skill and 10 in the second. Who worked with netherite begins at 35: its tool, or the
armour of a guard, is looked at once, as soon as its hut is loaded; with empty hands the best tool in its store counts. Until then `Skills.hadWork` is set, and the database keeps it.

## Which tools somebody may use

The main skill of the job decides, for a guard that of the weapon: from level 1 wood, gold, stone and copper, from 8 iron, from 20 diamond, from 35 netherite.
Rods, bows and shears are for everybody. The levels are in `Numbers.kt` (`levelFor` knows armour too), everything else in `Equipment.kt`.

- `Tool.fits(tool, level)` is the one question that everybody asks: who fetches a tool, the courier, the smith, and what counts how many are missing.
  `Learning.toolLimitOf` gives the level of somebody, `Request.level` that of whoever asks for a tool.
- A tool in the hand is used until it breaks or a better one is allowed, also when the skill falls. One that somebody else has left at the post and that is
  too good is used until there is one that will do.
- When only better tools are there, the smith makes one that will do, and `ToolLimit.tooGoodIn` says why the better one stays where it is.
- The builder may use any pickaxe for a block that only a better one can take away. Else a building could never be finished.
- Who had work before there were skills has no limit until its tool has been looked at.

## Armour of the guards

A guard wears copies. The real pieces lie in the chests of its tower and are worn down there, so nothing of it is in its hands. All of this is in `guard/Armoury.kt`.

- The levels are those of the tools. The skill of the weapon in the hand decides, see `armourLimitOf`: everything of leather, gold, copper and chain from level 1 on.
- In a tower the guard who may use the fewest pieces chooses first, and each takes the best that it may wear. The data of the world remembers what each one
  wears: of that kind it goes on wearing when its skill falls. What is too good for everybody there stays in the chest.
- Helmets, chestplates, leggings and boots are kinds of `Tool` (`isArmour`), so they are asked for, brought, counted and made by the same code. Nobody works with them.
- A tower asks for each piece that somebody has none of. A better one is only brought when it lies ready. Without a courier the guard goes for it, and the
  piece moves from that chest into the tower's in one go; where that is full, the old piece and the new one change places.
- What nobody wears any more goes to the Warehouse. `Goods.staying` says what does not leave, piece by piece, because two may be alike.
- The smith makes armour of iron, for who may wear it and has none, after the tools.
