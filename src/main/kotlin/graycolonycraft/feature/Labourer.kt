package graycolonycraft.feature

import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.Hands
import graycolonycraft.building.OpenWay
import graycolonycraft.building.Person
import graycolonycraft.building.Store
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.areSeveral
import graycolonycraft.building.canStandAt
import graycolonycraft.building.counted
import graycolonycraft.building.describe
import graycolonycraft.building.harmBeside
import graycolonycraft.building.isUsable
import graycolonycraft.building.manyOf
import graycolonycraft.building.orSafePlace
import graycolonycraft.building.placeFor
import graycolonycraft.building.placeWith
import graycolonycraft.building.plain
import graycolonycraft.building.some
import graycolonycraft.building.ticksFor
import graycolonycraft.building.titleOf
import graycolonycraft.building.withoutNumbers
import graycolonycraft.building.worn
import graycolonycraft.building.worth
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.runnerOf
import graycolonycraft.colony.tell
import graycolonycraft.home.Entrances
import graycolonycraft.home.Stand
import graycolonycraft.life.isFoe
import graycolonycraft.protection.OwnWork
import graycolonycraft.skill.Act
import graycolonycraft.skill.ToolLimit
import graycolonycraft.skill.oneOf
import graycolonycraft.skill.toolLimitOf
import graycolonycraft.skill.toolsLastFor
import graycolonycraft.skill.words
import graycolonycraft.work.WHO_WORKS_WHERE
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.entity.Item
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import java.util.UUID
import java.util.logging.Level
import kotlin.math.abs
import kotlin.math.roundToInt

/** Ticks between two looks at a worker. */
internal const val LOOK_TICKS = 2

/** Citizens turns a head by 40 degrees in each tick. */
internal const val TURN_TICKS = 4

/**
 * Thrown by a worker that cannot go on now: it lets go of the colonist and tries again in [ticks]. [reason] is what its state says. With
 * [told] the owner also reads it in the chat, once, with [advice] behind it. [brief], [todo] and [stops] are for a sign, see [Call].
 */
internal class Waits(
    val reason: String,
    val told: Boolean = false,
    val ticks: Int = AGAIN,
    val advice: String = "",
    val brief: String? = null,
    val todo: String? = null,
    val stops: Boolean = true,
) : Exception(reason, null, false, false) {
    companion object {
        const val AGAIN = 40
        const val SLOW = 600
    }
}

/** Why there is no work at a post without anybody, and what helps. */
internal const val NOBODY =
    "nobody works here, because everybody has other work. More beds bring more people, or choose somebody at the Town Hall, under \"$WHO_WORKS_WHERE\""

/**
 * Where a [Labourer] works, and what it works with. [whoIs] is the one that learns by the work. [tell] tells the owner. Without [entrances] everything is
 * done from outside.
 */
internal class Workshop(
    val plugin: Plugin,
    val colonies: ColonyService,
    val stores: Stores,
    private val founded: Colony,
    private val first: Building,
    val hands: Hands,
    val personOf: () -> Person?,
    val whoIs: () -> Colonist? = { null },
    val entrances: Entrances? = null,
    val tell: (String) -> Unit,
) {
    /** As it is now: its land may have grown. */
    val colony: Colony get() = colonies.now(founded)

    init {
        hands.brought = { type, count -> stores.brought(founded.id, type, count) }
    }

    /** As it is now, with its level. */
    val building: Building get() = colonies.buildingsOf(colony).find { it.id == first.id } ?: first

    /** Whoever gets the messages of the colony reads it. */
    fun says(message: Component) {
        colonies.tell(colony, plugin.server, message)
    }

    /** As in "farmer". */
    val title: String = Features.workplaces[first.type]?.job?.title?.lowercase() ?: "worker"
}

/**
 * One worker. A look comes every [LOOK_TICKS], and [work] does one step in it. The colonist belongs to it from the first walk on, until it
 * waits or is wanted elsewhere; so [work] has to go on from what it finds in the world and in its [hands]. Server thread only.
 */
internal abstract class Labourer(protected val at: Workshop) {
    protected val hands: Hands get() = at.hands

    /** What it works with, if its chest has one: it fetches the best one, and a better one later. Null: always by hand. */
    protected open val tool: Tool? = null

