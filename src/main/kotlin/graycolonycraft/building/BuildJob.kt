package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.protection.OwnWork
import graycolonycraft.repair.isGap
import graycolonycraft.repair.stepsLeft
import graycolonycraft.skill.Act
import graycolonycraft.skill.TOP_LEVEL
import graycolonycraft.skill.fits
import net.kyori.adventure.text.Component
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.block.data.type.Bed
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.logging.Level
import kotlin.math.roundToInt

/** Ticks between two steps: 2 seconds. */
const val STEP_TICKS = 40

/** Ticks to the next try after another plugin's refusal or an error, which rarely pass at once: 30 seconds. */
const val SLOW_TICKS = 600

/** So many looks at a builder that is on its way, one each [STEP_TICKS], then it is asked again: 1 minute. */
private const val MAX_LOOKS = 30

/** A thing that is missing again after a few more blocks is told again, but not more often than this: 1 minute. */
private const val MISSING_TICKS = 20 * 60

/** So long the builder stands at the chest. */
internal const val CHEST_TICKS = 10

/** So often somebody stands in the way before he is put out of it, when he is a builder too. */
private const val CROWDED = 3

/** So often a repair does the same step, then it leaves it out. */
private const val MOST_TIMES = 3

private const val ERROR = "there was an error, please tell an administrator"

/** For which [colony] something is built, by its id, in the name of which [player] just now, and who reads what there is to say. Null: nobody of it is on the server. */
internal class Runs(val colony: UUID, val player: () -> Player?, val tell: (Component) -> Unit = { player()?.sendMessage(it) })

/**
 * One building going up, on the server thread. What stands in the world is its only measure of progress: the next step is always
 * the first one of the plan that does not stand. So it can begin on a half-built site, and builds again what has been lost.
 *
 * Each step but the core is paid with its item, and only when it stands: out of the hands of the builder, who fetches it from what [supply]
 * says, or straight from there when he carries nothing.
 *
 * Whatever is in its way or missing, it waits and tries again. It ends when every step stands, which [finished] hears, or by
 * [stop].
 * [waits] hears each reason to wait once until the next block stands, and that a thing is missing at most once a minute. The
 * world is looked up by its key each time, because it may be unloaded and come back.
 */
