package graycolonycraft.food

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Several
import graycolonycraft.building.Stock
import graycolonycraft.building.Stores
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.colony.untilStored
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.npc.Population
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.LookOnly
import graycolonycraft.skill.diggingFactorOf
import graycolonycraft.skill.workFactorOf
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Chest
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

private const val MINUTE = 1200L
private const val DAY_TICKS = 20 * MINUTE

/** A colony of four with a finished Builder's Hut, whose chest is its store. Only the bodies are fakes; without a wish of the test there are none. */
internal class FoodTest {
    /** Is at once where it is sent, unless it [stays]. */
    private inner class FakeBody(start: Location) : Body {
        var at: Location = start.clone()
        var held: ItemStack? = null
        override val location get() = at.clone()
        override val walking get() = false
        override fun walkTo(place: Location, slowly: Boolean) {
            if (!stays) at = place.clone()
        }
        override fun putAt(place: Location) = walkTo(place)
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun hold(item: ItemStack?) {
            held = item
        }
        override fun remove() = Unit
    }

    private class CountingStorage : MemoryStorage() {
        val writes = AtomicInteger()
        override fun update(lives: Map<UUID, Life>) {
            writes.incrementAndGet()
            super.update(lives)
        }

        @Volatile
        var isFull = false
        override fun keepFood(colony: UUID, item: String, keep: Boolean) =
            if (isFull) throw PassingStorageException(java.io.IOException("full")) else super.keepFood(colony, item, keep)
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var shared: Shared
    private lateinit var food: Running
    private lateinit var colony: Colony
    private lateinit var hut: Building
    private val storage = CountingStorage()
    private val bodies = mutableListOf<FakeBody>()
    private var seen = false
    private var stays = false
    private var opened: LookOnly? = null

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = server.addSimpleWorld("world")
        for (x in -3..3) for (z in -3..3) world.loadChunk(x, z)
        for (x in -30..30) for (z in -30..30) world.getBlockAt(x, 69, z).type = Material.STONE
        player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 0.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
        hut = building(Blueprints.BUILDERS_HUT.name, 20)
        storage.stored += colony
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun building(type: String, x: Int, state: BuildingState = BuildingState.FINISHED) =
        Building(UUID.randomUUID(), colony.id, type, 1, BlockPosition(world.key.toString(), x, 70, 10), Look.SOUTH, state, Instant.EPOCH)

    private fun begin(vararg more: Building, withHut: Boolean = true) {
        if (withHut) storage.buildings += hut
        storage.buildings += more
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val stores = Stores(service)
        var running = emptyList<Running>()
        val people = Population(plugin, service, { running.flatMap { it.activities } }) { _, _, place ->
            if (seen) FakeBody(place).also { bodies += it } else null
        }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { running }, { _, menu -> opened = menu })
        chestBlock(stores).type = Material.CHEST
        food = FoodFeature.start(shared)!!
        running = listOf(food)
        people.start()
    }