    /** Whether [other] is one that it could work with. */
    fun usesTool(other: ItemStack): Boolean = tool?.all?.isTagged(other.type) == true

    /** What it picks up when it lies about, see [gather]. */
    protected open val trade: Set<Material> = emptySet()

    /** Null: it works by hand. A precious tool that is almost broken is not used any more, but still there. */
    private val inUse: ItemStack? get() = hands.tool?.takeIf { it.isUsable }

    /** How many ticks it takes to break [block] with the tool that it has, for [pause]. [breaks] does the same and is seen. */
    protected fun ticksFor(block: Block): Int = ticksFor(block, inUse)

    /** What it does just now, for the owner: "the farmer harvests". */
    protected abstract val doing: String

    /** For the owner, as in "5 logs". Null: nothing. */
    protected open val carried: String? get() = hands.contents.values.sum().takeIf { it > 0 }?.let { some(it, "item") }

    /** One step. [Waits] says why there is none. The [owner] is online, and the building is there and loaded. */
    protected abstract fun work(world: World, owner: Player)

    /** Who works just now. In between it is free to walk about. */
    private var person: Person? = null
    private var way: Way? = null
    private var goal: BlockPosition? = null

    /** The building in which its [way] ends. Null: that is outside. */
    private var inside: Building? = null
    /** The last [openWay], and what it is for. */
    private var open: Pair<BlockPosition, OpenWay>? = null
    private var missing = 0
    private var bodies = 0
    private var pause = 0
    private var waiting: Waits? = null
    private var told: String? = null
    private var toldFor = 0
    private var failed = false
    private var releases = 0

    /** The block that it is at, see [breaks], and for how many ticks. */
    private var hit: Block? = null
    private var hitFor = 0.0

    /** The body that is seen with its tool in the hand. */
    private var shownOn: Body? = null

    /** Its trade has a tool, and nobody has one for it. The owner has read it. */
    private var isByHand = false

    /** Whether [who] is the one that works here. */
    fun isDoneBy(who: Person?): Boolean = who != null && at.personOf() === who

    /** How long it does not look for a tool, and for loose things. */
    private var toolPause = 0
    private var gatherPause = 0

    /** The tick of the last [look]. */
    private var lookedAt = 0

    /** What it goes to pick up, and what it leaves alone until when, because it did not get there. */
    private var prey: UUID? = null
    private val passedBy = HashMap<UUID, Int>()

    val state: String
        get() = waiting?.let { "the ${at.title} waits: ${it.reason}" + carried?.let { load -> ". Carrying $load" }.orEmpty() } ?: doing

    /** For the owner, wherever he reads of it. */
    val report: WorkNow get() = WorkNow(state, hands.tool, needs(), waiting?.brief, tool, tooGood)

    /** For who has to go there. A store has a longer name, which says too where its other containers are. */
    protected val house: String get() = "the ${at.colonies.titleOf(at.building)}"

    private fun needs(): Call? {
        val who = at.title.replaceFirstChar(Char::uppercase)
        waiting?.takeIf { it.told || it.todo != null }?.let { return Call("$who: ${it.brief ?: "needs you"}", "The ${at.title} waits: ${it.reason}${it.advice}.", it.todo, it.stops) }
        val kind = lackingTool ?: return null
        val words = "The ${at.title} has no ${kind.words} and $withoutTool.${tooGood?.let { " $it." }.orEmpty()}"
        return Call("$who: no ${kind.words}", words, "Put ${oneOf(kind, toolLevel)} into $house", stops = !worksByHand)
    }

    /** Every [LOOK_TICKS]. */
    fun look() {
        lookedAt = at.plugin.server.currentTick
        if ((person ?: at.personOf())?.isHeld == true) return stands(LOOK_TICKS)
        toldFor -= LOOK_TICKS
        pause -= LOOK_TICKS
        toolPause -= LOOK_TICKS
        gatherPause -= LOOK_TICKS
        if (pause > 0) return
        try {
            OwnWork.of(at.colony.id, ::begin)
            waiting = null
        } catch (e: Waits) {
            waits(e)
        } catch (e: Exception) {
            fails(e)
        } catch (e: LinkageError) {
            // Another version of Citizens than the one this was compiled against.
            fails(e)
        }
    }

