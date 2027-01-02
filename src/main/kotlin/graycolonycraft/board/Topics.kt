package graycolonycraft.board

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Job
import graycolonycraft.building.Progress
import graycolonycraft.building.Store
import graycolonycraft.building.callFor
import graycolonycraft.building.counted
import graycolonycraft.building.jobsOf
import graycolonycraft.building.manyOf
import graycolonycraft.building.posts
import graycolonycraft.building.some
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Call
import graycolonycraft.feature.Features
import graycolonycraft.feature.NOBODY_HAS_IT
import graycolonycraft.feature.Shared
import graycolonycraft.feature.WorkNow
import graycolonycraft.feature.isStock
import graycolonycraft.feature.readyOf
import graycolonycraft.feature.whyPaused
import graycolonycraft.food.DAY
import graycolonycraft.food.FOODS
import graycolonycraft.food.FULL
import graycolonycraft.food.Kind
import graycolonycraft.food.contentsOf
import graycolonycraft.food.foodIn
import graycolonycraft.food.isHungry
import graycolonycraft.food.item
import graycolonycraft.food.lackingKinds
import graycolonycraft.food.pantriesOf
import graycolonycraft.food.topOf
import graycolonycraft.food.worldOf
import graycolonycraft.growth.CHILDHOOD
import graycolonycraft.growth.DAY_MINUTES
import graycolonycraft.growth.ageOf
import graycolonycraft.home.bedsOf
import graycolonycraft.life.isSentInside
import graycolonycraft.skill.isBeginner
import graycolonycraft.skill.levelsOf
import graycolonycraft.skill.neededNowBy
import graycolonycraft.skill.tradesAt
import graycolonycraft.upgrade.Upgrades
import graycolonycraft.warehouse.emptySlots
import graycolonycraft.work.WHO_WORKS_WHERE
import org.bukkit.World
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/** The page of the Town Hall's menu that belongs to a sign. */
internal enum class Page { COLONY, REQUESTS, UPGRADES }

internal fun sentence(words: String) = words.replaceFirstChar(Char::uppercase)

/** With what the owner should do. */
internal fun wordsOf(call: Call) = call.words + call.todo?.let { " $it." }.orEmpty()

/** What [who] does just now, without the word for the [job]: the [work], or what goes on in the [place] where it is done. */
internal fun Shared.doingOf(who: Colonist, job: Job, work: WorkNow?, place: Building?): String = stateOf(who, job, work, place).removePrefix(job.subject)

/** The same as a whole sentence, for a menu. */
internal fun Shared.rightNow(who: Colonist, job: Job, work: WorkNow?, place: Building?): String = rightNow(who.name, job, stateOf(who, job, work, place))

/** As in "Right now Ada waits: there is nothing to cook". A [state] that is not about the one with the [job] stands behind a colon. */
internal fun rightNow(name: String, job: Job, state: String): String =
    if (state.startsWith(job.subject)) "Right now $name ${state.removePrefix(job.subject)}" else "Right now: $state"

private val Job.subject get() = "the ${title.lowercase()} "

private fun Shared.stateOf(who: Colonist, job: Job, work: WorkNow?, place: Building?): String =
    people.personOf(who)?.calledAway?.let { job.subject + it } ?: work?.state ?: place?.let(builds::state) ?: "${job.subject}has nothing to do"

/** What others say in one long sentence. A sign gets [brief], or as many of its clauses as fit, or says that a click tells the rest. */
internal fun long(words: String, brief: String? = null): Entry {
    val beginnings = listOf(". ", ", ", " (").map { words.substringBefore(it) }.filter { it != words }.distinct().sortedByDescending { it.length }
    return Entry(words, *(listOfNotNull(brief) + beginnings + Entry.MORE).toTypedArray())
}

/** What the signs of a board say, all of it asked from those who know it. It only looks, and loads no chunk. Server thread only. */
internal class Topics(private val shared: Shared) {
    /** [say] gets the colony, its world and what it remembers. */
    private class Topic(val title: String, val page: Page? = null, val say: (Colony, World, Diary) -> SignText)

    private val colonies = shared.colonies
    private val builds = shared.builds
    private val upgrades = Upgrades(shared)

