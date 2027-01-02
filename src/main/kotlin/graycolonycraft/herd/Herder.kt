package graycolonycraft.herd

import graycolonycraft.building.Building
import graycolonycraft.building.Store
import graycolonycraft.building.blockAt
import graycolonycraft.building.counted
import graycolonycraft.building.describe
import graycolonycraft.building.inOneList
import graycolonycraft.building.isUsable
import graycolonycraft.building.livingAt
import graycolonycraft.building.manyOf
import graycolonycraft.building.putSafely
import graycolonycraft.building.some
import graycolonycraft.colony.BlockPosition
import graycolonycraft.feature.Day
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.Lately
import graycolonycraft.feature.LooseThings
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.food.hasFoodForAll
import graycolonycraft.food.item
import graycolonycraft.life.Weather
import graycolonycraft.mine.workingLevel
import graycolonycraft.skill.Act
import graycolonycraft.warehouse.emptySlots
import org.bukkit.DyeColor
import org.bukkit.EntityEffect
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.data.type.Gate
import org.bukkit.entity.Animals
import org.bukkit.entity.Entity
import org.bukkit.entity.Item
import org.bukkit.entity.Player
import org.bukkit.entity.Sheep
import org.bukkit.event.entity.EntityEnterLoveModeEvent
import org.bukkit.event.player.PlayerShearEntityEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.loot.LootContext
import org.bukkit.loot.LootTables
import org.bukkit.util.BoundingBox
import java.util.Random
import java.util.UUID
import kotlin.math.abs

/** What a sheep gives that is shorn now, in the name of this player. */
internal typealias Wool = (Sheep, Player) -> Collection<ItemStack>

/**
 * The herder of one animal hut. It feeds two animals of its pen at a time, so that they breed, shears the sheep, picks up the eggs, and slaughters
 * those that are too many, see [surplus]. It goes through the gate when no animal is near that, and shuts it at once. Only where that does not help it
 * steps over it. What it does with an animal it does only to one that [Kind.isIts], and asks that again right before. Server thread only.
 */
internal class Herder(at: Workshop, private val shared: Shared, private val kind: Kind, private val wool: Wool = ::ofTheGame) : Labourer(at) {
    override val tool = kind.tool
    override val withoutTool = "cannot shear the sheep"

    override var doing = "the herder looks after the ${kind.many}"
        private set

    /** So much feed it misses, and nobody has any for it. */
    var lacking = 0
        private set

    /** What it asks for then. */
    val feed: String get() = (allowed.firstOrNull() ?: kind.eats.first()).item

    /** Without what the owner keeps for himself. */
    private val allowed get() = at.colonies.keptFoodOf(at.colony).let { kept -> kind.eats.filter { it.item !in kept } }

    private val site get() = at.building.site
    private val pen get() = Pen.of(at.building.design!!)!!
    private val now get() = at.plugin.server.currentTick

    /** It is on its way home with what it has, until the hands are empty. */
    private var bringing = false

    /** The animal or the egg that it goes to, since when, and to which place. */
    private var goal: UUID? = null
    private var goalSince = 0
    private var spot: BlockPosition? = null

    /** What it did not get to, or what somebody refuses, and until when it leaves that alone. */
    private val leftAlone = HashMap<UUID, Int>()

    /** Whom it has fed. An animal that finds no other one can be fed again soon, and that teaches nothing. */
    private val fed = Lately<UUID>(FED_TICKS)

    /** What is wrong with the pen, and whether the colony has enough to eat, as they were at the last look. */
    private var trouble: Waits? = null
    private var troubleAt = 0
    private var hasFood = false
    private var foodAt = 0

    /** Whatever it is called away for: it is not to stay in a pen out of which it does not find. */
    override fun waits(why: Waits): Boolean {
        goal = null
        isPutOut()
        return super.waits(why)
    }