    /** In the place of a look while it is held, see [Person.isHeld]. Who gives something up by the server's clock moves that on by these [ticks]. */
    protected open fun stands(ticks: Int) = Unit

    private fun begin() {
        val building = at.building
        at.plugin.server.whyPaused(at.colonies, at.colony, building)?.let { throw Waits(it) }
        val owner = at.colonies.runnerOf(at.colony, at.plugin.server)!!
        val world = at.plugin.server.worlds.first { it.key.toString() == building.corner.world }
        if (building.design == null) throw Waits("this version of the plugin does not know the building", ticks = Waits.SLOW)
        // Between two steps: here it can always let go.
        (person ?: at.personOf())?.calledAway?.let { throw Waits("the ${at.title} $it") }
        // Before anything that the owner could bring: that would help nobody.
        if (!hasPerson()) {
            putDown(world)
            throw Waits(NOBODY)
        }
        if (!changesTool(world, owner)) work(world, owner)
    }

    /** True: the owner has read it now. */
    protected open fun waits(why: Waits): Boolean {
        waiting = why
        pause = why.ticks
        release()
        val what = withoutNumbers(why.reason)
        if (!why.told || what == told || toldFor > 0) return false
        told = what
        toldFor = TOLD_TICKS
        at.tell(why.reason + why.advice)
        return true
    }

    /** The owner reads the same reason again when it comes back: something has gone well. */
    protected fun wentWell() {
        told = null
    }

    private fun fails(cause: Throwable) {
        if (!failed) at.plugin.logger.log(Level.SEVERE, "The ${at.title} of the colony ${at.colony.id} failed. It goes on; further errors are not logged", cause)
        failed = true
        waits(Waits("there was an error, please tell an administrator", told = true, ticks = Waits.SLOW))
    }

    /** It has done [act] so many [times], and learns by that. Only for what is really done, see [Act], and not after [goesOnAfter] was false. */
    protected fun learns(act: Act, times: Int = 1) {
        at.whoIs()?.let { at.colonies.skills.learns(it, act, times) }
    }

    /** The next step comes in so many [ticks] at the usual speed, sooner or later at another one. */
    protected fun pause(ticks: Int) {
        pause = (ticks / (person?.speed ?: 1.0)).roundToInt()
    }

    /**
     * Calls [event]. False: whoever heard of it has ended this work, by a stop or by unloading the world. What was in the hands is saved then, so
     * nothing may come into them or out of them any more.
     */
    protected fun goesOnAfter(event: () -> Unit): Boolean {
        val before = releases
        event()
        return releases == before
    }

    /** Lets go of the colonist. */
    fun release() {
        releases++
        way = null
        goal = null
        inside = null
        open = null
        hit = null
        shownOn = null
        person?.run {
            body?.lookAhead()
            body?.hold(null)
            if (dressedIn.isNotEmpty()) body?.wear(emptyMap())
            dressedIn = emptyMap()
            rest()
            leaveWork()
        }
        person = null
    }

    /** Another one comes in its place, or nobody. Then the next look is not later than it must be. */
    fun handOver() {
        release()
        waiting = null
        pause = 0
        // The next one may use other tools.
        toolPause = 0
        tooGood = null
    }

    /**
     * Nobody works here: what is in the [hands] goes into the chest, where it is safe. The building is loaded. What has no room there stays, is kept as
     * always, and is tried again.
     */
    protected open fun putDown(world: World) {
        if (hands.isBare) return
        val store = storeOrNull(world) ?: return
        for (type in hands.contents.keys.toList()) store.into.forEach { hands.putInto(it, type) }
        hands.tool?.let { if (store.putTool(it)) hands.tool = null }
    }

    /** Null: it cannot be used now. */
    protected fun storeOrNull(world: World): Store? = try {
        store(world)
    } catch (_: Waits) {
        null
    }

    /** Whether somebody could do the work at all. */
    protected fun hasPerson() = at.personOf() != null

    /** Turns to [block] and swings the arm. */
    protected fun swingAt(world: World, block: BlockPosition) {
        person?.body?.workAt(middle(world, block).add(0.0, 0.5, 0.0))
    }

    /** Turns to [block], which takes it [TURN_TICKS]: [pause] for them, and it looks there when it does something. */
    protected fun turnTo(world: World, block: BlockPosition) {
        person?.body?.lookAt(middle(world, block).add(0.0, 0.5, 0.0))
    }

