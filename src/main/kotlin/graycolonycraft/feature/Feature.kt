package graycolonycraft.feature

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Builds
import graycolonycraft.building.Hands
import graycolonycraft.building.Site
import graycolonycraft.building.Store
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.Workplace
import graycolonycraft.building.hasLoaded
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Right
import graycolonycraft.colony.runnerOf
import graycolonycraft.home.Doors
import graycolonycraft.home.Entrances
import graycolonycraft.life.Leaves
import graycolonycraft.npc.ChunkHolds
import graycolonycraft.npc.Population
import graycolonycraft.placing.LookOnly
import graycolonycraft.skill.TOP_LEVEL
import graycolonycraft.skill.hasLimit
import graycolonycraft.skill.tierOf
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.RecipeChoice
import org.bukkit.plugin.Plugin
import java.util.UUID

/** One part of the game, in a package of its own. This is what is known of it before the plugin runs; [start] sets it going. */
internal interface Feature {
    /** Every level is one design; those with the same name are one building. */
    val designs: List<Blueprint> get() = emptyList()

    /** Asked while a server runs, because the game's own lists of materials are there only then. */
    fun recipes(): List<CoreRecipe> = emptyList()

    val workplaces: List<Workplace> get() = emptyList()

    /** How many buildings of a type a colony may have. Those that are not in here: one. */
    val most: Map<String, Int> get() = emptyMap()

    /** Once at the start of the plugin, when the colonies are loaded. Null: nothing of it goes on by itself. */
    fun start(shared: Shared): Running? = null
}

/** What somebody carries, to be read: kinds and numbers, and never the things themselves. The [tool] is the one that it works with or brings somewhere. */
internal class Carried(val goods: Map<Material, Int>, val tool: Material? = null) {
    constructor(hands: Hands) : this(hands.contents.toMap(), hands.tool?.type)
}

/** The block that [design] starts with is made of an ordinary one with eight of [around]. */
internal class CoreRecipe(val design: Blueprint, val around: RecipeChoice)

/** A feature while the plugin runs. Server thread only. */
internal interface Running {
    val activities: List<Activity> get() = emptyList()

    /** What goes on in a finished [building], or what it waits for. Null: it is not one of this feature. */
    fun stateOf(building: Building): String? = null

    /** What is used where [building] has its [own] store. */
    fun storeFor(building: Building, own: Store): Store = own

    /** Lines for the owner in /colony info. */
    fun info(colony: Colony): List<String> = emptyList()

    /** Lines for the owner below a colonist in the menu of the Town Hall. */
    fun about(colonist: Colonist): List<String> = emptyList()

    /** Pictures in the menu of the Town Hall. */
    fun menu(colony: Colony): List<MenuEntry> = emptyList()

    /** Pictures for one [building] alone: what the owner can see and change there. The pages of the Town Hall show the same ones. */
    fun menuOf(building: Building): List<MenuEntry> = emptyList()

    /** What comes after [menuOf] on the page that this [viewer] sees, and is about himself. */
    fun menuFor(building: Building, viewer: Player): List<MenuEntry> = emptyList()

    /** What [who] does just now. Null: it does not work in this feature. */
    fun workOf(who: Colonist): WorkNow? = null

    /** What waits for the owner besides the workers, who say it in [workOf]. The most urgent first. */
    fun calls(colony: Colony): List<Call> = emptyList()

    /** Those of the [calls] that are about [building]. */
    fun callsOf(building: Building): List<Call> = emptyList()

    /** From now on nobody holds the land of [colony] loaded any more, see [StayLoaded]: it pauses, unless a player is near. */
    fun letGo(colony: Colony) = Unit

    /** What is missing here. */
    fun requests(colony: Colony): List<Request> = emptyList()

    /** What the owner can do so that somebody here makes what [request] asks for, as in "Nobody has taught the Sawmill oak stairs". Null: nothing. */
    fun hintFor(colony: Colony, request: Request): Hint? = null

    /**
     * [who] goes to meet danger now: it does not hide, sleep or run away. Asked every second for each colonist: be quick, change nothing, and
     * do not throw.
     */
    fun onDuty(who: Colonist): Boolean = false

