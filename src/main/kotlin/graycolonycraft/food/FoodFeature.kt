package graycolonycraft.food

import graycolonycraft.building.Body
import graycolonycraft.building.Cell
import graycolonycraft.building.EDGE
import graycolonycraft.building.Job
import graycolonycraft.building.Store
import graycolonycraft.building.canStandAt
import graycolonycraft.building.placesToReach
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.runnerOf
import graycolonycraft.colony.tell
import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Arrival
import graycolonycraft.feature.Feature
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Way
import graycolonycraft.life.isKeptInByWeather
import graycolonycraft.skill.COURIER
import graycolonycraft.skill.diggingFactorOf
import graycolonycraft.skill.walkFactorOf
import graycolonycraft.skill.workFactorOf
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.inventory.ItemStack
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Colonists get hungry, eat out of the store of the colony, and are more or less happy. */
internal object FoodFeature : Feature {
    override fun start(shared: Shared): Running = Needs(shared)
}

private class Needs(private val shared: Shared) : Running {
    private val colonies = shared.colonies
    private val menu = FoodMenu(shared)

    /** By the id of the colony: how many looks of the minute are over. */
    private val looks = HashMap<UUID, Int>()

    /** By the id of the colony: what its owner has read since everybody had enough, true for that they starve. */
    private val told = HashMap<UUID, MutableSet<Boolean>>()

    override val activities = listOf(Eating(shared), Starving(shared))

    init {
        shared.plugin.server.scheduler.runTaskTimer(shared.plugin, Runnable { colonies.all().forEach(::look) }, LOOK_TICKS, LOOK_TICKS)
    }

    /** Hunger and happiness change once a minute, so that not every look is a write to the database. */
    private fun look(colony: Colony) {
        if (colonies.runnerOf(colony, shared.plugin.server) == null) return
        val world = shared.worldOf(colony) ?: return
        val people = colonies.colonistsOf(colony)
        people.forEach { who ->
            val person = shared.people.personOf(who) ?: return@forEach
            val life = colonies.lifeOf(who)
            person.speed = speedOf(life, shared.workFactorOf(who))
            person.diggingSpeed = speedOf(life, shared.diggingFactorOf(who))
            person.walkingSpeed = shared.walkFactorOf(who)
        }
        val store = shared.storeOf(world, colony) ?: return
        val now = (looks[colony.id] ?: 0) + 1
        looks[colony.id] = now % LOOKS
        if (now < LOOKS) return
        // Bad weather can last for days. Who only waits for its end gets neither hungrier nor less happy.
        people.filterNot { shared.isKeptInByWeather(it, colony, world) }.forEach { minute(it, colony) }
        tell(world, colony, store, people)
    }

    private fun minute(who: Colonist, colony: Colony) = colonies.change(who) { life ->
        // Who cannot starve stays hungry at worst, and so has a whole day left when that changes.
        val least = if (shared.canStarve(colony, life)) 0.0 else minOf(life.food, HUNGRY)
        val after = life.copy(food = maxOf(least, life.food - hungerOf(life) / MINUTES), lived = life.lived + 1)
        after.copy(happiness = happinessAfter(after, by = HAPPIER))
    }

    private fun tell(world: World, colony: Colony, store: Store, people: List<Colonist>) {
        val lives = people.map(colonies::lifeOf)
        val known = told.getOrPut(colony.id, ::mutableSetOf)
        if (lives.none(::isHungry)) return known.clear()
        if (foodIn(contentsOf(shared.pantriesOf(world, colony)), colonies.keptFoodOf(colony)) > 0) return
        val starving = lives.any { shared.isStarving(world, colony, it) }
        if (!known.add(starving)) return
        val message = if (starving) {
            "Your colonists are starving and have stopped working. They will start again as soon as there is food, such as bread, in ${store.name}."
        } else {
            "Your colonists are hungry and working more slowly: there is no food, such as bread, in ${store.name}."
        }
        colonies.tell(colony, shared.plugin.server, text(message, NamedTextColor.YELLOW))
    }

    override fun menu(colony: Colony): List<MenuEntry> = listOf(menu.entry(colony))