    /**
     * Works at [block], look by look: it looks at it and swings its arm. True once it has done so for [ticksFor], and the block can be taken away
     * then, without a [pause]. Whoever asks for another block in between begins anew.
     */
    protected fun breaks(block: Block): Boolean {
        if (hit != block) {
            hit = block
            hitFor = 0.0
        }
        val worker = person ?: return false
        if (hitFor.toInt() % SWING_TICKS < LOOK_TICKS) swingAt(block.world, positionOf(block.location))
        hitFor += LOOK_TICKS * worker.speed
        if (hitFor < ticksFor(block)) return false
        hit = null
        return true
    }

    /** It is seen with [other] in its hand, whatever it works with. Null: with that again. */
    protected fun seenWith(other: ItemStack?) {
        person?.body?.hold(other ?: inUse)
    }

    // ---- Its tool

    /**
     * Asked at each look before it walks to a chest [of] a building for a tool. False: it does one step out of a place that nobody can walk out of, such as a
     * shaft with a ladder.
     */
    protected open fun canWalkToChest(world: World, of: Building): Boolean = true

    /** Whether it goes for a tool, or a better one, when there is one. Otherwise it goes on with what it has. */
    protected open val seeksTool: Boolean get() = true

    /** Which tools of this [kind] who works here now may use. */
    protected fun limitFor(kind: Tool): ToolLimit = at.whoIs()?.let { at.colonies.skills.toolLimitOf(it, kind) } ?: ToolLimit.NONE

    /** It may use the tools that are allowed at this level. */
    val toolLevel: Int get() = tool?.let(::limitFor)?.level ?: ToolLimit.NONE.level

    /** For the owner: a better tool is there, and why it does not take that. As it was at its last look for one. */
    var tooGood: String? = null
        protected set

    /**
     * Whose tool it has in its hand: who has taken it, or who may use it. After a start it is who works here. One that somebody has left at this post, and that
     * is too good for who works here now, is used only until there is one that this one may use. But nobody gives his own away when his skill falls.
     */
    private var toolOf: UUID? = null

    private fun isLeft(mine: ItemStack, limit: ToolLimit): Boolean {
        val me = at.whoIs()?.id
        if (toolOf == null || limit.allows(mine.type)) toolOf = me
        return toolOf != me
    }

    /**
     * Goes for a better tool to the chest that has it, and brings one that is almost broken back. What it had goes into its own hut, and somewhere else
     * only when that is full. It takes only what it may use, see [limitFor]. True: it is busy with that.
     */
    private fun changesTool(world: World, owner: Player): Boolean {
        val kind = tool ?: return false
        if (toolPause > 0 || !seeksTool || !hasPerson()) return false
        // Its work says so when it needs the chest.
        val store = storeOrNull(world) ?: return false
        val mine = hands.tool
        val home = at.building.id
        val limit = limitFor(kind)
        if (mine == null) toolOf = null
        val worth = if (mine == null || !mine.isUsable || isLeft(mine, limit)) null else mine.worth
        tooGood = limit.tooGoodIn(store, kind, inUse)
        var better = store.placeWith(kind, limit.level)?.takeIf { worth == null || it.bestTool(kind, limit.level)!!.worth > worth }
        // A courier brings it: until then it works with what it has.
        toolIsBrought = better?.building?.id != home && (better != null || inUse == null) && at.stores.carrier.bringsTool(at.building, kind, worth ?: 0.0, limit.level)
        if (toolIsBrought) better = null
        val back = if (mine == null || better == null && mine.isUsable) null else store.into.find { it.hasRoom() }
        if (better == null && back == null) {
            toolPause = TOOL_TICKS
            if (!toolIsBrought) saysByHand(world, kind, owner)
            return false
        }
        // First home with the old one, when the better one is somewhere else. In its own hut one takes the place of the other.
        val place = if (better == null || better.building.id != home && back?.building?.id == home) back!! else better
        if (!canWalkToChest(world, place.building) || !isAt(world, place)) return true
        swingAt(world, place.chest)
        shownOn = null
        hands.tool = if (place === better) place.takeTool(kind, limit.level) else null
        toolOf = if (hands.tool == null) null else at.whoIs()?.id
        // After it has put the old one away it goes for the better one at once.
        toolPause = if (hands.tool == null) 0 else TOOL_TICKS
        if (hands.tool != null) isByHand = false
        if (mine == null) return true
        if (!place.putTool(mine)) {
            // There was room a moment ago, so this should not happen. The tool must be somewhere.
            if (hands.tool == null) {
                hands.tool = mine
                toolPause = TOOL_TICKS
                return false
            }
            world.dropItem(middle(world, place.chest).add(0.0, 1.0, 0.0), mine)
        }
        if (!mine.isUsable) {
            val name = mine.type.key.key.replace('_', ' ')
            val message = "The ${at.title} has put the $name back into ${place.name}: it is almost broken and too good to lose. Please repair it."
            at.says(text(message, NamedTextColor.YELLOW))
        }
        return true
    }