    /** In the order of the signs in front: six for level 1, three more for level 3, and three more for level 4. */
    private val topics = listOf(
        Topic(COLONY, Page.COLONY) { colony, _, _ -> aboutColony(colony) },
        Topic("Building now") { colony, _, _ -> buildingNow(colony) },
        Topic("Attention") { colony, world, _ -> attention(colony, world) },
        Topic("Next") { colony, _, _ -> next(colony) },
        Topic("Missing", Page.REQUESTS) { colony, _, _ -> missing(colony) },
        Topic("Food", say = ::food),
        Topic("Store") { colony, world, _ -> store(colony, world) },
        Topic("Today (before)") { _, _, diary -> today(diary) },
        Topic("Homes") { colony, _, _ -> homes(colony) },
        Topic("Can be upgraded", Page.UPGRADES) { colony, _, _ -> upgradable(colony) },
        Topic("News") { _, _, diary -> news(diary) },
        Topic("Safety") { colony, _, _ -> safety(colony) },
    )

    fun pageOf(index: Int): Page? = topics.getOrNull(index)?.page

    /** Whether a board with [count] signs in front has the one that needs [lookAtUpgrades]. */
    fun showsUpgrades(count: Int) = topics.take(count).any { it.page == Page.UPGRADES }

    /** The first [count] in front, as it is now, but for those that [known] has a text for. */
    fun front(colony: Colony, world: World, diary: Diary, count: Int, known: (Int) -> SignText?): List<SignText> =
        topics.take(count).mapIndexed { i, topic -> known(i) ?: topic.say(colony, world, diary) }

    /** The signs in the back, one for each worker. When there are more of them than [count], the last sign counts the rest. */
    fun back(colony: Colony, count: Int): List<SignText> {
        val all = workersOf(colony)
        // The first level has none.
        if (count == 0) return emptyList()
        if (all.size <= count) return all.map { (who, job) -> worker(colony, who, job) }
        val rest = all.drop(count - 1).map { (who, job) -> Entry(fullNameOf(who, job), nameOf(who, job)) }
        return all.take(count - 1).map { (who, job) -> worker(colony, who, job) } + SignText("More workers", Mood.WELL, rest)
    }

    /** What stands on all signs while nobody works. [since] is when that began, null when nobody knows. */
    fun paused(colony: Colony, front: Int, back: Int, since: Instant?): Pair<List<SignText>, List<SignText>> {
        fun rests(title: String): SignText {
            val whenever = since?.let { Entry("since ${TIME.format(it.atZone(ZoneId.systemDefault()))}") }
            return SignText(title, Mood.PAUSED, listOfNotNull(Entry("Paused"), whenever))
        }
        val names = workersOf(colony).take(back).map { (who, job) -> rests(nameOf(who, job)) }
        return topics.take(front).map { rests(if (it.title == COLONY) titleOf(colony) else it.title) } to names
    }

    // ---- In front

    private fun titleOf(colony: Colony) = colony.name.takeIf(::fits) ?: COLONY

    private fun aboutColony(colony: Colony): SignText {
        val people = colonies.colonistsOf(colony)
        val hall = colonies.buildingsOf(colony).find { it.type == Blueprints.TOWN_HALL.name && it.isInUse }
        val happiness = people.map { colonies.lifeOf(it).happiness }.average().let { if (it.isNaN()) 0 else it.roundToInt() }
        // With sweets somebody can be happier than 10.
        val top = (people.maxOfOrNull { topOf(colonies.lifeOf(it)) } ?: 10.0).roundToInt()
        val level = hall?.let { if (it.isUpgraded) it.level - 1 else it.level }
        val beds = colonies.bedsOf(colony)
        val missing = people.size - beds.all
        val mood = if (happiness >= 5) Mood.WELL else if (happiness >= 3) Mood.COULD_DO else Mood.NEEDS_OWNER
        val full = if (fits(colony.name)) "" else "${colony.name}: "
        return SignText(
            titleOf(colony), mood,
            if (level == null) Entry("${full}There is no Town Hall yet. Mood: $happiness of $top", "No Town Hall yet")
            else Entry("${full}Town Hall at level $level, mood $happiness of $top", "Hall $level, mood $happiness/$top", "Hall $level"),
            Entry(some(people.size, "colonist")),
            if (missing > 0) Entry("${some(missing, "bed")} missing") else Entry("${some(beds.free, "bed")} free"),
        )
    }

