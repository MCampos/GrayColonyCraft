package graycolonycraft.crusher

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.designs.CRUSHER_GRINDSTONE
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.Settings
import graycolonycraft.cook.CookTest
import graycolonycraft.cook.OvenMarks
import graycolonycraft.craft.UseUp
import graycolonycraft.feature.Hint
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.item
import graycolonycraft.npc.Population
import graycolonycraft.placing.ClickMenu
import graycolonycraft.smelt.SMELTERY
import graycolonycraft.smelt.SMELTS
import graycolonycraft.smelt.SmeltFeature
import graycolonycraft.warehouse.WAREHOUSE
import graycolonycraft.warehouse.Warehouses
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Container
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.time.Instant
import java.util.UUID

private val COBBLE = Material.COBBLESTONE
private val KINDS = listOf(COBBLE, Material.GRAVEL, Material.SAND, Material.CLAY)

/** A colony with a Builder's Hut, a Warehouse and a Crusher, of which only the chests and the grindstone stand. The bodies are at once where they are sent. */
internal class CrusherTest {
    private inner class FakeBody(start: Location) : Body {
        private var at = start.clone()
        override val location: Location get() = at.clone()
        override val walking get() = false
        override fun walkTo(place: Location, slowly: Boolean) {
            at = place.clone()
        }
        override fun putAt(place: Location) = walkTo(place)
        override fun workAt(block: Location) {
            if (block.block.type == Material.GRINDSTONE) swings++ else if (block.block.type == Material.BARREL || block.block.type == Material.CHEST) atChests++
        }
        override fun hold(item: ItemStack?) = Unit
        override fun rename(name: String) = Unit
        override fun remove() = Unit
    }

    private lateinit var server: ServerMock
    private lateinit var world: CookTest.LiveWorld
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var stores: Stores
    private lateinit var shared: Shared
    private lateinit var crushers: Running
    private lateinit var colony: Colony
    private lateinit var hut: Building
    private lateinit var house: Building
    private lateinit var crusher: Building
    private val storage = MemoryStorage()
    private var swings = 0
    private var atChests = 0
    private var page: ClickMenu? = null

