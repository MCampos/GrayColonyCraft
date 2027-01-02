package graycolonycraft.skill

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Life
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.untilStored
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.WorkNow
import graycolonycraft.food.FoodFeature
import graycolonycraft.food.speedOf
import graycolonycraft.guard.KnowsWeapons
import graycolonycraft.npc.Population
import graycolonycraft.placing.Clickable
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.block.Container
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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

/** People who had work before there were skills. What they have in their hands says the test. */
internal class SkillFeatureTest {
    private lateinit var server: ServerMock
    private lateinit var world: WorldMock
    private lateinit var plugin: GrayColonyCraftPlugin
    private lateinit var service: ColonyService
    private lateinit var shared: Shared
    private lateinit var colony: Colony
    private lateinit var skills: Running
    private var opened: Clickable? = null

    /** What the work of everybody takes. */
    private var kind: Tool? = null
    private val storage = MemoryStorage()

    /** Nobody has a body, unless a test says so. */
    private var bodyAt: (Location) -> Body? = { null }

    /** How often a new level was seen. */
    private var sparkles = 0

    private class StandingBody(override var location: Location?) : Body {
        override val walking = false
        override fun walkTo(place: Location, slowly: Boolean) = Unit
        override fun putAt(place: Location) {
            location = place.clone()
        }
        override fun workAt(block: Location) = Unit
        override fun rename(name: String) = Unit
        override fun remove() {
            location = null
        }
    }

    /** By the id of the colonist. Who is not in here has not begun to work. */
    private val hands = HashMap<UUID, ItemStack?>()

    private val working = object : Running, KnowsWeapons {
        override fun isArcher(who: Colonist) = hands[who.id]?.type == Material.BOW
        override fun isForArchers(tower: Building) = false
        override fun keepsTool(building: Building, tool: ItemStack) = building.type == "mine" && tool.type.key.key.endsWith("_pickaxe")
        override fun workOf(who: Colonist): WorkNow? = if (who.id in hands) WorkNow("works", hands[who.id], kind = kind) else null
    }

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        world = object : WorldMock() {
            override fun spawnParticle(particle: Particle, location: Location, count: Int, offsetX: Double, offsetY: Double, offsetZ: Double, extra: Double) {
                sparkles++
            }
        }
        server.addWorld(world)
        for (x in -3..3) for (z in -3..3) world.loadChunk(x, z)
        val player = server.addPlayer()
        player.location = Location(world, 0.5, 70.0, 0.5)
        colony = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", BlockPosition(world.key.toString(), 0, 70, 0), 1, Instant.EPOCH)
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