    private fun titleOf(building: Building) = builds.title(building)

    /** What is taken down goes up to no level. */
    private fun titleAndLevel(building: Building) = titleOf(building) + if (building.state == BuildingState.TAKEN_DOWN || building.isRoad) "" else " ${building.level}"

    private fun buildingNow(colony: Colony): SignText {
        val (held, waiting) = builds.progress(colony).partition { it.post != null }
        if (held.size > 1) return buildingNow(held)
        val now = held.firstOrNull() ?: waiting.firstOrNull()
            ?: return SignText("Building now", Mood.WELL, Entry("Nothing is ordered. Craft a building, or upgrade one.", "Nothing is ordered"))
        val percent = if (now.done == null || now.all == null) "" else ": ${now.done * 100 / now.all}%"
        // Short at once: the room is for what to do.
        val what = if (isRepair(now)) Entry("Repair: ${titleOf(now.building)}$percent", "${titleOf(now.building)}$percent") else Entry("${titleAndLevel(now.building)}$percent")
        val call = builds.callFor(now)
        // The last one leaves room for a long title. The sign "Missing" has the rest.
        val short = now.lacks?.let { (item, count) -> counted(count, item) }?.let { listOf("Put in $it", it, "Put in material") }
        val how = call?.let { Entry(wordsOf(it), *(listOfNotNull(it.todo) + (short ?: listOf("Needs you"))).toTypedArray()) }
            ?: now.waits?.let { long(it.replaceFirstChar(Char::uppercase)) } ?: now.doing?.let { Entry("The builder $it", "The builder ${it.substringBefore(',')}", it.substringBefore(',').replaceFirstChar(Char::uppercase)) }
            ?: Entry("The builder is at work")
        return SignText("Building now", if (call != null) Mood.NEEDS_OWNER else Mood.WELL, what, how)
    }

    private fun isRepair(now: Progress) = now.building.state == BuildingState.UNDER_REPAIR

    /** With several builders: who builds what, first those that need the owner. */
    private fun buildingNow(held: List<Progress>): SignText {
        val all = held.map { it to builds.callFor(it) }.sortedBy { (_, call) -> call == null }
        return SignText("Building now", if (all[0].second != null) Mood.NEEDS_OWNER else Mood.WELL, all.map { (now, call) ->
            val percent = if (now.done == null || now.all == null) "" else ": ${now.done * 100 / now.all}%"
            val what = if (isRepair(now)) "Repair: ${titleOf(now.building)}$percent" else "${titleAndLevel(now.building)}$percent"
            val how = call?.let(::wordsOf) ?: now.waits
            val who = now.post?.worker?.name
            Entry(what + (if (who == null) "" else ", $who") + (if (how == null) "" else ". $how"), what, titleOf(now.building))
        })
    }

    private fun next(colony: Colony): SignText {
        val all = builds.progress(colony)
        if (all.isEmpty()) {
            val canRise = upgrades.raisable(colony).isNotEmpty() && colonies.buildingsOf(colony).any { it.type == Blueprints.TOWN_HALL.name && it.isInUse }
            return SignText("Next", Mood.COULD_DO, Entry(if (canRise) "Order an upgrade at the Town Hall" else "Craft a building and place it"))
        }
        // While nobody is at one yet, the first is what comes now.
        val waiting = all.filter { it.post == null }.drop(if (all.none { it.post != null }) 1 else 0).map { it.building }
        if (waiting.isEmpty()) return SignText("Next", Mood.WELL, Entry("Nothing else is ordered"))
        return SignText("Next", Mood.WELL, waiting.map {
            if (it.state == BuildingState.UNDER_REPAIR) Entry("${titleOf(it)}, a repair", "Repair ${titleOf(it)}", titleOf(it)) else if (it.state == BuildingState.TAKEN_DOWN || it.isRoad) Entry(titleOf(it)) else Entry("${titleOf(it)}, level ${it.level}", "${titleOf(it)} ${it.level}")
        })
    }

