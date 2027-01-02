package graycolonycraft.placing

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.Builds
import graycolonycraft.building.Groundwork
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.jobsOf
import graycolonycraft.building.whyNoCore
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.CreateResult
import graycolonycraft.colony.Right
import graycolonycraft.command.BuildCommand
import graycolonycraft.command.CreateCommand
import graycolonycraft.command.NO_COLONY
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.describe
import graycolonycraft.command.explain
import graycolonycraft.command.refuse
import graycolonycraft.feature.Running
import graycolonycraft.mine.workingLevel
import graycolonycraft.move.PicksPlace
import graycolonycraft.move.levelIn
import io.papermc.paper.event.server.ServerResourcesReloadedEvent
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.plugin.Plugin
import java.util.UUID

/** An outline that nobody uses goes away after 5 minutes. */
private const val OUTLINE_TICKS = 5 * 60 * 20L

private const val NOT_ALLOWED = "You do not have permission to build (${BuildCommand.PERMISSION})."
private const val MAY_NOT_FOUND = "You do not have permission to found a colony (${CreateCommand.PERMISSION})."
private const val TAKES_DOWN = "It fits, but something that may be yours will be taken down. Use it again to see what"
private const val NOTHING_TAKEN = "Nothing was taken from you."

/**
 * From a building block in the hand to a building: the outline, its menu, the order, and the list of what it needs. Placing a Town
 * Hall founds the colony of a player who has none. Also the menu of the Town Hall.
 * One outline for each player at most, and its menu is only ever open while it is there. [colonies] and [builds] are null
 * while the colony database cannot be used. The [features] are those that run just now.
 */