    private fun building(type: String, x: Int) =
        Building(UUID.randomUUID(), colony.id, type, 1, BlockPosition(world.key.toString(), x, 70, 10), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
            .also { storage.buildings += it }

    /** Somebody who has had this [job] in [hut] before there were skills. */
    private fun worker(job: String, hut: Building): Colonist {
        val who = Colonist(UUID.randomUUID(), colony.id, Colonist.NAMES[storage.colonists.size], Instant.ofEpochMilli(storage.colonists.size.toLong()))
        storage.colonists += who
        storage.lives[who.id] = Life(job, hut.id)
        storage.hadWork[who.id] = hut.id.toString()
        return who
    }

    private fun begin() {
        service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
        val stores = Stores(service)
        var running = emptyList<Running>()
        val people = Population(plugin, service, { emptyList() }) { _, _, place -> bodyAt(place) }
        shared = Shared(plugin, service, Builds(plugin, service, { 6000 }, stores) { _, _, _ -> InstantBuilder }, stores, people, { running }) { _, menu -> opened = menu as Clickable }
        skills = SkillFeature.start(shared)!!
        running = listOf(working, FoodFeature.start(shared)!!, skills)
        people.start()
    }

    private fun putInto(building: Building, vararg items: Material) {
        val at = Stores(service).chestOf(building)!!
        val block = world.getBlockAt(at.x, at.y, at.z)
        if (block.state !is Container) block.type = Material.CHEST
        items.forEach { (block.state as Container).inventory.addItem(ItemStack.of(it)) }
    }

    private fun ticks(count: Int) = server.scheduler.performTicks(count.toLong())
    private fun levelOf(who: Colonist, skill: Skill) = service.skills.levelOf(who, skill)

    @Test
    fun `who works with netherite is good enough for it, once, and who has it later is not`() {
        val mine = building("mine", 0)
        val lodge = building("lumberjacks_hut", 20)
        val miner = worker("miner", mine)
        val lumberjack = worker("lumberjack", lodge)
        hands[miner.id] = ItemStack.of(Material.NETHERITE_PICKAXE)
        hands[lumberjack.id] = ItemStack.of(Material.DIAMOND_AXE)
        begin()
        assertEquals(20 to 20, levelOf(miner, Skill.STRENGTH) to levelOf(lumberjack, Skill.STRENGTH))
        ticks(21)
        assertEquals(35 to 20, levelOf(miner, Skill.STRENGTH) to levelOf(lumberjack, Skill.STRENGTH))
        assertEquals(10, levelOf(miner, Skill.STAMINA))
        assertNull(service.skills.of(miner).hadWork ?: service.skills.of(lumberjack).hadWork)
        hands[lumberjack.id] = ItemStack.of(Material.NETHERITE_AXE)
        ticks(400)
        assertEquals(20, levelOf(lumberjack, Skill.STRENGTH))
        // It is stored as done, although nobody gets hungrier here.
        ticks(1300)
        service.untilStored(storage)
        assertNull(storage.skills.getValue(lumberjack.id).hadWork)
        assertEquals(35, storage.skills.getValue(miner.id).levelOf(Skill.STRENGTH))
    }

    @Test
    fun `it waits until the hut is loaded and somebody works there`() {
        val far = building("mine", 200)
        val miner = worker("miner", far)
        begin()
        ticks(300)
        hands[miner.id] = ItemStack.of(Material.NETHERITE_PICKAXE)
        ticks(300)
        assertNotNull(service.skills.of(miner).hadWork)
        for (x in 10..16) for (z in -2..3) world.loadChunk(x, z)
        ticks(100)
        assertNull(service.skills.of(miner).hadWork)
        assertEquals(35, levelOf(miner, Skill.STRENGTH))
    }

    @Test
    fun `a guard is good enough for the netherite that it wears, with a sword and with a bow`() {
        val tower = building("guard_tower", 0)
        val guard = worker("guard", tower)
        hands[guard.id] = ItemStack.of(Material.IRON_SWORD)
        begin()
        putInto(tower, Material.NETHERITE_HELMET)
        ticks(21)
        assertEquals(35 to 35, levelOf(guard, Skill.STRENGTH) to levelOf(guard, Skill.AGILITY))
    }

    @Test
    fun `with empty hands it is what they fetch next, if that is a tool of their trade`() {
        val first = building("mine", 0)
        val second = building("mine", 20)
        val third = building("mine", -20)
        val miners = listOf(first, second, third).map { worker("miner", it) }
        miners.forEach { hands[it.id] = null }
        begin()
        putInto(first, Material.IRON_PICKAXE, Material.NETHERITE_PICKAXE)
        putInto(second, Material.NETHERITE_AXE, Material.DIAMOND_PICKAXE)
        putInto(third)
        ticks(21)
        assertEquals(listOf(35, 20, 20), miners.map { levelOf(it, Skill.STRENGTH) })
        assertTrue(miners.all { service.skills.of(it).hadWork == null })
    }

    @Test
    fun `the builder is good enough for the best tools in his chest, and not for a better one that he does not take`() {
        val hut = building("builders_hut", 0)
        val builder = worker("builder", hut)
        begin()
        putInto(hut, Material.NETHERITE_SHOVEL, Material.NETHERITE_INGOT)
        ticks(21)
        assertEquals(35, levelOf(builder, Skill.ADAPTABILITY))
    }

    @Test
    fun `who has got other work before the look keeps what it has begun with`() {
        val mine = building("mine", 0)
        val farm = building("farm", -20)
        val miner = worker("miner", mine)
        val farmer = worker("farmer", farm)
        hands[miner.id] = ItemStack.of(Material.NETHERITE_HOE)
        hands[farmer.id] = ItemStack.of(Material.NETHERITE_PICKAXE)
        begin()
        assertNull(service.send(miner, farm, insteadOf = farmer))
        ticks(21)
        assertNull(service.skills.of(miner).hadWork ?: service.skills.of(farmer).hadWork)
        assertEquals(20 to 20, levelOf(miner, Skill.STRENGTH) to levelOf(farmer, Skill.STAMINA))
        assertTrue(levelOf(miner, Skill.STAMINA) <= 10)
    }

    @Test
    fun `the main skill makes its worker faster, a courier not, and nobody faster than the server bears`() {
        val miner = worker("miner", building("mine", 0))
        val courier = worker("courier", building("couriers_hut", 20))
        val guard = worker("guard", building("guard_tower", -20))
        hands[guard.id] = ItemStack.of(Material.BOW)
        begin()
        val good = Skills(Skill.entries.associateWith { 0.0 } + (Skill.STRENGTH to pointsAt(20)), Skill.FOCUS, Skill.MANA)
        listOf(miner, courier, guard).forEach { service.skills.set(it, good) }
        ticks(101)
        fun speed(who: Colonist) = shared.people.personOf(who)!!.speed
        val usual = speedOf(service.lifeOf(miner))
        assertEquals(usual * workFactorAt(20), speed(miner), 1e-9)
        assertEquals(speedOf(service.lifeOf(courier)), speed(courier), 1e-9)
        assertEquals(usual * workFactorAt(1), speed(guard), 1e-9)
        assertEquals(FASTEST, speedOf(Life(happiness = 12.0, lived = 1, meals = mapOf("cooked_beef" to 1, "cookie" to 1)), workFactorAt(99) * 1.5))
    }

    @Test
    fun `below a colonist the owner reads only the skills of the job`() {
        val miner = worker("miner", building("mine", 0))
        begin()
        service.skills.set(miner, Skills(mapOf(Skill.STRENGTH to pointsAt(23), Skill.MANA to pointsAt(4)), gift = Skill.STAMINA, weakness = Skill.MANA))
        assertEquals(listOf("★★★☆☆ Strength 23, Stamina 1"), skills.about(miner))
        service.change(miner) { it.copy(childSince = Instant.now()) }
        assertEquals(emptyList<String>(), skills.about(miner))
    }

    /** What the page of [who] says of its tool. */
    private fun toolOf(who: Colonist): List<String> {
        (skills as ShowsPeople).show(server.getPlayer(colony.owner)!!, colony, who)
        val meta = opened!!.inventory.getItem(8)?.itemMeta ?: return emptyList()
        val plain = PlainTextComponentSerializer.plainText()
        return listOf(plain.serialize(meta.itemName()), meta.lore().orEmpty().joinToString(" ", transform = plain::serialize))
    }

    @Test
    fun `the page of somebody says which tool it uses, and from which level on the next better kind`() {
        val miner = worker("miner", building("mine", 0))
        val fisher = worker("fisher", building("fishers_hut", 20))
        val farmhand = worker("courier", building("couriers_hut", -20))
        hands[miner.id] = ItemStack.of(Material.STONE_PICKAXE)
        begin()
        ticks(21)
        kind = Tool.PICKAXE
        service.skills.set(miner, levels(Skill.STRENGTH to 14))
        assertEquals(listOf("Works with: stone pickaxe", "${miner.name} may use any pickaxe up to iron. Tools last 14% longer. Can use diamond from Strength 20 on (now 14)."), toolOf(miner))
        service.skills.set(miner, levels(Skill.STRENGTH to 35))
        assertEquals(listOf("Works with: stone pickaxe", "${miner.name} may use every pickaxe there is. Tools last 35% longer."), toolOf(miner))
        service.skills.set(miner, levels())
        assertEquals("${miner.name} may use a pickaxe of wood, gold, stone or copper. Can use iron from Strength 8 on (now 1).", toolOf(miner).last())
        assertEquals(emptyList<String>(), toolOf(farmhand))
        kind = Tool.FISHING_ROD
        hands[fisher.id] = null
        assertEquals("Has no fishing rod now", toolOf(fisher).first())
    }

    private fun levels(vararg levels: Pair<Skill, Int>) = Skills(levels.associate { (skill, level) -> skill to pointsAt(level) }, Skill.MANA, Skill.CREATIVITY)

    @Test
    fun `the best of each trade is named, whatever they do, and no child`() {
        val miner = worker("miner", building("mine", 0))
        val guard = worker("guard", building("guard_tower", 20))
        begin()
        service.skills.set(miner, levels(Skill.STRENGTH to 12, Skill.AGILITY to 3))
        service.skills.set(guard, levels(Skill.STRENGTH to 9, Skill.AGILITY to 30))
        val names = listOf(miner, guard).map { it.name }
        assertEquals(
            listOf("Best at each trade: Miner: ${names[0]} (Strength 12), Guard with a sword: ${names[0]} (Strength 12), Guard with a bow: ${names[1]} (Agility 30)"),
            skills.info(colony),
        )
        service.change(miner) { it.copy(childSince = Instant.now()) }
        assertTrue("Miner: ${names[1]} (Strength 9)" in skills.info(colony).single())
    }

    private fun PlayerMock.read() = generateSequence { nextComponentMessage() }.map(PlainTextComponentSerializer.plainText()::serialize).toList()

    @Test
    fun `the owner reads nothing of the tenth levels of a child`() {
        val who = worker("miner", building("mine", 0))
        val home = building("residence", -20).also { storage.buildings[storage.buildings.indexOf(it)] = it.copy(level = 5) }
        storage.lives[who.id] = storage.lives.getValue(who.id).copy(home = home.id)
        begin()
        ticks(5)
        val owner = server.getPlayer(colony.owner) as PlayerMock
        fun learnsPast20() {
            service.skills.set(who, levels(Skill.INTELLIGENCE to 19))
            service.skills.teach(who, Skill.INTELLIGENCE, pointsAt(20) - pointsAt(19), 5)
            assertTrue(levelOf(who, Skill.INTELLIGENCE) >= 20)
            ticks(1300)
        }
        service.change(who) { it.copy(job = null, workplace = null, childSince = Instant.now()) }
        owner.read()
        learnsPast20()
        assertTrue(owner.read().none { "has reached level" in it })
    }

    @Test
    fun `only each tenth level is told, in one line and once a minute, and what has waited comes then`() {
        val mine = building("mine", 0)
        val lodge = building("lumberjacks_hut", 20)
        val miner = worker("miner", mine)
        val lumberjack = worker("lumberjack", lodge)
        val home = building("residence", -20).also { storage.buildings[storage.buildings.indexOf(it)] = it.copy(level = 5) }
        for (who in listOf(miner, lumberjack)) storage.lives[who.id] = storage.lives.getValue(who.id).copy(home = home.id)
        begin()
        ticks(5)
        val owner = server.getPlayer(colony.owner) as PlayerMock
        fun rises(who: Colonist, from: Int) {
            service.skills.set(who, levels(Skill.STRENGTH to from))
            val points = pointsAt(from + 1) - pointsAt(from)
            service.skills.learns(who, Act.BLOCK_MINED, times = (points / Act.BLOCK_MINED.points).toInt())
            assertEquals(from + 1, levelOf(who, Skill.STRENGTH))
        }
        owner.read()
        rises(miner, 17)
        rises(miner, 18)
        assertEquals(emptyList<String>(), owner.read())
        rises(miner, 19)
        assertEquals(listOf("${miner.name} has reached level 20 in Strength."), owner.read())
        // It has fallen a little and is there again.
        rises(miner, 19)
        rises(lumberjack, 29)
        rises(miner, 29)
        ticks(1000)
        assertEquals(emptyList<String>(), owner.read())
        ticks(300)
        assertEquals(listOf("${lumberjack.name} has reached level 30 in Strength, ${miner.name} level 30 in Strength."), owner.read())
        ticks(1500)
        assertEquals(emptyList<String>(), owner.read())
    }

    @Test
    fun `the builder places by his main skill and digs by the second one, and a courier walks faster`() {
        val builder = worker("builder", building("builders_hut", 0))
        val courier = worker("courier", building("couriers_hut", 20))
        begin()
        val skills = mapOf(Skill.ADAPTABILITY to pointsAt(50), Skill.ATHLETICS to pointsAt(20), Skill.AGILITY to pointsAt(60))
        listOf(builder, courier).forEach { service.skills.set(it, Skills(skills, Skill.FOCUS, Skill.MANA)) }
        ticks(101)
        val usual = speedOf(service.lifeOf(builder))
        val person = shared.people.personOf(builder)!!
        assertEquals(usual * workFactorAt(50), person.speed, 1e-9)
        assertEquals(usual * workFactorAt(20), person.diggingSpeed, 1e-9)
        assertEquals(1.0, person.walkingSpeed)
        assertEquals(walkFactorAt(60), shared.people.personOf(courier)!!.walkingSpeed, 1e-9)
        assertTrue(shared.running.flatMap { it.about(builder) }.any { it.startsWith("Speed of work: ") && it.endsWith("% when digging") })
        assertTrue(shared.running.flatMap { it.about(courier) }.any { it.startsWith("Speed of work: ") && it.endsWith("% when walking") })
    }

    @Test
    fun `acts with a limit teach no more than that in any minute`() {
        val smelter = worker("smelter", building("smeltery", 0))
        begin()
        val learnt = Learnt(service, smelter)
        service.skills.learns(smelter, Act.PIECE_SMELTED, 20)
        learnt.assertIs(2.0)
        ticks(600)
        service.skills.learns(smelter, Act.PIECE_SMELTED, 20)
        learnt.assertIs(3.0)
        ticks(599)
        service.skills.learns(smelter, Act.PIECE_SMELTED, 20)
        learnt.assertIs(3.0)
        // The first two are a minute ago now, the third is not.
        ticks(1)
        service.skills.learns(smelter, Act.PIECE_SMELTED, 40)
        learnt.assertIs(5.0)
    }

    @Test
    fun `a new level is shown once, not at each act, and not again when it has fallen a little`() {
        val miner = worker("miner", building("mine", 0))
        bodyAt = { StandingBody(it) }
        begin()
        ticks(100)
        assertNotNull(shared.people.personOf(miner)!!.body?.location)
        // The other skills are at the limit without a home, so that only one can rise.
        val others = Skill.entries.filter { it != Skill.STRENGTH }.map { it to 10 }.toTypedArray()
        service.skills.set(miner, levels(Skill.STRENGTH to 3, *others))
        var acts = 0
        while (levelOf(miner, Skill.STRENGTH) == 3) {
            assertEquals(0, sparkles)
            service.skills.learns(miner, Act.BLOCK_MINED)
            acts++
        }
        assertTrue(acts > 100, "$acts")
        assertEquals(1, sparkles)
        repeat(20) { service.skills.learns(miner, Act.BLOCK_MINED) }
        assertEquals(1, sparkles)
        service.skills.set(miner, levels(Skill.STRENGTH to 3, *others))
        repeat(acts) { service.skills.learns(miner, Act.BLOCK_MINED) }
        assertEquals(4, levelOf(miner, Skill.STRENGTH))
        assertEquals(1, sparkles)
    }
}