    private fun missing(colony: Colony): SignText {
        val missing = shared.wanted.answer(colony)
        // What the owner has to see to comes first.
        val byItem = missing.all.filter { it.nobody > 0 && it.request.isNeeded }.groupBy { it.request.item }.map { (item, all) ->
            val short = counted(all.sumOf { it.nobody }, item)
            Entry("$short, for ${all.map { it.request.who }.distinct().joinToString()}: $NOBODY_HAS_IT", short)
        }
        // What the owner has ordered for himself is on the page of his box.
        val others = missing.all.filterNot { it.request.isWish }
        // These lie somewhere already, and only have to get there.
        val ready = others.flatMap { one -> shared.readyOf(colony, one).map { one.request to it } }
            .groupBy { (request, where) -> request.item to where.words }.map { (what, all) ->
                val short = counted(all.sumOf { (_, where) -> where.count }, what.first)
                val where = all.first().second
                Entry("$short, for ${all.map { it.first.who }.distinct().joinToString()}: ${where.words}", "$short: ${where.brief}", "${sentence(where.brief)}: ${manyOf(what.first)}")
            }
        // Nobody waits for this.
        val stock = missing.all.filter { it.nobody > 0 && it.request.isStock }.map { counted(it.nobody, it.request.item) }.map { Entry("$it more, kept in store", "Store: $it") }
        val unknown = missing.unknown.map { Entry("Not known for $it", "Not all is known") }
        // Nobody has to do anything about it.
        val made = others.flatMap { one -> one.made.map { (maker, count) -> (one.request.item to titleOf(maker)) to count } }.groupBy({ it.first }, { it.second }).map { (what, counts) ->
            val short = counted(counts.sum(), what.first)
            Entry("The ${what.second} makes $short", "Makes $short", short)
        }
        return when {
            byItem.isNotEmpty() -> SignText("Missing", moodFor(callsOf(colony)), byItem + ready + made + unknown + stock)
            ready.isNotEmpty() || made.isNotEmpty() || unknown.isNotEmpty() || stock.isNotEmpty() -> SignText("Missing", Mood.WELL, ready + made + unknown + stock)
            else -> SignText("Missing", Mood.WELL, Entry("Nothing is missing"))
        }
    }

    private fun attention(colony: Colony, world: World): SignText {
        val people = colonies.colonistsOf(colony)
        val lives = people.map(colonies::lifeOf)
        val all = mutableListOf<Entry>()
        val calls = callsOf(colony)
        if (!colonies.canWrite()) all += Entry("Nothing can be saved any more. Please tell an administrator.", "Nothing is saved")
        if (lives.any(::isHungry) && hasNoFood(colony, world)) {
            all += Entry("Your colonists have nothing to eat. Put food into the ${Blueprints.BUILDERS_HUT.title}.", "Put food into the store", "No food left")
        }
        val stops = all.isNotEmpty() || calls.any { it.stops }
        calls.mapTo(all) { Entry(wordsOf(it), *listOfNotNull(it.todo, it.brief).toTypedArray()) }
        val homeless = lives.count { it.home == null }
        if (homeless > 0) all += Entry("${some(homeless, "colonist has", "colonists have")} no bed. Build or upgrade a Residence.", "Build a home: no bed for $homeless", "No bed for $homeless")
        for (building in colonies.buildingsOf(colony).filter { it.isInUse && it.type in Features.workplaces }) {
            val title = titleOf(building)
            val (there, posts) = colonies.workersOf(building).size to building.posts
            if (there >= posts) continue
            val who = if (there == 0) "Nobody works in the $title" else "Only $there of $posts work in the $title"
            all += Entry("$who: everybody has other work. More beds bring more people, or choose somebody at the Town Hall, under \"$WHO_WORKS_WHERE\".", if (there == 0) "$title: no worker" else "$title: $there of $posts at work")
        }
        return if (all.isEmpty()) SignText("Attention", Mood.WELL, Entry("Everybody has all they need", "All is well")) else SignText("Attention", if (stops) Mood.NEEDS_OWNER else Mood.COULD_DO, all)
    }

    private fun callsOf(colony: Colony) = colonies.colonistsOf(colony).mapNotNull { workOf(it)?.needs } + shared.running.flatMap { it.calls(colony) }

    /** For what is asked of the owner, whether or not anybody waits for it. */
    private fun moodFor(calls: List<Call>) = if (calls.any { it.stops }) Mood.NEEDS_OWNER else Mood.COULD_DO

    /** False too when no store can be used: then nobody gets hungrier. */
    private fun hasNoFood(colony: Colony, world: World): Boolean {
        val stores = shared.pantriesOf(world, colony)
        return stores.isNotEmpty() && foodIn(contentsOf(stores), colonies.keptFoodOf(colony)) == 0.0
    }

