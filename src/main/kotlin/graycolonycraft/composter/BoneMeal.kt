package graycolonycraft.composter

import graycolonycraft.building.Building
import graycolonycraft.building.Store
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Right
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.refuse
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.food.worldOf
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.Clickable
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Effect
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack

/** As with a piece of bone meal in the hand of a player. False: it has done nothing there, or something has forbidden it. */
internal fun fertilize(block: Block): Boolean = block.applyBoneMeal(BlockFace.UP)

/**
 * Bone meal for the plants of the huts of one [type]. Each has a switch for it, which is off at first. While it is on a few pieces lie in the hut, and its
 * worker uses them one at a time, no more than its [Portions]. [about] tells the owner on what. Server thread only.
 */
internal class BoneMeal(private val shared: Shared, private val type: String, private val about: String, private val gives: (Block) -> Boolean = ::fertilize) {
    private val colonies = shared.colonies

    fun isOn(hut: Building): Boolean = hut.type == type && colonies.settingIn(hut, Settings.BONE_MEAL) == 1

    /** So much of it stays in [hut] for its worker. */
    fun keeps(hut: Building, item: Material): Int = if (item == ITEM && isOn(hut)) STOCK else 0

    /** What the huts are short of. It is to be used up, so it waits for all that the builder and others need. */
    fun requests(colony: Colony): List<Request> {
        val huts = colonies.buildingsOf(colony).filter { it.isInUse && isOn(it) && colonies.workerOf(it) != null }.ifEmpty { return emptyList() }
        val world = shared.worldOf(colony) ?: return emptyList()
        return huts.mapNotNull { hut ->
            val there = shared.stores.containersOf(world, hut).sumOf { it.count(ITEM.item) }
            if (there >= FEW) null else Request(ITEM.item, STOCK - there, "the ${shared.builds.title(hut)}", hut, usesUp = true)
        }
    }

    /** Where the worker of [hut] gets some now: at home, and where nobody carries things also elsewhere, if nobody else needs it. */
    fun placeFor(world: World, hut: Building): Store? {
        val colony = colonies.all().find { it.id == hut.colony } ?: return null
        val places = if (shared.goods.isCarried(colony)) shared.stores.containersOf(world, hut) else shared.goods.toUseUp(world, hut)?.from.orEmpty()
        return places.find { it.count(ITEM.item) > 0 }
    }

    /** One piece on [block]. The caller takes it out of the hands. False: it was of no use, or something has forbidden it. */
    fun giveTo(block: Block): Boolean = gives(block).also { if (it) block.world.playEffect(block.location, Effect.BONE_MEAL_USE, 15) }

    /** A piece that was of no use falls to the ground at [block]: whoever heard of it has ended the work, and its hands are put away already. */
    fun leaveAt(block: Block) {
        block.world.dropItem(block.location.add(0.5, 0.5, 0.5), ItemStack.of(ITEM))
    }

    /** The button with the switch. */
    fun entry(hut: Building): MenuEntry {
        val on = isOn(hut)
        val state = if (on) line("ON. Click to switch it off.", NamedTextColor.GREEN) else line("OFF. Click to switch it on.", NamedTextColor.RED)
        return MenuEntry(picture(if (on) Material.BONE_MEAL else Material.BARRIER, "Use bone meal", listOf(state) + "$about At most ${Portions.A_DAY} pieces a day.".inLines())) { set(it, hut, !on) }
    }

    /** To what the picture has offered, whatever has been clicked since. */
    private fun set(player: Player, hut: Building, on: Boolean) {
        val colony = colonies.where(player.uniqueId, Right.MANAGE, hut.colony) ?: return player.refuse("This is no longer your colony.")
        if (colonies.buildingsOf(colony).none { it.id == hut.id }) return player.refuse("This building is no longer there.")
        colonies.setIn(hut, Settings.BONE_MEAL, if (on) 1 else 0) { result ->
            if (result == StoreResult.STORED) return@setIn
            val now = shared.plugin.server.getPlayer(player.uniqueId) ?: return@setIn
            now.refuse(if (result == StoreResult.SWITCHED_OFF) SWITCHED_OFF else "That could not be saved, so nothing has changed. Please try again later.")
            (now.openInventory.topInventory.holder as? Clickable)?.takeIf { it !is ClickMenu }?.let { shared.open(now, it.again()) }
        }
    }

    companion object {
        val ITEM = Material.BONE_MEAL

        /** So many a hut asks for, and when it has fewer than [FEW] it asks again. */
        const val STOCK = 16
        private const val FEW = 8
    }
}

/** How many pieces of bone meal one worker may use [now], spread over the day. What it could not use at night it makes up for, but not more than that of half a day. */
internal class Portions(private val now: () -> Int) {
    private var from: Int? = null

    /** So many at this moment. It begins with none. */
    val ready: Int get() = minOf(MOST, (now() - (from ?: now().also { from = it })) / EACH)

    fun isUsed() {
        from = maxOf(from ?: now(), now() - MOST * EACH) + EACH
    }

    /** It is switched off. */
    fun end() {
        from = null
    }

    companion object {
        const val A_DAY = 16
        private const val MOST = A_DAY / 2

        /** In ticks. */
        private const val EACH = 24000 / A_DAY
    }
}