class BuildJob internal constructor(
    private val plugin: Plugin,
    private val whose: Runs,
    val blueprint: Blueprint,
    val site: Site,
    private val supply: (World) -> Supply,
    private val newBuilder: (World, Site, Blueprint) -> Builder,
    private val waits: (String) -> Unit,
    private val finished: () -> Unit,
    /** The design of the level below, when the building goes up from there. What of it has no place any more is taken down first. */
    private val old: Blueprint? = null,
    /** What comes before the first step. Null: nothing. */
    private val ground: GroundJob? = null,
    /** The building is finished and was damaged. What somebody has put into a gap stays, and nobody waits for it. */
    private val isRepair: Boolean = false,
    /** Nothing goes up: all of it is taken away, as this says. */
    internal val down: TakingDown? = null,
    /** What the same builder needs right after this, when it is one part of something longer: he takes that along too. */
    private val later: () -> List<String> = { emptyList() },
    /** He comes from the part before this one, and has his things with him. */
    private var stocked: Boolean = false,
) {
    /** Pieces of [old], or what is left of them, where [blueprint] has nothing. The last one that went up goes first. */
    private val leftovers: List<Step> = down?.steps ?: old?.steps.orEmpty().reversed().mapNotNull { step ->
        val rest = step.parts.filterKeys { it !in blueprint.parts }
        if (rest.isEmpty()) null else Step(rest, step.item, step.against)
    }

    /** Steps of a repair that do not stay, whatever holds them. They are left out, or it would never end. */
    private val gone = mutableSetOf<Step>()
    internal val givenUp: Set<Step> get() = gone

    /** How often a step of a repair was done. */
    private val times = mutableMapOf<Step, Int>()

    /** By these the builder has learnt already. Who breaks a block again and again teaches him nothing. */
    private val taught = mutableSetOf<Step>()

    /** How many steps stood at the last look. Null: it has not seen the place yet. */
    var done: Int? = null
        private set

    /** Why nothing is built just now. */
    var waiting: String? = null
        private set

    /** The item that the next step needs and nobody has, and how many of it the rest of the building needs. For [waiting]. */
    var lacks: Pair<String, Int>? = null
        private set

    /** It does not go on without the owner. */
    val needsOwner: Boolean get() = lacks != null || waiting?.let(::withoutNumbers) in told

    /** Since which tick nothing goes on here without the owner. Null: it goes on, or will by itself. */
    internal var standsSince: Int? = null
        private set

    /** Null until it is needed, and while the world is not loaded. */
    var builder: Builder? = null
        private set
    private val server: Server get() = plugin.server
    private var over = false
    internal val isOver: Boolean get() = over

    /** What the builder does before the first step, as in "clears the ground, 40 of 120 blocks". Null: the building itself goes up. */
    val doing: String? get() = ground?.doing
    private val told = mutableSetOf<String>()

    /** By the item, when the owner has last read that it is missing. */
    private val missingTold = mutableMapOf<String, Int>()
    private var task: BukkitTask? = null

    /** Counts the requests to the builder, so that an answer to an old one is recognised. Null: none is open. */
    private var openRequest: Int? = null
    private var requests = 0
    private var looks = 0

    /** How often in a row somebody has stood where the next block comes. */
    private var crowded = 0

    /** It has not tried anything yet. Who was asked to build is the only one there is, or the first of several. */
    internal var isFresh = true
        private set

    /** Before [start], for who wants to know [done] and [builder] at once. The place must be loaded. */
    fun prepare(world: World) {
        look(world)
        ground?.read(world)
        builder = newBuilder(world, site, blueprint)
    }

    /** What to expect, for the owner at the start. Fewer than all steps when a part of it stands already. */
    fun outlook(): String {
        val steps = blueprint.steps.size - (done ?: 0)
        val seconds = steps * (STEP_TICKS + (builder?.ticksOnTheWay ?: 0)) / 20
        val first = world()?.let { ground?.outlook(it) }.orEmpty()
        return "$first${some(steps, "step")}, about ${seconds / 60} min ${seconds % 60} s. Work stops while you are offline or far " +
            "away.${builder?.remark.orEmpty()}"
    }

    internal fun dirtNeeded(world: World): Int = ground?.dirtNeeded(world) ?: 0

    /** Something came to [block] that nobody has confirmed. */
    internal fun groundChanged(block: Block) {
        ground?.changed(block)
    }

    /** [world] has come, maybe not for the first time. */
    internal fun readGroundAgain(world: World) {
        ground?.readAgain(world)
    }

    /** At the end of the plugin: what is left to do at the ground is there at the next start. */
    internal fun saveGround() {
        world()?.let { ground?.save(it) }
    }

    /** The first try comes after [STEP_TICKS]. False: it was stopped before. */
    fun start(): Boolean {
        if (!over) nextTryIn(STEP_TICKS)
        return !over
    }

    /** Ends the job and removes nothing. From inside the event of a step, that step is still finished and counts. */
    fun stop() {
        if (over) return
        over = true
        task?.cancel()
        releaseBuilder()
    }

    /** The one that builds is gone. The next try asks for another one. */
    internal fun changeBuilder() {
        releaseBuilder()
        looks = 0
    }

    /** Another builder comes to this building, or the same one after he was elsewhere. What he carries may be for another one. */
    internal fun begin() {
        if (over) return
        changeBuilder()
        stocked = false
        standsSince = null
        waiting = null
        lacks = null
        // Before [start] nothing runs yet.
        if (task != null) nextTryIn(STEP_TICKS)
    }

    /** See [GroundJob.lacking]. What he has taken since he looked is not lacking any more, also while he is on his way back with it. */
    internal fun lackingTools() = ground?.lacking.orEmpty().filterKeys { kind -> builder?.hands?.tool?.let { kind.fits(it, TOP_LEVEL) } != true }

    /** Whether there is work at the ground that costs nothing. */
    internal fun clearsGround(world: World): Boolean = ground?.clears(world) == true

    internal fun nextTryIn(ticks: Int) {
        task?.cancel()
        task = server.scheduler.runTaskLater(plugin, Runnable { guarded(::attempt) }, ticks.toLong())
    }

    private fun attempt() {
        isFresh = false
        nextTryIn(STEP_TICKS)
        // First, so that the reason is the right one, also while the builder is on its way.
        val (world, _) = ready() ?: return
        if (builderIn(world).isHeld) return
        val piece = ground?.next(world, builderIn(world).hands)
        val step = look(world)
        if (piece == null && step == null) {
            if (down == null) return finish()
            down.waiting?.let { return waitFor(it) }
            if (down.isOver) finish()
            return
        }
        waiting = null
        lacks = null
        if (openRequest != null) {
            if (builder?.isOnItsWay == true || ++looks < MAX_LOOKS) return
            openRequest = null
            return waitFor("the builder does not arrive")
        }
        val from = (if (piece == null) supplyFor(world, step!!) else payer(world)) ?: return
        val builder = builderIn(world)
        // It comes back by itself, so nobody is told.
        builder.calledAway?.let {
            waiting = "the builder $it"
            standsSince = null
            // There may be somebody the next time.
            if (builder === NobodyBuilds) releaseBuilder()
            return
        }
        looks = 0
        if ((down != null || blueprint.isOnLand && piece == null) && !hasRoomFor(world, step!!, from as? Supply.From)) return
        if (piece != null) return ground!!.work(this, piece, from as Supply.From)
        step!!
        val request = ++requests
        openRequest = request
        val hands = builder.hands
        val fetches = hands != null && from is Supply.From && step !in leftovers
        val place = if (fetches) hands.placeFor(from.store, step.item, itemsLeft(world), first = !stocked) else null
        if (place != null && from is Supply.From && hands?.count(plain(step.item).type) == 0 && place.count(step.item) > 0 && isBrought(from, place, step.item)) {
            openRequest = null
            return
        }
        // It has all that it needs now, and nowhere to put the rest.
        if (fetches && place == null) stocked = true
        if (place != null && hands != null) {
            builder.goToChest(place.chest, place.building) { there -> guarded { atChest(request, hands, place.chest, there) } }
        } else {
            builder.goTo(site.at(step.cell)) { there -> guarded { answered(request, step, there) } }
        }
    }

    /**
     * For the work on the [ground]: the builder goes where [go] sends him, and [then] hears whether he got there. Not when the job has ended or
     * has asked for something else by then, nor while the world or the owner is not there.
     */
    internal fun send(go: Builder.((Boolean) -> Unit) -> Unit, then: (World, Player, Boolean) -> Unit) {
        val request = ++requests
        openRequest = request
        builder!!.go { there ->
            guarded {
                if (over || request != openRequest) return@guarded
                openRequest = null
                ready()?.let { (world, player) -> then(world, player, there) }
            }
        }
    }

    /** Something has been done, so that the owner reads the same reason to wait again when it comes back. */
    internal fun wentWell() {
        told.clear()
        standsSince = null
        crowded = 0
    }

    /** Whether [being], who has been in the way several times, is out of it now, see [Builder.putsAside]. */
    internal fun makesWay(being: LivingEntity): Boolean = ++crowded >= CROWDED && builder?.putsAside(being) == true

    internal fun tellOwner(message: Component) {
        whose.tell(message)
    }

    private fun builderIn(world: World): Builder = builder ?: newBuilder(world, site, blueprint).also { builder = it }

    /** The builder is at [chest], one of those that pay: it leaves there what this building does not need, and takes along what the next steps do. */
    private fun atChest(request: Int, hands: Hands, chest: BlockPosition, there: Boolean) {
        if (over || request != openRequest) return
        openRequest = null
        val (world, _) = ready() ?: return
        val step = look(world)?.takeIf { it !in leftovers } ?: return
        val from = supplyFor(world, step) as? Supply.From ?: return
        if (!there) return waitFor("the builder cannot get to ${from.store.name}")
        // Somebody may have emptied it or taken it away meanwhile. Then the next try goes to another one, or waits.
        val place = from.store.at(chest) ?: return nextTryIn(CHEST_TICKS)
        hands.exchange(place, itemsLeft(world))
        stocked = true
        if (hands.count(plain(step.item).type) == 0 && place.count(step.item) > 0) {
            return waitFor("the builder's hands are full, and so is ${from.store.name}")
        }
        nextTryIn(CHEST_TICKS)
    }

    private fun answered(request: Int, step: Step, there: Boolean) {
        if (over || request != openRequest) return
        openRequest = null
        // The way may have taken long. If it is not possible now, or another step comes first now, the next try sees to it.
        val (world, player) = ready() ?: return
        if (look(world) !== step) return
        if (!there) return waitFor("the builder cannot get to ${world.blockAt(site.at(step.cell)).place()}")

        if (step in leftovers) return takeDown(world, player, step)
        // What holds things is never replaced, whatever a design says.
        val replaced = step.parts.keys.filter { world.blockAt(site.at(it)).run { isOf(old?.parts?.get(it)) && getState(false) !is Container } }
        // For a new building a plant that somebody has put there since is in the way too: it was not confirmed.
        val inTheWay = (step.parts.keys - replaced.toSet()).map { world.blockAt(site.at(it)) }
            .find { if (isRepair) !it.isGap() else !it.isFree() || old == null && it in PlacedGround }
        if (inTheWay != null) return waitFor("${inTheWay.describe()} is in the way")
        world.livingIn(site, step)?.let { (being, at) ->
            if (makesWay(being)) return nextTryIn(CHEST_TICKS)
            val who = if (being == player) "you are" else "${being.describe()} is"
            return waitFor("$who in the way at $at")
        }
        val from = supplyFor(world, step) ?: return
        oldBedIn(world, step, replaced)?.let { return takeOldBed(world, player, from, it) }
        val places = step.parts.keys.map { world.blockAt(site.at(it)) }
        if (replaced.isNotEmpty()) {
            // Who may build here may not always take away.
            val refused = whyNotTakeAway(replaced.map { world.blockAt(site.at(it)) }, player, places)
            // A listener may have stopped the job.
            if (over) return
            if (refused != null) return waitFor(refused, SLOW_TICKS)
        }
        val worth = replaced.map { itemAt(world, it, old?.steps.orEmpty()) }
        val failure = world.place(site, step, player, (from as? Supply.From)?.let { builder?.hands ?: it.store })
        if (failure == null) {
            done = done?.plus(1)
            replaced.zip(worth).forEach { (cell, name) -> giveBack(world, from, name, cell) }
            // A crash had lost it, or a command has taken it away.
            if (step === blueprint.core) BuildingItem.markBlock(world.blockAt(site.at(step.cell)), blueprint)
        }
        // A listener of the step's own event may have stopped the job.
        if (over) return
        if (failure != null) {
            return if (failure == ITEM_GONE) waitForMaterial(world, step, from as Supply.From) else waitFor(failure, SLOW_TICKS)
        }
        // The listener may have unloaded something too. Then the next try waits for it.
        val loaded = world.hasLoaded(site, blueprint)
        val next = if (loaded) look(world) else null
        // It is paid all the same: a block that breaks off drops its item, and would be there for free every time.
        if (isRepair) {
            // Its item has dropped, or something burns or breaks it again and again.
            if (next === step || times.merge(step, 1, Int::plus)!! >= MOST_TIMES) gone += step
        } else if (next === step) return waitFor("the block at ${world.blockAt(site.at(step.cell)).place()} did not stay", SLOW_TICKS)
        wentWell()
        if (loaded && next !== step && taught.add(step)) builder?.learns(Act.BLOCK_PLACED)
        if (loaded && (next == null || isRepair && look(world) == null)) finish() else nextTryIn(untilNextStep())
    }

    private fun untilNextStep(speed: Double? = builder?.speed) = (STEP_TICKS / (speed ?: 1.0)).roundToInt()

    /** One of the [leftovers]. */
    private fun takeDown(world: World, player: Player, step: Step) {
        val from = supplyFor(world, step) ?: return
        if (down == null) step.parts.keys.map { world.blockAt(site.at(it)) }.find { it.getState(false) is Container }
            ?.let { return waitFor("${it.describe()} is in the way") }
        if (down != null && !hasRoomFor(world, step, from as? Supply.From)) return
        val there = down?.cellsOf(world, step) ?: step.parts.filter { (cell, part) -> world.blockAt(site.at(cell)).isOf(part) }.keys
        if (down == null) oldBedIn(world, step, there)?.let { return takeOldBed(world, player, from, it) }
        val worth = there.associateWith { itemAt(world, it, if (down != null) listOf(step) else old?.steps.orEmpty()) }
        val failure = if (down != null) down.take(world, step, player) else takeDown(there.map { world.blockAt(site.at(it)) }, player)
        val back = there.find { world.blockAt(site.at(it)).isOf(step.parts[it]) }
        // The core was worth a building item, and the other place has got its core for that.
        if (failure == null && (down == null || step !== blueprint.core)) there.forEach { if (it != back) giveBack(world, from, worth[it], it) }
        if (over) return
        if (failure != null) return waitFor(failure, SLOW_TICKS)
        if (back != null) return waitFor("the block at ${world.blockAt(site.at(back)).place()} did not go away", SLOW_TICKS)
        wentWell()
        if (there.isNotEmpty() && taught.add(step)) builder?.learns(Act.BLOCK_TAKEN_DOWN)
        nextTryIn(untilNextStep(builder?.diggingSpeed))
    }

    /** Which of [cells] has a bed that one step did not put there, or that is not in the places of [step] as a whole. Without one half the other breaks off and drops. */
    private fun oldBedIn(world: World, step: Step, cells: Collection<Cell>): Cell? {
        val places = step.parts.keys.map { world.blockAt(site.at(it)) }
        return cells.find { cell ->
            val block = world.blockAt(site.at(cell))
            block.blockData is Bed && (block.type.key.key != old?.parts?.get(cell)?.block || listOf(block).withWholeBeds().any { it !in places })
        }
    }

    /** It goes as a whole and comes back once. What is to be in its place comes with the next try. */
    private fun takeOldBed(world: World, player: Player, from: Supply, cell: Cell) {
        val blocks = listOf(world.blockAt(site.at(cell))).withWholeBeds()
        val ours = old?.parts.orEmpty().filter { (one, part) -> world.blockAt(site.at(one)).isOf(part) }.keys.map { world.blockAt(site.at(it)) }
        blocks.find { it !in ours }?.let { return waitFor("${it.describe()} reaches out of the building") }
        val worth = blocks.first().type.key.key
        val failure = takeDown(blocks, player)
        if (failure == null) giveBack(world, from, worth, cell)
        if (over) return
        if (failure != null) waitFor(failure, SLOW_TICKS) else nextTryIn(untilNextStep(builder?.diggingSpeed))
    }

    /** What comes back for the block at [cell] when one of [steps] has put it there. Null: nothing, as for the upper half of a door, and for water. */
    private fun itemAt(world: World, cell: Cell, steps: List<Step>): String? =
        steps.find { it.cell == cell }?.itemOf(world.blockAt(site.at(cell)))?.takeIf { it != "water_bucket" }

    /**
     * What was worth [name] is gone. That goes into the hands of the builder, who brings it to the chest later or uses it
     * again. When they are full or there are none it goes to who pays, and drops at the core when it does not fit.
     */
    private fun giveBack(world: World, to: Supply, name: String?, cell: Cell) {
        val item = name?.let(::plain) ?: return
        // A listener of the event may have stopped the job. Then there is no builder any more.
        builder?.hands?.takeIf { it.hasRoom(item.type) }?.let { return it.addKnown(item.type, 1, site.at(cell)) }
        val left = if (to is Supply.From) to.store.put(item.type, 1) else 1
        if (left > 0) world.dropItemNaturally(world.blockAt(site.at(blueprint.core?.cell ?: cell)).location.add(0.5, 1.0, 0.5), item)
    }

    /** Whether the item of [step] has somewhere to go, so that nothing drops. False: the builder empties his hands first, or waits for room. */
    private fun hasRoomFor(world: World, step: Step, from: Supply.From?): Boolean {
        if (from == null || step === blueprint.core || step.item == "water_bucket") return true
        val known = if (down != null) step else old?.steps?.find { it.cell == step.cell && world.blockAt(site.at(it.cell)).isOf(it.parts[it.cell]) } ?: return true
        val type = plain(known.itemOf(world.blockAt(site.at(step.cell)))).type
        val hands = builder?.hands
        if (hands?.hasRoom(type) ?: from.store.hasRoom(type)) return true
        val chest = hands?.let { from.store.into.find { one -> hands.contents.keys.any(one::hasRoom) } }?.let { from.store.at(it.chest) }
        if (hands == null || chest == null) {
            waitForRoom(from.store)
            return false
        }
        waiting = "the builder brings away what he has taken down"
        nextTryIn(STEP_TICKS)
        send({ goToChest(chest.chest, chest.building, it) }) { world, _, there ->
            if (!there) return@send waitFor("the builder cannot get to ${from.store.name}")
            if (chest.whyNot == null) hands.exchange(chest, itemsLeft(world))
            nextTryIn(CHEST_TICKS)
        }
        return false
    }

    /** What pays now, or null, and the job waits. */
    private fun payer(world: World): Supply? = supply(world).let {
        if (it is Supply.None) waitFor(it.reason)
        it.takeIf { from -> from !is Supply.None }
    }

    /** What pays for [step] now. Null when nothing does; then the job waits already. The player has paid the core. */
    private fun supplyFor(world: World, step: Step): Supply? {
        val from = if (step === blueprint.core && down == null) Supply.Free else supply(world)
        if (from is Supply.None) {
            waitFor(from.reason)
        } else if (from is Supply.From && step !in leftovers && from.store.count(step.item) == 0 &&
            (builderIn(world).hands?.count(plain(step.item).type) ?: 0) == 0
        ) {
            waitForMaterial(world, step, from)
        } else {
            return from
        }
        return null
    }

    /** Then nothing is missing, so nobody is told. */
    internal fun isBrought(from: Supply.From, place: Store?, item: String): Boolean {
        if (!from.isBrought(place, item)) return false
        waiting = "the courier brings ${manyOf(item)}"
        standsSince = null
        return true
    }

    private fun waitForMaterial(world: World, step: Step, from: Supply.From) {
        if (isBrought(from, null, step.item)) return nextTryIn(STEP_TICKS)
        if (putsBack(world, from)) return
        val name = manyOf(step.item)
        val rest = needsOf(itemsLeft(world), from.store, builder?.hands).single { it.item == step.item }.missing
        val none = if (from.isKept(step.item)) "${from.store.name} holds its $name for another building first" else "${from.store.name} has no $name"
        waitForItem(step.item, rest, "$none, and the rest of the building needs $rest")
    }

    /** Other builders may wait for what this one carries and does not need here. True: he takes it to a chest. */
    private fun putsBack(world: World, from: Supply.From): Boolean {
        val hands = builder?.hands ?: return false
        val givenUp = from.givesUp() ?: return false
        fun wanted(now: World) = itemsLeft(now).filter { plain(it).type !in givenUp }
        val over = hands.beyond(wanted(world))
        val chest = from.store.into.find { over.any(it::hasRoom) }?.let { from.store.at(it.chest) } ?: return false
        waiting = "the builder brings back what others need"
        nextTryIn(STEP_TICKS)
        send({ goToChest(chest.chest, chest.building, it) }) { now, _, there ->
            if (!there) return@send waitFor("the builder cannot get to ${from.store.name}")
            if (chest.whyNot == null) hands.exchange(chest, wanted(now))
            nextTryIn(CHEST_TICKS)
        }
        return true
    }

    /** Until somebody brings [item], of which [count] are missing. */
    internal fun waitForItem(item: String, count: Int, reason: String) {
        waiting = reason
        lacks = item to count
        nextTryIn(STEP_TICKS)
        val now = server.currentTick
        if (standsSince == null) standsSince = now
        if (item in told || missingTold[item]?.let { now - it < MISSING_TICKS } == true) return
        told += item
        missingTold[item] = now
        waits(reason)
    }

    /** The first of the [leftovers] that is there, then the first step that does not stand, or null when all is done. The place must be loaded. */
    private fun look(world: World): Step? {
        if (down != null) return down.next(world).also { done = down.done }
        val missing = world.stepsLeft(site, blueprint, isRepair).filter { it !in gone }
        done = blueprint.steps.size - missing.size
        return leftovers.find { it.parts.any { (cell, part) -> world.blockAt(site.at(cell)).isOf(part) } } ?: missing.firstOrNull()
    }

    /** What the builder carries on a road keeps while he is at its ground: he would only have to fetch it again. */
    internal fun keeps(): List<String> = if (blueprint.isOnLand) world()?.let(::itemsLeft).orEmpty() else emptyList()

    private fun itemsLeft(world: World) = if (down != null) emptyList() else world.missingItems(site, blueprint, isRepair, gone) + later()

    private fun finish() {
        stop()
        finished()
    }

    private fun world(): World? = server.worlds.find { it.key.toString() == site.world }

    /** The world and the owner when both are there and the place is loaded, which this never does itself. */
    private fun ready(): Pair<World, Player>? {
        val world = world()
        // It belongs to the world that is gone.
        if (world == null) releaseBuilder()
        val player = whose.player()
        when {
            player == null -> waitFor("you are away")
            world == null -> waitFor("its world is not loaded")
            !world.hasLoaded(site, blueprint) -> waitFor("nobody is near and the place is not loaded")
            else -> return world to player
        }
        // Then nothing goes on anywhere.
        if (player == null || world == null) standsSince = null
        return null
    }

    /** [store] is full. When a courier makes room there, the owner need not do anything. */
    internal fun waitForRoom(store: Store, more: String = "") {
        val reason = "${store.name} is full$more"
        if (!store.isEmptied) return waitFor(reason)
        waiting = reason
        lacks = null
        standsSince = null
        nextTryIn(STEP_TICKS)
    }

    internal fun waitFor(reason: String, ticks: Int = STEP_TICKS) {
        waiting = reason
        lacks = null
        nextTryIn(ticks)
        if (standsSince == null) standsSince = server.currentTick
        if (told.add(withoutNumbers(reason))) waits(reason)
    }

    private fun releaseBuilder() {
        val last = builder ?: return
        builder = null
        openRequest = null
        letGo(plugin, last::release)
    }

    private fun guarded(work: () -> Unit) {
        try {
            OwnWork.of(whose.colony, work)
        } catch (e: Throwable) {
            openRequest = null
            if (ERROR !in told) plugin.logger.log(Level.SEVERE, "A step of building the ${blueprint.name} of the colony ${whose.colony} failed", e)
            if (!over) waitFor(ERROR, SLOW_TICKS)
        }
    }
}