internal class Placing(
    private val plugin: Plugin,
    private val colonies: ColonyService?,
    private val builds: Builds?,
    private val features: () -> List<Running> = { emptyList() },
) : Listener {
    private val outlines = mutableMapOf<UUID, Outline>()
    private val ghosts = colonies?.let { Ghosts(plugin, it) }

    /** The last list or Town Hall menu that each player has opened, for [close]. */
    private val lists = mutableMapOf<UUID, LookOnly>()

    /** The menus whose click is dealt with in the next tick. */
    private val used = mutableSetOf<Clickable>()

    /** Whose colony is on its way to the storage. */
    private val founding = mutableSetOf<UUID>()

    @EventHandler
    fun on(event: PlayerJoinEvent) = BuildingItem.showRecipes(event.player)

    /** `/minecraft:reload` forgets every recipe of a plugin. */
    @EventHandler
    fun on(event: ServerResourcesReloadedEvent) {
        BuildingItem.addRecipes(plugin.server)
        plugin.server.onlinePlayers.forEach(BuildingItem::showRecipes)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun on(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_BLOCK && event.action != Action.RIGHT_CLICK_AIR) return
        if (event.action == Action.RIGHT_CLICK_BLOCK && (asksForMenu(event) || asksForList(event))) return
        val blueprint = BuildingItem.blueprintOf(event.item) ?: return movesTo(event)
        // Another plugin does not want it here. Then the game does not place it either.
        if (event.useItemInHand() == Event.Result.DENY) return
        event.isCancelled = true
        use(event.player, blueprint, event.clickedBlock?.let { if (it.isReplaceable) it else it.getRelative(event.blockFace) })
    }

    /**
     * Using the lectern of a Town Hall opens its menu, for anybody. The game never hears of it, so no book gets on it. Who sneaks with
     * something in the hand uses that beside it, as everywhere. True: the click is dealt with.
     */
    private fun asksForMenu(event: PlayerInteractEvent): Boolean {
        val player = event.player
        val block = event.clickedBlock!!
        if (block.type != Material.LECTERN) return false
        val building = builds?.withCore(block)
        if (building == null && BuildingItem.blueprintOf(block) == null) return false
        if (player.isSneaking && !player.inventory.itemInMainHand.isEmpty) return false
        // Another plugin does not want the lectern to be used.
        if (event.useInteractedBlock() == Event.Result.DENY) return false
        event.isCancelled = true
        if (event.hand != EquipmentSlot.HAND) return true
        if (builds == null) {
            player.refuse(SWITCHED_OFF)
        } else if (building == null) {
            player.refuse("Nothing is built here. Break the lectern to get the Town Hall back.")
        } else {
            open(player, ColonyMenu(plugin.server, colonies!!, builds, features, builds.colonyOf(building), block.world))
        }
        return true
    }

    /** Shows [menu], and closes it when the plugin stops. */
    fun open(player: Player, menu: LookOnly) {
        lists[player.uniqueId] = menu
        player.openInventory(menu.inventory)
    }

    /**
     * Sneaking with an empty hand on the chest that pays for a building that goes up opens the list instead of the chest. True: the click
     * is dealt with. The game sends one for each hand, and the other one may hold something that must not go down here.
     */
    private fun asksForList(event: PlayerInteractEvent): Boolean {
        val player = event.player
        if (!player.isSneaking || !player.inventory.itemInMainHand.isEmpty) return false
        // Another plugin does not want the chest to be used.
        if (event.useInteractedBlock() == Event.Result.DENY) return false
        val block = event.clickedBlock!!
        val building = builds?.paidFrom(block) ?: return false
        val needs = builds.needs(block.world, building)
        // Every step stands, and the job is about to see it.
        if (needs?.isEmpty() == true) return false
        event.isCancelled = true
        if (event.hand != EquipmentSlot.HAND) return true
        if (needs == null) {
            player.refuse("The place of the ${builds.title(building)} is not loaded yet. Please try again.")
            return true
        }
        open(player, MaterialList(plugin.server, builds.title(building), needs))
        return true
    }

    private fun picks(): PicksPlace? = features().firstNotNullOfOrNull { it as? PicksPlace }

    /** Somebody has chosen to move a building, and shows with an empty hand where to. Doors and chests open as always, unless he sneaks. */
    private fun movesTo(event: PlayerInteractEvent) {
        val player = event.player
        if (event.action != Action.RIGHT_CLICK_BLOCK || !player.inventory.itemInMainHand.isEmpty) return
        val building = picks()?.pickedBy(player) ?: return
        val block = event.clickedBlock!!
        @Suppress("DEPRECATION") // The game has no other word for it.
        if (block.type.isInteractable && !player.isSneaking || event.useInteractedBlock() == Event.Result.DENY) return
        val design = Blueprints.of(building.type, 1, building.style) ?: Blueprints.toOrder(building.type, building.style) ?: return
        event.isCancelled = true
        if (event.hand != EquipmentSlot.HAND) return
        use(player, design, if (block.isReplaceable) block else block.getRelative(event.blockFace), building)
    }

    /** Also hears of an armour stand. Without this a donkey would take the item as a chest to carry. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun on(event: PlayerInteractEntityEvent) {
        val blueprint = BuildingItem.blueprintOf(event.player.inventory.getItem(event.hand)) ?: return
        event.isCancelled = true
        use(event.player, blueprint, null)
    }

    /** [block] is where the game would put the item. Null: it was not used on a block. Without an item it is [moves] that is to stand there. */
    private fun use(player: Player, blueprint: Blueprint, block: Block?, moves: Building? = null) {
        if (builds == null) return player.refuse(SWITCHED_OFF)
        if (!player.hasPermission(BuildCommand.PERMISSION)) return player.refuse(NOT_ALLOWED)
        if (!canPlace(player)) return
        val place = block?.let { BlockPosition(it.world.key.toString(), it.x, it.y, it.z) }
        val old = outlines[player.uniqueId]?.takeIf { it.blueprint.name == blueprint.name && it.moves?.id == moves?.id }
        if (old != null && place != null && player.isSneaking) {
            old.moveTo(place)
            restartTimer(old)
            val colony = colonyFor(old)
            val (refusal, ground) = look(old, colony)
            val warning = if (refusal == null) warning(old, colony) ?: ground.warning?.let { TAKES_DOWN } else null
            return player.sendActionBar(
                when {
                    refusal != null -> text(refusal, NamedTextColor.RED)
                    warning != null -> text(warning, NamedTextColor.YELLOW)
                    else -> text("The ${blueprint.title} fits here", NamedTextColor.GREEN)
                },
            )
        }
        val outline = old ?: run {
            if (place == null) return player.sendActionBar(text("Use the ${blueprint.title} on the ground", NamedTextColor.YELLOW))
            end(player)
            val first = if (moves != null) blueprint else Blueprints.toOrder(blueprint.name, defaultStyle(player, place)) ?: blueprint
            Outline(plugin, player, first, place, moves).also {
                it.rises = moves != null && picks()?.rises(moves) == true
                outlines[player.uniqueId] = it
            }
        }
        outline.drawIfGone()
        restartTimer(outline)
        fillMenu(outline)
        player.openInventory(outline.inventory)
    }

    /** The style of the colony that builds at [place], which is the first to be picked. */
    private fun defaultStyle(player: Player, place: BlockPosition): String = colonies!!.meantBy(player.uniqueId, Right.BUILD, place)?.let(colonies::styleOf) ?: Blueprint.STYLE

    private fun defaultStyle(outline: Outline) = defaultStyle(outline.player, placeOf(outline))

    /** Where its block is to stand: that decides whose land it is for. */
    private fun placeOf(outline: Outline): BlockPosition = outline.site.run { outline.blueprint.core?.let { at(it.cell) } ?: corner }

    /** The game lets nobody else place a block. */
    private fun canPlace(player: Player) = player.gameMode == GameMode.SURVIVAL || player.gameMode == GameMode.CREATIVE

    /** Why [player] cannot build anything now. It may have changed since the outline appeared. */
    private fun whyNot(player: Player): String? = when {
        !player.hasPermission(BuildCommand.PERMISSION) -> NOT_ALLOWED
        !canPlace(player) -> "You cannot build in this game mode."
        else -> null
    }

    /**
     * The colony on whose land the outline is, when the player may build there, else his own, or the one that begins with this Town Hall. What moves stays in its
     * colony. Null when there is none, and another building needs one.
     */
    private fun colonyFor(outline: Outline): Colony? {
        val player = outline.player
        outline.moves?.let { return colonies!!.where(player.uniqueId, Right.BUILD, it.colony) }
        colonies!!.meantBy(player.uniqueId, Right.BUILD, placeOf(outline))?.let { return it }
        if (outline.blueprint.name != Blueprints.TOWN_HALL.name) return null
        return colonies.plan(player.uniqueId, player.name, outline.site.at(outline.blueprint.core!!.cell))
    }

    private fun isFounded(colony: Colony) = colonies!!.all().any { it.id == colony.id }

    /** Why the building cannot be there, or what has to be done to the ground first. */
    private fun look(outline: Outline, colony: Colony?): Pair<String?, Groundwork> {
        val refusal = if (colony == null) NO_COLONY else if (isFounded(colony)) null else whyNotFound(outline.player, colony)
        if (refusal != null) return refusal to Groundwork()
        return builds!!.look(outline.player.world, outline.site, outline.blueprint, colony!!, outline.moves)
    }

    private fun whyNotFound(player: Player, colony: Colony): String? {
        if (!player.hasPermission(CreateCommand.PERMISSION)) return MAY_NOT_FOUND
        if (colony.owner in founding) return "Your colony is being founded. Please wait a moment."
        return colonies!!.refusalFor(colony)?.explain()
    }

    private fun fillMenu(outline: Outline) {
        val colony = colonyFor(outline)
        val (refusal, ground) = look(outline, colony)
        val warning = if (refusal == null) warning(outline, colony) else null
        outline.stays = colonies!!.seesOutlines(outline.player.uniqueId)
        outline.offer = outline.moves?.let { picks()?.offer(it, outline.blueprint) }
        outline.fillMenu(refusal, defaultStyle(outline), colony?.takeUnless(::isFounded)?.name, warning, ground.takeIf { refusal == null }, colony?.let { builds!!.hasHut(it) } == true, promise(outline, colony))
    }

    /** What moves gets to its old level again. */
    private fun promise(outline: Outline, colony: Colony?): String? {
        val (design, moves) = outline.blueprint to outline.moves
        val last = moves?.let { Blueprints.of(it.type, levelIn(it.type, design.style, it.workingLevel), design.style) } ?: design
        return colony?.let { features().firstNotNullOfOrNull { it.promise(outline.site, last, colony) } }
    }

    private fun warning(outline: Outline, colony: Colony?): String? =
        colony?.let { features().firstNotNullOfOrNull { it.warning(outline.player.world, outline.site, outline.blueprint, colony) } }

    private fun restartTimer(outline: Outline) {
        outline.timer?.cancel()
        outline.timer = plugin.server.scheduler.runTaskLater(plugin, Runnable { end(outline.player) }, OUTLINE_TICKS)
    }

    // Nothing ever moves while a menu is open, in the player's own inventory neither.

    @EventHandler(priority = EventPriority.LOWEST)
    fun on(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is LookOnly) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun on(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? LookOnly ?: return
        event.isCancelled = true
        if (event.click != ClickType.LEFT && event.click != ClickType.RIGHT) return
        if (holder is Clickable) return clicked(event.whoClicked as Player, holder) {
            if (event.rawSlot < event.view.topInventory.size) holder.at(event.rawSlot)?.let { it to holder.rightAt(event.rawSlot) }
            else event.clickedInventory?.getItem(event.slot)?.takeUnless { it.isEmpty }?.let { holder.atOwn(it.clone()) }?.let { it to Right.MANAGE }
        }
        val outline = holder as? Outline ?: return
        if (outline.clicked) return
        val button = event.rawSlot
        if (button !in listOf(Outline.TURN_LEFT, Outline.TURN_RIGHT, Outline.SWITCH, Outline.RISE, Outline.CONFIRM, Outline.CANCEL) && outline.styleAt(button) == null) return
        outline.clicked = true
        // Inside this event no inventory may be opened, closed or changed.
        plugin.server.scheduler.runTask(
            plugin,
            Runnable {
                outline.clicked = false
                if (outlines[outline.player.uniqueId] === outline) press(outline, button)
            },
        )
    }

    /** Once for each menu that is drawn: it is drawn again after the click. */
    private fun clicked(player: Player, menu: Clickable, what: () -> Pair<(Player) -> Unit, Right>?) {
        val (work, right) = what() ?: return
        fun may() = colonies!!.friends.may(player.uniqueId, right, menu.colony)
        if (!may()) return
        if (!used.add(menu)) return
        plugin.server.scheduler.runTask(
            plugin,
            Runnable {
                used -= menu
                // It was closed meanwhile, for example because the player has died.
                if (!isOpen(player, menu)) return@Runnable
                // His rank may be another one since the click.
                if (!may()) return@Runnable player.refuse("You may no longer do this in \"${menu.colony.name}\".")
                work(player)
                if (isOpen(player, menu)) open(player, menu.again())
            },
        )
    }

    private fun isOpen(player: Player, menu: LookOnly) = player.openInventory.topInventory.holder === menu

    private fun press(outline: Outline, button: Int) {
        when (button) {
            Outline.CONFIRM -> return confirm(outline)
            Outline.CANCEL -> return end(outline.player)
            Outline.TURN_LEFT -> outline.turn(Side.LEFT)
            Outline.TURN_RIGHT -> outline.turn(Side.RIGHT)
            Outline.RISE -> outline.rises = !outline.rises
            Outline.SWITCH -> colonies!!.switchOutlines(outline.player)
            else -> outline.styleAt(button)?.let(outline::pick)
        }
        restartTimer(outline)
        fillMenu(outline)
    }

    private fun confirm(outline: Outline) {
        val player = outline.player
        val colony = colonyFor(outline)
        val refusal = whyNot(player) ?: when {
            colony == null -> NO_COLONY
            isFounded(colony) -> place(player, colony, outline.blueprint, outline.site, outline.ground, outline.moves, outline.offer?.upTo?.takeIf { outline.rises })
            // All that can be known before, so that no colony is founded for nothing.
            else -> (look(outline, colony).first ?: player.world.whyNoCore(outline.site, outline.blueprint, player))
                .also { if (it == null) found(colony, outline.blueprint, outline.site, outline.ground) }
        }
        // It may still be refused later, when it cannot be stored. The outline goes all the same.
        if (refusal == null) return end(player)
        player.refuse(refusal)
        outline.fillMenu(refusal, defaultStyle(outline))
    }

    /**
     * Puts the block down and orders the building. The answer is why not, and then nothing has changed. After null the player may
     * still read later that the order could not be stored. After a move the building goes [upTo] this level by itself.
     */
    private fun place(player: Player, colony: Colony, blueprint: Blueprint, site: Site, shown: Groundwork?, moves: Building? = null, upTo: Int? = null): String? {
        var refusal: String? = null
        var atOnce = true
        if (blueprint.isOwnersBox) {
            builds!!.putDown(player, colony, blueprint, site, { if (atOnce) refusal = it else player.refuse(it) }) { building ->
                val words = features().firstNotNullOfOrNull { it.welcome(building) }.orEmpty()
                player.sendMessage(text("Your ${blueprint.title} is ready. $words".trim(), NamedTextColor.GREEN))
            }
            atOnce = false
            return refusal
        }
        builds!!.start(player, colony, blueprint, site, shown, { if (atOnce) refusal = it else player.refuse(it) }, moves) { job ->
            ghosts?.look(player)
            val core = blueprint.core!!
            if (moves != null) {
                picks()?.goesUp(moves, upTo)
                val after = if (upTo == null) "" else " After that it goes up to level $upTo again by itself."
                val words = "The ${builds!!.title(moves)} gets a new place at ${site.at(core.cell).describe()}: ${job.outlook()} The material comes from your Builder's Hut. " +
                    "It stays in use where it is until the new place is ready, and then everything goes over by itself.$after /colony build cancel stops it."
                return@start player.sendMessage(text(words, NamedTextColor.GREEN))
            }
            val hasHut = builds!!.hasHut(colony)
            val paidByHut = "The material comes from the chest of your Builder's Hut, which is built first."
            val material = when (blueprint.name) {
                Blueprints.BUILDERS_HUT.name -> if (hasHut) "The material comes from your other Builder's Hut. To see what is needed, sneak and use the chest with an empty hand." else "Put the material into the chest. To see what is needed, sneak and use the chest with an empty hand."
                Blueprints.TOWN_HALL.name -> "$paidByHut Use the lectern to see the progress."
                else -> "$paidByHut To see what is needed, sneak and use that chest with an empty hand."
            }
            val message = "The ${blueprint.title} is being built behind its ${core.item} at ${site.at(core.cell).describe()}: ${job.outlook()} " +
                "$material /colony build cancel stops it; then break the ${core.item} to get the block back."
            player.sendMessage(text(message, NamedTextColor.GREEN))
        }
        atOnce = false
        return refusal
    }

    /**
     * Stores [colony] and only then puts its Town Hall down, which looks as [hall] does. Whatever has changed by then, the item is still the player's until
     * that moment, and a colony without a Town Hall can have one placed later.
     */
    private fun found(colony: Colony, hall: Blueprint, site: Site, shown: Groundwork?) {
        founding += colony.owner
        colonies!!.create(colony) { result ->
            founding -= colony.owner
            // The one who is there now: after leaving and coming back it is another object.
            val now = plugin.server.getPlayer(colony.owner) ?: return@create
            when (result) {
                is CreateResult.Created -> {
                    val founded = "Your colony \"${colony.name}\" is founded. Center: ${colony.centre.describe()}.\n" +
                        "${describe(colonies.jobsOf(colony))}\nTo give it another name: /colony rename <name>"
                    now.sendMessage(text(founded, NamedTextColor.GREEN))
                    val refusal = if (now.isDead) "You are dead." else whyNot(now) ?: place(now, colony, hall, site, shown)
                    if (refusal != null) {
                        now.refuse("The Town Hall was not placed: $refusal $NOTHING_TAKEN You can place it anywhere in your claim.")
                    }
                }
                is CreateResult.Refused -> now.refuse("${result.refusal.explain()} $NOTHING_TAKEN")
                CreateResult.SwitchedOff -> now.refuse("$SWITCHED_OFF $NOTHING_TAKEN")
                CreateResult.Failed -> now.refuse("Your colony could not be saved, so nothing is built. Please try again later. $NOTHING_TAKEN")
            }
        }
    }

    @EventHandler
    fun on(event: PlayerQuitEvent) {
        lists.remove(event.player.uniqueId)
        end(event.player)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: PlayerDeathEvent) = end(event.player)

    @EventHandler
    fun on(event: PlayerChangedWorldEvent) = end(event.player)

    private fun end(player: Player) {
        val outline = outlines.remove(player.uniqueId) ?: return
        outline.timer?.cancel()
        if (outline.moves != null) picks()?.isDone(player)
        outline.clear()
        outline.inventory.close()
    }

    /** For the end of the plugin. A menu that stayed open would be a chest full of real items. */
    fun close() {
        outlines.values.map { it.player }.forEach(::end)
        ghosts?.close()
        lists.values.forEach { it.inventory.close() }
        lists.clear()
    }
}
