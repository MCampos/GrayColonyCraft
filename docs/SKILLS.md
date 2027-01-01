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

## Who works where

- A free post goes to whoever suits it best of those without work: the main skill decides, then the second one, then who came first. Who has a post
  keeps it.
- `Trades.kt` knows the trades, two for a guard and one for each hut of the herders. Stars, from one to five, go by the main skill; the table is in
  `Numbers.kt`.
- The page "Who works where" shows for each post who suits it best, warns of beginners, and proposes one exchange when it is clearly better. Nobody is
  moved without a click.

## What the owner sees

- "People" at the Town Hall shows everybody, and a click opens a page for one of them, see `PeoplePages.kt`. The place for the next better tool on it is
  `PeoplePages.tool`; until something limits the tools it stays empty.
- `NewLevels.kt` shows a new level at the colonist. In the chat the owner reads of each tenth one, at most once a minute.
- `/colony info` names the best at each trade. On the Status Board they have a star, and a click on the sign of a worker names the best one.

## Colonies from before

Who had a job when the skills came begins at level 20 in its main skill and 10 in the second. Who worked with netherite begins at 35: its tool, or the
armour of a guard, is looked at once, as soon as its hut is loaded; with empty hands the best tool in its store counts. Until then `Skills.hadWork` is set, and the database keeps it.