    /** A courier is to bring it a tool, or a better one. */
    protected var toolIsBrought = false
        private set

    /** What it does without a [tool], for the owner: "The miner has no pickaxe and digs by hand". */
    protected open val withoutTool: String get() = if (tool == Tool.PICKAXE) "digs by hand, which is slow" else "works by hand, which is slow"

    /** Whether it does anything at all without a [tool]. */
    protected open val worksByHand: Boolean get() = true

    /** Once, until it has had a tool. */
    private fun saysByHand(world: World, kind: Tool, owner: Player) {
        if (inUse != null || isByHand) return
        isByHand = true
        val where = at.stores.ownOf(world, at.building)?.name ?: "the hut"
        val one = if (kind == Tool.SHEARS) "some" else limitFor(kind).one
        val why = tooGood?.let { " $it." }.orEmpty()
        at.says(text("The ${at.title} has no ${kind.words} and $withoutTool.$why Put $one into $where.", NamedTextColor.YELLOW))
    }

    /** For the owner, while it works by hand: what it lacks. Null also when a courier brings one, and when nobody works here any more. */
    val lackingTool: Tool?
        get() = tool?.takeIf { isByHand && !toolIsBrought && hasPerson() && at.plugin.server.currentTick - lookedAt <= LOOK_TICKS }

    /** The tool in its hand was used once, for [what]. A plain one breaks in the end. */
    protected fun wear(what: Block) = wear(what.location)

    private fun wear(place: Location) {
        val before = inUse ?: return
        val lasting = at.whoIs()?.let { at.colonies.skills.toolsLastFor(it, bow = Tool.BOW.all.isTagged(before.type)) } ?: 1.0
        hands.wear(before.worn(at.colonies.skills.chance, lasting))
        if (hands.tool != null && inUse != null) return
        // Now it looks for another one.
        toolPause = 0
        shownOn = null
        if (hands.tool == null) place.world.playSound(place, Sound.ENTITY_ITEM_BREAK, 1f, 1f)
    }

    private fun showTool(body: Body) {
        if (shownOn === body && dressedIn == armour) return
        shownOn = body
        body.hold(inUse)
        if (dressedIn.isEmpty() && armour.isEmpty()) return
        dressedIn = armour
        body.wear(armour.mapValues { it.value.clone() })
    }

    // ---- Fighting

    /**
     * What it has on while it works, by the slots of a player's armour. They are copies: the real pieces stay where they are, for example in its
     * chest, and whoever says this wears them down there.
     */
    protected open val armour: Map<EquipmentSlot, ItemStack> get() = emptyMap()
    private var dressedIn: Map<EquipmentSlot, ItemStack> = emptyMap()