    /** All that they eat from, also the Cookhouse, without what the owner keeps for himself. */
    private fun food(colony: Colony, world: World, diary: Diary): SignText {
        val stores = shared.pantriesOf(world, colony).ifEmpty { null }
            ?: return SignText("Food", Mood.WELL, Entry("There is no store that can be used, so nobody gets hungry", "No store in use"))
        val people = colonies.colonistsOf(colony).size
        val kept = colonies.keptFoodOf(colony)
        val there = contentsOf(stores).filterKeys { it in FOODS && it.item !in kept }
        val days = foodIn(there, kept) / (DAY * people)
        // Each kind has its benefit, but bread.
        val lacking = (lackingKinds(there, kept) - Kind.BREAD).map { it.title.substringBefore(" and ") }
        val shown = days(days)
        val mood = if (days < 1) Mood.NEEDS_OWNER else if (days < 3) Mood.COULD_DO else Mood.WELL
        val came = diary.today(Goods.FOOD) to diary.yesterday(Goods.FOOD)
        return SignText(
            "Food", mood,
            Entry("Enough for $shown days: ${some(there.values.sum(), "piece")} for ${some(people, "colonist")}", "For $shown days"),
            if (lacking.isEmpty()) Entry("All kinds are there") else Entry("Missing: ${lacking.joinToString()}. Each kind is good for your colonists", "No ${lacking.joinToString()}", "${some(lacking.size, "kind")} missing"),
            Entry("Brought in today: ${came.first}, the day before: ${came.second}", "Brought today: ${came.first}", "Came in: ${came.first}"),
        )
    }

    private fun days(days: Double) = "%.1f".format(Locale.ROOT, days)

    /** Where the workers bring things to. */
    private fun store(colony: Colony, world: World): SignText {
        val store = shared.stores.ofColony(world, colony) ?: return SignText("Store", Mood.WELL, Entry("There is no store until the Builder's Hut is finished", "No store yet"))
        store.whyNot?.let { return SignText("Store", Mood.NEEDS_OWNER, long(it.replaceFirstChar(Char::uppercase))) }
        val slots = store.into.flatMap { emptySlots(world, it.chest) }
        val full = slots.count { !it } * 100 / slots.size.coerceAtLeast(1)
        val things = store.into.map(Store::contents).flatMap { it.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }
        // What takes the most room comes first.
        val most = things.entries.sortedByDescending { (type, count) -> count.toDouble() / type.maxStackSize }.take(LINES - 1)
            .map { (type, count) -> Entry(counted(count, type.item)) }
        val mood = if (full >= 95) Mood.NEEDS_OWNER else if (full >= 80) Mood.COULD_DO else Mood.WELL
        return SignText("Store", mood, listOf(if (full >= 95) Entry("$full% full. Make room", "$full% full") else Entry("$full% full")) + most)
    }

    private fun today(diary: Diary) = SignText(
        "Today (before)", Mood.WELL,
        listOf(Goods.WOOD, Goods.STONE, Goods.ORE).map {
            val (now, before) = diary.today(it) to diary.yesterday(it)
            Entry("${it.title} brought in today: $now, the day before: $before", "${it.title} $now ($before)", "${it.title} $now")
        },
    )

    private fun homes(colony: Colony): SignText {
        val beds = colonies.bedsOf(colony)
        val people = colonies.colonistsOf(colony)
        val missing = people.size - beds.all
        val children = people.mapNotNull { who -> colonies.ageOf(who)?.let { who.name to CHILDHOOD - it } }.sortedBy { it.second }
        val grow = children.map { (name, minutes) -> "$name grows up ${daysUntil(minutes)}" }
        val next = children.firstOrNull()?.let { (_, minutes) -> "${some(children.size, "child", "children")}, next adult ${daysUntil(minutes)}" }
        val room = if (missing > 0) Entry("${some(beds.all, "bed")}, $missing missing") else Entry("${some(beds.all, "bed")}, ${beds.free} free")
        return SignText("Homes", if (missing > 0) Mood.COULD_DO else Mood.WELL, listOf(room, if (next == null) Entry("No children") else Entry(grow.joinToString(), next)))
    }