    /** What somebody at the Builder's Hut asks for, less what lies there. */
    private var asked: List<Pair<Material, Int>> = emptyList()

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = CookTest.LiveWorld()
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        for (x in -50..50) for (z in -50..50) world.getBlockAt(x, 69, z).type = Material.STONE
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 0.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        storage.stored += colony
        hut = building(Blueprints.BUILDERS_HUT.name, 20)
        house = building(WAREHOUSE, -40)
    }

    private fun building(type: String, x: Int, z: Int = 10, level: Int = 1) =
        Building(UUID.randomUUID(), colony.id, type, level, BlockPosition(world.key.toString(), x, 70, z), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH.plusMillis(storage.buildings.size.toLong())).also { new ->
            storage.buildings += new
            for ((cell, part) in new.blueprint!!.parts.filterValues { it.block in setOf("chest", "barrel", "grindstone", "furnace") }) world.getBlockAt(place(new.site.at(cell))).type = Material.matchMaterial(part.block)!!
        }

    private fun worker(of: Building, job: String = "grinder") {
        val who = Colonist(UUID.randomUUID(), colony.id, "Name${storage.colonists.size}", Instant.ofEpochMilli(storage.colonists.size.toLong()))
        storage.colonists += who
        storage.lives[who.id] = Life(job, of.id)
    }

    private fun newCrusher(x: Int = -10, z: Int = 10, level: Int = 1) = building("crusher", x, z, level).also(::worker)

    private fun begin(smelts: Boolean = false) {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        stores = Stores(service)
        var running = emptyList<Running>()
        val people = Population(plugin, service, { running.flatMap { it.activities } }) { _, _, place -> FakeBody(place) }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { running }) { _, menu -> page = menu as ClickMenu }
        crushers = CrusherFeature.start(shared)
        running = listOf(crushers) + (if (smelts) listOf(SmeltFeature.start(shared)) else emptyList()) + object : Running {
            override fun requests(colony: Colony) = asked.mapNotNull { (type, count) -> (count - count(hut, type)).takeIf { it > 0 }?.let { Request(type.item, it, "somebody", hut) } }
        }
        stores.instead = Warehouses(server, service, stores, shared.goods::othersFor, shared.goods::bringsItself)::storeFor
        people.start()
    }

    private fun ends() {
        shared.running.forEach { it.close() }
        server.scheduler.cancelTasks(plugin)
    }

    @AfterEach
    fun stop() {
        try {
            if (::shared.isInitialized) ends()
            if (::service.isInitialized) service.close()
        } finally {
            OvenMarks.trades -= SMELTS
            MockBukkit.unmock()
        }
    }

    private fun place(at: BlockPosition) = Location(world, at.x.toDouble(), at.y.toDouble(), at.z.toDouble())
    private fun chestsOf(building: Building) = stores.containersOf(world, building).map { (world.getBlockAt(place(it.chest)).getState(false) as Container).inventory }
    private fun count(building: Building, type: Material) = chestsOf(building).sumOf { chest -> chest.contents.filterNotNull().filter { it.type == type }.sumOf { it.amount } }
    private fun all(type: Material) = storage.buildings.sumOf { count(it, type) }
    private fun put(building: Building, type: Material, count: Int) {
        val rest = chestsOf(building).fold(List(count) { ItemStack.of(type) }) { left, chest -> if (left.isEmpty()) left else chest.addItem(*left.toTypedArray()).values.toList() }
        assertTrue(rest.isEmpty())
    }
    private fun take(building: Building, type: Material) = chestsOf(building).forEach { it.remove(type) }

    /** By what it is worth in cobblestone: two for each step. */
    private fun worth() = KINDS.withIndex().sumOf { (i, type) -> all(type) shl i }
    private fun counts() = KINDS.map(::all)
    private fun ticks(count: Int) = server.scheduler.performTicks(count.toLong())
    private val state get() = crushers.stateOf(crusher)!!
    private fun until(what: String, most: Int = 20000, isSo: () -> Boolean) {
        repeat(most / 2) { if (isSo()) return else ticks(2) }
        assertTrue(isSo(), "$what: $state, ${counts()}")
    }
    private fun rests(ticks: Int = 400) {
        var still = 0
        until("it has nothing to do", most = 60000) {
            still = if ("waits" in state) still + 2 else 0
            still >= ticks
        }
    }
    private fun keep(vararg items: Pair<Material, Int>) {
        storage.minimumStock[colony.id] = items.associateTo(LinkedHashMap()) { (type, count) -> type.key.toString() to count }
    }
    private fun set(name: String, value: Int, of: Building = crusher) = service.setIn(of, name, value) {}
    private fun useUp(above: Int, goal: Int = 0, of: Building = crusher) {
        set(Settings.USE_UP_ABOVE, above, of)
        set(Settings.USE_UP_FOR, goal, of)
        set(Settings.USE_UP, 1, of)
    }
    private fun plain(text: Component) = PlainTextComponentSerializer.plainText().serialize(text)
    private val ItemStack.title get() = plain(itemMeta.displayName() ?: itemMeta.itemName())
    private val ItemStack.words get() = lore().orEmpty().joinToString(" ", transform = ::plain)
    private fun hint(type: Material): Hint? = shared.running.firstNotNullOfOrNull { it.hintFor(colony, Request(type.item, 1, "somebody", hut)) }

    // ---- What somebody asks for

    @Test
    fun `gravel that somebody asks for is made at the grindstone, two cobblestone for one, and no more of it`() {
        crusher = newCrusher()
        begin()
        put(house, COBBLE, 100)
        asked = listOf(Material.GRAVEL to 20)
        rests()
        assertEquals(listOf(60, 20, 0, 0), counts())
        assertEquals(20, count(crusher, Material.GRAVEL))
        assertEquals(Material.GRINDSTONE, world.getBlockAt(place(crusher.site.at(CRUSHER_GRINDSTONE))).type)
        assertTrue(swings > 100, "$swings")
        assertTrue(player.heardSounds.any { it.sound == "block.grindstone.use" }, "${player.heardSounds.map { it.sound }.distinct()}")
    }

    @Test
    fun `clay is made out of cobblestone in three steps, without standing still in between`() {
        crusher = newCrusher()
        begin()
        put(house, COBBLE, 100)
        asked = listOf(Material.CLAY to 5)
        var idle = 0
        until("the clay is there") {
            if ("waits" in state) idle += 2
            all(Material.CLAY) == 5
        }
        // 20 gravel, 10 sand and 5 clay are 35 steps of 150 ticks.
        assertTrue(idle < 35 * 150 / 10, "it stood still for $idle ticks")
        rests()
        assertEquals(listOf(60, 0, 0, 5), counts())
    }

    @Test
    fun `without a wish nothing is crushed, and it says so`() {
        crusher = newCrusher()
        begin()
        put(house, COBBLE, 500)
        rests(2000)
        assertEquals(listOf(500, 0, 0, 0), counts())
        assertEquals("the grinder waits: nobody needs anything that can be made here", state)
    }

    @Test
    fun `it is taught nothing, calls nobody for it, and its page has no recipes`() {
        crusher = newCrusher()
        begin()
        asked = listOf(Material.SAND to 5)
        ticks(400)
        assertTrue(crushers.calls(colony).isEmpty() && crushers.callsOf(crusher).isEmpty() && crushers.menu(colony).isEmpty())
        assertEquals(listOf("Use up what is over"), crushers.menuOf(crusher).map { it.picture.title })
        assertTrue(crushers.menuOf(hut).isEmpty())
        assertNull(player.nextComponentMessage())
        // It lacks the stone for it, and says that.
        assertEquals("the grinder waits: the work needs gravel and cobblestone, and nobody can spare any", state.replace("cobblestone and gravel", "gravel and cobblestone"))
    }

    /** In a day of 24000 ticks nobody works from 12542 to 23459. */
    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4, 5])
    fun `in a working day 64 pieces come out at level 1, and twice as many with each level`(level: Int) {
        crusher = newCrusher(level = level)
        begin()
        put(house, COBBLE, 1000)
        put(hut, COBBLE, 1728 - 1000)
        val pieces = 64 shl (level - 1)
        asked = listOf(Material.GRAVEL to minOf(pieces, 800))
        val from = server.currentTick
        until("so much is made", most = 30000) { all(Material.GRAVEL) >= minOf(pieces, 800) }
        // Here nobody needs time for his ways and his meals, and no courier is waited for. A quarter of the 13083 ticks is for that.
        val day = (server.currentTick - from) * (pieces.toDouble() / minOf(pieces, 800))
        assertTrue(day in 8500.0..10000.0, "$day ticks")
    }

    @Test
    fun `what is kept in store is made too, after what somebody needs, and the cobblestone keeps its number`() {
        crusher = newCrusher()
        keep(Material.SAND to 10, COBBLE to 30)
        begin()
        put(house, COBBLE, 90)
        asked = listOf(Material.GRAVEL to 8)
        until("gravel first") { all(Material.GRAVEL) >= 8 }
        assertEquals(0, all(Material.SAND))
        rests()
        // 74 were left. 44 of them may go, for 11 sand, and 10 are wanted.
        assertEquals(listOf(34, 8, 10, 0), counts())
    }

    @Test
    fun `sand that the Smeltery lacks for glass is made, out of cobblestone`() {
        crusher = newCrusher()
        val smeltery = building(SMELTERY.type, 30, -30).also { worker(it, "smelter") }
        storage.taught[smeltery.id] = setOf("minecraft:glass")
        begin(smelts = true)
        put(house, COBBLE, 60)
        asked = listOf(Material.GLASS to 6)
        put(smeltery, Material.COAL, 4)
        val ovens = smeltery.design!!.parts.filterValues { it.block == "furnace" }.keys.map { world.getBlockAt(place(smeltery.site.at(it))) }
        fun inOvens() = ovens.sumOf { (it.getState(false) as Container).inventory.contents.filterNotNull().filter { item -> item.type == Material.SAND }.sumOf { item -> item.amount } }
        // The ovens of this world do not burn: what is in them stays sand.
        until("all the sand for it is there") { inOvens() > 0 && inOvens() + all(Material.SAND) == 6 }
        ticks(1000)
        assertEquals(60, worth() + 4 * inOvens())
        assertNull(hint(Material.SAND))
    }

    @Test
    fun `two Crushers share a wish, and nothing is made twice`() {
        crusher = newCrusher()
        newCrusher(x = 30, z = -30)
        begin()
        put(house, COBBLE, 200)
        asked = listOf(Material.GRAVEL to 30, Material.SAND to 6)
        until("all is made") { all(Material.GRAVEL) >= 30 && all(Material.SAND) >= 6 }
        rests()
        assertEquals(6, all(Material.SAND))
        assertEquals(30, all(Material.GRAVEL))
        assertEquals(200, worth())
    }

    // ---- What is over

    @Test
    fun `what is over is crushed when the owner wants it, down to his number and not below`() {
        crusher = newCrusher()
        begin()
        put(house, COBBLE, 150)
        useUp(above = 101)
        rests(1000)
        assertEquals(listOf(102, 24, 0, 0), counts())
        set(Settings.USE_UP_ABOVE, 90)
        until("it goes on") { all(COBBLE) < 102 }
        rests(1000)
        assertEquals(listOf(90, 30, 0, 0), counts())
    }

    @Test
    fun `the minimum stock and what anybody waits for stay, also when the number is lower`() {
        crusher = newCrusher()
        keep(COBBLE to 60)
        begin()
        put(house, COBBLE, 100)
        asked = listOf(COBBLE to 25)
        useUp(above = 10)
        rests(1000)
        assertEquals(listOf(86, 7, 0, 0), counts())
        asked = emptyList()
        until("it goes on") { all(COBBLE) < 86 }
        rests(1000)
        assertEquals(listOf(60, 20, 0, 0), counts())
    }

    @Test
    fun `sand or clay can be chosen, and of each kind before it the number stays`() {
        crusher = newCrusher()
        begin()
        put(house, COBBLE, 100)
        put(house, Material.GRAVEL, 3)
        useUp(above = 4, goal = 1)
        rests(1000)
        assertEquals(103 + 3, worth())
        assertEquals(listOf(4, 5), counts().take(2))
        set(Settings.USE_UP_FOR, 2)
        set(Settings.USE_UP_ABOVE, 0)
        until("it goes on") { all(Material.CLAY) > 0 }
        rests(1000)
        assertEquals(106, worth())
        // Of each kind less than two are left.
        assertTrue(counts().take(3).all { it < 2 }, "${counts()}")
    }

    @Test
    fun `a wish ends the load of what is over, and comes first`() {
        crusher = newCrusher(level = 3)
        begin()
        put(house, COBBLE, 800)
        useUp(above = 0)
        until("it is at it") { all(COBBLE) < 800 && "makes" in state }
        ticks(400)
        asked = listOf(Material.SAND to 4)
        val from = server.currentTick
        until("the sand is there") { all(Material.SAND) >= 4 }
        // Two steps, and what it was at goes home first. A whole load would be 2400 ticks.
        assertTrue(server.currentTick - from < 1200, "${server.currentTick - from}")
        rests()
        assertEquals(4, all(Material.SAND))
        assertEquals(800, worth())
    }

    @Test
    fun `a wish that nobody can fulfil does not keep it from what is over, nor make it run to and fro`() {
        crusher = newCrusher()
        begin()
        put(house, Material.SAND, 40)
        asked = listOf(Material.GRAVEL to 9)
        useUp(above = 0, goal = 2)
        rests(1000)
        assertEquals(listOf(0, 0, 0, 20), counts())
        // Two loads: out of the chest and into it.
        assertTrue(atChests < 20, "$atChests")
    }

    @Test
    fun `switched off in between it brings home what it has, and nothing is lost`() {
        crusher = newCrusher()
        begin()
        put(house, COBBLE, 100)
        useUp(above = 0)
        until("some is made") { "makes" in state }
        ticks(500)
        set(Settings.USE_UP, 0)
        rests()
        assertEquals(100, worth())
        assertTrue(all(Material.GRAVEL) in 1..4, "${counts()}")
        val before = counts()
        ticks(2000)
        assertEquals(before, counts())
    }

    @Test
    fun `a higher number in between ends the load, and what it has not crushed goes home`() {
        crusher = newCrusher(level = 5)
        begin()
        put(house, COBBLE, 400)
        useUp(above = 0)
        until("it has fetched a load") { "makes" in state }
        ticks(20)
        // All of them are in its hands.
        assertEquals(0, all(COBBLE))
        set(Settings.USE_UP_ABOVE, 390)
        rests(1000)
        assertEquals(listOf(390, 5, 0, 0), counts())
    }

    @Test
    fun `another choice in between ends the load of what is not wanted any more`() {
        crusher = newCrusher(level = 5)
        begin()
        put(house, Material.SAND, 300)
        useUp(above = 0, goal = 2)
        until("it has fetched a load") { "makes" in state }
        ticks(20)
        set(Settings.USE_UP_FOR, 0)
        rests(1000)
        assertEquals(listOf(0, 0, 300, 0), counts())
    }

    @Test
    fun `a stop in the middle loses nothing, and the switch is still on after it`() {
        crusher = newCrusher()
        begin()
        put(house, COBBLE, 40)
        useUp(above = 10)
        until("it is at it") { "makes" in state }
        ticks(500)
        until("the switch is stored") { Thread.sleep(1); storage.loadBuildingSettings()[crusher.id]?.size == 3 }
        ends()
        service.close()
        begin()
        rests(1000)
        assertEquals(listOf(10, 15, 0, 0), counts())
    }

    @Test
    fun `two Crushers together do not go below the number either`() {
        crusher = newCrusher()
        val other = newCrusher(x = 30, z = -30)
        begin()
        put(house, COBBLE, 70)
        useUp(above = 50)
        useUp(above = 50, of = other)
        rests(1500)
        assertEquals(listOf(50, 10, 0, 0), counts())
    }

    // ---- What the owner reads

    @Test
    fun `who lacks gravel, sand or clay reads that a Crusher makes it, also when there is none`() {
        begin()
        assertEquals("A Crusher makes gravel out of cobblestone, and there is none yet. Build one, or bring some gravel.", hint(Material.GRAVEL)!!.words)
        assertEquals("A Crusher makes sand out of gravel, and there is none yet. Build one, or bring some sand.", hint(Material.SAND)!!.words)
        assertEquals("A Crusher makes clay out of sand, and there is none yet. Build one, or bring some clay.", hint(Material.CLAY)!!.words)
        assertEquals("A Crusher makes clay balls out of clay, and there is none yet. Build one, or bring some clay balls.", hint(Material.CLAY_BALL)!!.words)
        assertNull(hint(COBBLE))
        ends()
        service.close()
        crusher = building("crusher", -10)
        // The only one there is the builder.
        storage.colonists.clear()
        worker(hut, job = "builder")
        begin()
        assertEquals("The Crusher makes clay, but nobody works there.", hint(Material.CLAY)!!.words)
        ends()
        service.close()
        worker(crusher)
        begin()
        assertNull(hint(Material.CLAY))
    }

    private fun open() {
        crushers.menuOf(crusher).single().click!!(player)
    }
    private val pictures get() = page!!.inventory.contents.filterNotNull()
    private fun click(title: String) {
        page!!.at(pictures.indexOfFirst { it.title == title })!!(player)
        page = page!!.again() as ClickMenu
    }

    @Test
    fun `its page has the switch, the number and the kinds, and says what it would take now`() {
        crusher = newCrusher()
        begin()
        put(house, COBBLE, 300)
        assertEquals("OFF Click to see and to change it", crushers.menuOf(crusher).single().picture.words)
        open()
        assertTrue(pictures.first().words.endsWith("It would crush now: 44 cobblestone"), pictures.first().words)
        assertEquals(listOf("Use up what is over", "OFF", "Keep 256 of each kind", "256 less", "64 less", "16 less", "16 more", "64 more", "256 more", "Make gravel", "Make sand", "Make clay"), pictures.map { it.title })
        click("OFF")
        click("64 less")
        click("Make sand")
        put(house, Material.GRAVEL, 200)
        page = page!!.again() as ClickMenu
        assertTrue(pictures.first().words.endsWith("To crush now: 108 cobblestone and 8 gravel"), pictures.first().words)
        assertEquals("Out of cobblestone and gravel, 1 from 2 each time Chosen", pictures.single { it.title == "Make sand" }.words)
        assertEquals("ON Makes sand and keeps 192 of each kind Click to see and to change it", crushers.menuOf(crusher).single().picture.words)
        repeat(30) { click("256 less") }
        assertEquals(0, service.settingIn(crusher, Settings.USE_UP_ABOVE))
        repeat(30) { click("256 more") }
        assertEquals(UseUp.MOST, service.settingIn(crusher, Settings.USE_UP_ABOVE))
        assertTrue(pictures.first().words.endsWith("Nothing is over now"))
        for (picture in pictures) for (line in picture.lore().orEmpty().map(::plain)) assertTrue(line.length in 1..40, line)
        val stranger = server.addPlayer()
        page!!.at(1)!!(stranger)
        assertEquals("This is no longer your colony.", plain(stranger.nextComponentMessage()!!))
        assertEquals(1, service.settingIn(crusher, Settings.USE_UP))
    }
}