    /** [who] fights or saves itself now, so that nobody may hold it, see [graycolonycraft.building.Person.isHeld]. Be quick and change nothing. */
    fun isAlert(who: Colonist): Boolean = false

    /** What [who] has in its hands or pockets for this feature. Null: nothing of this feature. */
    fun carriedBy(who: Colonist): Carried? = null

    /** How many of [item] stay in the chests of [building] when somebody fetches its goods, see [Goods]. */
    fun keeps(building: Building, item: Material): Int = 0

    /**
     * What [building] should have at hand and how much of it is lacking there, before its worker misses it: a courier brings that in his spare time.
     * [there] says how many of something lie in its chests. Never ask for more than it [keeps], or it is carried away again.
     */
    fun runsShortOf(building: Building, there: (Material) -> Int): Map<Material, Int> = emptyMap()

    /** Whether [tool] stays in the chests of [building] for whoever works there. */
    fun keepsTool(building: Building, tool: ItemStack): Boolean = false

    /** Whether [tool] lies in [building] for others, because it was made there. Without this no weapon leaves a hut. */
    fun givesTool(building: Building, tool: ItemStack): Boolean = false

    /**
     * [who] is dead and gone in a moment; it still has its job. The answer is what it had in its hands, which it has no more. Whoever does the
     * work next begins with empty hands. Null: it does not work here.
     */
    fun lost(who: Colonist): Hands? = null

    /** The owner sends [who] to another place in a moment; it still has its job. Whoever works with it lets go of it, and its things stay for the next one. */
    fun handsOver(who: Colonist) = Unit

    /**
     * A building has another place from this tick on: it was as [before] and is as [now], with the same id. Whoever goes by its old place forgets that, and nobody in
     * its colony walks on to a chest there. What lies in the old chests goes over right after this. It can come again after a start, and then changes nothing.
     */
    fun hasMoved(before: Building, now: Building) = Unit

    /** The tools in the hands of its workers are in the data of the world after this, saved when one has come or gone. It does not throw, see [ToolCopies]. */
    fun keepTools() = Unit

    /** The plugin stops. */
    fun close() = Unit

    /** What the owner reads when [building], which nobody has to build, was put down. Null: it is not one of this feature. */
    fun welcome(building: Building): String? = null

    /** What the owner should know before [blueprint] is built at [site]. It refuses nothing. */
    fun warning(world: World, site: Site, blueprint: Blueprint, colony: Colony): String? = null

    /** What [colony] gets by a building of this [design] at [site] beside the building itself, also when it goes up to that from a lower level. */
    fun promise(site: Site, design: Blueprint, colony: Colony): String? = null
}

/** What every feature works with. */
internal class Shared(
    val plugin: Plugin,
    val colonies: ColonyService,
    val builds: Builds,
    val stores: Stores,
    val people: Population,
    private val all: () -> List<Running>,
    private val openMenu: (Player, LookOnly) -> Unit,
) {
    /** Of all features. Not yet complete while they are started. */
    val running: List<Running> get() = all()

    val alarm = Alarm(plugin.server::getCurrentTick)
    val goods = Goods(this)
    val wanted = Wanted(this)
    val minimum = Minimum(this)
    val leaves = Leaves(plugin.server::getCurrentTick)

    /** The plugin puts the one in here that the bodies of the colonists use: two would take the tickets of each other away. */
    var holds = ChunkHolds(plugin)

    /** One for all, so that no feature shuts a door that a colonist of another one still goes through. */
    val doors = Doors()

    /** One for all too: how they get into a building, and where they stand there. */
    val entrances = Entrances(plugin, colonies, doors)

    init {
        people.onDuty = { who -> running.any { it.onDuty(who) } }
    }

    /** The buildings whose worker has its things in its hands, by their ids. What the data of the world has of them is a copy of its tool. */
    val atWork: MutableSet<UUID> = HashSet()

    /** Shows [menu], and closes it when the plugin stops. */
    fun open(player: Player, menu: LookOnly) = openMenu(player, menu)
}

/**
 * A [picture] in a menu. [click] runs when somebody clicks on it who has this [right] in the colony, one tick later; then the menu is drawn again unless another is
 * open.
 */
internal class MenuEntry(val picture: ItemStack, val right: Right = Right.MANAGE, val click: ((Player) -> Unit)? = null)

