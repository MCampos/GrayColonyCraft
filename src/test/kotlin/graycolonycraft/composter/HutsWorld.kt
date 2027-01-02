package graycolonycraft.composter

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.cook.CookTest
import graycolonycraft.feature.Hint
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.npc.Population
import graycolonycraft.placing.ClickMenu
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.warehouse.Warehouses
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.block.data.Levelled
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.time.Instant
import java.util.UUID

/** A colony with a Builder's Hut and a Warehouse. Of each building only what its worker needs stands. The bodies are at once where they are sent. */
internal abstract class HutsWorld {
    private class FakeBody(start: Location) : Body {
        private var at = start.clone()
        override val location: Location get() = at.clone()
        override val walking get() = false
        override fun walkTo(place: Location, slowly: Boolean) {
            at = place.clone()
        }
        override fun putAt(place: Location) = walkTo(place)
        override fun workAt(block: Location) = Unit
        override fun hold(item: ItemStack?) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit
    }

    protected lateinit var server: ServerMock
    protected lateinit var world: CookTest.LiveWorld
    protected lateinit var player: PlayerMock
    protected lateinit var plugin: GrayColonyCraftPlugin
    protected lateinit var service: ColonyService
    protected lateinit var stores: Stores
    protected lateinit var shared: Shared
    protected lateinit var colony: Colony
    protected lateinit var hut: Building
    protected lateinit var house: Building
    protected open val storage: MemoryStorage = MemoryStorage()
    protected var page: ClickMenu? = null

    /** What somebody at the Builder's Hut asks for, less what lies there. */
    protected var asked: List<Pair<Material, Int>> = emptyList()

    protected open val stands = setOf("chest", "barrel", "composter", "grindstone", "furnace")

    protected abstract fun features(shared: Shared): List<Running>

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = CookTest.LiveWorld()
        server.addWorld(world)
        for (x in -5..5) for (z in -5..5) world.loadChunk(x, z)
        for (x in -60..60) for (z in -60..60) world.getBlockAt(x, 69, z).type = Material.STONE
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 0.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        storage.stored += colony
        hut = building(Blueprints.BUILDERS_HUT.name, 20)
        house = building(WAREHOUSE, -40)
    }

    protected fun building(type: String, x: Int, z: Int = 10, level: Int = 1) =
        Building(UUID.randomUUID(), colony.id, type, level, BlockPosition(world.key.toString(), x, 70, z), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH.plusMillis(storage.buildings.size.toLong())).also { new ->
            storage.buildings += new
            for ((cell, part) in new.blueprint!!.parts.filterValues { it.block in stands }) world.getBlockAt(place(new.site.at(cell))).type = Material.matchMaterial(part.block)!!
        }

    protected fun worker(of: Building, job: String) {
        val who = Colonist(UUID.randomUUID(), colony.id, "Name${storage.colonists.size}", Instant.ofEpochMilli(storage.colonists.size.toLong()))
        storage.colonists += who
        storage.lives[who.id] = Life(job, of.id)
    }

    protected fun begin() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        stores = Stores(service)
        var running = emptyList<Running>()
        val people = Population(plugin, service, { running.flatMap { it.activities } }) { _, _, place -> FakeBody(place) }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { running }) { _, menu -> page = menu as ClickMenu }
        running = features(shared) + object : Running {
            override fun requests(colony: Colony) = asked.mapNotNull { (type, count) -> (count - count(hut, type)).takeIf { it > 0 }?.let { Request(type.item, it, "somebody", hut) } }
        }
        stores.instead = Warehouses(server, service, stores, shared.goods::othersFor, shared.goods::bringsItself)::storeFor
        people.start()
    }

    protected fun ends() {
        shared.running.forEach { it.close() }
        server.scheduler.cancelTasks(plugin)
    }

    protected fun again() {
        ends()
        service.close()
        begin()
    }

    @AfterEach
    fun stop() {
        try {
            if (::shared.isInitialized) ends()
            if (::service.isInitialized) service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    protected fun place(at: BlockPosition) = Location(world, at.x.toDouble(), at.y.toDouble(), at.z.toDouble())
    protected fun chestsOf(building: Building) = stores.containersOf(world, building).map { (world.getBlockAt(place(it.chest)).getState(false) as Container).inventory }
    protected fun count(building: Building, type: Material) = chestsOf(building).sumOf { chest -> chest.contents.filterNotNull().filter { it.type == type }.sumOf { it.amount } }
    protected fun all(type: Material) = storage.buildings.sumOf { count(it, type) }
    protected fun put(building: Building, type: Material, count: Int) {
        val rest = chestsOf(building).fold(List(count) { ItemStack.of(type) }) { left, chest -> if (left.isEmpty()) left else chest.addItem(*left.toTypedArray()).values.toList() }
        assertTrue(rest.isEmpty())
    }
    protected fun take(building: Building, type: Material) = chestsOf(building).forEach { it.remove(type) }
    protected fun ticks(count: Int) = server.scheduler.performTicks(count.toLong())
    protected fun stateOf(building: Building) = shared.running.firstNotNullOf { it.stateOf(building) }
    protected fun until(what: String, most: Int = 40000, isSo: () -> Boolean) {
        repeat(most / 2) { if (isSo()) return else ticks(2) }
        assertTrue(isSo(), what + storage.buildings.mapNotNull { one -> shared.running.firstNotNullOfOrNull { it.stateOf(one) } })
    }
    protected fun rests(building: Building, ticks: Int = 600) {
        var still = 0
        until("it has nothing to do", most = 100000) {
            still = if ("waits:" in stateOf(building)) still + 2 else 0
            still >= ticks
        }
    }
    protected fun keep(vararg items: Pair<Material, Int>) {
        storage.minimumStock[colony.id] = items.associateTo(LinkedHashMap()) { (type, count) -> type.key.toString() to count }
    }
    protected fun set(name: String, value: Int, of: Building) = service.setIn(of, name, value) {}
    protected fun plain(text: Component) = PlainTextComponentSerializer.plainText().serialize(text)
    protected val ItemStack.title get() = plain(itemMeta.displayName() ?: itemMeta.itemName())
    protected val ItemStack.words get() = lore().orEmpty().joinToString(" ", transform = ::plain)
    protected fun hint(type: Material): Hint? = shared.running.firstNotNullOfOrNull { it.hintFor(colony, Request(type.item, 1, "somebody", hut)) }
    protected val pictures get() = page!!.inventory.contents.filterNotNull()
    protected fun click(title: String) {
        page!!.at(pictures.indexOfFirst { it.title == title })!!(player)
        page = page!!.again() as ClickMenu
    }
    protected fun button(of: Building, title: String) = shared.running.flatMap { it.menuOf(of) }.single { it.picture.title == title }
    protected var Block.level: Int
        get() = (blockData as Levelled).level
        set(value) {
            blockData = (blockData as Levelled).also { it.level = value }
        }
}