    /**
     * One look of a fight: it goes after [foe] and strikes it with what it has in its hand, or shoots it, when that is a bow and there are arrows
     * in the [hands]. The game counts the damage and calls its events. False: [foe] is dead, gone or none, see [isFoe]. It never gives up by
     * itself: whoever calls this sees to how far and for how long it goes after one that it cannot reach.
     */
    protected fun fight(foe: Mob): Boolean {
        if (!foe.isValid || foe.isDead || !isFoe(foe)) return false
        val body = person?.body?.takeIf { it.location?.world == foe.world && it.being != null }
        if (body == null) {
            isAt(foe.world, store(foe.world))
            return true
        }
        val being = body.being!!
        // Afterwards it sets off anew, wherever it was going to.
        way = null
        showTool(body)
        val bow = inUse?.takeIf { Tool.BOW.all.isTagged(it.type) && hands.count(Material.ARROW) > 0 }
        val away = being.location.distance(foe.location)
        when {
            !being.hasLineOfSight(foe) || away > if (bow == null) REACH else SHOT -> {
                body.walkTo(foe.location)
                pause = CHASE_TICKS
            }
            bow == null -> {
                body.workAt(foe.eyeLocation)
                val before = foe.health
                if (goesOnAfter { being.attack(foe) }) {
                    wear(being.location)
                    if (foe.health < before) hasHurt()
                }
                pause(STRIKE_TICKS)
            }
            else -> {
                if (body.walking) body.walkTo(being.location)
                body.lookAt(foe.eyeLocation)
                hands.take(Material.ARROW, 1)
                if (goesOnAfter { being.shoot(foe, bow) }) wear(being.location)
                pause(SHOOT_TICKS)
            }
        }
        return true
    }

    /** A blow of it has hurt a foe. An arrow does so later, and is not told here. */
    protected open fun hasHurt() = Unit

    // ---- Things

    /** Its own chest or what is used in its place, and it can be used. */
    protected open fun store(world: World): Store {
        val store = at.stores.of(world, at.building) ?: throw Waits("the colony has no finished Builder's Hut with a chest", told = true)
        store.whyNot?.let { throw Waits(it, told = true) }
        return store
    }

    /** Whether it is beside the chest of [store]. To take or to put something ask for one of its containers, see [Store.from] and [Store.into]. */
    protected fun isAt(world: World, store: Store): Boolean = isAt(world, store.chest, store.building)

    /** Whether it stands where it can work at [block] of [building], a chest or a table: inside, when that can be. */
    protected fun isAt(world: World, block: BlockPosition, building: Building): Boolean = goesTo(world, block, building) { from, body ->
        val entrances = at.entrances
        if (entrances != null) entrances.standFor(world, block, building, from, body)
        else world.placeFor(block, building.site, building.design!!, from)?.let { Stand(it, isInside = false) }
    }

    /** Brings everything in its [hands] to [store], from one container with room to the next. True: they are empty. */
    protected fun deliver(world: World, store: Store): Boolean {
        val types = hands.contents.keys.toList()
        if (types.isEmpty()) return true
        val place = store.into.find { types.any(it::hasRoom) } ?: throw full(store)
        if (!isAt(world, place)) return false
        swingAt(world, place.chest)
        types.forEach { hands.putInto(place, it) }
        if (hands.isEmpty) wentWell()
        return hands.isEmpty
    }

    /** For who finds no room in [store]. The owner need not do anything when a courier makes some. */
    protected fun full(store: Store, reason: String = "${store.name} is full", advice: String = "", brief: String = "no room") =
        if (store.isEmptied) Waits(reason, brief = "the courier makes room")
        else Waits(reason, told = true, advice = advice, brief = brief, todo = "Make room in $house")

    /** For who does nothing until a courier brings [what]. */
    protected fun awaits(what: String, ticks: Int = Waits.AGAIN) = Waits("the courier is bringing $what", ticks = ticks, brief = "waits for the courier")

    /** Gets [item] out of [store], from one container to the next, until there are [count] in its [hands]. True: it has them. */
    protected fun fetch(world: World, store: Store, item: String, count: Int): Boolean {
        val left = count - hands.count(plain(item).type)
        if (left <= 0) return true
        val name = manyOf(item)
        val isShort = store.count(item) < left
        if (isBrought(store, item, count) || isShort && at.stores.carrier.brings(at.building, item, left)) throw awaits(name)
        if (isShort) throw Waits("there ${if (areSeveral(item)) "are" else "is"} not enough $name in ${store.name}: $count needed", told = true, brief = "no $name", todo = "Put ${counted(left, item)} into $house")
        val place = store.placeWith(item) ?: return false
        if (!isAt(world, place)) return false
        swingAt(world, place.chest)
        hands.takeOutOf(place, item, minOf(left, place.count(item)))
        return hands.count(plain(item).type) >= count
    }

    /** Whether a courier brings it [count] of [item], which its own hut has not. Then it does something else, or waits, and asks again. */
    protected fun isBrought(store: Store, item: String, count: Int): Boolean =
        store.placeWith(item)?.building?.id != at.building.id && at.stores.carrier.brings(at.building, item, count)

