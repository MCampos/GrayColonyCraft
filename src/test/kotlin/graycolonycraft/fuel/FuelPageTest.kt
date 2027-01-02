package graycolonycraft.fuel

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.cook.CookFeature
import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.cook.CookTest
import graycolonycraft.cook.OvenMarks
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import graycolonycraft.placing.ClickMenu
import graycolonycraft.smelt.SMELTERY
import graycolonycraft.smelt.SMELTS
import graycolonycraft.smelt.SmeltFeature
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.block.Container
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.time.Instant
import java.util.UUID

/** What burns, and the page on which the owner chooses it, in a Smeltery and a Cookhouse. */
internal class FuelPageTest {
    private lateinit var server: ServerMock
    private lateinit var world: CookTest.LiveWorld
    private lateinit var player: PlayerMock
    private lateinit var service: ColonyService
    private lateinit var stores: Stores
    private lateinit var colony: Colony
    private lateinit var running: List<Running>
    private lateinit var smeltery: Building
    private lateinit var cookhouse: Building
    private var fails = false
    private val storage = object : MemoryStorage() {
        override fun setInBuilding(building: UUID, name: String, value: Int?) {
            if (fails) throw PassingStorageException(RuntimeException("planned"))
            super.setInBuilding(building, name, value)
        }
    }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        val plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        server.scheduler.cancelTasks(plugin)
        world = CookTest.LiveWorld()
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        player = server.addPlayer()
        player.teleport(org.bukkit.Location(world, 0.5, 70.0, 0.5))
        val place = BlockPosition(world.key.toString(), 0, 70, 0)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", place, 1, Instant.EPOCH)
        fun building(type: String, x: Int) = Building(UUID.randomUUID(), colony.id, type, 1, place.copy(x = x), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH).also { storage.buildings += it }
        smeltery = building(SMELTERY.type, 0)
        cookhouse = building(COOKHOUSE, 30)
        storage.stored += colony
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val people = Population(plugin, service, { emptyList() }) { _, _, _ -> null }
        stores = Stores(service)
        val shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, stores, people, { running }) { player, menu -> player.openInventory(menu.inventory) }
        running = emptyList()
        running = listOf(SmeltFeature.start(shared), CookFeature.start(shared))
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            OvenMarks.trades -= SMELTS
            MockBukkit.unmock()
        }
    }

    private fun plain(text: net.kyori.adventure.text.Component) = PlainTextComponentSerializer.plainText().serialize(text)
    private val ItemStack.title get() = plain(itemMeta.displayName() ?: itemMeta.itemName())
    private val ItemStack.words get() = lore().orEmpty().joinToString(" ", transform = ::plain)
    private fun buttonOf(building: Building): MenuEntry = running.flatMap { it.menuOf(building) }.single { it.picture.type == Material.COAL && it.picture.title == "Fuel" }

    /** The open page. After each click it is made again, as [graycolonycraft.placing.Placing] does. */
    private var page: ClickMenu? = null

    private fun open(building: Building) {
        buttonOf(building).click!!(player)
        page = player.openInventory.topInventory.holder as ClickMenu
    }

    private val pictures get() = page!!.inventory.contents.filterNotNull()
    private fun slotOf(type: Material) = pictures.drop(1).indexOfFirst { it.type == type } + 1

    private fun click(slot: Int, who: Player = player) {
        page!!.at(slot)!!(who)
        page = page!!.again() as ClickMenu
    }

    private fun wordsOf(type: Material) = pictures[slotOf(type)].words
    private fun eventually(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000
        while (!done() && System.nanoTime() < until) {
            Thread.sleep(1)
            server.scheduler.performOneTick()
        }
        assertTrue(done(), what)
    }

    private fun told() = generateSequence { player.nextComponentMessage() }.map(::plain).toList()

    @Test
    fun `all that burns in the game is there, without tools, coal first and then the shortest`() {
        val all = Fuel.all
        assertEquals(listOf(Material.COAL, Material.CHARCOAL), all.take(2).map { it.type })
        assertEquals(all.drop(2).map { it.ticks }.sorted(), all.drop(2).map { it.ticks })
        assertTrue(all.size > 200, "${all.size}")
        assertTrue(all.none { it.type.maxDurability > 0 || "CRIMSON" in it.type.name || it.type == Material.BUCKET })
        assertTrue(all.map { it.type }.containsAll(listOf(Material.STICK, Material.OAK_SAPLING, Material.LAVA_BUCKET, Material.BLAZE_ROD)))
    }

    @Test
    fun `how much a piece is worth is whole things, and never more than it burns for`() {
        fun of(type: Material) = Fuel.all.single { it.type == type }
        assertEquals(listOf(8, 3, 1, 0, 100), listOf(of(Material.COAL).makes(1), of(Material.OAK_LOG).makes(2), of(Material.STICK).makes(3), of(Material.BAMBOO).makes(3), of(Material.LAVA_BUCKET).makes(1)))
        for (fuel in Fuel.all) for (count in 1..64) {
            val pieces = fuel.piecesFor(count)
            assertTrue(fuel.makes(pieces) >= count && (pieces == 1 || fuel.makes(pieces - 1) < count), "${fuel.type} $count")
            assertTrue(pieces * (fuel.ticks / 2) >= 100 * count, "${fuel.type} $count")
        }
        val coal = of(Material.COAL)
        for (count in 1..64) assertEquals(count, coal.toGain(count).let { it - coal.piecesFor(it) }, "$count")
    }

    @Test
    fun `at first coal and charcoal burn, and wood in the Cookhouse, but in the Smeltery only for charcoal`() {
        assertEquals("May burn: coal, charcoal, planks or logs Click to choose what may burn", buttonOf(smeltery).picture.words)
        open(smeltery)
        assertEquals(54, pictures.size)
        assertTrue(wordsOf(Material.COAL).startsWith("ON One is enough for 8 items In all chests now: 0"), wordsOf(Material.COAL))
        assertTrue(wordsOf(Material.OAK_LOG).startsWith("ON, but only to make charcoal One is enough for 1.5 items"), wordsOf(Material.OAK_LOG))
        open(cookhouse)
        assertTrue(wordsOf(Material.OAK_LOG).startsWith("ON One is enough"), wordsOf(Material.OAK_LOG))
        assertTrue(emptyMap<String, Int>() == service.settingsIn(smeltery) && service.settingsIn(cookhouse).isEmpty())
    }

    @Test
    fun `a click changes it at once, in this building alone, and the picture stays where it is`() {
        open(smeltery)
        val slot = slotOf(Material.OAK_LOG)
        click(slot)
        assertTrue(wordsOf(Material.OAK_LOG).startsWith("OFF"))
        click(slot)
        assertTrue(wordsOf(Material.OAK_LOG).startsWith("ON One"))
        click(slot)
        assertTrue(wordsOf(Material.OAK_LOG).startsWith("ON, but only"))
        assertTrue(service.settingsIn(smeltery).isEmpty(), "as it was at first")
        click(slotOf(Material.COAL))
        assertEquals(mapOf("burns minecraft:coal" to 0), service.settingsIn(smeltery))
        assertTrue(service.settingsIn(cookhouse).isEmpty())
        assertFalse("coal" in buttonOf(smeltery).picture.words.substringBefore("charcoal"))
        assertTrue("May burn: coal," in buttonOf(cookhouse).picture.words)
    }

    @Test
    fun `the arrow turns the pages, and what is on comes first, and then what lies in a chest`() {
        val chest = stores.containersOf(world, smeltery)
        if (chest.isEmpty()) smeltery.design!!.parts.filterValues { it.block == "barrel" || it.block == "chest" }.forEach { (cell, part) ->
            val at = smeltery.site.at(cell)
            world.getBlockAt(at.x, at.y, at.z).type = Material.matchMaterial(part.block)!!
        }
        val place = stores.containersOf(world, smeltery).first().chest
        (world.getBlockAt(place.x, place.y, place.z).getState(false) as Container).inventory.addItem(ItemStack.of(Material.BLAZE_ROD, 5))
        open(smeltery)
        val seen = mutableListOf<Material>()
        val pages = (Fuel.all.size + 51) / 52
        repeat(pages) {
            seen += pictures.drop(1).dropLast(1).map { it.type }
            assertEquals("Page ${it + 1} of $pages", pictures.last().title)
            click(pictures.size - 1)
        }
        assertEquals("Page 1 of $pages", pictures.last().title)
        assertEquals(Fuel.all.map { it.type }.toSet(), seen.toSet())
        assertEquals(Fuel.all.size, seen.size)
        val on = Fuel.all.filter { it.type in FIRE || it.isWood }.map { it.type }
        assertEquals(on + Material.BLAZE_ROD, seen.take(on.size + 1))
        click(pictures.size - 1)
        assertTrue("One is enough for 12 items In all chests now: 5" in wordsOf(Material.BLAZE_ROD), wordsOf(Material.BLAZE_ROD))
    }

    @Test
    fun `with everything off the button says so, and a fuel that the game does not know does no harm`() {
        service.setIn(smeltery, "burns minecraft:peat", 1) {}
        Fuel.all.forEach { service.setIn(smeltery, "burns ${it.type.key}", 0) {} }
        assertTrue(buttonOf(smeltery).picture.words.startsWith("Nothing may burn here"), buttonOf(smeltery).picture.words)
    }

    @Test
    fun `only the owner changes it, and not in a building that is gone`() {
        open(smeltery)
        assertEquals(player.uniqueId, page!!.colony.owner)
        val stranger = server.addPlayer()
        click(slotOf(Material.COAL), stranger)
        assertEquals("This is no longer your colony.", plain(stranger.nextComponentMessage()!!))
        assertTrue(service.settingsIn(smeltery).isEmpty())
    }

    @Test
    fun `what could not be saved is taken back, and the owner reads it`() {
        open(smeltery)
        fails = true
        click(slotOf(Material.COAL))
        assertEquals(1, service.settingsIn(smeltery).size)
        eventually("it is taken back") { service.settingsIn(smeltery).isEmpty() }
        assertEquals("That could not be saved, so nothing has changed for the coal.", told().last())
    }

    @Test
    fun `no line is wider than the other pages`() {
        open(smeltery)
        repeat((Fuel.all.size + 51) / 52) {
            for (picture in pictures) for (line in picture.lore().orEmpty().map(::plain)) assertTrue(line.length in 1..40, line)
            click(pictures.size - 1)
        }
    }

    @Test
    fun `other buildings have no such button`() {
        assertTrue(running.flatMap { it.menuOf(smeltery.copy(type = Blueprints.BUILDERS_HUT.name)) }.none { it.picture.title == "Fuel" })
    }
}
