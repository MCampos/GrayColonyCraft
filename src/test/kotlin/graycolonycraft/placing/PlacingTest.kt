package graycolonycraft.placing

import graycolonycraft.building.Blueprints
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.Look
import graycolonycraft.building.Site
import graycolonycraft.colony.BlockPosition
import graycolonycraft.command.HutTest
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.HeightMap
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.BlockState
import org.bukkit.block.Chest
import org.bukkit.block.Lectern
import org.bukkit.block.Sign
import org.bukkit.block.data.BlockData
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.entity.Item
import org.bukkit.event.block.Action
import org.bukkit.event.entity.CreatureSpawnEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.block.state.SignStateMock
import org.mockbukkit.mockbukkit.entity.BlockDisplayMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.nio.file.Path
import java.util.UUID
import java.util.function.Consumer

const val BUTTON_LEFT = 1
const val BUTTON_RIGHT = 2
const val BUTTON_CONFIRM = 5
const val BUTTON_CANCEL = 7

/** The first of the pictures of the styles. */
const val BUTTON_STYLES = 9

/** The material of what is outlined, up to the end of the menu. */
const val MATERIAL_FROM = 18

/** What a Builder's Hut costs without its chest, counted by hand, in the order in which it is needed. */
val MATERIAL = mapOf(
    Material.COBBLESTONE_STAIRS to 1,
    Material.COBBLESTONE to 14,
    Material.SPRUCE_PLANKS to 21,
    Material.OAK_LOG to 8,
    Material.OAK_PLANKS to 16,
    Material.OAK_DOOR to 1,
    Material.GLASS to 2,
    Material.TORCH to 1,
    Material.SPRUCE_STAIRS to 10,
)

/** What MockBukkit cannot do: it remembers who may see it. */
class ShownBlock(server: ServerMock) : BlockDisplayMock(server, UUID.randomUUID()) {
    private var everybody = true
    val seenBy = mutableSetOf<UUID>()

    override fun setVisibleByDefault(visible: Boolean) {
        everybody = visible
    }

    override fun isVisibleByDefault() = everybody
}

/** What MockBukkit cannot do: it can be waxed. */
private class WaxableSign(from: SignStateMock) : SignStateMock(from) {
    private var wax: Boolean = (from as? WaxableSign)?.wax ?: false
    override fun isWaxed() = wax
    override fun setWaxed(waxed: Boolean) {
        wax = waxed
    }

    override fun getSnapshot(): WaxableSign = WaxableSign(this)
    override fun copy(): WaxableSign = WaxableSign(this)
}

/**
 * Has a chest in it as soon as its data say so; MockBukkit does that for [setType] only. And its state is a full copy, as on the
 * server: with the block data of now, and with the contents in the snapshot.
 */
class KeepingBlock(
    type: Material,
    location: Location,
    private val before: (Block, BlockData) -> Unit,
    private val neighbours: (Block) -> Unit,
) : BlockMock(type, location) {
    override fun setBlockData(data: BlockData, applyPhysics: Boolean) {
        if (applyPhysics) before(this, data)
        if (data.material != type) type = data.material
        super.setBlockData(data, applyPhysics)
        if (applyPhysics) neighbours(this)
    }

    override fun getState(): BlockState = super.getState().let { state ->
        if (state is SignStateMock && state !is WaxableSign) WaxableSign(state).also(::setState) else state
    }.also {
        if (it is Chest || it is Lectern || it is Sign) it.blockData = blockData
        if (it !is Chest) return@also
        it.snapshotInventory.contents = it.blockInventory.contents.map { item -> item?.clone() }.toTypedArray()
    }

    override fun getState(useSnapshot: Boolean): BlockState = getState()
}

class SeeingWorld(private val mock: ServerMock, private val ground: Int = 4) : WorldMock(Material.GRASS_BLOCK, ground) {
    /** The mock cannot save, and says so in a way that only skips the test. */
    override fun save() = onSave(false)

    /** With true the server comes back when all is on the disk. */
    override fun save(flush: Boolean) = onSave(flush)
    var onSave: (Boolean) -> Unit = {}

    /** Where its files are. Null: nowhere, as the mock has it. */
    var folder: Path? = null
    override fun getWorldPath(): Path = folder ?: super.getWorldPath()

    /** For how long it has gone on besides. */
    var passed = 0L
    override fun getGameTime() = super.getGameTime() + passed

    /** Called when the neighbours of a block hear that it has changed. */
    var onNeighbours: (Block) -> Unit = {}

    /** Called before a block is put of which the neighbours will hear. */
    var beforePut: (Block, BlockData) -> Unit = { _, _ -> }
    private val kept = mutableMapOf<Triple<Int, Int, Int>, KeepingBlock>()

    /** The highest block of each column that anybody has asked for. Above it is air. */
    private val highest = HashMap<Pair<Int, Int>, Int>()
    private var sky: Int? = null

    /** Who sees any chunk of it. Null: as MockBukkit does it, which cannot say. */
    var watchers: List<Player>? = null

    override fun getPlayersSeeingChunk(x: Int, z: Int): Collection<Player> = watchers ?: super.getPlayersSeeingChunk(x, z)

    override fun getMaxHeight() = sky ?: super.getMaxHeight()

    /** The mock makes every block from the sky down, and a lumberjack asks for thousands of columns: that is more than the memory holds. */
    override fun getHighestBlockYAt(x: Int, z: Int, heightMap: HeightMap): Int {
        sky = (highest[x to z] ?: ground) + 1
        return try {
            super.getHighestBlockYAt(x, z, heightMap)
        } finally {
            sky = null
        }
    }