    private fun daysUntil(minutes: Int) = if (minutes < DAY_MINUTES) "today" else "in ${some((minutes + DAY_MINUTES - 1) / DAY_MINUTES, "day")}"

    /** What stands against one level more for a building of [level]: a [refusal], or so many kinds of [missing] items. */
    private class Outlook(val level: Int, val refusal: String?, val missing: Int)

    private val outlooks = HashMap<UUID, Outlook>()

    /** How far the look at the buildings of a colony is. [open] is not refused, and what it lacks comes with the next step. */
    private class Round(var turn: Int = 0, var open: Building? = null)

    private val rounds = HashMap<UUID, Round>()

    /** To look at a building and all its blocks costs time. So one step does only half of it for one building, and each comes in its turn. */
    fun lookAtUpgrades(colony: Colony) {
        val round = rounds.getOrPut(colony.id) { Round() }
        val now = round.open
        round.open = null
        if (now != null) {
            outlooks[now.id] = Outlook(now.level, null, upgrades.missing(now))
            return
        }
        val all = upgrades.raisable(colony)
        if (all.isEmpty()) return
        val next = all[round.turn++ % all.size]
        val refusal = upgrades.refusal(colony, next)
        if (refusal == null) round.open = next else outlooks[next.id] = Outlook(next.level, refusal, 0)
    }

    private fun upgradable(colony: Colony): SignText {
        val all = upgrades.raisable(colony)
        val known = all.mapNotNull { building -> outlooks[building.id]?.takeIf { it.level == building.level }?.let { building to it } }
        fun next(building: Building) = "${titleOf(building)} ${building.level + 1}"
        val (open, shut) = known.partition { it.second.refusal == null }
        val ready = open.filter { it.second.missing == 0 }.map { (it, _) -> Entry("${next(it)}: everything is there", "${next(it)}: all there", "${next(it)}: ready") }
        val lacking = open.filter { it.second.missing > 0 }.sortedBy { it.second.missing }.map { (it, how) ->
            Entry("${next(it)}: ${some(how.missing, "kind")} of material missing", "${next(it)}: ${how.missing} missing", "${next(it)}: lacks ${how.missing}")
        }
        val refused = shut.mapNotNull { it.second.refusal }.distinct().map { long(it) }
        val entries = ready + lacking + refused
        return when {
            all.isEmpty() -> SignText("Can be upgraded", Mood.WELL, Entry("Nothing: every building is at its highest level", "Nothing more"))
            entries.isEmpty() -> SignText("Can be upgraded", Mood.WELL, Entry("Checking the buildings"))
            else -> SignText("Can be upgraded", if (ready.isNotEmpty()) Mood.WELL else Mood.COULD_DO, entries)
        }
    }

    private fun news(diary: Diary) = SignText(
        "News", Mood.WELL, diary.news.map { Entry("Day ${it.day}: ${it.what}", it.what) }.ifEmpty { listOf(Entry("Nothing has happened yet", "Nothing yet")) },
    )

    private fun safety(colony: Colony): SignText {
        val people = colonies.colonistsOf(colony)
        val alarm = shared.alarm.isOn(colony)
        val guards = colonies.jobsOf(colony).count { (_, job) -> job.id == "guard" }
        val onDuty = people.count { who -> shared.running.any { it.onDuty(who) } }
        val inside = people.count { shared.isSentInside(it) }
        return SignText(
            "Safety", if (alarm) Mood.NEEDS_OWNER else Mood.WELL,
            if (alarm) Entry("Danger! Everybody is going inside", "Danger!") else Entry("No alarm"),
            if (guards == 0) Entry("No guard yet") else Entry("${some(guards, "guard")}, $onDuty on duty", "${some(guards, "guard")}, $onDuty out"),
            Entry("$inside of ${people.size} are inside or on their way there", "$inside of ${people.size} inside"),
        )
    }

    // ---- In the back

    private fun workersOf(colony: Colony) = colonies.jobsOf(colony).filter { (_, job) -> job != Job.CHILD && job != Job.NONE }

    /** The job is always whole, as in the menus. A long name gives way. */
    private fun nameOf(who: Colonist, job: Job) =
        listOf(fullNameOf(who, job), "${job.title} ${who.name.first()}.").find(::fits) ?: job.title

    private fun fullNameOf(who: Colonist, job: Job) = "${job.title} ${who.name}"