    /** Before anybody else gets it: out of the pen, if it is in there and does not get out through the gate by itself. */
    fun isPutOut() {
        body()?.takeIf { it.location?.let(::isInPen) == true }?.let { body -> before()?.takeUnless { body.passesTo(it.middle()) }?.let { body.putSafely(it.middle()) } }
    }

    override fun canWalkToChest(world: World, of: Building): Boolean = leaves(world)

    override fun work(world: World, owner: Player) {
        leftAlone.values.removeIf { it <= now }
        if (shutsGate(world)) return
        if (Day.isNight(world)) throw Waits("the ${kind.many} are left alone at night")
        if (Weather.isWet(world, at.building.corner)) throw Waits("the ${kind.many} are left alone in the rain")
        val own = at.stores.ownOf(world, at.building) ?: throw Waits("the hut has no barrel", told = true)
        own.whyNot?.let { throw Waits(it, told = true) }
        troubleIn(world)?.let { throw it }
        lacking = 0
        val herd = herdIn(world)
        if (hands.contents.filterKeys { it !in kind.eats }.values.sum() >= LOAD) bringing = true
        if (bringing) return brings(world, own)

        yields(world).filter { own.hasRoom(it.itemStack.type) }.nearest()?.let { return picksUp(world, it) }
        if (hands.tool?.isUsable == true) {
            herd.filterIsInstance<Sheep>().filter { it.isWoolly() && own.hasRoom(woolOf(it)) }.nearest()?.let { return shears(world, owner, it) }
        }
        surplus(world).nearest()?.let { return slaughters(world, it) }
        val (grown, young) = herd.partition { it.isAdult }
        val inLove = grown.count { it.isLoveMode }
        val ready = grown.filter { it.canBreed() && !it.isLoveMode && it.uniqueId !in leftAlone }
        val due = if (isOpen(world)) 0 else feedsDue(at.building.workingLevel, grown.size, young.size, ready.size, inLove)
        if (due > 0) return feeds(world, owner, ready, due, needed = 2 - inLove % 2)
        rests(world, own, nothingToDo(world, herd.size, inLove))
    }

    private fun nothingToDo(world: World, all: Int, inLove: Int): Waits = when {
        all < 2 -> Waits(
            "there are fewer than two ${kind.many} in the pen", told = true, ticks = LOOK_AGAIN,
            advice = ". Animals with a name or on a lead do not count, and the herder does not catch any", brief = "no ${kind.many}", todo = "Bring two ${kind.many} into the pen",
        )
        isOpen(world) -> Waits("the gate of the pen is open", ticks = LOOK_AGAIN)
        inLove > 0 -> Waits("the ${kind.many} are breeding", ticks = LOOK_AGAIN)
        all >= 2 * EACH_LEVEL * at.building.workingLevel -> Waits("the pen is full, with $all ${kind.many}", ticks = LOOK_AGAIN)
        else -> Waits("the $all ${kind.many} are doing well, but are not ready to breed yet", ticks = LOOK_AGAIN)
    }

    /** Home with what is left in the hands, and out of the pen on foot, before it waits for the reason [why]. */
    private fun rests(world: World, own: Store, why: Waits) {
        if (!hands.isEmpty) {
            bringing = true
            return brings(world, own)
        }
        if (leaves(world)) throw why
    }

    private fun brings(world: World, own: Store) {
        doing = "the herder brings ${some(hands.contents.values.sum(), "item")} to the hut"
        if (leaves(world) && deliver(world, own)) bringing = false
    }

    // ---- The animals

    /** Those of the pen that belong to the hut. */
    private fun herdIn(world: World): List<Animals> = inPen(world).filterIsInstance<Animals>().filter(kind::isIts)

    /** How many grown and young ones the hut has, for the menu. Null: its pen is not loaded. */
    fun count(): Pair<Int, Int>? {
        val world = world() ?: return null
        if (pen.placesAt(site).any { !world.isChunkLoaded(it.x shr 4, it.z shr 4) || !world.getChunkAt(it.x shr 4, it.z shr 4).isEntitiesLoaded }) return null
        return herdIn(world).partition { it.isAdult }.let { (grown, young) -> grown.size to young.size }
    }