    /**
     * Picks up what lies loose within [range] blocks of its building, is of its [trade], fits into [store] and belongs to nobody, see [LooseThings].
     * The nearest first. True: it is busy with that. An item is taken out of the world and is in the [hands] in the same moment.
     */
    protected fun gather(world: World, store: Store, range: Int): Boolean {
        if (prey == null && gatherPause > 0) return false
        val now = at.plugin.server.currentTick
        passedBy.values.removeIf { it <= now }
        val centre = middle(world, at.building.site.middle(at.building.design!!))
        fun mayTake(item: Item) = item.uniqueId !in passedBy && LooseThings.isLoose(item) && item.itemStack.type in trade &&
            at.colony.claim.containsBlock(at.building.corner.world, item.location.blockX, item.location.blockZ) && store.hasRoom(item.itemStack.type)
        fun lying(around: Location, away: Int) =
            world.getNearbyEntities(around, away.toDouble(), away.toDouble(), away.toDouble()) { it is Item && mayTake(it) }.map { it as Item }

        val from = person?.body?.location?.takeIf { it.world == world } ?: centre
        val item = (prey?.let(world::getEntity) as? Item)?.takeIf(::mayTake) ?: lying(centre, range).minByOrNull { it.location.distanceSquared(from) }
        prey = item?.uniqueId
        if (item == null) {
            gatherPause = GATHER_TICKS
            return false
        }
        val place = positionOf(item.location)
        val beside = (-1..1).flatMap { y -> (-1..1).flatMap { x -> (-1..1).map { z -> BlockPosition(place.world, place.x + x, place.y + y, place.z + z) } } }
            .sortedBy { abs(it.x - place.x) + abs(it.y - place.y) + abs(it.z - place.z) }
        val open = openWay(world, place) { beside.filter(world::canStandAt) }
        if (open.goesOn()) return true
        if (open.place == null) {
            passedBy[item.uniqueId] = now + PASSED_TICKS
            prey = null
            this.open = null
            return true
        }
        if (!isAt(world, place) { open.place }) return true
        this.open = null
        world.playSound(item.location, Sound.ENTITY_ITEM_PICKUP, 0.5f, 1f)
        lying(item.location, 2).forEach {
            val stack = it.itemStack
            it.remove()
            hands.add(stack.type, stack.amount, positionOf(it.location), inOneGo = true)
        }
        prey = null
        return true
    }

    /**
     * Breaks [block] in the name of [owner], who is asked by the game's event as for a block of his own. What it would have dropped for the tool
     * in the [hands], or for [instead], is in the [hands] then; nothing drops, and the tool wears. False: it is still there, because somebody
     * refuses it or because it holds things.
     */
    protected fun takeAway(block: Block, owner: Player, instead: ItemStack? = null): Boolean {
        val tool = inUse ?: instead
        if (block.getState(false) is Container) return false
        val before = block.blockData
        val drops = dropsOf(block, tool).filterNot { it.isEmpty }
        swingAt(block.world, BlockPosition(block.world.key.toString(), block.x, block.y, block.z))
        val event = BlockBreakEvent(block, owner).apply { isDropItems = false }
        if (!goesOnAfter { at.plugin.server.pluginManager.callEvent(event) }) return false
        if (event.isCancelled || block.blockData != before || block.getState(false) is Container) return false
        // Before the neighbours hear that it is gone: one of them may stop the plugin or unload the world, and that saves what is in the hands.
        val place = positionOf(block.location)
        hands.add(drops, place)
        try {
            block.type = Material.AIR
        } finally {
            if (block.blockData == before) drops.forEach { hands.take(it.type, it.amount, place) }
        }
        if (block.blockData == before) return false
        if (before.material.hardness > 0) wear(block)
        return true
    }

    /** What [block] would drop now for the tool that it works with. The game rolls the dice each time. */
    protected fun dropsOf(block: Block): List<ItemStack> = dropsOf(block, inUse)

    private fun dropsOf(block: Block, tool: ItemStack?) = (if (tool == null) block.drops else block.getDrops(tool)).toList()

    // ---- Walking

