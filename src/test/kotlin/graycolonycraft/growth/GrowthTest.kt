package graycolonycraft.growth

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.isBeside
import graycolonycraft.building.jobsOf
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.PassingStorageException
import graycolonycraft.colony.Settings
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.home.HomeFeature
import graycolonycraft.home.bedsOf
import graycolonycraft.npc.Population
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.Clickable
import graycolonycraft.skill.PageMenu
import graycolonycraft.skill.Price
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import graycolonycraft.skill.Traveler
import graycolonycraft.skill.bestTradeFor
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Chest
import org.bukkit.entity.Entity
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
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private const val MINUTE = 1200L

/** A colony with a finished Builder's Hut, whose chest is its store. Only this feature runs, so nobody eats and nobody's happiness changes. */
internal class GrowthTest {
    private class FakeBody(start: Location, var name: String) : Body {
        private var at = start.clone()
        var size = 1.0

        /** Dead, or taken out of the world by somebody else. */
        var lost = false
        var removed = false

        /** It cannot be removed. */
        var sticks = false
        var looksLike: Entity? = null
        override val location get() = at.clone().takeUnless { lost || removed }
        override fun isSeenAs(entity: Entity) = entity == looksLike
        override val walking get() = false
        override fun walkTo(place: Location, slowly: Boolean) {
            at = place.clone()
        }
        override fun putAt(place: Location) = walkTo(place)
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) {
            this.name = name
        }
        override fun resize(size: Double) {
            this.size = size
        }
        override fun remove() {
            check(!sticks) { "it sticks" }
            removed = true
        }
    }

    private class Storage : MemoryStorage() {
        @Volatile
        var full = false

        @Volatile
        var breaks = false

        /** No building can be stored. */
        @Volatile
        var broken = false

        /** Before this is open no building is stored. */
        @Volatile
        var gate = CountDownLatch(0)

        override fun update(building: Building) {
            check(gate.await(10, TimeUnit.SECONDS)) { "the gate stays closed" }
            check(!broken) { "broken" }
            super.update(building)
        }

        override fun add(colonist: Colonist, life: Life, skills: Skills?, waitedAt: UUID?) {
            if (full) throw PassingStorageException(IOException("full"))
            super.add(colonist, life, skills, waitedAt)
            check(!breaks) { "stored, and then broken" }
        }
    }

    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var player: PlayerMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var growth: Running
    private lateinit var colony: Colony
    private lateinit var hut: Building
    private val storage = Storage()
    private val stored = LinkedBlockingQueue<Runnable>()
    private val bodies = HashMap<UUID, FakeBody>()

    /** Every body that a traveller has had. */
    private val travellers = mutableListOf<FakeBody>()
    private var opened: Clickable? = null
    private var seen = false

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
        storage.buildings += hut
    }

    @AfterEach
    fun stop() {
        try {
            service.close()
        } finally {
            MockBukkit.unmock()
        }
    }

    private fun building(type: String, x: Int, level: Int = 1) =
        Building(UUID.randomUUID(), colony.id, type, level, BlockPosition(world.key.toString(), x, 70, 10), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)

    /** Two of them, so 2 beds at level 1, and 2 more with each level. */
    private fun residence(level: Int) = arrayOf(building(HomeFeature.RESIDENCE, -20, level), building(HomeFeature.RESIDENCE, -30, level))
    private fun townHall() = building(Blueprints.TOWN_HALL.name, -40)

    private fun begin(vararg more: Building, colonists: Int = 4) {
        storage.buildings += more
        val now = Instant.ofEpochMilli(1_700_000_000_000)
        storage.colonists += Colonist.NAMES.take(colonists).map { Colonist(UUID.randomUUID(), colony.id, it, now) }.sortedWith(Colonist.ORDER)
        launch()
        chestBlock().type = Material.CHEST
    }

    private fun launch() {
        service = ColonyService(storage, stored::add, plugin.logger)
        val stores = Stores(service)
        val people = Population(plugin, service) { who, name, place -> if (seen) FakeBody(place, name).also { if (name == "Traveler") travellers += it else bodies[who.id] = it } else null }
        val builds = Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }
        growth = GrowthFeature.start(Shared(plugin, service, builds, stores, people, { emptyList() }, { _, menu -> opened = menu as Clickable }))!!
        people.start()
    }

    private fun startAgain() {
        server.scheduler.cancelTasks(plugin)
        service.close()
        stored.clear()
        launch()
    }

    private val people get() = service.colonistsOf(colony)
    private val children get() = people.filter { service.lifeOf(it).childSince != null }
    private fun chestBlock() = Stores(service).chestOf(hut)!!.let { world.getBlockAt(it.x, it.y, it.z) }
    private val chest: Inventory get() = (chestBlock().state as Chest).blockInventory
    private fun count(type: Material) = chest.contents.filterNotNull().filter { it.type == type }.sumOf { it.amount }
    private fun food() = chest.addItem(ItemStack.of(Material.BREAD, 64))
    private fun messages() = generateSequence { player.nextComponentMessage() }.map { PlainTextComponentSerializer.plainText().serialize(it) }.toList()

    /** Everything that was handed to the storage comes back, in the order of the calls. */
    private fun flush() {
        var done = false
        service.replace(hut) { done = true }
        while (!done) checkNotNull(stored.poll(10, TimeUnit.SECONDS)) { "the storage does not answer" }.run()
    }

    private fun minutes(count: Int) = repeat(count) {
        server.scheduler.performTicks(MINUTE)
        flush()
    }

    private fun click(entry: MenuEntry) = entry.click!!(player)

    /** What the menu of the traveller has now: what he can do, the price, away. */
    private fun answers(): List<MenuEntry> {
        click(growth.menu(colony).single())
        val menu = opened!!
        return (0 until 3).map { slot -> MenuEntry(menu.getInventory().getItem(slot)!!, click = menu.at(slot)) }
    }

    // ---- Children

    @Test
    fun `a child is born when there is a bed, food and happiness, and it does not work`() {
        begin(*residence(3), building(Blueprints.LUMBERJACKS_HUT.name, 0))
        food()
        minutes(1)
        val child = children.single()
        assertEquals(5, people.size)
        assertEquals(Job.CHILD, service.jobsOf(colony).last().second)
        assertNull(service.lifeOf(child).job)
        assertEquals(1, messages().count { it == "${child.name} was born in Alpha! ${child.name} may become a good ${bestTradeFor(service.skills.of(child))!!.title.lowercase()}. Ready to work in 5 days." })
        assertEquals("Grows up in 5.0 days", growth.about(child).single())
    }

    @Test
    fun `without a free bed there is no child`() {
        begin(*residence(2))
        food()
        minutes(3)
        assertEquals(4, people.size)
    }

    @Test
    fun `without a free bed there is no child either when there is room for a fourth colonist`() {
        begin(*residence(1), colonists = 3)
        food()
        minutes(3)
        assertEquals(3, people.size)
    }

    @Test
    fun `without food for all there is no child`() {
        begin(*residence(3))
        minutes(3)
        assertEquals(4, people.size)
        food()
        minutes(1)
        assertEquals(5, people.size)
    }

    @Test
    fun `when they are not happy there is no child`() {
        begin(*residence(3))
        food()
        people.forEach { who -> service.change(who) { it.copy(happiness = 4.9) } }
        minutes(3)
        assertEquals(4, people.size)
        people.forEach { who -> service.change(who) { it.copy(happiness = 5.0) } }
        minutes(1)
        assertEquals(5, people.size)
    }

    @Test
    fun `there is one birth in two days at most, also over a restart, and never more people than beds`() {
        begin(*residence(3))
        food()
        minutes(1)
        assertEquals(5, people.size)
        minutes(BETWEEN_BIRTHS / 2)
        startAgain()
        minutes(BETWEEN_BIRTHS / 2 - 1)
        assertEquals(5, people.size)
        minutes(1)
        assertEquals(6, people.size)
        minutes(BETWEEN_BIRTHS + 5)
        assertEquals(6, people.size)
    }

    @Test
    fun `after five days it is grown up, over a restart and only while the owner is there, and is seen so`() {
        seen = true
        begin(*residence(3))
        food()
        minutes(1)
        val child = children.single()
        server.scheduler.performTicks(200)
        assertEquals("Child ${child.name}" to 0.6, bodies.getValue(child.id).let { it.name to it.size })
        // So that no other child is born.
        people.forEach { who -> service.change(who) { it.copy(happiness = 0.0) } }
        minutes(CHILDHOOD / 2)
        startAgain()
        minutes(CHILDHOOD / 2 - 2)
        assertEquals(listOf(child), children)
        player.disconnect()
        minutes(DAY_MINUTES)
        assertEquals(listOf(child), children)
        player.reconnect()
        minutes(1)
        assertEquals(listOf(child), children)
        minutes(1)
        assertTrue(children.isEmpty())
        server.scheduler.performTicks(200)
        assertEquals(child.name to 1.0, bodies.getValue(child.id).let { it.name to it.size })
        assertTrue("${child.name} has grown up and has no job yet." in messages())
    }

    @Test
    fun `who is grown up takes the next free job`() {
        begin(*residence(1), building(Blueprints.LUMBERJACKS_HUT.name, 0), colonists = 1)
        val new = Colonist(UUID.randomUUID(), colony.id, "Zoe", Instant.now())
        service.close()
        storage.add(new, Life(childSince = new.createdAt.minusSeconds(60L * (CHILDHOOD - 1))))
        startAgain()
        assertNull(service.lifeOf(new).job)
        minutes(1)
        assertEquals(Job.LUMBERJACK.id, service.lifeOf(new).job)
        assertTrue("Zoe has grown up and is a lumberjack now." in messages())
    }

    @Test
    fun `a child lives with two grown people of one home and takes after them, and is stored with its skills`() {
        val homes = residence(3)
        begin(*homes)
        food()
        // Two live together, one alone and one nowhere.
        people.take(2).forEach { who -> service.change(who) { it.copy(home = homes[1].id) } }
        service.change(people[2]) { it.copy(home = homes[0].id) }
        people.take(2).forEach { service.skills.set(it, Skills(mapOf(Skill.MANA to 9000.0, Skill.FOCUS to 8000.0), Skill.MANA, Skill.FOCUS)) }
        repeat(20) { assertEquals(people.take(2).toSet() to homes[1].id, Newcomers(service).familyIn(colony).let { it.parents.toSet() to it.home }) }
        minutes(1)
        val child = children.single()
        assertEquals(homes[1].id, service.lifeOf(child).home)
        assertEquals(storage.skills[child.id], service.skills.of(child))
        assertTrue(listOf(Skill.MANA, Skill.FOCUS).sumOf { service.skills.levelOf(child, it) } > 12)
    }

    @Test
    fun `a full home, children and people who live apart make no family of their own`() {
        val homes = residence(1)
        begin(*homes)
        people.take(3).forEach { who -> service.change(who) { it.copy(home = homes[0].id) } }
        fun family() = Newcomers(service).familyIn(colony)
        assertNull(family().home)
        assertEquals(2, family().parents.size)
        people.drop(1).forEach { who -> service.change(who) { it.copy(childSince = who.createdAt) } }
        assertEquals(listOf(people[0]) to null, family().let { it.parents to it.home })
        service.change(people[0]) { it.copy(childSince = people[0].createdAt) }
        assertTrue(family().parents.isEmpty())
    }

    // ---- Back to four

    @Test
    fun `a colony with fewer than four gets one after each day, without beds and food`() {
        begin(colonists = 2)
        assertEquals("Somebody will join the colony in 20 minutes", growth.info(colony).single())
        minutes(DAY_MINUTES - 1)
        assertEquals(2, people.size)
        minutes(1)
        assertEquals(3, people.size)
        assertTrue(children.isEmpty())
        minutes(DAY_MINUTES)
        assertEquals(4, people.size)
        minutes(2 * DAY_MINUTES)
        assertEquals(4, people.size)
    }

    /** Four that are children from now on. */
    private fun beginWithChildren(vararg more: Building) {
        begin(*more)
        people.forEach { who -> service.change(who) { it.copy(childSince = who.createdAt) } }
        assertEquals(4, children.size)
    }

    @Test
    fun `when there are only children, somebody who is grown up comes after a day, once, and works`() {
        beginWithChildren(*residence(3))
        assertTrue("Somebody will join the colony in 20 minutes" in growth.info(colony))
        minutes(DAY_MINUTES - 1)
        assertEquals(4, people.size)
        minutes(1)
        val new = people.single { it !in children }
        assertEquals(Job.BUILDER.id, service.lifeOf(new).job)
        assertFalse(growth.info(colony).any { "joins" in it })
        minutes(DAY_MINUTES + 1)
        assertEquals(5, people.size)
    }

    @Test
    fun `when there are only children and no room, nobody comes until there is some`() {
        beginWithChildren()
        minutes(DAY_MINUTES + 5)
        assertEquals(4, people.size)
        assertTrue("There are no adults, and nobody can join: all 4 places are taken" in growth.info(colony))
        residence(3).forEach { service.add(it) {} }
        minutes(1)
        assertEquals(1, (people - children).size)
    }

    @Test
    fun `time stands still while the owner is away`() {
        begin(colonists = 2)
        player.disconnect()
        minutes(2 * DAY_MINUTES)
        assertEquals(2, people.size)
    }

    @Test
    fun `when nobody can be stored it is tried again`() {
        begin(colonists = 3)
        storage.full = true
        minutes(DAY_MINUTES + 2)
        assertEquals(3, people.size)
        storage.full = false
        minutes(1)
        assertEquals(4, people.size)
    }

    // ---- Travellers

    /** Of the one who waits from the start on. Null: the first one comes after a day. */
    private var waiting: Price? = null

    private fun numberOf(price: Price) = generateSequence(5) { it + 8 }.first { Traveler(it).price == price }

    private fun beginWithTraveller(vararg more: Building, colonists: Int = 4) {
        val hall = townHall()
        waiting?.let { storage.buildingSettings[hall.id] = mapOf(Settings.TRAVELER to numberOf(it)) }
        begin(hall, *more, colonists = colonists)
        if (waiting != null) return assertEquals(1, growth.menu(colony).size)
        minutes(DAY_MINUTES - 1)
        assertTrue(growth.menu(colony).isEmpty())
        minutes(1)
        assertEquals(1, growth.menu(colony).size)
    }

    @Test
    fun `a traveller comes after a day, the owner reads it once, and it leaves after another one`() {
        beginWithTraveller(*residence(3))
        minutes(DAY_MINUTES - 1)
        val told = messages()
        assertEquals(1, told.count { "A traveler has arrived at the Town Hall of Alpha" in it }, "$told")
        assertEquals(1, told.count { "Use the lectern at -42, 70, 10 to answer within 20 minutes." in it }, "$told")
        assertEquals("A traveler will wait at the Town Hall for 1 more minute", growth.info(colony).single())
        assertEquals("A traveler waits" to "Answer the traveler at the Town Hall", growth.calls(colony).single().let { it.brief to it.todo })
        minutes(1)
        assertTrue(growth.menu(colony).isEmpty())
        assertEquals(listOf("The traveler at the Town Hall of Alpha has moved on."), messages())
        assertEquals(emptyList<Any>(), growth.calls(colony))
        minutes(BETWEEN_TRAVELLERS - 1)
        assertTrue(growth.menu(colony).isEmpty())
        minutes(1)
        assertFalse(growth.menu(colony).isEmpty())
        assertEquals(4, people.size)
    }

    @Test
    fun `without a Town Hall no traveller comes`() {
        begin(*residence(3))
        minutes(2 * DAY_MINUTES)
        assertTrue(growth.menu(colony).isEmpty())
    }

    @Test
    fun `without room no traveller comes`() {
        begin(townHall())
        minutes(2 * DAY_MINUTES)
        assertTrue(growth.menu(colony).isEmpty())
    }

    @Test
    fun `after a restart the same traveller waits, for the same price, and after his visit nobody does`() {
        beginWithTraveller(*residence(3))
        fun page() = answers().map { PlainTextComponentSerializer.plainText().serialize(it.picture.itemMeta.itemName()) to it.picture.type }
        fun skills() = answers()[0].picture.itemMeta.lore()
        val before = page() to skills()
        startAgain()
        assertEquals(before, page() to skills())
        assertEquals(4, people.size)
        minutes(DAY_MINUTES)
        assertTrue(growth.menu(colony).isEmpty())
        startAgain()
        assertTrue(growth.menu(colony).isEmpty())
    }

    @Test
    fun `a colony from before this was stored has nobody waiting, and the next one comes after a day`() {
        begin(townHall(), *residence(3))
        assertTrue(growth.menu(colony).isEmpty())
        minutes(DAY_MINUTES)
        assertEquals(1, growth.menu(colony).size)
    }

    @Test
    fun `the owner sees what he can do before paying, and he comes with just that, also in the storage`() {
        waiting = Price.GOLD
        beginWithTraveller(*residence(3))
        val skills = Traveler(numberOf(Price.GOLD)).skills
        val (best, second) = skills.best(2)
        val lore = answers()[0].picture.itemMeta.lore()!!.joinToString(" ") { PlainTextComponentSerializer.plainText().serialize(it) }
        assertTrue("Best skills: ${best.title} ${skills.levelOf(best)}, ${second.title} ${skills.levelOf(second)}" in lore, lore)
        assertTrue("Best job: ${bestTradeFor(skills)!!.title}" in lore, lore)
        click(answers()[0])
        val page = opened as PageMenu
        assertEquals(skills.best(11).map(skills::levelOf), (0 until Skill.entries.size).map { page.inventory.getItem(it)!!.amount })
        page.at(18)!!(player)
        assertEquals("A traveler", (opened as ClickMenu).title)
        chest.addItem(ItemStack.of(Material.GOLD_INGOT, 9))
        val known = people
        click(answers()[1])
        flush()
        val new = (people - known.toSet()).single()
        assertEquals(1, count(Material.GOLD_INGOT))
        assertEquals(skills, service.skills.of(new))
        assertEquals(skills, storage.skills[new.id])
        assertTrue(storage.buildingSettings.values.all { it.isEmpty() })
    }

    @Test
    fun `a page that is still open from the last traveller does not answer the next one`() {
        waiting = Price.IRON
        beginWithTraveller(*residence(3))
        chest.addItem(ItemStack.of(Material.IRON_INGOT, 16), ItemStack.of(Material.BREAD, 64), ItemStack.of(Material.GOLD_INGOT, 32))
        val old = answers()
        click(old[2])
        people.forEach { who -> service.change(who) { it.copy(happiness = 0.0) } }
        minutes(BETWEEN_TRAVELLERS)
        assertEquals(1, growth.menu(colony).size)
        messages()
        click(old[1])
        click(old[2])
        flush()
        assertEquals(listOf("The traveler is no longer there."), messages())
        assertEquals(1, growth.menu(colony).size)
        assertEquals(listOf(4, 16, 64, 32), listOf(people.size, count(Material.IRON_INGOT), count(Material.BREAD), count(Material.GOLD_INGOT)))
    }

    @Test
    fun `it is taken in for its price, which is taken once`() {
        waiting = Price.IRON
        beginWithTraveller(*residence(3))
        chest.addItem(ItemStack.of(Material.IRON_INGOT, 20), ItemStack.of(Material.BREAD, 20))
        messages()
        val answers = answers()
        click(answers[1])
        // More clicks before it has arrived.
        click(answers[1])
        flush()
        click(answers[1])
        flush()
        assertEquals(5, people.size)
        assertTrue(children.isEmpty())
        assertEquals(12, count(Material.IRON_INGOT))
        assertEquals(20, count(Material.BREAD))
        assertTrue(growth.menu(colony).isEmpty())
        assertTrue("${people.last().name} has joined Alpha for 8 iron ingots." in messages())
    }

    @Test
    fun `when there is not enough, nothing is taken and the owner reads what is missing`() {
        waiting = Price.BREAD
        beginWithTraveller(*residence(3))
        chest.addItem(ItemStack.of(Material.IRON_INGOT, 64), ItemStack.of(Material.BREAD, 14))
        messages()
        click(answers()[1])
        flush()
        assertEquals(4, people.size)
        assertEquals(listOf(64, 14), listOf(Material.IRON_INGOT, Material.BREAD).map(::count))
        assertEquals(
            listOf(
                "You need 2 more bread: the traveler wants 16, and there are only 14 in the chest of the Builder's Hut.",
            ),
            messages(),
        )
        assertFalse(growth.menu(colony).isEmpty())
    }

    @Test
    fun `when it cannot be stored, the owner has the price back and the traveller still waits`() {
        waiting = Price.IRON
        beginWithTraveller(*residence(3))
        chest.addItem(ItemStack.of(Material.IRON_INGOT, 8))
        storage.full = true
        click(answers()[1])
        assertEquals(0, count(Material.IRON_INGOT))
        flush()
        assertEquals(4, people.size)
        assertEquals(8, count(Material.IRON_INGOT))
        // He also does after a restart.
        startAgain()
        storage.full = false
        click(answers()[1])
        flush()
        assertEquals(5, people.size)
        assertEquals(0, count(Material.IRON_INGOT))
    }

    @Test
    fun `when nobody knows whether it was stored, the price does not come back, because the colonist may`() {
        waiting = Price.IRON
        beginWithTraveller(*residence(3))
        chest.addItem(ItemStack.of(Material.IRON_INGOT, 16))
        storage.breaks = true
        val answers = answers()
        click(answers[1])
        flush()
        assertEquals(4, people.size)
        assertEquals(8, count(Material.IRON_INGOT))
        // Nobody waits any more, so nothing more is taken.
        click(answers[1])
        flush()
        assertEquals(8, count(Material.IRON_INGOT))
        startAgain()
        assertEquals(5, people.size)
        assertTrue(growth.menu(colony).isEmpty(), "he does not wait and live there both")
    }

    @Test
    fun `the price comes back when it was not stored, also if the storage breaks before the answer is there`() {
        waiting = Price.IRON
        beginWithTraveller(*residence(3))
        chest.addItem(ItemStack.of(Material.IRON_INGOT, 8))
        storage.full = true
        click(answers()[1])
        storage.broken = true
        service.replace(hut) {}
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (service.canWrite()) {
            check(System.nanoTime() < end) { "the storage does not break" }
            Thread.sleep(1)
        }
        flush()
        assertEquals(8, count(Material.IRON_INGOT))
        startAgain()
        assertEquals(4, people.size)
    }

    @Test
    fun `the price comes back when an earlier write breaks the storage, so that nobody tries to store the traveller`() {
        waiting = Price.IRON
        beginWithTraveller(*residence(3))
        chest.addItem(ItemStack.of(Material.IRON_INGOT, 8))
        storage.gate = CountDownLatch(1)
        storage.broken = true
        service.replace(hut) {}
        click(answers()[1])
        assertEquals(0, count(Material.IRON_INGOT))
        storage.gate.countDown()
        flush()
        assertFalse(service.canWrite())
        assertEquals(8, count(Material.IRON_INGOT))
        startAgain()
        assertEquals(4, people.size)
    }

    @Test
    fun `who is sent away leaves at once`() {
        beginWithTraveller(*residence(3))
        click(answers()[2])
        assertTrue(growth.menu(colony).isEmpty())
        minutes(BETWEEN_TRAVELLERS - 1)
        assertTrue(growth.menu(colony).isEmpty())
        assertEquals(4, people.size)
    }

    // ---- The traveller as he is seen

    private fun seconds(count: Int) = server.scheduler.performTicks(20L * count)
    private val there get() = travellers.filterNot { it.removed }
    private fun FakeBody.spot() = location!!.let { Triple(it.blockX, it.blockY, it.blockZ) }

    /** The Town Hall looks south from -40, 70, 10, so its front is at z = 10 and its lectern at x = -42. */
    private fun beginWithSeenTraveller(vararg more: Building) {
        seen = true
        for (x in -5..-3) for (z in -1..2) world.loadChunk(x, z)
        for (x in -60..-31) for (z in 0..30) world.getBlockAt(x, 69, z).type = Material.STONE
        beginWithTraveller(*residence(3), *more)
        seconds(1)
        there.single().looksLike = server.addPlayer("Body")
    }

    private fun useOn(body: FakeBody, by: PlayerMock = player, hand: EquipmentSlot = EquipmentSlot.HAND) =
        PlayerInteractEntityEvent(by, body.looksLike!!, hand).also(server.pluginManager::callEvent)

    @Test
    fun `while a traveller waits somebody stands beside the lectern, who is no colonist, and goes with him`() {
        beginWithSeenTraveller()
        assertEquals(Triple(-40, 70, 9), there.single().spot())
        assertEquals("Traveler", there.single().name)
        assertEquals(4, people.size)
        assertTrue(messages().any { "Right-click the traveler near the lectern at -42, 70, 10, or use the lectern, to answer within 20 minutes." in it })
        minutes(DAY_MINUTES - 1)
        assertEquals(1, travellers.size)
        assertEquals(1, there.size)
        minutes(1)
        assertTrue(there.isEmpty())
        seconds(5)
        assertEquals(1, travellers.size)
    }

    @Test
    fun `a click of the owner opens the page, and who is sent away or taken in is gone at once`() {
        waiting = Price.IRON
        beginWithSeenTraveller()
        chest.addItem(ItemStack.of(Material.IRON_INGOT, 8))
        val body = there.single()
        assertTrue(useOn(body, hand = EquipmentSlot.OFF_HAND).isCancelled)
        assertNull(opened)
        assertTrue(useOn(body).isCancelled)
        assertEquals("A traveler", (opened as ClickMenu).title)
        opened!!.at(1)!!(player)
        assertTrue(there.isEmpty())
        flush()
        seconds(5)
        assertEquals(5, people.size)
        assertEquals(1, travellers.size)
        minutes(BETWEEN_TRAVELLERS + 1)
        assertEquals(1, there.size)
        click(answers()[2])
        assertTrue(there.isEmpty())
    }

    @Test
    fun `others than the owner cannot answer`() {
        beginWithSeenTraveller()
        val other = server.addPlayer("Other")
        while (other.nextComponentMessage() != null) Unit
        assertTrue(useOn(there.single(), other).isCancelled)
        assertNull(opened)
        val told = PlainTextComponentSerializer.plainText().serialize(other.nextComponentMessage()!!)
        assertEquals("The traveler is waiting for an answer from the owner of Alpha.", told)
    }

    @Test
    fun `he makes room for a block, for what hurts and for a building, and without a place he is not seen`() {
        beginWithSeenTraveller()
        world.getBlockAt(-40, 70, 9).type = Material.STONE
        seconds(1)
        val second = there.single().spot()
        assertFalse(second == Triple(-40, 70, 9))
        world.getBlockAt(second.first, 69, second.third).type = Material.MAGMA_BLOCK
        seconds(1)
        val third = there.single().spot()
        assertFalse(third == second)
        // A building is ordered where he stands.
        val corner = BlockPosition(world.key.toString(), third.first, third.second, third.third)
        val ordered = building(Blueprints.LUMBERJACKS_HUT.name, 0).copy(corner = corner, state = BuildingState.UNDER_CONSTRUCTION)
        service.add(ordered) {}
        flush()
        seconds(1)
        assertTrue(ordered.site.isBeside(ordered.design!!, there.single().location!!.x, there.single().location!!.z, 0.3))
        assertEquals(1, travellers.size)
        // Otherwise he would stand on it.
        world.getBlockAt(-40, 70, 9).type = Material.AIR
        for (x in -60..-31) for (z in 0..30) world.getBlockAt(x, 69, z).type = Material.AIR
        seconds(1)
        assertTrue(there.isEmpty())
        assertEquals(1, growth.menu(colony).size)
        for (x in -60..-31) for (z in 0..30) world.getBlockAt(x, 69, z).type = Material.STONE
        seconds(1)
        assertEquals(1, there.size)
    }

    @Test
    fun `who is killed comes again, and there are never two`() {
        beginWithSeenTraveller()
        val first = there.single()
        first.lost = true
        first.sticks = true
        seconds(10)
        assertEquals(listOf(first), travellers)
        first.sticks = false
        seconds(2)
        assertTrue(first.removed)
        assertEquals(1, there.size)
        assertEquals(2, travellers.size)
    }

    @Test
    fun `he goes with his chunk and comes back with it`() {
        beginWithSeenTraveller()
        world.unloadChunk(-3, 0)
        assertFalse(world.isChunkLoaded(-3, 0))
        seconds(1)
        assertTrue(there.isEmpty())
        assertFalse(world.isChunkLoaded(-3, 0))
        world.loadChunk(-3, 0)
        seconds(1)
        assertEquals(1, there.size)
    }

    @Test
    fun `he goes with the Town Hall, and when the plugin stops`() {
        beginWithSeenTraveller()
        val hall = service.buildingsOf(colony).single { it.type == Blueprints.TOWN_HALL.name }
        service.remove(hall) {}
        flush()
        seconds(1)
        assertTrue(there.isEmpty())
        service.add(hall) {}
        flush()
        seconds(1)
        assertEquals(1, there.size)
        growth.close()
        assertTrue(there.isEmpty())
        seconds(2)
        assertTrue(there.isEmpty())
    }

    // ---- The limit

    @Test
    fun `the limit is four, then the beds, and 40 at most`() {
        begin()
        val newcomers = Newcomers(service)
        assertEquals(4, newcomers.limitOf(colony))
        for ((beds, limit) in listOf(2 to 4, 10 to 10, 26 to 26, 42 to 40)) {
            service.buildingsOf(colony).filter { it.type == HomeFeature.RESIDENCE }.forEach { service.remove(it) {} }
            flush()
            repeat(beds / 8) { residence(4).forEach { service.add(it) {} } }
            residence(1).forEach { service.add(it) {} }
            flush()
            assertEquals(beds, service.bedsOf(colony).all)
            assertEquals(limit, newcomers.limitOf(colony))
        }
    }

    @Test
    fun `two at the same moment do not take the last place both`() {
        begin(*residence(3), colonists = 5)
        val newcomers = Newcomers(service)
        var came = 0
        assertTrue(newcomers.join(colony, child = true) { if (it != null) came++ })
        assertFalse(newcomers.join(colony, child = false) { came++ })
        flush()
        assertFalse(newcomers.join(colony, child = false) { came++ })
        flush()
        assertEquals(1, came)
        assertEquals(6, people.size)
    }

    @Test
    fun `a traveller costs nothing when a child has taken the last bed`() {
        waiting = Price.IRON
        beginWithTraveller(*residence(3), colonists = 5)
        chest.addItem(ItemStack.of(Material.IRON_INGOT, 8))
        food()
        minutes(1)
        assertEquals(6, people.size)
        messages()
        click(answers()[1])
        flush()
        assertEquals(6, people.size)
        assertEquals(8, count(Material.IRON_INGOT))
        assertEquals("Alpha is full: it has room for 6 colonists. Build or upgrade a Residence for more beds.", messages().single())
    }
}