    private fun yields(world: World): List<Item> = inPen(world).filterIsInstance<Item>().filter(::isYield)

    /** An egg, or what falls when it slaughters. */
    private fun isYield(item: Item): Boolean = LooseThings.isLoose(item) && item.itemStack.type.let {
        it in kind.leaves || kind == Kind.CHICKENS && Tag.ITEMS_EGGS.isTagged(it) || kind == Kind.SHEEP && Tag.WOOL.isTagged(it)
    }

    private fun inPen(world: World): Collection<Entity> {
        val places = pen.placesAt(site)
        // Half of them would look like a pen with room.
        if (places.any { !world.getChunkAt(it.x shr 4, it.z shr 4).isEntitiesLoaded }) throw Waits("the animals in the pen are not loaded")
        val box = places.map { BoundingBox.of(world.blockAt(it)) }.reduce(BoundingBox::union)
        return world.getNearbyEntities(box.expand(SIZE)) { pen.holds(site, it.location) }
    }

    private fun isStillIts(being: Animals) = kind.isIts(being) && pen.holds(site, being.location)

    private fun <T : Entity> List<T>.nearest(): T? {
        val from = body()?.location ?: pen.gateAt(site).middle()
        // It keeps to the one that it goes to.
        return filter { it.uniqueId !in leftAlone && it.world == from.world }.minByOrNull { if (it.uniqueId == goal) -1.0 else it.location.distanceSquared(from) }
    }

    /** Gives [due] of [ready] something to eat, one each, as a player does. It sets off only when there is enough for as many as are [needed] to breed. */
    private fun feeds(world: World, owner: Player, ready: List<Animals>, due: Int, needed: Int) {
        val own = at.stores.ownOf(world, at.building)!!
        if (!hasFoodForAll()) return rests(world, own, Waits("the colony has less than a day of food left, so the ${kind.many} get nothing", ticks = LOOK_AGAIN))
        if (isCourted(world)) return rests(world, own, Waits("one of the ${kind.many} at the pen is not part of the herd and wants to breed", ticks = LOOK_AGAIN))
        val feed = allowed.find { hands.count(it) >= needed } ?: return fetches(world, own, due, needed)
        doing = "the herder feeds the ${kind.many}"
        val being = ready.nearest() ?: return
        if (!gets(world, being) || !mayFeed(world, being)) return
        swingAt(world, being.location.position())
        pause(STEP)
        val event = EntityEnterLoveModeEvent(being, owner, IN_LOVE)
        if (!goesOnAfter { at.plugin.server.pluginManager.callEvent(event) }) return
        if (event.isCancelled) return leavesAlone(being, REFUSED)
        // Whoever heard of it may have done something to it.
        if (!mayFeed(world, being) || !hands.take(feed, 1)) return
        being.loveModeTicks = event.ticksInLove
        being.playEffect(EntityEffect.LOVE_HEARTS)
        if (fed.isNew(being.uniqueId, now)) learns(Act.ANIMAL_FED)
        wentWell()
    }

    /** All that it set off with, asked anew: it may be some seconds old. What is wrong with the pen the next look says. */
    private fun mayFeed(world: World, being: Animals): Boolean {
        troubleAt = 0
        return isStillIts(being) && being.canBreed() && !being.isLoveMode && !isOpen(world) && troubleIn(world) == null && !isCourted(world) && hasFoodNow()
    }

    /** Whether somebody else's animal is ready to breed near the pen, in it or beside it: the game would give it one of those that are fed here. */
    private fun isCourted(world: World): Boolean {
        val box = pen.placesAt(site).map { BoundingBox.of(world.blockAt(it)) }.reduce(BoundingBox::union)
        return world.getNearbyEntities(box.expand(COURTS)) { it is Animals && it.type == kind.animal && it.isLoveMode && !isStillIts(it) }.isNotEmpty()
    }