    override fun getBlockAt(x: Int, y: Int, z: Int): BlockMock {
        highest.merge(x to z, maxOf(y, ground), ::maxOf)
        val block = super.getBlockAt(x, y, z)
        return kept.getOrPut(Triple(x, y, z)) { KeepingBlock(block.type, block.location, { at, data -> beforePut(at, data) }) { onNeighbours(it) } }
    }

    override fun <T : Entity> spawn(
        location: Location,
        clazz: Class<T>,
        function: Consumer<in T>?,
        reason: CreatureSpawnEvent.SpawnReason,
    ): T {
        if (clazz != BlockDisplay::class.java) return super.spawn(location, clazz, function, reason)
        val display = ShownBlock(mock)
        display.setLocation(location)
        @Suppress("UNCHECKED_CAST")
        function?.accept(display as T)
        // From here on others would see it, and the server would save it.
        check(!display.isVisibleByDefault && !display.isPersistent) { "seen by everybody or saved" }
        mock.registerEntity(display)
        @Suppress("UNCHECKED_CAST")
        return display as T
    }
}

class SeeingPlayer(server: ServerMock, name: String) : PlayerMock(server, name) {
    /** How many building blocks the player had each time the server was told to save. */
    val saved = mutableListOf<Int>()

    /** Called when the server is told to save. */
    var onSave: () -> Unit = {}

    override fun saveData() {
        onSave()
        saved += inventory.contents.sumOf { if (BuildingItem.blueprintOf(it) != null) it!!.amount else 0 }
    }

    override fun showEntity(plugin: Plugin, entity: Entity) {
        (entity as ShownBlock).seenBy += uniqueId
    }
}

/**
 * A player with one Builder's Hut in the hand. Used on the ground at 100, 69, -19 from where the player stands, the chest comes to
 * 100, 70, -19 and the hut behind it: from x = 101 to 97 and z = -19 to -15.
 */
abstract class PlacingTest : HutTest() {
    protected val hut = Blueprints.BUILDERS_HUT
    protected val spot: Block get() = world.getBlockAt(100, 70, -19)
    protected val seeing get() = player as SeeingPlayer

    override fun newWorld() = SeeingWorld(server).also {
        it.name = "world"
        server.addWorld(it)
    }

    override fun newPlayer(name: String): PlayerMock = SeeingPlayer(server, name).also(server::addPlayer)

    protected fun take(count: Int = 1) =
        player.inventory.setItemInMainHand(BuildingItem.of(hut).apply { amount = count })

    protected fun use(
        block: Block? = spot.getRelative(BlockFace.DOWN),
        face: BlockFace = BlockFace.UP,
        hand: EquipmentSlot = EquipmentSlot.HAND,
        by: PlayerMock = player,
        change: (PlayerInteractEvent) -> Unit = {},
    ): PlayerInteractEvent {
        val action = if (block == null) Action.RIGHT_CLICK_AIR else Action.RIGHT_CLICK_BLOCK
        val event = PlayerInteractEvent(by, action, by.inventory.getItem(hand), block, face, hand)
        change(event)
        server.pluginManager.callEvent(event)
        return event
    }

    protected fun useOn(being: Entity) = PlayerInteractEntityEvent(player, being).also(server.pluginManager::callEvent)

    protected fun press(button: Int, by: PlayerMock = player) {
        assertTrue(menuIsOpen(by), "no menu is open")
        by.simulateInventoryClick(by.openInventory, ClickType.LEFT, button)
        tick(1)
    }

    /** Founds a colony, puts the chest down and waits for the answer. */
    protected fun order() {
        found()
        take()
        use()
        press(BUTTON_CONFIRM)
        assertTrue(next(player).startsWith("The Builder's Hut is being built"))
    }

    protected fun menuIsOpen(by: PlayerMock = player) = (by.openInventory.topInventory as Inventory?)?.holder is Outline

    /** What the confirm button says, without its line breaks. */
    protected fun confirmSays(): String = player.openInventory.topInventory.getItem(BUTTON_CONFIRM)!!.lore()!!
        .joinToString(" ", transform = PlainTextComponentSerializer.plainText()::serialize)

    protected fun shown(to: PlayerMock = player) =
        world.entities.filterIsInstance<ShownBlock>().filter { it.isValid && to.uniqueId in it.seenBy }

    protected fun countShown() = world.entities.count { it is BlockDisplay }

    protected fun isMarked(item: ItemStack?) = BuildingItem.blueprintOf(item) === hut

    protected fun carried() = player.inventory.contents.filter(::isMarked).sumOf { it!!.amount }

    protected fun lying() = world.entities.filterIsInstance<Item>()

    protected fun chest() = (spot.state as Chest).blockInventory

    /** Puts all that the hut costs into the chest at [block], and nothing else, from the second slot on. */
    protected fun supply(block: Block = spot) {
        val inventory = (block.state as Chest).blockInventory
        MATERIAL.entries.forEachIndexed { i, (type, count) -> inventory.setItem(i + 1, ItemStack.of(type, count)) }
    }

    protected fun siteAt(place: BlockPosition, look: Look) = Site.around(place, look, hut)

    protected fun position(block: Block) = BlockPosition(world.key.toString(), block.x, block.y, block.z)
}