    override fun about(colonist: Colonist): List<String> {
        val life = colonies.lifeOf(colonist)
        fun percent(skill: Double) = (speedOf(life, skill) * 100).roundToInt()
        val reasons = reasonsOf(life).joinToString { "${it.what} (${if (it.points > 0) "+" else ""}${it.points})" }
        return listOf(
            "Food: ${life.food.roundToInt()} of ${FULL.toInt()}" + if (isHungry(life)) ", hungry" else "",
            "Happiness: ${life.happiness.roundToInt()} of ${topOf(life).roundToInt()}: $reasons",
            "Speed of work: ${percent(shared.workFactorOf(colonist))}%" +
                when (life.job) {
                    Job.BUILDER.id -> ", and ${percent(shared.diggingFactorOf(colonist))}% when digging"
                    COURIER -> ", and ${(shared.walkFactorOf(colonist) * 100).roundToInt()}% when walking"
                    else -> ""
                },
        ) + mealsOf(life)
    }

    override fun info(colony: Colony): List<String> {
        val world = shared.worldOf(colony) ?: return emptyList()
        // Without it nobody gets hungrier, so there is nothing to say.
        val contents = contentsOf(shared.pantriesOf(world, colony).ifEmpty { return emptyList() })
        val kept = colonies.keptFoodOf(colony)
        val lacking = lackingKinds(contents, kept)
        val lives = colonies.colonistsOf(colony).map(colonies::lifeOf)
        val days = "%.1f".format(Locale.ROOT, foodIn(contents, kept) / (DAY * lives.size))
        val hungry = lives.count(::isHungry)
        val starving = lives.count { shared.isStarving(world, colony, it) }
        return listOfNotNull(
            "Food: enough for $days days" + (if (hungry > 0) ", $hungry of ${lives.size} are hungry" else "") +
                if (starving > 0) ", $starving too hungry to work" else "",
            lacking.takeIf { it.isNotEmpty() }?.let { "Kinds of food that are missing: ${it.joinToString { kind -> kind.title }}" },
        )
    }

    override fun requests(colony: Colony): List<Request> {
        val stores = shared.worldOf(colony)?.let { shared.pantriesOf(it, colony) }.orEmpty().ifEmpty { return emptyList() }
        val missing = DAY * colonies.colonistsOf(colony).size - foodIn(contentsOf(stores), colonies.keptFoodOf(colony))
        return if (missing <= 0) emptyList() else listOf(Request("bread", ceil(missing / DAY).toInt(), "the colonists, to eat"))
    }

    private companion object {
        const val LOOK_TICKS = 100L

        /** In a minute. */
        const val LOOKS = 12

        /** In a minute: from the middle to the top in a day. */
        const val HAPPIER = 0.25
    }
}

/** Goes to the store and eats there, a piece in each look. */
private class Eating(private val shared: Shared) : Activity {
    /** Where somebody eats, at which [chest] of which [building], and the way there. Null: there is no place to stand, so it eats from where it is. */
    private class Seat(val chest: BlockPosition, val building: UUID, val way: Way?, val isInside: Boolean = false)

    /** Who is at a meal, by its id. Null: nobody sees it. */
    private val seats = HashMap<UUID, Seat?>()

    override val what = "eats"
    override val priority = Activity.EAT

    override fun wants(who: Colonist, colony: Colony, world: World): Boolean {
        val life = shared.colonies.lifeOf(who)
        if (life.food > HUNGRY && (who.id !in seats || life.food >= SATED)) return false
        return shared.colonies.runnerOf(colony, shared.plugin.server) != null && shared.nextBite(world, colony, life) != null
    }