    private fun fetches(world: World, own: Store, due: Int, needed: Int) {
        val allowed = allowed
        val store = shared.goods.toUseUp(world, at.building) ?: own
        val feed = allowed.find { hands.count(it) + store.count(it.item) >= needed }
        if (feed != null) {
            doing = "the herder fetches feed for the ${kind.many}"
            if (leaves(world)) fetch(world, store, feed.item, minOf(due, hands.count(feed) + store.count(feed.item)))
            return
        }
        if (allowed.any { at.stores.carrier.brings(at.building, it.item, due) }) return rests(world, own, awaits("feed", LOOK_AGAIN))
        lacking = due
        val any = kind.eats.map { manyOf(it.item) }.inOneList("or")
        rests(world, own, Waits("there is no feed for the ${kind.many}", told = true, ticks = LOOK_AGAIN, advice = ". They eat $any", brief = "no feed", todo = "Put ${counted(due, this.feed)} into $house"))
    }

    private fun shears(world: World, owner: Player, sheep: Sheep) {
        doing = "the herder shears a sheep"
        if (!gets(world, sheep) || !isStillIts(sheep)) return
        val tool = hands.tool?.takeIf { it.isUsable } ?: return
        swingAt(world, sheep.location.position())
        pause(STEP)
        val event = PlayerShearEntityEvent(owner, sheep, tool.clone(), EquipmentSlot.HAND, wool(sheep, owner).toList())
        if (!goesOnAfter { at.plugin.server.pluginManager.callEvent(event) }) return
        if (event.isCancelled) return leavesAlone(sheep, REFUSED)
        if (!isStillIts(sheep) || !sheep.isWoolly()) return
        sheep.isSheared = true
        learns(Act.ANIMAL_SHORN)
        val (plain, other) = event.drops.filterNot { it.isEmpty }.partition(LooseThings::isPlain)
        hands.add(plain, sheep.location.position())
        // The hands hold plain things only.
        other.forEach { world.dropItem(sheep.location, it) }
        world.playSound(sheep.location, Sound.ENTITY_SHEEP_SHEAR, 1f, 1f)
        wear(sheep.location.block)
        wentWell()
    }

    /**
     * Whom it may slaughter now: grown ones that belong to the hut, while there are more of them than [EACH_LEVEL] for each level, the owner has not
     * switched it off, none can run away through the gate, nothing lies in the pen from before, and there is room for what falls. This is the one place
     * that decides it. Those that breed just now count, but are left alone.
     */
    private fun surplus(world: World): List<Animals> {
        if (!at.colonies.maySlaughterIn(at.building) || isOpen(world) || yields(world).isNotEmpty()) return emptyList()
        val grown = herdIn(world).filter { it.isAdult }
        return if (grown.size > EACH_LEVEL * at.building.workingLevel) grown.filter { !it.isLoveMode && hasRoomFor(world, it) } else emptyList()
    }

    /** An empty slot for each kind that may fall, and for each that is in the hands: none of them comes to more than a stack. */
    private fun hasRoomFor(world: World, being: Animals): Boolean {
        val own = at.stores.ownOf(world, at.building) ?: return false
        val kinds = kind.leaves + listOfNotNull((being as? Sheep)?.let(::woolOf)) + hands.contents.keys
        return own.into.sumOf { store -> emptySlots(world, store.chest).count { it } } >= kinds.size
    }

    /** One blow at [being], with leave for this one only: it takes several. The game counts the damage, and what falls is picked up like the eggs. */
    private fun slaughters(world: World, being: Animals) {
        doing = "the herder slaughters a ${kind.one}"
        // One that was hit just now feels no second blow.
        if (!gets(world, being) || being.noDamageTicks > being.maximumNoDamageTicks / 2) return
        val butcher = body()?.being ?: return
        val who = at.colonies.workerOf(at.building) ?: return
        swingAt(world, being.location.position())
        pause(STEP)
        // Everything again, right before the blow: the way took its time, and whoever has seen it swing may have done something.
        troubleAt = 0
        if (being !in surplus(world) || troubleIn(world) != null) {
            goal = null
            return
        }
        val health = being.health
        shared.leaves.give(who, being)
        if (!goesOnAfter { butcher.attack(being) }) return
        // Somebody has refused it.
        if (being.isValid && !being.isDead && being.health >= health) return leavesAlone(being, REFUSED)
        // It takes several blows, and only the last one counts.
        if (being.health <= 0) learns(Act.ANIMAL_SLAUGHTERED)
        goalSince = now
        wentWell()
    }

