package graycolonycraft.skill

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Builds
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Stores
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.feature.Activity
import graycolonycraft.feature.Carried
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/** One colonist, who is clicked on. What it carries and what it does say the tests. */
internal class TalksTest {
    private inner class FakeBody(place: Location) : Body {
        val looks = PlayerMock(server, "Body", UUID.randomUUID())
        var at: Location? = place.clone()
        var face: Location? = null
        var goneOn = 0
        override var onGround = true
        override val location get() = at?.clone()
        override val walking = false
        override val being: LivingEntity get() = looks
        override fun isSeenAs(entity: Entity) = entity === looks
        override fun attend(face: Location) {
            this.face = face.clone()
        }

        override fun goOn() {
            face = null
            goneOn++
        }

        override fun walkTo(place: Location, slowly: Boolean) = Unit
        override fun putAt(place: Location) {
            at = place.clone()
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() {
            at = null
        }
    }

    /** What it wants to do by itself, and how often it got to that. */
    private inner class Doing(override val priority: Int) : Activity {
        override val what = "it does something"
        var isOn = false
        var looks = 0
        var ends = 0
        override fun wants(who: Colonist, colony: Colony, world: World) = isOn
        override fun look(who: Colonist, body: Body?, world: World): Boolean {
            looks++
            return true
        }

        override fun end(who: Colonist, body: Body?) {
            ends++
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var colony: Colony
    private lateinit var player: PlayerMock
    private lateinit var talks: Talks
    private lateinit var body: FakeBody
    private val storage = MemoryStorage()
    private val sleep = Doing(Activity.SLEEP)
    private val flight = Doing(Activity.FLEE)
    private var goods: Map<Material, Int> = mapOf(Material.OAK_PLANKS to 130)
    private var isAlert = false
    private val who = Colonist(UUID.randomUUID(), UUID.randomUUID(), "Ada", Instant.EPOCH)

    private val working = object : Running {
        override fun carriedBy(who: Colonist) = Carried(goods, Material.STONE_AXE)
        override fun isAlert(who: Colonist) = isAlert
    }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = WorldMock(Material.GRASS_BLOCK, 69)
        server.addWorld(world)
        for (x in -3..3) for (z in -3..3) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 3.5)
        colony = Colony(who.colony, player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        storage.stored += colony
        storage.colonists += who
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val stores = Stores(service)
        people = Population(plugin, service, { listOf(sleep, flight) }) { one, _, place -> FakeBody(place).also { if (one.id == who.id) body = it } }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { listOf(working) }) { to, menu -> to.openInventory(menu.inventory) }
        talks = Talks(shared, PeoplePages(shared))
        people.start()
        ticks(40)
        assertTrue(::body.isInitialized)
    }

    @AfterEach
    fun stop() {
        try {
            talks.close()
            service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun ticks(count: Int) = server.scheduler.performTicks(count.toLong())
    private fun click(by: PlayerMock = player, hand: EquipmentSlot = EquipmentSlot.HAND) = PlayerInteractEntityEvent(by, body.looks, hand).also(server.pluginManager::callEvent)
    private fun pageOf(one: PlayerMock = player): PageMenu? {
        val top: Inventory? = one.openInventory.topInventory
        return top?.holder as? PageMenu
    }

    private fun nameOf(item: ItemStack?) = item?.itemMeta?.let { it.displayName() ?: it.itemName() }?.let(PlainTextComponentSerializer.plainText()::serialize)
    private fun names(one: PlayerMock = player) = one.openInventory.topInventory.contents.mapNotNull(::nameOf)
    private fun isHeld() = people.personOf(who)!!.isHeld

    @Test
    fun `a click opens its page with what it carries, and it looks at the player until that is closed`() {
        assertTrue(click().isCancelled)
        assertEquals(who.id, pageOf()?.about)
        assertTrue("Carries: 130 oak planks" in names(), "${names()}")
        assertEquals(player.eyeLocation, body.face)
        player.location = Location(world, 2.5, 70.0, 3.5)
        ticks(2)
        assertEquals(player.eyeLocation, body.face)
        ticks(100)
        assertEquals(true to 0, isHeld() to body.goneOn)
        player.closeInventory()
        ticks(2)
        assertEquals(false to 1, isHeld() to body.goneOn)
        ticks(100)
        assertEquals(1, body.goneOn)
    }

    @Test
    fun `the other hand opens nothing, and nothing in it is used`() {
        assertTrue(click(hand = EquipmentSlot.OFF_HAND).isCancelled)
        assertNull(pageOf())
        assertFalse(isHeld())
        player.inventory.setItemInMainHand(ItemStack.of(Material.NAME_TAG))
        assertTrue(click().isCancelled)
        assertEquals(ItemStack.of(Material.NAME_TAG), player.inventory.itemInMainHand)
    }

    @Test
    fun `somebody else reads why not, and does not stop it`() {
        val visitor = server.addPlayer()
        visitor.location = player.location
        assertTrue(click(visitor).isCancelled)
        assertNull(pageOf(visitor))
        assertFalse(isHeld())
        assertTrue("Only its owner" in PlainTextComponentSerializer.plainText().serialize(visitor.nextComponentMessage()!!))
    }

    @Test
    fun `who has a building in the hand places it`() {
        player.inventory.setItemInMainHand(BuildingItem.of(Blueprints.BUILDERS_HUT))
        click()
        assertNull(pageOf())
        assertFalse(isHeld())
    }

    @Test
    fun `no click takes anything out or puts anything in`() {
        player.inventory.setItem(0, ItemStack.of(Material.DIRT, 5))
        click()
        val view = player.openInventory
        val own = player.inventory.contents.map { it?.clone() }
        val page = view.topInventory.contents.map { it?.clone() }
        val slot = page.indexOfFirst { nameOf(it)?.startsWith("Carries: ") == true }
        for (type in ClickType.entries) for (one in listOf(slot, view.topInventory.size)) {
            val event = player.simulateInventoryClick(view, type, one)
            assertTrue(event.isCancelled, "$type $one")
        }
        assertEquals(own, player.inventory.contents.toList())
        assertEquals(page, view.topInventory.contents.toList())
        assertTrue(player.itemOnCursor.isEmpty)
        assertEquals(mapOf(Material.OAK_PLANKS to 130), goods)
    }

    @Test
    fun `two players hold it until the last has closed`() {
        val second = server.addPlayer()
        second.location = Location(world, -3.5, 70.0, 0.5)
        click()
        talks.begin(second, colony, who)
        player.closeInventory()
        ticks(2)
        assertEquals(second.eyeLocation to 0, body.face to body.goneOn)
        second.closeInventory()
        ticks(2)
        assertEquals(false to 1, isHeld() to body.goneOn)
    }

    @Test
    fun `it goes on when the player leaves the server, dies or goes to another world`() {
        click()
        player.disconnect()
        ticks(2)
        assertFalse(isHeld())
        player.reconnect()
        click()
        assertTrue(isHeld())
        player.health = 0.0
        ticks(2)
        assertFalse(isHeld())
        assertEquals(2, body.goneOn)
        val second = server.addPlayer()
        second.location = Location(world, 0.5, 70.0, 3.5)
        talks.begin(second, colony, who)
        assertTrue(isHeld())
        second.location = Location(server.addSimpleWorld("elsewhere"), 0.5, 70.0, 0.5)
        ticks(2)
        assertFalse(isHeld())
    }

    @Test
    fun `after a minute it goes on, and the page stays open`() {
        click()
        ticks(Talks.LONGEST - 2)
        assertTrue(isHeld())
        ticks(4)
        assertFalse(isHeld())
        assertEquals(who.id, pageOf()?.about)
        ticks(200)
        assertEquals(false to 1, isHeld() to body.goneOn)
    }

    @Test
    fun `many kinds go on a page of their own, which holds it too, and the way back to everybody does not`() {
        goods = listOf(
            Material.STONE, Material.DIRT, Material.SAND, Material.GRAVEL, Material.COAL, Material.STRING,
            Material.OAK_LOG, Material.OAK_PLANKS, Material.GLASS, Material.BRICKS, Material.BREAD, Material.APPLE,
        ).associateWith { 3 }
        click()
        fun press(name: String) {
            val slot = player.openInventory.topInventory.contents.indexOfFirst { nameOf(it)?.startsWith(name) == true }
            assertTrue(slot >= 0, "$name: ${names()}")
            player.simulateInventoryClick(player.openInventory, ClickType.LEFT, slot)
            ticks(4)
        }
        press("And ")
        assertEquals(12, names().count { it.startsWith("Carries: 3 ") }, "${names()}")
        assertTrue(isHeld())
        press("Back to Ada")
        assertTrue(isHeld())
        assertEquals(0, body.goneOn)
        press("Back")
        assertNull(pageOf()!!.about)
        assertFalse(isHeld())
    }

    @Test
    fun `who sleeps sleeps on, and nothing that it does by itself goes on or ends meanwhile`() {
        sleep.isOn = true
        ticks(40)
        val before = sleep.looks
        assertTrue(before > 0)
        click()
        sleep.isOn = false
        ticks(200)
        assertEquals(before to 0, sleep.looks to sleep.ends)
        player.closeInventory()
        ticks(40)
        assertEquals(1, sleep.ends)
    }

    @Test
    fun `who has to flee does not wait for the page`() {
        click()
        flight.isOn = true
        ticks(40)
        assertFalse(isHeld())
        assertTrue(flight.looks > 0)
        flight.isOn = false
        ticks(40)
        assertTrue(isHeld())
    }

    @Test
    fun `who fights, falls, burns or was just hurt is not held, and is afterwards`() {
        val reasons = listOf<(Boolean) -> Unit>({ isAlert = it }, { body.onGround = !it }, { body.looks.fireTicks = if (it) 50 else 0 }, { body.looks.noDamageTicks = if (it) 20 else 0 })
        click()
        for ((number, reason) in reasons.withIndex()) {
            assertTrue(isHeld(), "$number")
            reason(true)
            ticks(2)
            assertFalse(isHeld(), "$number")
            reason(false)
            ticks(2)
        }
        assertTrue(isHeld())
    }

    @Test
    fun `on a ladder it does not sink`() {
        body.at!!.add(0.0, 0.5, 0.0)
        world.getBlockAt(body.at!!).type = Material.LADDER
        body.onGround = false
        val here = body.location!!
        click()
        assertTrue(isHeld())
        body.at = here.clone().subtract(0.0, 0.3, 0.0)
        ticks(2)
        assertEquals(here, body.location)
    }
}