    private val farm get() = building("farm", -20)
    private val people get() = service.colonistsOf(colony)
    private fun chestBlock(stores: Stores = Stores(service)) = stores.chestOf(hut)!!.let { world.getBlockAt(it.x, it.y, it.z) }
    private val chest: Inventory get() = (chestBlock().state as Chest).blockInventory
    private fun life(who: Colonist = people.first()) = service.lifeOf(who)
    private fun ticks(count: Long) = server.scheduler.performTicks(count)
    private fun feedAll(food: Double) = people.forEach { service.change(it) { life -> life.copy(food = food) } }
    private fun count(type: Material) = chest.contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun calledAway(who: Colonist) = shared.people.personOf(who)!!.calledAway
    private fun messages() =
        generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }.filter { "Your colonists" in it }.toList()

    @Test
    fun `a full colonist is hungry after a day and starves after two`() {
        begin(farm)
        ticks(DAY_TICKS - MINUTE)
        assertFalse(isHungry(life()))
        ticks(MINUTE)
        assertTrue(isHungry(life()))
        ticks(DAY_TICKS - MINUTE)
        assertNull(calledAway(people.first()))
        ticks(MINUTE + 40)
        assertEquals("is starving and needs food in the colony's store", calledAway(people.first()))
        assertEquals(0.0, life().food)
    }

    @Test
    fun `each hungry colonist eats one bread, and it is gone from the store`() {
        begin(farm)
        chest.addItem(ItemStack.of(Material.BREAD, 10))
        ticks(DAY_TICKS + 100)
        assertEquals(6, count(Material.BREAD))
        people.forEach { assertEquals(20.0, life(it).food) }
        ticks(MINUTE)
        assertEquals(6, count(Material.BREAD))
    }

    @Test
    fun `whoever is seen walks to the store and has the food in its hand`() {
        seen = true
        begin()
        ticks(100)
        assertEquals(4, bodies.size)
        chest.addItem(ItemStack.of(Material.SWEET_BERRIES, 64))
        service.change(people.first()) { it.copy(food = 5.0) }
        ticks(80)
        val chestAt = Stores(service).chestOf(hut)!!
        val eater = bodies.single { it.held?.type == Material.SWEET_BERRIES }
        assertTrue(eater.at.distance(Location(world, chestAt.x + 0.5, 70.0, chestAt.z + 0.5)) < 4, "${eater.at}")
        ticks(100)
        assertNull(eater.held)
        // Three times 4.
        assertEquals(17.0, life().food)
        assertEquals(61, count(Material.SWEET_BERRIES))
    }

    @Test
    fun `whoever is hungry walks to the container that has the food, and it goes out of that one`() {
        seen = true
        val farm = farm
        begin(farm)
        val place = shared.stores.chestOf(farm)!!
        world.getBlockAt(place.x, place.y, place.z).type = Material.BARREL
        val other = Stock(world, farm, place, "the Farm")
        shared.stores.instead = { building, own -> if (building.id == hut.id) Several("all", own, { own.from + other }) else own }
        ticks(100)
        other.put(Material.BREAD, 5)
        service.change(people.first()) { it.copy(food = 5.0) }
        until { bodies.any { it.held?.type == Material.BREAD } }
        val eater = bodies.single { it.held?.type == Material.BREAD }
        assertTrue(eater.at.distance(Location(world, place.x + 0.5, 70.0, place.z + 0.5)) < 6, "${eater.at}")
        until { life().food > 5 }
        assertEquals(4, other.count("bread"))
    }

    private fun until(done: () -> Boolean) {
        repeat(200) { if (!done()) ticks(10) }
        assertTrue(done())
    }

    @Test
    fun `nothing is eaten on the way`() {
        seen = true
        stays = true
        begin()
        ticks(100)
        chest.addItem(ItemStack.of(Material.BREAD, 4))
        feedAll(5.0)
        ticks(200)
        assertEquals(4, count(Material.BREAD))
        assertEquals(5.0, life().food)
    }

    @Test
    fun `golden, harmful, named and enchanted food stays`() {
        begin()
        val special = listOf(
            ItemStack.of(Material.GOLDEN_APPLE), ItemStack.of(Material.ENCHANTED_GOLDEN_APPLE), ItemStack.of(Material.GOLDEN_CARROT),
            ItemStack.of(Material.ROTTEN_FLESH), ItemStack.of(Material.CHICKEN), ItemStack.of(Material.SPIDER_EYE),
            ItemStack.of(Material.POISONOUS_POTATO), ItemStack.of(Material.PUFFERFISH), ItemStack.of(Material.SUSPICIOUS_STEW),
            ItemStack.of(Material.CHORUS_FRUIT),
            ItemStack.of(Material.BREAD).apply { editMeta { it.displayName(Component.text("Mine")) } },
            ItemStack.of(Material.BREAD).apply { addUnsafeEnchantment(Enchantment.SHARPNESS, 1) },
        )
        special.forEach { chest.addItem(it.clone()) }
        feedAll(1.0)
        ticks(200)
        assertEquals(special, chest.contents.filterNotNull())
        assertEquals(1.0, life().food)
        assertFalse(shared.hasFoodForAll(colony))
    }

    @Test
    fun `each takes what it has not had for the longest time, and what only fills comes last`() {
        begin()
        val all = listOf(Material.BREAD, Material.COOKED_BEEF, Material.BAKED_POTATO, Material.BEEF)
        for (type in all) chest.addItem(ItemStack.of(type, 4))
        for (left in listOf(listOf(0, 4, 4, 4), listOf(0, 4, 0, 4), listOf(0, 0, 0, 4))) {
            feedAll(9.0)
            ticks(100)
            assertEquals(left, all.map(::count))
        }
        chest.addItem(ItemStack.of(Material.BREAD, 4), ItemStack.of(Material.COOKED_BEEF, 4))
        // Bread was the first, but it was a moment ago for all of them alike: only the clock of the colonist counts.
        people.forEach { service.change(it) { life -> life.copy(food = 9.0, lived = 5, meals = life.meals + ("bread" to 4)) } }
        ticks(100)
        assertEquals(listOf(4, 0, 0, 4), all.map(::count))
    }

    @Test
    fun `vegetables let the hunger come later, by the clock of the game`() {
        begin()
        val (one, other) = people
        service.change(one) { it.copy(meals = mapOf("carrot" to 0)) }
        ticks(DAY_TICKS)
        assertEquals(12.5, life(one).food, 1e-9)
        assertEquals(10.0, life(other).food, 1e-9)
        ticks(MINUTE)
        assertEquals(12.0, life(one).food, 1e-9)
        assertEquals(21, life(one).lived)
    }

    @Test
    fun `sweets make the happiest happier, and it comes down again`() {
        begin()
        val who = people.first()
        chest.addItem(ItemStack.of(Material.BREAD, 64))
        val best = Life(job = "builder", home = UUID.randomUUID(), happiness = 10.0)
        assertEquals(10.0, aimOf(best))
        assertEquals(12.0, aimOf(best.copy(meals = mapOf("cookie" to 0))))
        assertEquals(1.35, speedOf(best.copy(happiness = 12.0)), 1e-9)
        service.change(who) { it.copy(home = null, happiness = 6.0, meals = mapOf("cookie" to 0)) }
        ticks(10 * MINUTE)
        assertEquals(8.0, life(who).happiness)
        assertTrue("Happiness: 8 of 12: " in food.about(who)[1] && "something sweet (+2)" in food.about(who)[1], food.about(who)[1])
        ticks(20 * MINUTE)
        assertEquals(6.0, life(who).happiness)
    }

    @Test
    fun `with bread alone everybody lives as before`() {
        begin()
        chest.addItem(ItemStack.of(Material.BREAD, 64))
        // In the middle of a day: when hunger comes it costs a little happiness each time, as ever.
        ticks(5 * DAY_TICKS + DAY_TICKS / 2)
        // One a day for each.
        assertEquals(64 - 4 * 5, count(Material.BREAD))
        people.forEach {
            // Five, and two for enough to eat, two less without a home, and one more or less for a job: as it was before there were kinds.
            val works = life(it).job != null
            assertEquals(if (works) 6.0 else 4.0, life(it).happiness)
            assertEquals((if (works) 1.05 else 0.95) * shared.workFactorOf(it), shared.people.personOf(it)!!.speed, 1e-9)
            assertEquals(mapOf("bread" to 100), life(it).meals)
            assertEquals(110, life(it).lived)
        }
    }

    @Test
    fun `the owner keeps food for himself by a click, and allows it again`() {
        begin()
        chest.addItem(ItemStack.of(Material.BREAD, 4), ItemStack.of(Material.COOKED_BEEF, 4))
        food.menu(colony).single().click!!(player)
        fun page() = (opened as ClickMenu).again()
        fun words(slot: Int) = page().inventory.getItem(slot)!!.lore()!!.joinToString(" ") { PlainTextComponentSerializer.plainText().serialize(it) }
        fun settled(kept: Set<String>) {
            repeat(500) {
                if (service.keptFoodOf(colony) == kept) return
                Thread.sleep(2)
                ticks(1)
            }
            assertEquals(kept, service.keptFoodOf(colony))
        }
        val bread = FOODS.keys.indexOf(Material.BREAD)
        assertEquals("Bread: fills There: 4 Colonists may eat this. Click to forbid it", words(bread))
        page().at(bread)!!(player)
        // At once, also while it is on its way to the storage.
        assertTrue("Colonists may not eat this" in words(bread), words(bread))
        settled(setOf("bread"))
        assertEquals(setOf("bread"), storage.keptFood[colony.id])
        feedAll(5.0)
        ticks(100)
        assertEquals(4 to 0, count(Material.BREAD) to count(Material.COOKED_BEEF))
        feedAll(5.0)
        ticks(100)
        assertEquals(4, count(Material.BREAD))
        // It does not count as food any more either.
        assertFalse(shared.hasFoodForAll(colony))
        assertEquals("Food: enough for 0.0 days, 4 of 4 are hungry", food.info(colony).first())
        storage.isFull = true
        page().at(bread)!!(player)
        service.untilStored(storage)
        ticks(1)
        assertEquals(setOf("bread"), service.keptFoodOf(colony))
        assertTrue("Colonists may not eat this" in words(bread), words(bread))
        storage.isFull = false
        page().at(bread)!!(player)
        settled(emptySet())
        ticks(100)
        assertEquals(0, count(Material.BREAD))
    }

    @Test
    fun `everybody who has starved comes back as soon as there is food, the builder too`() {
        begin(farm)
        feedAll(0.0)
        ticks(40)
        val (farmer, others) = people.partition { life(it).job == Job.FARMER.id }
        assertTrue(others.any { life(it).job == Job.BUILDER.id })
        others.forEach { assertTrue(calledAway(it)!!.startsWith("is starving")) }
        farmer.forEach { assertNull(calledAway(it)) }
        chest.addItem(ItemStack.of(Material.BREAD, 8))
        ticks(100)
        people.forEach {
            assertNull(calledAway(it))
            assertFalse(isHungry(life(it)))
        }
    }

    @Test
    fun `the farmer is hungry at worst and never stops`() {
        begin(farm)
        // Nobody gets this job by himself, and the service takes it away again: its workplace is given too.
        val place = service.buildingsOf(colony).last().id
        val farmer = people.find { life(it).job == Job.FARMER.id }
            ?: people.last().also { who -> service.change(who) { it.copy(job = Job.FARMER.id, workplace = place) } }
        assertEquals(Job.FARMER.id, life(farmer).job)
        ticks(3 * DAY_TICKS)
        assertEquals(HUNGRY, life(farmer).food)
        assertNull(calledAway(farmer))
        assertEquals(0.0, life().food)
    }

    @Test
    fun `without a finished farm nobody starves`() {
        begin(building("farm", -20, BuildingState.UNDER_CONSTRUCTION))
        ticks(3 * DAY_TICKS)
        people.forEach {
            assertEquals(HUNGRY, life(it).food)
            assertNull(calledAway(it))
        }
    }

    @Test
    fun `without a Builder's Hut nobody gets hungrier and nobody starves, so that one can be built`() {
        begin(farm, withHut = false)
        ticks(2 * MINUTE)
        assertEquals(20.0, life().food)
        feedAll(0.0)
        ticks(40)
        people.forEach { assertNull(calledAway(it)) }
    }

    @Test
    fun `time stands still while the owner is away`() {
        begin(farm)
        chest.addItem(ItemStack.of(Material.BREAD, 4))
        player.disconnect()
        ticks(3 * MINUTE)
        assertEquals(20.0, life().food)
        feedAll(5.0)
        ticks(100)
        assertEquals(4, count(Material.BREAD))
    }

    @Test
    fun `what changes is stored once a minute, not in each look`() {
        begin(farm)
        ticks(40)
        val before = storage.writes.get()
        ticks(MINUTE - 100)
        assertEquals(before, storage.writes.get())
        ticks(4 * MINUTE)
        service.close()
        assertTrue(storage.writes.get() - before in 1..20, "${storage.writes.get() - before}")
        people.forEach { assertEquals(life(it), storage.lives[it.id]) }
        assertTrue(life().food < 20.0)
    }

    @Test
    fun `the owner reads once that they are hungry and once that they starve`() {
        begin(farm)
        feedAll(9.0)
        ticks(3 * MINUTE)
        assertEquals(listOf("Your colonists are hungry and working more slowly: there is no food, such as bread, in the chest of the Builder's Hut."), messages())
        feedAll(0.0)
        ticks(3 * MINUTE)
        assertEquals(1, messages().count { it.startsWith("Your colonists are starving and have stopped working.") })
        // Two for each: after one they would still be hungry.
        chest.addItem(ItemStack.of(Material.BREAD, 8))
        ticks(2 * MINUTE)
        feedAll(0.0)
        ticks(2 * MINUTE)
        assertEquals(1, messages().size)
    }

    @ParameterizedTest
    @ValueSource(doubles = [0.0, 5.0, 10.0])
    fun `happiness sets the speed`(happiness: Double) {
        begin()
        service.change(people.first()) { it.copy(happiness = happiness) }
        ticks(100)
        val skill = shared.workFactorOf(people.first())
        assertEquals((0.75 + happiness / 20) * skill, shared.people.personOf(people.first())!!.speed, 1e-9)
        service.change(people.first()) { it.copy(food = 5.0) }
        ticks(100)
        assertEquals((0.75 + happiness / 20) * 0.7 * skill, shared.people.personOf(people.first())!!.speed, 1e-9)
    }

    @Test
    fun `happiness comes from food, a home and a job, and changes slowly`() {
        val good = Life(job = "builder", home = UUID.randomUUID())
        assertEquals(10.0, aimOf(good))
        assertEquals(6.0, aimOf(good.copy(home = null)))
        assertEquals(6.0, aimOf(good.copy(food = 10.0)))
        assertEquals(3.0, aimOf(good.copy(food = 0.0)))
        assertEquals(0.0, aimOf(Life(food = 0.0)))
        begin()
        ticks(2 * MINUTE)
        assertEquals(5.5, life().happiness)
        ticks(10 * MINUTE)
        assertEquals(6.0, life().happiness)
    }

    @Test
    fun `there is food for all when each one has a meal`() {
        begin()
        chest.addItem(ItemStack.of(Material.BREAD, 3))
        assertFalse(shared.hasFoodForAll(colony))
        assertEquals(listOf("bread" to 1), food.requests(colony).map { it.item to it.count })
        chest.addItem(ItemStack.of(Material.BREAD, 1))
        assertTrue(shared.hasFoodForAll(colony))
        assertTrue(food.requests(colony).isEmpty())
    }

    @Test
    fun `the menu and the info say how they are`() {
        begin(farm)
        chest.addItem(ItemStack.of(Material.BREAD, 6))
        val speed = (shared.workFactorOf(people.first()) * 100).roundToInt()
        val digging = (shared.diggingFactorOf(people.first()) * 100).roundToInt()
        assertEquals(listOf("Food: enough for 1.5 days", "Kinds of food that are missing: meat, fish, vegetables and fruit, sweets"), food.info(colony))
        assertEquals(
            listOf("Food: 20 of 20", "Happiness: 5 of 10: enough to eat (+2), no home and no bed (-2), something to do (+1)", "Speed of work: $speed%, and $digging% when digging", "Eaten in the last day: nothing"),
            food.about(people.first()),
        )
        service.change(people.first()) { it.copy(food = 20.0, lived = 100, meals = mapOf("cooked_beef" to 90, "carrot" to 100, "bread" to 50)) }
        assertEquals(
            listOf("Eaten in the last day: carrots, cooked beef", "Thanks to this food: works 15% faster, gets hungry 25% slower, works 5% faster for eating 3 kinds of food in 3 days"),
            food.about(people.first()).takeLast(2),
        )
        chest.clear()
        feedAll(0.0)
        val starving = people.count { life(it).job != Job.FARMER.id }
        assertEquals("Food: enough for 0.0 days, 4 of 4 are hungry, $starving too hungry to work", food.info(colony).first())
        assertEquals("Food: 0 of 20, hungry", food.about(people.first()).first())
    }
}