    private fun Sheep.isWoolly() = isAdult && !isSheared

    private fun woolOf(sheep: Sheep): Material = Material.valueOf("${sheep.color ?: DyeColor.WHITE}_WOOL")

    /** It is out of the world and in the hands in the same moment. */
    private fun picksUp(world: World, item: Item) {
        doing = "the herder picks up ${item.itemStack.run { counted(amount, type.item) }}"
        if (!gets(world, item) || !isYield(item)) return
        val stack = item.itemStack
        item.remove()
        hands.add(stack.type, stack.amount, item.location.position(), inOneGo = true)
        world.playSound(item.location, Sound.ENTITY_ITEM_PICKUP, 0.5f, 1f)
        pause(STEP)
        wentWell()
    }

    override fun stands(ticks: Int) {
        goalSince += ticks
    }

    /** Goes after [being] in the pen. True: it is beside it. Whom it does not reach in [LONG] ticks it leaves alone for a while. */
    private fun gets(world: World, being: Entity): Boolean {
        if (goal != being.uniqueId) {
            goal = being.uniqueId
            goalSince = now
            spot = null
        }
        if (!enters(world)) {
            goalSince = now
            return false
        }
        if (now - goalSince > LONG) {
            leavesAlone(being, WHILE)
            return false
        }
        val there = being.location.position()
        val to = spot?.takeIf { abs(it.x - there.x) <= 1 && abs(it.z - there.z) <= 1 } ?: pen.inside(world, site, there).first()
        spot = to
        isAt(world, to) { to }
        return body()?.location?.let { isInPen(it) && it.distanceSquared(being.location) <= REACH * REACH } == true
    }

    private fun leavesAlone(being: Entity, ticks: Int) {
        leftAlone[being.uniqueId] = now + ticks
        goal = null
    }

    // ---- The pen

    /** Through the gate, or over it, to the place behind it. True: it is in the pen. */
    private fun enters(world: World): Boolean {
        if (body()?.location?.let(::isInPen) == true) return true
        val behind = pen.inside(world, site, pen.gateAt(site)).firstOrNull() ?: throw Waits("nobody can stand in the pen", told = true, ticks = Waits.SLOW)
        if (body()?.passesTo(behind.middle()) == true) {
            isAt(world, behind) { behind }
            return false
        }
        // With no place before the gate it gets there as to any other place that no way leads to.
        val before = before() ?: return isAt(world, behind) { behind }
        if (isAt(world, before) { before } && body()?.putSafely(behind.middle()) == false) throw Waits("something in the pen would hurt the herder", told = true, ticks = Waits.SLOW)
        return false
    }

    /** The same way out. True: it is not in the pen. */
    private fun leaves(world: World): Boolean {
        if (body()?.location?.let(::isInPen) != true) return true
        val before = before() ?: return true
        if (body()?.passesTo(before.middle()) == true) return isAt(world, before) { before }
        val behind = pen.inside(world, site, pen.gateAt(site)).firstOrNull()
        if (behind != null && !isAt(world, behind) { behind }) return false
        body()?.putSafely(before.middle())
        return true
    }