    /**
     * Looks for the first of [places], the best first, that can be walked to from its building. The same one as long as it is for the same [goal] and
     * somebody can stand at what it has found. Ask it whether it [OpenWay.goesOn].
     */
    protected fun openWay(world: World, goal: BlockPosition, places: () -> List<BlockPosition>): OpenWay {
        open?.let { (last, way) -> if (last == goal && way.place?.let(world::canStandAt) != false) return way }
        val design = at.building.design!!
        val way = OpenWay(world, places(), at.building.site.middle(design), maxOf(design.width, design.depth) / 2 + BESIDE)
        open = goal to way
        return way
    }

    /**
     * Brings it to the place for [goal] that [choose] finds, with the place where it is. True when it is there. Also when there is no place: then
     * it works from where it is.
     */
    protected fun isAt(world: World, goal: BlockPosition, choose: (BlockPosition?) -> BlockPosition?): Boolean =
        goesTo(world, goal, null) { from, _ -> choose(from)?.let { Stand(it, isInside = false) } }

    /** The same for a place that may be in [building]. Who does not get there on foot is not put there: it does its work from outside then. */
    private fun goesTo(world: World, goal: BlockPosition, building: Building?, choose: (BlockPosition?, Body?) -> Stand?): Boolean {
        val worker = person ?: (at.personOf() ?: throw Waits(NOBODY)).also {
            if (!it.work()) throw Waits("the other work has to be finished first")
            person = it
        }
        val here = worker.body?.location?.takeIf { it.world == world }
        var now = way
        if (now == null || this.goal != goal || !isStillGood(world, now.place)) {
            val stand = choose(here?.let(::positionOf), worker.body) ?: return true
            now = Way(middle(world, stand.place), mayBePut = !stand.isInside).also { way = it }
            this.goal = goal
            inside = building?.takeIf { stand.isInside }
            missing = 0
            bodies = 0
        }
        val body = worker.body
        if (body == null || here == null) {
            missing += LOOK_TICKS
            if (body != null) {
                if (missing > APPEAR) worker.vanish()
                return false
            }
            missing = 0
            if (now.place.orSafePlace() == null) {
                throw Waits("nobody can appear at the workplace, because ${now.place.harmBeside()?.describe()} is right beside it and there is no safe place nearby", told = true, ticks = Waits.SLOW)
            }
            if (bodies++ == BODIES || !worker.appear(now.place)) {
                throw Waits("nobody can be seen: the plugin Citizens is not running, or does not show the colonist", told = true, ticks = Waits.SLOW)
            }
            return false
        }
        missing = 0
        showTool(body)
        return when (now.look(body, LOOK_TICKS)) {
            Arrival.THERE -> true
            Arrival.ON_THE_WAY -> false
            Arrival.STUCK -> if (inside != null) fromOutside() else throw Waits(now.whyNot ?: "the ${at.title} can neither walk nor be moved. Please tell an administrator", told = true, ticks = Waits.SLOW)
        }
    }

    private fun isStillGood(world: World, place: Location) =
        inside?.let { at.entrances!!.isStillGood(world, positionOf(place), it) } ?: world.canStandAt(positionOf(place))

    /** Whether it is on its way to something in its own building, or there. */
    protected val worksInside: Boolean get() = inside?.id == at.building.id

    /** At the next look it chooses a place outside. */
    private fun fromOutside(): Boolean {
        at.entrances!!.hasFailed(inside!!)
        way = null
        inside = null
        return false
    }

    private fun positionOf(place: Location) = BlockPosition(place.world.key.toString(), place.blockX, place.blockY, place.blockZ)

    private fun middle(world: World, place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)

    private companion object {
        // In ticks.
        const val TOLD_TICKS = 20 * 60
        const val APPEAR = 40
        const val SWING_TICKS = 6
        const val TOOL_TICKS = 100
        const val GATHER_TICKS = 100
        const val PASSED_TICKS = 20 * 300

        const val BODIES = 3

        /** The game lets a sword strike with all its force after 12.5 ticks, and a bow is drawn after 20. */
        const val STRIKE_TICKS = 14
        const val SHOOT_TICKS = 30
        const val CHASE_TICKS = 6

        // In blocks.
        const val REACH = 2.8
        const val SHOT = 16.0

        /** So near to its building a way begins. */
        const val BESIDE = 3
    }
}
