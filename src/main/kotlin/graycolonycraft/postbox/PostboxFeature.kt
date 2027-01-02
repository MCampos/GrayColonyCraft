package graycolonycraft.postbox

import graycolonycraft.board.Entry
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.blockAt
import graycolonycraft.building.some
import graycolonycraft.colony.Colony
import graycolonycraft.colony.StoreResult
import graycolonycraft.colony.tell
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.food.worldOf
import graycolonycraft.hutsign.HasOwnPage
import graycolonycraft.protection.keepsOut
import graycolonycraft.warehouse.warehousesOf
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.RecipeChoice
import java.util.UUID

/** The type of the building. The database and the items in the world hold it: never change it. */
internal const val POSTBOX = "postbox"

/** One barrel. */
internal val POSTBOX_DESIGN =
    Blueprint(POSTBOX, listOf(listOf("B")), mapOf('B' to Piece(Part("barrel", mapOf("facing" to "up")))), title = "Postbox", core = 'B', isOwnersBox = true)

/** A box into which the couriers bring what its owner orders out of the store. Nobody works there. */
internal object PostboxFeature : Feature {
    override val designs = listOf(POSTBOX_DESIGN)
    override val most = mapOf(POSTBOX to 4)

    override fun recipes() = listOf(CoreRecipe(POSTBOX_DESIGN, RecipeChoice.MaterialChoice(Material.STICK)))

    override fun start(shared: Shared): Running = Postboxes(shared)
}

/** The boxes of all colonies. What lies in them is never looked at while nothing is ordered. It loads no chunk. Server thread only. */
internal class Postboxes(private val shared: Shared) : Running, Listener, HasOwnPage {
    private val plugin = shared.plugin
    private val colonies = shared.colonies
    private val page = PostboxPage(shared)

    /** The ids of the boxes whose removal is on its way to the storage. */
    private val leaving = HashSet<UUID>()

    /** The ids of those whose barrel was not there at the last look. */
    private val missed = HashSet<UUID>()

    init {
        plugin.server.pluginManager.registerEvents(this, plugin)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::look), LOOK_TICKS, LOOK_TICKS)
    }

    private fun boxesOf(colony: Colony): List<Building> = colonies.buildingsOf(colony).filter { it.type == POSTBOX && it.isInUse }

    /** One for each kind and box: whoever brings or makes something need not know of single orders. */
    override fun requests(colony: Colony): List<Request> = boxesOf(colony).filter { it.id !in leaving }.flatMap { box ->
        colonies.orderedIn(box).map { (type, count) -> Request(type.item, count, "the ${shared.builds.title(box)}", box, isWish = true) }
    }

    override fun welcome(building: Building): String? =
        if (building.type == POSTBOX) "Right-click its sign to order things. If it has no sign, sneak and right-click the barrel with empty hands." else null

    // ---- It goes

    /** A box is no more than its barrel: when that is gone, so is the box. Seldom, and only the kind of block is asked for. */
    private fun look() {
        for (colony in colonies.all()) {
            val world = shared.worldOf(colony) ?: continue
            for (box in boxesOf(colony)) {
                val place = shared.builds.coreOf(box) ?: continue
                if (!world.isChunkLoaded(place.x shr 4, place.z shr 4)) continue
                if (world.blockAt(place).type == Material.BARREL) missed -= box.id
                // Twice, or a box that was broken a moment ago would be told of twice.
                else if (!missed.add(box.id)) end(colony, box)
            }
        }
    }

    private fun end(colony: Colony, box: Building) {
        if (!leaving.add(box.id)) return
        val open = colonies.ordersIn(box).size
        val title = shared.builds.title(box)
        colonies.remove(box) { result ->
            leaving -= box.id
            missed -= box.id
            // Else it is tried again at a later look.
            if (result != StoreResult.STORED) return@remove
            shared.worldOf(colony)?.let { forgetOrders(it, box) }
            plugin.logger.info("The $title ${box.id} of the colony ${colony.id} is gone, with $open open orders")
            val orders = if (open == 0) "" else " ${some(open, "open order")} ${if (open == 1) "has" else "have"} ended. What was on the way goes back to a Warehouse."
            colonies.tell(colony, plugin.server, text("Your $title is gone.$orders", NamedTextColor.YELLOW))
        }
    }

    /** Who may not break it was refused before. What lies in it drops as from every barrel. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: BlockBreakEvent) {
        if (event.block.type != Material.BARREL) return
        val box = shared.builds.withCore(event.block)?.takeIf { it.type == POSTBOX } ?: return
        end(shared.builds.colonyOf(box), box)
    }

    // ---- Its sign and its page

    override fun signOf(building: Building): List<Entry>? {
        if (building.type != POSTBOX) return null
        val colony = shared.builds.colonyOf(building)
        val open = colonies.ordersIn(building).size
        val what = when {
            open == 0 -> Entry("Order here")
            colonies.warehousesOf(colony).isEmpty() -> Entry("No Warehouse")
            !shared.goods.isCarried(colony) -> Entry("No courier")
            shared.goods.onTheWay(colony).any { it.to.id == building.id } -> Entry("On the way")
            else -> Entry("Waiting")
        }
        return listOf(Entry(if (open == 0) "No orders" else some(open, "order")), what)
    }

    override fun open(player: Player, colony: Colony, building: Building) = page.open(player, colony, building)

    /**
     * Who sneaks and has nothing in his hands gets the page from the barrel too, for a box that has no room for a sign. Before the listeners that guard the land:
     * everybody may look.
     */
    @EventHandler(priority = EventPriority.NORMAL)
    fun on(event: PlayerInteractEvent) {
        val block = event.clickedBlock ?: return
        if (event.action != Action.RIGHT_CLICK_BLOCK || block.type != Material.BARREL) return
        val hands = event.player.inventory
        if (!event.player.isSneaking || !hands.itemInMainHand.isEmpty || !hands.itemInOffHand.isEmpty) return
        if (event.useInteractedBlock() == Event.Result.DENY) return
        val box = shared.builds.withCore(block)?.takeIf { it.type == POSTBOX } ?: return
        val colony = shared.builds.colonyOf(box)
        if (colonies.keepsOut(event.player, colony)) return
        event.isCancelled = true
        if (event.hand == EquipmentSlot.HAND) open(event.player, colony, box)
    }

    private companion object {
        /** 5 seconds. */
        const val LOOK_TICKS = 100L
    }
}