    override fun look(who: Colonist, body: Body?, world: World): Boolean {
        val colony = shared.colonies.all().find { it.id == who.colony } ?: return false
        val here = body?.location
        val bites = shared.bitesFor(world, colony, shared.colonies.lifeOf(who), here, seats[who.id]?.building)
        var bite = bites.firstOrNull() ?: return false
        if (here == null) {
            // It eats all the same.
            seats[who.id] = null
        } else {
            val seat = seats[who.id]?.takeIf { it.chest == bite.store.chest } ?: if (bite.store.building.type == COOKHOUSE) {
                // Where all places are taken it goes to the next one. When there is none, it walks about until somebody has eaten.
                bites.firstNotNullOfOrNull { one -> seatAtCookhouse(who, one.store, world)?.also { bite = one } } ?: return false
            } else {
                seatAt(bite.store, here, world, body)
            }
            seats[who.id] = seat
            val arrival = seat.way?.look(body, LOOK_TICKS)
            if (arrival == Arrival.ON_THE_WAY) return true
            if (arrival == Arrival.STUCK && seat.isInside) {
                // At the next look it goes to a place outside.
                shared.entrances.hasFailed(bite.store.building)
                seats.remove(who.id)
                return true
            }
        }
        // Out of the store and eaten in one go.
        if (!bite.store.take(bite.type.key.key)) return false
        // There is room where the soup was, but into the hut of somebody else it puts nothing.
        if (FOODS.getValue(bite.type).inBowl && bite.store.put(Material.BOWL, 1) > 0 && (shared.storeOf(world, colony)?.put(Material.BOWL, 1) ?: 1) > 0) {
            world.dropItem(middle(world, bite.store.chest).add(0.0, 1.0, 0.0), ItemStack.of(Material.BOWL))
        }
        shared.colonies.change(who) { afterEating(it, bite.type) }
        if (here != null) {
            body.hold(ItemStack.of(bite.type))
            body.workAt(middle(world, bite.store.chest))
        }
        return true
    }

    /**
     * A place in the Cookhouse, or beside it when none is free there, that nobody else eats at, not in the way of who goes in or out. Null: all are taken. Where nobody can stand at all
     * it eats from where it is, as anywhere.
     */
    private fun seatAtCookhouse(who: Colonist, store: Store, world: World): Seat? {
        val design = store.building.design ?: return Seat(store.chest, store.building.id, null)
        val living = shared.colonies.all().flatMap(shared.colonies::colonistsOf).map { it.id }.toSet()
        seats.keys.retainAll(living)
        val taken = seats.filterKeys { it != who.id }.values.mapNotNull { it?.way?.place }
        shared.entrances.placesAt(world, store.chest, store.building).map { middle(world, it) }.find { it !in taken }
            ?.let { return Seat(store.chest, store.building.id, Way(it, mayBePut = false), isInside = true) }
        val site = store.building.site
        val doors = design.parts.filterValues { it.block.endsWith("_door") }.keys
            .flatMap { door -> (-1..1).flatMap { x -> (-door.z - EDGE until 0).map { z -> site.at(door + Cell(x, 0, z)) } } }.map { it.x to it.z }.toSet()
        val places = site.placesToReach(store.chest, design).filter { (it.x to it.z) !in doors && world.canStandAt(it) }.map { middle(world, it) }
        if (places.isEmpty()) return Seat(store.chest, store.building.id, null)
        return places.find { it !in taken }?.let { Seat(store.chest, store.building.id, Way(it)) }
    }

    private fun seatAt(store: Store, here: Location, world: World, body: Body): Seat {
        val from = BlockPosition(store.chest.world, here.blockX, here.blockY, here.blockZ)
        val stand = shared.entrances.standFor(world, store.chest, store.building, from, body)
        return Seat(store.chest, store.building.id, stand?.let { Way(middle(world, it.place), mayBePut = !it.isInside) }, stand?.isInside == true)
    }

    private fun middle(world: World, place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)

    override fun end(who: Colonist, body: Body?) {
        seats.remove(who.id)
        body?.hold(null)
    }

    private companion object {
        /** From one look to the next. */
        const val LOOK_TICKS = 20
    }
}

/** Does no work, and walks about. [Eating] goes first as soon as there is food. */
private class Starving(private val shared: Shared) : Activity {
    override val what = "is starving and needs food in the colony's store"
    override val priority = Activity.EAT - 1

    override fun wants(who: Colonist, colony: Colony, world: World) = shared.isStarving(world, colony, shared.colonies.lifeOf(who))

    override fun look(who: Colonist, body: Body?, world: World) = false
}