    /** Shuts the gate when somebody has left it open and is gone. True: it is busy with that. */
    private fun shutsGate(world: World): Boolean {
        val gate = world.blockAt(pen.gateAt(site))
        if (!isOpen(world)) return false
        val middle = pen.gateAt(site).middle()
        if ((gate.blockData as Gate).isPowered || world.livingAt(BoundingBox.of(gate)).isNotEmpty()) return false
        if (world.players.any { it.location.distanceSquared(middle) < NEAR * NEAR }) return false
        doing = "the herder shuts the gate"
        val place = (if (body()?.location?.let(::isInPen) == true) pen.inside(world, site, pen.gateAt(site)).firstOrNull() else before()) ?: return false
        if (!isAt(world, place) { place }) return true
        swingAt(world, pen.gateAt(site))
        gate.blockData = (gate.blockData as Gate).apply { isOpen = false }
        world.playSound(middle, Sound.BLOCK_FENCE_GATE_CLOSE, 1f, 1f)
        pause(STEP)
        return true
    }

    /** Not when it is itself on the way through. */
    private fun isOpen(world: World) = world.blockAt(pen.gateAt(site)).let { (it.blockData as? Gate)?.isOpen == true && !shared.doors.isUsed(it) }

    /** Why it would be no good to keep animals here now. */
    private fun troubleIn(world: World): Waits? {
        if (troubleAt != 0 && now - troubleAt < LOOK_AGAIN) return trouble
        troubleAt = now
        val gap = pen.gapIn(world, site)
        val harm = pen.harmIn(world, site)
        val step = pen.stepIn(world, site)
        trouble = when {
            // Those that breed in an open pen are gone, and it would breed more for ever.
            gap != null -> Waits("the fence of the pen is open at ${gap.x}, ${gap.y}, ${gap.z}", told = true, ticks = LOOK_AGAIN, brief = "the pen is open", todo = "Close the fence of the pen")
            harm != null -> Waits("${harm.describe()} hurts the animals in the pen", told = true, ticks = LOOK_AGAIN, brief = "unsafe pen", todo = "Take it out of the pen")
            step != null -> Waits("${step.describe()} is right behind the gate, and young animals can climb out over it", told = true, ticks = LOOK_AGAIN, brief = "the pen is open", todo = "Take it away from the gate")
            else -> null
        }
        return trouble
    }

    private fun hasFoodNow(): Boolean {
        foodAt = 0
        return hasFoodForAll()
    }

    private fun hasFoodForAll(): Boolean {
        if (foodAt == 0 || now - foodAt >= FOOD_TICKS) {
            foodAt = now
            hasFood = shared.hasFoodForAll(at.colony)
        }
        return hasFood
    }

    private fun body() = at.personOf()?.body

    private fun isInPen(here: Location) = pen.holds(site, here)

    private fun before(): BlockPosition? = world()?.let { pen.before(it, site) }

    private fun world() = at.plugin.server.worlds.find { it.key.toString() == at.building.corner.world }

    private fun BlockPosition.middle() = Location(world(), x + 0.5, y.toDouble(), z + 0.5)

    private fun Location.position() = BlockPosition(world.key.toString(), blockX, blockY, blockZ)

    companion object {
        /** With so many things it goes home. */
        private const val LOAD = 32

        // In blocks.
        private const val REACH = 2.5
        private const val NEAR = 6.0
        private const val SIZE = 1.0

        /** Of the game: so far an animal looks for another one. */
        private const val COURTS = 8.0

        // In ticks.
        private const val STEP = 10
        private const val LOOK_AGAIN = 100
        private const val FOOD_TICKS = 40
        private const val LONG = 20 * 20
        private const val WHILE = 20 * 60
        private const val REFUSED = 20 * 600

        /** Of the game: so long an animal that has bred is not ready for it again. */
        private const val FED_TICKS = 20 * 300

        /** Of the game, for an animal that a player has fed. */
        const val IN_LOVE = 600

        /** Out of the game's own list for its colour. That one asks for a tool, and the server gives it one only together with a [player]. */
        fun ofTheGame(sheep: Sheep, player: Player): Collection<ItemStack> {
            val list = LootTables.valueOf("SHEARING_SHEEP_${sheep.color ?: DyeColor.WHITE}").lootTable
            return list.populateLoot(Random(), LootContext.Builder(sheep.location).lootedEntity(sheep).killer(player).build())
        }
    }
}
