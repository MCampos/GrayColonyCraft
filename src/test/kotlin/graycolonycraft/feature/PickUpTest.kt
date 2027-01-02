package graycolonycraft.feature

import com.destroystokyo.paper.event.block.BlockDestroyEvent
import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Several
import graycolonycraft.building.Stores
import graycolonycraft.building.jobsOf
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.life.Shelter
import graycolonycraft.npc.Population
import net.kyori.adventure.text.Component.text
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.damage.DamageType
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Allay
import org.bukkit.entity.Chicken
import org.bukkit.entity.Cow
import org.bukkit.entity.Entity
import org.bukkit.entity.Item
import org.bukkit.entity.Mob
import org.bukkit.entity.Wolf
import org.bukkit.entity.Zombie
import org.bukkit.event.block.BlockDropItemEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityDropItemEvent
import org.bukkit.event.entity.ItemSpawnEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.damage.DamageSourceMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

/**
 * What colonists pick up on their way, with bodies that are fakes. The chest of the Builder's Hut is at 20, 70, 0 or near it, that of the [Pump] at
 * 0, 70, 0. The colony has a builder, a pumper, one without a job and a child.
 */
internal class PickUpTest {
    private inner class FakeBody(val who: Colonist, start: Location) : Body {
        var at: Location? = start.clone()
        var target: Location? = null

        init {
            registry.add(who.id)
        }

        override val location get() = at?.clone()
        override val walking get() = target != null
        override fun walkTo(place: Location, slowly: Boolean) {
            // Who walks about without a purpose stays where the test has put it.
            if (!slowly) target = place.clone()
        }

        override fun putAt(place: Location) {
            target = null
            at = place.clone()
        }

        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() {
            registry.remove(who.id)
            at = null
            target = null
        }

        fun tick() {
            val to = target ?: return
            val here = at ?: return
            val way = to.toVector().subtract(here.toVector())
            if (way.length() < 0.01) target = null
            else at = here.clone().add(way.clone().multiply(minOf(0.25, way.length()) / way.length()))
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var people: Population
    private lateinit var shared: Shared
    private lateinit var home: Colony
    private lateinit var pump: Building
    private lateinit var hut: Building
    private var running: List<Running> = emptyList()
    private val storage = MemoryStorage()
    private val registry = BodyRegistry()
    private val bodies = mutableListOf<FakeBody>()
    private var onDuty = false
    private var hides = false

    /** What the data of the world had at each save. */
    private val saves = mutableListOf<Set<String>>()

    private lateinit var idle: Colonist
    private lateinit var child: Colonist

    /** As a storm does it. */
    private val hiding = object : Activity {
        override val what = "hides"
        override val priority = Activity.INSIDE
        override val isInside = true
        override fun wants(who: Colonist, colony: Colony, world: org.bukkit.World) = hides
        override fun look(who: Colonist, body: Body?, world: org.bukkit.World) = true
    }

    @BeforeEach
    fun start() {
        Features.use(Features.standard + Pump)
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        // Its own features know nothing of the colony here.
        server.scheduler.cancelTasks(plugin)
        world = object : WorldMock(Material.GRASS_BLOCK, 69) {
            // The mock cannot save.
            override fun save() {
                saves += persistentDataContainer.keys.map { it.key }.toSet()
            }
        }
        server.addWorld(world)
        for (x in -4..4) for (z in -4..4) world.loadChunk(x, z)
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 5.5)
        home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", at(0, 70, 8), 1, Instant.EPOCH)
        pump = building("pump", 0, 0)
        hut = building(Blueprints.BUILDERS_HUT.name, 20, 0)
        storage.stored += home
        val all = List(4) { Colonist(UUID.randomUUID(), home.id, "Body$it", Instant.EPOCH.plusSeconds(it.toLong())) }
        storage.colonists += all
        storage.lives[all[3].id] = Life(childSince = Instant.now())
        child = all[3]
        idle = all[2]
        world.getBlockAt(0, 70, 0).type = Material.CHEST
        begin()
        val chest = Stores(service).chestOf(hut)!!
        world.getBlockAt(chest.x, chest.y, chest.z).type = Material.CHEST
        until("all are there") { all.all { bodyOf(it)?.at != null } }
        assertEquals("pumper", service.jobsOf(home).single { it.first.id == service.workerOf(pump)!!.id }.second.id)
        assertEquals("none", service.jobsOf(home).single { it.first.id == idle.id }.second.id)
    }

    private fun begin() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        people = Population(plugin, service, { running.flatMap { it.activities } }) { who, _, place -> FakeBody(who, place).also { bodies += it } }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }, Stores(service), people, { running }) { _, _ -> }
        val others = object : Running {
            override val activities = listOf(hiding)
            override fun onDuty(who: Colonist) = onDuty
        }
        running = listOf(Pump.start(shared), Shelter(shared), others, PickUp(shared))
        server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
        people.start()
    }

    /** The plugin stops and starts again. */
    private fun restart() {
        end()
        begin()
    }

    private fun end() {
        running.reversed().forEach { it.close() }
        running = emptyList()
        people.close()
        service.close()
        server.scheduler.cancelTasks(plugin)
        bodies.clear()
    }

    @AfterEach
    fun stop() {
        Pump.dirt.clear()
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
            Features.use(Features.standard)
        }
        registry.assertNoError()
    }

    private fun at(x: Int, y: Int, z: Int) = BlockPosition(world.key.toString(), x, y, z)

    private fun building(type: String, x: Int, z: Int) =
        Building(UUID.randomUUID(), home.id, type, 1, at(x, 70, z), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH).also { storage.buildings += it }

    private fun bodyOf(who: Colonist) = people.personOf(who)?.body as FakeBody?
    private fun chestOf(building: Building): Inventory =
        Stores(service).chestOf(building)!!.let { (world.getBlockAt(it.x, it.y, it.z).state as Chest).blockInventory }

    private fun Inventory.count(type: Material) = contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun Inventory.fill() = repeat(size) { setItem(it, ItemStack.of(Material.STONE, 64)) }
    private fun seconds(count: Int) = server.scheduler.performTicks(count * 20L)
    private fun lying(type: Material) = world.entities.filterIsInstance<Item>().filter { it.itemStack.type == type }.sumOf { it.itemStack.amount }
    private fun carried(who: Colonist) =
        running.flatMap { it.about(who) }.singleOrNull { it.startsWith("Has picked up") }?.filter(Char::isDigit)?.toInt() ?: 0

    private fun until(what: String, most: Int = 120, done: () -> Boolean) {
        repeat(most * 10) {
            if (done()) return
            server.scheduler.performTicks(2)
        }
        assertTrue(done(), what)
    }

    private fun drop(stack: ItemStack, x: Double = -20.5, z: Double = 20.5): Item =
        world.dropItem(Location(world, x, 70.0, z), stack).also { it.pickupDelay = 0 }

    /** What an animal has left there that nobody has killed. */
    private fun loose(stack: ItemStack, x: Double = -20.5, z: Double = 20.5): Item = drop(stack, x, z).also { die(world.spawn(it.location, Cow::class.java), it) }

    private fun loose(type: Material, count: Int = 1, x: Double = -20.5, z: Double = 20.5) = loose(ItemStack.of(type, count), x, z)

    /** As the game does it: first the event, then its things appear. */
    private fun die(being: Mob, vararg items: Item) {
        server.pluginManager.callEvent(EntityDeathEvent(being, DamageSourceMock(DamageType.GENERIC, null, null, null), items.map { it.itemStack }.toMutableList()))
        being.remove()
        items.forEach { server.pluginManager.callEvent(ItemSpawnEvent(it)) }
    }

    /** Walks past [x], [z], from three blocks before it to three behind it. */
    private fun walkPast(who: Colonist, x: Double = -20.5, z: Double = 20.5) {
        val body = bodyOf(who)!!
        body.at = Location(world, x - 3, 70.0, z)
        body.target = Location(world, x + 3, 70.0, z)
        server.scheduler.performTicks(26)
    }

    private fun worn() = ItemStack.of(Material.IRON_PICKAXE).also { stack ->
        stack.editMeta { (it as Damageable).damage = 7 }
        stack.addEnchantment(Enchantment.EFFICIENCY, 2)
    }

    // ---- On the way

    @Test
    fun `who walks by picks it up without stopping, and brings it to the store when it has nothing to do`() {
        val apples = loose(Material.APPLE, 3)
        val far = loose(Material.APPLE, 5, z = 23.5)
        walkPast(idle)
        assertFalse(apples.isValid)
        assertTrue(far.isValid)
        assertEquals(3, carried(idle))
        assertEquals(0, chestOf(hut).count(Material.APPLE))
        assertEquals(-17.5, bodyOf(idle)!!.at!!.x, 0.6)
        until("it is in the store") { chestOf(hut).count(Material.APPLE) == 3 }
        assertEquals(0, carried(idle))
        seconds(30)
        assertEquals(3 to 5, chestOf(hut).count(Material.APPLE) to lying(Material.APPLE))
        assertNull(people.personOf(idle)!!.calledAway)
    }

    @Test
    fun `what has a name, an enchantment or wear is picked up and stays what it is, one at a time`() {
        val named = ItemStack.of(Material.BONE, 2).also { stack -> stack.editMeta { it.customName(text("Rex")) } }
        val first = loose(worn())
        walkPast(idle)
        val second = loose(named)
        walkPast(idle)
        assertEquals(false to true, first.isValid to second.isValid)
        until("it is in the store") { chestOf(hut).count(Material.IRON_PICKAXE) == 1 }
        walkPast(idle)
        until("the other one too") { chestOf(hut).count(Material.BONE) == 2 }
        assertEquals(setOf(worn(), named), chestOf(hut).contents.filterNotNull().toSet())
        assertEquals(0, lying(Material.BONE) + lying(Material.IRON_PICKAXE))
    }

    @Test
    fun `what is somebody's, has just fallen or lies outside the claim stays`() {
        val his = drop(ItemStack.of(Material.APPLE))
        val fresh = loose(Material.BONE).also { it.pickupDelay = 40 }
        val owned = loose(Material.LEATHER).also { it.owner = UUID.randomUUID() }
        repeat(2) { walkPast(idle) }
        val away = home.claim.let { claim -> generateSequence(0) { it - 1 }.first { !claim.containsBlock(world.key.toString(), it, 20) } } + 0.5
        val outside = loose(Material.STRING, x = away)
        walkPast(idle, x = away)
        assertTrue(listOf(his, fresh, owned, outside).all { it.isValid })
        assertEquals(0, carried(idle))
    }

    @Test
    fun `nobody picks up anything who is a child, stands, is on duty or ought to be inside, nor while the owner is away`() {
        val item = loose(Material.APPLE)
        walkPast(child)
        bodyOf(idle)!!.at = item.location
        seconds(2)
        assertTrue(item.isValid, "a child, or standing")
        onDuty = true
        walkPast(idle)
        assertTrue(item.isValid, "on duty")
        onDuty = false
        hides = true
        walkPast(idle)
        assertTrue(item.isValid, "bad weather")
        hides = false
        shared.alarm.raise(home, ticks = 30)
        walkPast(idle)
        assertTrue(item.isValid, "an alarm")
        seconds(3)
        player.disconnect()
        walkPast(idle)
        assertTrue(item.isValid, "the owner is away")
        player.reconnect()
        walkPast(idle)
        assertFalse(item.isValid)
    }

    @Test
    fun `it leaves lying what the store has no room for, and keeps what does not go in any more`() {
        chestOf(hut).fill()
        val item = loose(Material.APPLE)
        val special = loose(worn())
        walkPast(idle)
        assertTrue(item.isValid && special.isValid)
        chestOf(hut).setItem(5, null)
        walkPast(idle)
        assertFalse(item.isValid || special.isValid)
        chestOf(hut).fill()
        seconds(40)
        assertEquals(2, carried(idle))
        assertNull(people.personOf(idle)!!.calledAway)
        chestOf(hut).setItem(5, null)
        until("one is in", most = 400) { carried(idle) == 1 }
        chestOf(hut).setItem(6, null)
        until("both are in", most = 400) { carried(idle) == 0 }
        assertEquals(1 to 1, chestOf(hut).count(Material.APPLE) to chestOf(hut).count(Material.IRON_PICKAXE))
    }

    @Test
    fun `nine stacks are all that it carries`() {
        val types = listOf(
            Material.APPLE, Material.BONE, Material.LEATHER, Material.STRING, Material.BEEF, Material.FEATHER, Material.EGG, Material.STICK, Material.ARROW, Material.DIRT,
        )
        val items = types.map { loose(it) }
        walkPast(idle)
        assertEquals(9, carried(idle))
        assertEquals(1, items.count { it.isValid })
    }

    @Test
    fun `a worker goes on working, and has rid itself of it when it comes to its chest`() {
        for (x in 5..8) {
            (world.getBlockAt(x, 70, 10).apply { type = Material.DIRT } as BlockMock).setDrops(listOf(ItemStack.of(Material.DIRT)))
            Pump.dirt += at(x, 70, 10)
        }
        val worker = service.workerOf(pump)!!
        until("it works, far from its chest") { people.personOf(worker)!!.atWork && bodyOf(worker)!!.run { walking && at!!.x > 4 && at!!.z > 8 } }
        val here = bodyOf(worker)!!.at!!
        val item = loose(Material.APPLE, x = here.x, z = here.z)
        until("it has it", most = 2) { !item.isValid }
        assertEquals(1, carried(worker))
        var called: String? = null
        until("it is in its chest") {
            called = called ?: people.personOf(worker)!!.calledAway
            chestOf(pump).count(Material.APPLE) == 1
        }
        assertNull(called)
        until("the work is done") { chestOf(pump).count(Material.DIRT) == 4 }
        assertEquals(0, carried(worker) + chestOf(hut).count(Material.APPLE))
    }

    @Test
    fun `who comes by the chest leaves it there without standing still`() {
        loose(Material.APPLE)
        walkPast(idle)
        val chest = Stores(service).chestOf(hut)!!
        val body = bodyOf(idle)!!
        body.at = Location(world, chest.x - 1.5, 70.0, chest.z + 2.5)
        body.target = Location(world, chest.x + 30.5, 70.0, chest.z + 2.5)
        server.scheduler.performTicks(8)
        assertTrue(body.walking)
        assertEquals(0 to 1, carried(idle) to chestOf(hut).count(Material.APPLE))
    }

    @Test
    fun `it goes into the first container with room, and passes the others by`() {
        val stores = shared.stores
        // As with a warehouse: the own hut comes first.
        stores.instead = { building, own ->
            if (building.id == hut.id) Several(own.name, own, { own.from }, { own.into + stores.containersOf(world, pump) }) else own
        }
        loose(Material.APPLE)
        walkPast(idle)
        walkPast(idle, x = 0.5, z = 2.5)
        assertEquals(1 to 0, carried(idle) to chestOf(pump).count(Material.APPLE))
        until("it is at home") { chestOf(hut).count(Material.APPLE) == 1 }
        loose(Material.BONE)
        walkPast(idle)
        stores.containersOf(world, hut).forEach { place ->
            (world.getBlockAt(place.chest.x, place.chest.y, place.chest.z).getState(false) as Container).inventory.fill()
        }
        until("it is in the other one") { chestOf(pump).count(Material.BONE) == 1 }
        assertEquals(0, carried(idle))
    }

    // ---- Stop, start and death

    @Test
    fun `over a stop it keeps what it has, once, and the world is saved without it before it goes into a chest`() {
        loose(Material.APPLE, 3)
        loose(worn())
        walkPast(idle)
        restart()
        val kept = world.persistentDataContainer.keys.map { it.key }.toSet()
        assertEquals(2, kept.size)
        saves.clear()
        until("it is in the store") { chestOf(hut).count(Material.APPLE) == 3 }
        assertTrue(saves.first().none { it in kept && !it.startsWith("tool_") })
        assertEquals(worn(), chestOf(hut).contents.filterNotNull().single { it.type == Material.IRON_PICKAXE })
        restart()
        seconds(40)
        assertEquals(3 to 1, chestOf(hut).count(Material.APPLE) to chestOf(hut).count(Material.IRON_PICKAXE))
        assertEquals(0, lying(Material.APPLE) + lying(Material.IRON_PICKAXE))
    }

    @Test
    fun `what a dead one had picked up is for the owner to fetch, all of it, once`() {
        loose(Material.APPLE, 3)
        loose(worn())
        walkPast(idle)
        val hands = running.last().lost(idle)!!
        assertEquals(mapOf(Material.APPLE to 3), hands.contents)
        assertNull(hands.tool)
        val special = world.entities.filterIsInstance<Item>().single { it.itemStack.type == Material.IRON_PICKAXE }
        assertEquals(worn(), special.itemStack)
        assertFalse(LooseThings.isNobodys(special))
        assertEquals(0, carried(idle))
        end()
        assertTrue(world.persistentDataContainer.keys.isEmpty())
        begin()
    }

    @Test
    fun `who dies right after a start has it once, and the world is saved without it before it drops`() {
        loose(Material.APPLE, 3)
        loose(worn())
        walkPast(idle)
        restart()
        val kept = world.persistentDataContainer.keys.map { it.key }.toSet()
        assertEquals(2, kept.size)
        saves.clear()
        assertEquals(mapOf(Material.APPLE to 3), running.last().lost(idle)!!.contents)
        assertTrue(saves.first().none { it in kept && !it.startsWith("tool_") })
        assertEquals(1, lying(Material.IRON_PICKAXE))
        saves.clear()
        assertTrue(running.last().lost(idle)!!.isEmpty)
        assertEquals(0 to 1, saves.size to lying(Material.IRON_PICKAXE))
    }

    // ---- What belongs to nobody

    /** Whether anybody may have [item] now, and after a minute. */
    private fun mayHave(item: Item): Pair<Boolean, Boolean> {
        item.ticksLived = 1
        val now = LooseThings.isNobodys(item)
        item.ticksLived = 1200
        return now to LooseThings.isNobodys(item)
    }

    private val never = false to false
    private val later = false to true
    private val atOnce = true to true

    private fun <T : Mob> being(type: Class<T>): T = world.spawn(Location(world, -20.5, 70.0, 20.5), type)

    @Test
    fun `what a creature leaves is the player's for a minute if he has killed it, and nobody's else`() {
        val beef = drop(ItemStack.of(Material.BEEF, 2))
        die(being(Cow::class.java), beef)
        assertEquals(atOnce, mayHave(beef))
        val hunted = drop(ItemStack.of(Material.BEEF, 2))
        die(being(Cow::class.java).also { it.killer = player }, hunted)
        assertEquals(later, mayHave(hunted))
    }

    @Test
    fun `what falls in the same tick as the things of a dead creature is not taken for one of them`() {
        // The event comes with it.
        fun appears(count: Int = 2, x: Double = -20.5, thrower: UUID? = null): Item =
            world.dropItem(Location(world, x, 70.0, 20.5), ItemStack.of(Material.BEEF, count)) { it.thrower = thrower }
        fun dies(being: Mob, count: Int) {
            val drops = MutableList(count) { ItemStack.of(Material.BEEF, 2) }
            server.pluginManager.callEvent(EntityDeathEvent(being, DamageSourceMock(DamageType.GENERIC, null, null, null), drops))
        }
        dies(being(Cow::class.java), 1)
        assertEquals(listOf(atOnce, never), List(2) { mayHave(appears()) }, "one more than it had")
        dies(being(Cow::class.java), 3)
        assertEquals(atOnce, mayHave(appears()))
        assertEquals(never, mayHave(appears(count = 3)), "not out of that cow")
        assertEquals(never, mayHave(appears()), "after something else")
        dies(being(Cow::class.java), 1)
        assertEquals(never, mayHave(appears(x = -19.0)), "at another place")
        dies(being(Cow::class.java), 1)
        dies(being(Allay::class.java), 1)
        assertEquals(never, mayHave(appears()), "after another death")
        dies(being(Cow::class.java), 1)
        assertEquals(never, mayHave(appears(thrower = player.uniqueId)), "thrown")
        assertEquals(never, mayHave(appears()), "after something thrown")
        val cane = world.getBlockAt(-21, 70, 20).also { it.type = Material.SUGAR_CANE }
        dies(being(Cow::class.java), 1)
        server.pluginManager.callEvent(BlockDestroyEvent(cane, Material.AIR.createBlockData(), cane.blockData, 0, true))
        assertEquals(later, mayHave(appears()), "out of the block")
        cane.type = Material.AIR
        assertEquals(never, mayHave(appears()), "after something out of a block")
    }

    @Test
    fun `what a creature was given or has picked up stays somebody's`() {
        val sword = ItemStack.of(Material.IRON_SWORD)
        fun zombie(chance: Float) = being(Zombie::class.java).also {
            it.equipment.setItem(EquipmentSlot.HAND, sword)
            it.equipment.setDropChance(EquipmentSlot.HAND, chance)
        }
        val found = drop(sword)
        val flesh = drop(ItemStack.of(Material.ROTTEN_FLESH))
        die(zombie(2f), found, flesh)
        assertEquals(never to atOnce, mayHave(found) to mayHave(flesh))
        val its = drop(sword)
        die(zombie(0.085f), its)
        assertEquals(atOnce, mayHave(its))
        val lead = drop(ItemStack.of(Material.LEAD))
        die(being(Cow::class.java), lead)
        assertEquals(never, mayHave(lead))
        val armour = drop(ItemStack.of(Material.WOLF_ARMOR))
        die(being(Wolf::class.java).also { it.isTamed = true }, armour)
        assertEquals(never, mayHave(armour))
        val given = drop(ItemStack.of(Material.DIAMOND))
        die(being(Allay::class.java), given)
        assertEquals(never, mayHave(given))
    }

    @Test
    fun `an egg is nobody's, what else a creature lets fall is not`() {
        val egg = drop(ItemStack.of(Material.EGG))
        val lead = drop(ItemStack.of(Material.LEAD))
        val hen: Entity = being(Chicken::class.java)
        listOf(egg, lead).forEach { server.pluginManager.callEvent(EntityDropItemEvent(hen, it)) }
        assertEquals(atOnce to never, mayHave(egg) to mayHave(lead))
        val carried = drop(ItemStack.of(Material.EGG))
        server.pluginManager.callEvent(EntityDropItemEvent(being(Zombie::class.java), carried))
        assertEquals(never, mayHave(carried))
    }

    @Test
    fun `what drops from a block that loses its hold counts after a minute, and what was in a block never`() {
        val block = world.getBlockAt(-21, 70, 20)
        fun destroy(type: Material): Item {
            block.type = type
            server.pluginManager.callEvent(BlockDestroyEvent(block, Material.AIR.createBlockData(), block.blockData, 0, true))
            return drop(ItemStack.of(Material.SUGAR_CANE)).also { server.pluginManager.callEvent(ItemSpawnEvent(it)) }
        }
        assertEquals(later, mayHave(destroy(Material.SUGAR_CANE)))
        block.type = Material.AIR
        val after = drop(ItemStack.of(Material.SUGAR_CANE)).also { server.pluginManager.callEvent(ItemSpawnEvent(it)) }
        assertEquals(never, mayHave(after))
        server.scheduler.performOneTick()
        assertEquals(never, mayHave(destroy(Material.CHEST)))
        block.type = Material.JUKEBOX
        val disc = drop(ItemStack.of(Material.MUSIC_DISC_CAT))
        server.pluginManager.callEvent(BlockDropItemEvent(block, block.state, player, mutableListOf(disc)))
        assertEquals(never, mayHave(disc))
        assertEquals(never, mayHave(destroy(Material.RED_BED)))
        val bed = drop(ItemStack.of(Material.RED_BED))
        server.pluginManager.callEvent(BlockDropItemEvent(block, block.state, player, mutableListOf(bed)))
        assertEquals(never, mayHave(bed))
    }
}