/**
 * [who], a building or a colonist, lacks [count] of [item], a name as in [Store.count]. [to] is where somebody can bring it; null: nowhere. With a
 * [kind] any tool of it will do, [item] is only the plainest one, and no courier brings it for this: who lacks a tool waits for that by himself. With
 * [usesUp] something else is made out of it, so that it gets only what nobody else needs, see [Goods.free]. Who asks for a tool may use those that are
 * allowed at [level], see [graycolonycraft.skill.ToolLimit].
 */
internal class Request(
    val item: String,
    val count: Int,
    val who: String,
    val to: Building? = null,
    val kind: Tool? = null,
    val usesUp: Boolean = false,
    /** Else it is for a building under construction. Only [Wanted] says so. */
    val isOfFeature: Boolean = true,
    /** It is for a building that a builder is at. */
    val isFirst: Boolean = false,
    val level: Int = TOP_LEVEL,
    /** It is for the [Minimum] stock, or for who makes something for that. It comes after all else, and the owner need not see to it. */
    val isForStore: Boolean = false,
    /** The owner has ordered it for himself. It comes after all that the colony needs, but before the minimum stock, and nobody has to see to it. */
    val isWish: Boolean = false,
) {
    /** Somebody in the colony needs it. */
    val isNeeded: Boolean get() = !isForStore && !isWish

    /** What two requests have alike that one and the same thing can fulfil. */
    val what: String get() = when {
        // Who makes something for the store has to leave more to others, so the two are never one task.
        isForStore -> "$item for the store"
        kind == null -> item
        kind.hasLimit && tierOf(level) < tierOf(TOP_LEVEL) -> "${kind.name} for ${tierOf(level)}"
        else -> kind.name
    }

    fun with(count: Int) = if (count == this.count) this else Request(item, count, who, to, kind, usesUp, isOfFeature, isFirst, level, isForStore, isWish)
}

/** Why nobody makes what is missing although somebody could, in a whole sentence for the owner. [click] is what a click on it does. */
internal class Hint(val words: String, val click: ((Player) -> Unit)? = null)

/**
 * What a worker does: its [state] as in "the farmer harvests", the [tool] in its hands, and what it needs from the owner. [brief] says a long state in
 * one line of a sign. [kind] is what tool its work takes, and [tooGood] says of a better one that is there why it does not use that.
 */
internal class WorkNow(
    val state: String,
    val tool: ItemStack? = null,
    val needs: Call? = null,
    val brief: String? = null,
    val kind: Tool? = null,
    val tooGood: String? = null,
)

/**
 * Something that the owner has to see to: [words] say in whole sentences what the matter is, [todo] what he should do about it, in a few words and
 * without a full stop, and [brief] is short enough for one line of a sign, as in "Farmer: no seeds". Without [stops] the work goes on meanwhile, or
 * by itself later. [over] is the news when the matter is settled; without it they name the matter.
 */
internal class Call(val brief: String, val words: String, val todo: String? = null, val stops: Boolean = true, val over: String? = null)

/**
 * Why nobody can work in [building] of [colony] now, whatever there is to do: its owner and his officers are away, or nobody is near. Null: work goes on. This is the
 * one place that decides it.
 */
internal fun Server.whyPaused(colonies: ColonyService, colony: Colony, building: Building): String? {
    if (colonies.runnerOf(colony, this) == null) return "you are not on the server"
    val world = worlds.find { it.key.toString() == building.corner.world } ?: return "the world of the hut is not loaded"
    return if (building.design?.let { world.hasLoaded(building.site, it) } == false) "the hut is not loaded, because nobody is near" else null
}

/** By which a colony knows that there is danger. While it is on, everybody goes inside who is not [Running.onDuty]. Not stored. */
internal class Alarm(private val now: () -> Int) {
    /** By the id of the colony. */
    private val until = HashMap<UUID, Int>()

    /** It is on for so many [ticks] from now. Raise it again for as long as the danger is there; it ends by itself. */
    fun raise(colony: Colony, ticks: Int = 200) {
        until[colony.id] = now() + ticks
    }

    fun isOn(colony: Colony): Boolean = until[colony.id]?.let { now() < it } == true
}