    private fun workOf(who: Colonist) = shared.running.firstNotNullOfOrNull { it.workOf(who) }

    /** Who would do the work of [who] best, of all who are grown up, and what the owner reads about it. Null: nobody knows what it asks for. */
    private fun bestAt(colony: Colony, who: Colonist, job: Job): Pair<Colonist, String>? {
        val needed = shared.neededNowBy(who) ?: return null
        val best = colonies.skills.bestOf(colonies.colonistsOf(colony).filter { colonies.lifeOf(it).childSince == null }, needed) ?: return null
        val type = colonies.buildingsOf(colony).find { it.id == colonies.lifeOf(who).workplace }?.type
        val trade = (type?.let(::tradesAt)?.find { it.skills == needed }?.title ?: job.title).lowercase()
        val levels = colonies.skills.levelsOf(best, needed)
        return best to if (best.id == who.id) "The best $trade in ${colony.name}, with $levels" else "The best $trade in ${colony.name} would be ${best.name}, with $levels"
    }

    /** Whoever is the best at the work, and no beginner, has a star behind the name, if there is room. */
    private fun worker(colony: Colony, who: Colonist, job: Job): SignText {
        val life = colonies.lifeOf(who)
        val best = bestAt(colony, who, job)
        val name = nameOf(who, job).let { if (best?.first?.id == who.id && !colonies.skills.isBeginner(who, shared.neededNowBy(who)!!) && fits("$it $STAR")) "$it $STAR" else it }
        val more = listOfNotNull(best?.second)
        val place = colonies.buildingsOf(colony).find { it.id == life.workplace }
        if (place != null && shared.plugin.server.whyPaused(shared.colonies, colony, place) != null) {
            return SignText(name, Mood.PAUSED, Entry("Paused, because nobody is near the hut", "Paused: nobody is near"))
        }
        val work = workOf(who)
        val state = shared.doingOf(who, job, work, place)
        val needs = work?.needs
        val first = needs?.let { Entry(wordsOf(it), *listOfNotNull(it.todo, sentence(it.brief.substringAfter(": "))).toTypedArray()) }
            ?: long(sentence(state), work?.brief?.let(::sentence))
        val hungry = isHungry(life)
        // Who is hungry goes and eats. Only when there is nothing the owner can help.
        val starves = hungry && shared.worldOf(colony)?.let { hasNoFood(colony, it) } == true
        val mood = if (needs != null) moodFor(listOf(needs)) else if (starves) Mood.COULD_DO else Mood.WELL
        val food = life.food.roundToInt()
        val full = FULL.toInt()
        val hunger = if (hungry) Entry("Hungry: food $food of $full", "Hungry: $food/$full") else Entry("Food $food of $full")
        val tool = work?.tool ?: return SignText(name, mood, listOf(first, hunger), fullNameOf(who, job), more)
        // What it does comes first. When that needs two lines, the rest has to do with one.
        val rest = if (first.within(1) != listOf(Entry.MORE)) listOf(tool(tool), hunger) else listOf(both(tool, food))
        return SignText(name, mood, listOf(first) + rest, fullNameOf(who, job), more)
    }

    private fun nameOf(tool: ItemStack) = tool.type.key.key.replace('_', ' ').replaceFirstChar(Char::uppercase)

    /** In percent. Null: it does not wear out. */
    private fun leftOf(tool: ItemStack): Int? {
        val meta = tool.itemMeta as? Damageable ?: return null
        val most = if (meta.hasMaxDamage()) meta.maxDamage else tool.type.maxDurability.toInt()
        return if (most <= 0) null else (most - meta.damage) * 100 / most
    }

    private fun tool(tool: ItemStack): Entry {
        val left = leftOf(tool) ?: return Entry(nameOf(tool))
        return Entry("${nameOf(tool)}, $left% left", "${nameOf(tool)} $left%", "Tool $left%")
    }

    private fun both(tool: ItemStack, food: Int): Entry {
        val left = leftOf(tool)?.let { " $it%" }.orEmpty()
        return Entry("${nameOf(tool)}$left, food $food of ${FULL.toInt()}", "Tool$left, food $food", "Food $food of ${FULL.toInt()}")
    }

    private companion object {
        const val COLONY = "Your colony"
        const val STAR = "★"
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ENGLISH)
    }
}
