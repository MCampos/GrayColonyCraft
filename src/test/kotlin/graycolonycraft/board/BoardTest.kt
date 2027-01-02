package graycolonycraft.board

import graycolonycraft.building.Blueprints
import graycolonycraft.building.BuilderFeature
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Job
import graycolonycraft.building.Look
import graycolonycraft.building.Site
import graycolonycraft.building.blockAt
import graycolonycraft.building.designs.STATUS_BOARD_LEVELS
import graycolonycraft.building.designs.backSignsOf
import graycolonycraft.building.designs.frontSignsOf
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.StoreResult
import graycolonycraft.feature.Call
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.WorkNow
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.ColonyMenu
import graycolonycraft.placing.HallTest
import graycolonycraft.placing.SeeingWorld
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import graycolonycraft.skill.pointsAt
import graycolonycraft.storage.SqliteColonyStorage
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Sign
import org.bukkit.block.sign.Side
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The Status Board through the whole plugin. Its shelf comes to 100, 70, -30, in chunk 6, -2. */
internal class BoardTest : HallTest() {
    /** What a made-up feature knows of the first and the second colonist and of the whole colony. */
    private var works = emptyList<WorkNow>()
    private var calls = emptyList<Call>()

    init {
        val other = object : Feature {
            override fun start(shared: Shared) = object : Running {
                init {
                    this@BoardTest.shared = shared
                }

                override fun workOf(who: graycolonycraft.colony.Colonist) = works.getOrNull(shared.colonies.colonistsOf(colony()).indexOf(who) - 1)
                override fun calls(colony: Colony) = calls
            }
        }
        Features.use(listOf(other) + Features.standard)
    }

    @AfterEach
    fun onlyTheStandardOnes() = Features.use(Features.standard)

    private lateinit var shared: Shared
    private lateinit var site: Site
    private var level = 0
    private val design get() = STATUS_BOARD_LEVELS[level - 1]
    private fun colony() = colonies.all().single()
    private fun at(cell: Cell): Block = site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }

    /** As a finished one stands, without building it. */
    private fun stand(level: Int, vararg others: Building) {
        this.level = level
        site = Site.around(BlockPosition(world.key.toString(), 100, 70, -30), Look.SOUTH, design)
        val stored = Building(UUID.randomUUID(), colony().id, design.name, level, site.corner, Look.SOUTH, BuildingState.FINISHED, Instant.now(), design.style)
        restart {
            sql { it.execute("DELETE FROM building WHERE type = 'status_board'") }
            SqliteColonyStorage(file).use { storage -> (others.toList() + stored).forEach { storage.add(it) } }
            // The world of a test is never saved, so the hut would be built again.
            sql { it.execute("UPDATE building SET state = 'FINISHED'") }
            for ((cell, part) in design.parts) at(cell).setBlockData(server.createBlockData(site.blockString(part)), false)
        }
        look()
        drain()
    }

    /** Another one in use, for [stand]. Its blocks are not there. */
    private fun other(type: String, level: Int = 1): Building {
        for (x in 1..6) for (z in -4..0) world.loadChunk(x, z)
        val corner = BlockPosition(world.key.toString(), 60, 70, -30)
        return Building(UUID.randomUUID(), colony().id, type, level, corner, Look.SOUTH, BuildingState.FINISHED, Instant.now(), "standard")
    }

    private fun look() = tick(100)

    private fun linesOf(cell: Cell) =
        (at(cell).state as Sign).getSide(Side.FRONT).lines().map(PlainTextComponentSerializer.plainText()::serialize).also { lines ->
            assertTrue(lines.all { widthOf(it) <= 90 }, "$lines")
        }

    private fun front() = frontSignsOf(design).map(::linesOf).associate { it.first() to it.drop(1) }
    private fun front(title: String) = front()[title] ?: error("no sign $title in ${front().keys}")
    private fun back() = backSignsOf(design).map(::linesOf)
    private fun moodOf(title: String): Any? {
        val cell = frontSignsOf(design).single { linesOf(it).first() == title }
        return Mood.entries.find { it.colour == (at(cell).state as Sign).getSide(Side.FRONT).line(0).color() }
    }

    /** Nobody eats [item] any more. Ends when that is stored, whatever else the owner is told meanwhile. */
    private fun keepFood(item: String) {
        var stored: StoreResult? = null
        colonies.keepFood(colony(), item, true) { stored = it }
        val deadline = System.nanoTime() + 20_000_000_000
        while (stored == null && System.nanoTime() < deadline) {
            tick(1)
            Thread.sleep(2)
        }
        assertEquals(StoreResult.STORED, stored)
    }

    private fun change(who: Int, change: (graycolonycraft.colony.Life) -> graycolonycraft.colony.Life) = colonies.change(colonies.colonistsOf(colony())[who], change)

    @Test
    fun `a repair and a damaged building stand on the signs`() {
        found()
        finishHut()
        stand(1, other("farm"))
        val hut = colonies.buildingsOf(colony()).single { it.type == "builders_hut" }
        hut.blueprint!!.steps.last().let { world.blockAt(hut.site.at(it.cell)).type = Material.AIR }
        tick(600)
        // On the sign more urgent ones come first.
        assertTrue(shared.running.flatMap { it.calls(colony()) }.any { it.words == "The Builder's Hut is damaged: 1 block is missing." && !it.stops })
        drain()
        assertTrue("The Builder's Hut is damaged: 1 block is missing." in reply("colony info"))
        val farm = colonies.buildingsOf(colony()).single { it.type == "farm" }
        fun mend(vararg ones: Building) {
            var stored = 0
            for (one in ones) colonies.replace(one.copy(state = BuildingState.UNDER_REPAIR)) { stored++ }
            for (i in 1..1000) if (stored < ones.size) {
                Thread.sleep(5)
                tick(1)
            }
            assertEquals(ones.size, stored)
            look()
        }
        mend(farm, hut)
        assertTrue("Farm, a repair" in front("Next").joinToString(" "), "${front("Next")}")
        // The other way round: the title of the hut is too long for the word before it.
        mend(farm.copy(orderedAt = Instant.EPOCH))
        assertTrue(front("Building now").joinToString(" ").startsWith("Repair: Farm"), "${front("Building now")}")
        assertTrue("Builder's Hut" in front("Next").joinToString(" "), "${front("Next")}")
    }

    @Test
    fun `each level has its signs, and what they say is what the menu and the info say`() {
        found()
        finishHut()
        stand(1)
        assertEquals(listOf("Alpha", "Building now", "Attention", "Next", "Missing", "Food"), front().keys.toList())
        assertEquals(listOf("No Town Hall yet", "4 colonists", "4 beds missing"), front("Alpha"))
        assertTrue("Beds: 0 for 4 colonists, 4 missing" in reply("colony info"))
        assertEquals("Nothing is ordered", front("Building now").joinToString(" ").trim())
        // The same request as in the menu.
        assertEquals("4 bread, for the colonists, to eat: nobody has it", front("Missing").joinToString(" ").trim())
        assertEquals("For 0.0 days", front("Food")[0])
        assertTrue("Food: enough for 0.0 days" in reply("colony info"))
        assertEquals(Mood.NEEDS_OWNER, moodOf("Food"))
        // Bread is a meal for a day.
        hutChest().addItem(ItemStack.of(Material.BREAD, 8))
        look()
        assertEquals("Nothing is missing", front("Missing").first())
        assertEquals(listOf("For 2.0 days", "4 kinds missing", "Brought today: 0"), front("Food"))
        assertTrue("Food: enough for 2.0 days" in reply("colony info"))
        assertEquals(Mood.COULD_DO, moodOf("Food"))
        // What lies in the Cookhouse is eaten too, and what the owner keeps for himself is not.
        val kitchen = other("cookhouse")
        stand(1, kitchen)
        val cell = kitchen.design!!.parts.entries.first { it.value.block == "barrel" }.key
        val barrel = kitchen.site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }.apply { type = Material.BARREL }.state as org.bukkit.block.Barrel
        barrel.inventory.addItem(ItemStack.of(Material.COOKED_BEEF), ItemStack.of(Material.COOKED_COD), ItemStack.of(Material.CARROT))
        look()
        assertEquals("No sweets", front("Food")[1])
        keepFood("cooked_beef")
        keepFood("bread")
        look()
        assertEquals(listOf("For 0.4 days", "No meat, sweets"), front("Food").take(2))
        // Meanwhile the owner may have heard that the Cookhouse is damaged: most of its blocks are not there.
        drain()
        assertTrue("Food: enough for 0.4 days" in reply("colony info"))
        // With sweets the best mood is 12.
        change(0) { it.copy(happiness = 12.0, meals = mapOf("cookie" to it.lived)) }
        look()
        assertTrue(Topics(shared).front(colony(), world, Diary.of(world, colony().id), 1) { null }.single().entries.first().words.endsWith(" of 12"))
        // Nothing is in work at all, so it says what would help.
        assertEquals("Craft a building and place it", front("Next").joinToString(" ").trim())
        assertEquals(Mood.COULD_DO, moodOf("Next"))
        stand(4)
        assertEquals(
            listOf("Alpha", "Building now", "Attention", "Next", "Missing", "Food", "Store", "Today (before)", "Homes", "Can be upgraded", "News", "Safety"),
            front().keys.toList(),
        )
        assertEquals(12, frontSignsOf(design).size)
        assertEquals(20, backSignsOf(design).size)
    }

    @Test
    fun `it says what the builder builds, and what to do when that waits`() {
        found()
        finishHut()
        stand(1)
        confirm()
        answer()
        tick(80)
        look()
        val hall = front("Building now")
        assertEquals("Town Hall 1: 0%", hall.first())
        val (item, count) = builds.progress(colony()).first().lacks!!
        assertEquals(Mood.NEEDS_OWNER, moodOf("Building now"))
        assertEquals("$count ${item.replace('_', ' ')}", hall.drop(1).joinToString(" ").trim().removePrefix("Put in "))
        assertEquals(Mood.NEEDS_OWNER, moodOf("Missing"))
        assertTrue(front("Missing").last().matches(Regex("and \\d+ more")), "${front("Missing")}")
        supplyHall()
        hutChest().addItem(ItemStack.of(Material.BREAD, 8))
        tick(200)
        look()
        assertEquals(Mood.WELL, moodOf("Building now"))
        assertEquals("The builder is at work", front("Building now").drop(1).joinToString(" ").trim())
        assertEquals("Nothing is missing", front("Missing").first())
    }

    @Test
    fun `with two builders it says what each of them builds, and what waits`() {
        found()
        finishHut()
        val hut = other("builders_hut")
        // A millisecond between them, as between all orders of a player. Within the same one their numbers would go by chance.
        val first = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val houses = listOf(60, 75, 90).mapIndexed { i, x ->
            val at = first.plusMillis(i.toLong())
            other("residence").run { copy(corner = corner.copy(x = x, z = -50), createdAt = at, orderedAt = at) }
        }
        stand(1, hut, *houses.toTypedArray())
        restart { sql { it.execute("UPDATE building SET state = 'UNDER_CONSTRUCTION' WHERE type = 'residence'") } }
        look()
        assertEquals(2, builds.progress(colony()).count { it.post != null })
        val now = front("Building now").joinToString(" ")
        assertTrue("Residence #1" in now && "Residence #2" in now && "#3" !in now, now)
        assertTrue("Residence #3" in front("Next").joinToString(" "), "${front("Next")}")
        val states = colonies.colonistsOf(colony()).mapNotNull { BuilderFeature.start(shared).workOf(it)?.state }
        assertEquals(2, states.size, "$states")
    }

    @Test
    fun `it says that the builder clears the ground first`() {
        found()
        finishHut()
        stand(1)
        for (x in 94..102) for (z in -19..-13) world.getBlockAt(x, 73, z).type = Material.DIRT
        confirm()
        answer()
        tick(20)
        look()
        val said = front("Building now").drop(1).joinToString(" ").trim()
        assertTrue("lears the ground" in said, said)
        assertEquals(Mood.WELL, moodOf("Building now"))
        val who = colonies.colonistsOf(colony()).first()
        assertTrue(BuilderFeature.start(shared).workOf(who)!!.state.startsWith("the builder clears the ground, "))
    }

    @Test
    fun `one thing that needs the owner is told with what to do, several are counted`() {
        found()
        finishHut()
        stand(1)
        fun attention() = front("Attention").filter { it.isNotEmpty() }
        assertTrue(attention().joinToString(" ").lowercase().endsWith("no bed for 4"), "${attention()}")
        val homes = colonies.buildingsOf(colony()).first().id
        // It is no home, so they soon move out again.
        fun lookHoused() = repeat(5) {
            (0..3).forEach { who -> change(who) { it.copy(home = homes) } }
            tick(20)
        }
        lookHoused()
        assertEquals("Everybody has all they need", attention().joinToString(" "))
        assertEquals(Mood.WELL, moodOf("Attention"))
        calls = listOf(Call("Farmer: no seeds", "The farmer waits: more seeds are needed in the barrel of the Farm.", "Put seeds into the Farm"))
        lookHoused()
        assertEquals("Put seeds into the Farm", attention().joinToString(" "))
        assertEquals(Mood.NEEDS_OWNER, moodOf("Attention"))
        // Red is only for work that stands still.
        calls = listOf(Call("Miner: no pickaxe", "The miner works by hand.", "Put a pickaxe into the Mine", stops = false))
        lookHoused()
        assertEquals("Put a pickaxe into the Mine", attention().joinToString(" "))
        assertEquals(Mood.COULD_DO, moodOf("Attention"))
        calls = listOf(calls.single(), Call("Farmer: no seeds", "The farmer waits: more seeds are needed in the barrel of the Farm.", "Put seeds into the Farm"))
        lookHoused()
        assertEquals(Mood.NEEDS_OWNER, moodOf("Attention"))
        calls = List(5) { calls.last() }
        lookHoused()
        assertEquals(listOf("Farmer: no seeds", "Farmer: no seeds", "and 3 more"), attention())
    }

    @Test
    fun `while the owner is away it says so and since when, and nothing old`() {
        found()
        finishHut()
        stand(2)
        val worker = back().first().first()
        player.disconnect()
        fun paused() = (front().values + back().filter { it.first().isNotEmpty() }.map { it.drop(1) })
        assertEquals(7, paused().size)
        for (lines in paused()) {
            assertEquals("Paused", lines[0])
            assertTrue(lines.drop(1).joinToString(" ").trim().matches(Regex("since \\d+ [A-Z][a-z]+, \\d\\d:\\d\\d")), "$lines")
        }
        assertEquals(worker, back().first().first())
        val before = front()
        look()
        assertEquals(before, front())
        player.reconnect()
        tick(1)
        assertEquals("Nothing is ordered", front("Building now").joinToString(" ").trim())
        assertEquals(1, back().count { it.first().isNotEmpty() })
        server.pluginManager.disablePlugin(plugin)
        assertTrue(paused().all { it.first() == "Paused" })
    }

    @Test
    fun `it pauses when no other building is loaded, also with the owner on the server, and its chunk brings it up to date`() {
        found()
        finishHut()
        stand(1)
        world.unloadChunk(7, -2)
        look()
        assertEquals("Paused", front("Food").first())
        world.loadChunk(7, -2)
        look()
        assertFalse("Paused" in front("Food"))
        // As it was saved a while ago.
        val sign = at(frontSignsOf(design).first()).state as Sign
        sign.getSide(Side.FRONT).line(1, text("old"))
        sign.update()
        ChunkLoadEvent(world.getChunkAt(6, -2), false).callEvent()
        tick(1)
        assertEquals("No Town Hall yet", front("Alpha").first())
    }

    /** Nobody knows how long the server takes to unload the land. The workers go on until then. */
    @Test
    fun `when its land is let go it says Paused in the same moment, and stays so until the owner is near`() {
        found()
        finishHut()
        stand(1)
        val seeing = world as SeeingWorld
        seeing.watchers = emptyList()
        shared.running.forEach { it.letGo(colony()) }
        assertEquals("Paused", front("Food").first())
        val since = Diary.of(world, colony().id).seen
        tick(5000)
        assertEquals("Paused", front("Food").first())
        assertEquals(since, Diary.of(world, colony().id).seen)
        // Where another player is, the workers go on, and he reads what they do. When he has gone nobody is there again.
        seeing.watchers = listOf(server.addPlayer())
        look()
        assertFalse("Paused" in front("Food"))
        seeing.watchers = emptyList()
        look()
        assertEquals("Paused", front("Food").first())
        // The owner has come back before anything was unloaded.
        seeing.watchers = listOf(player)
        look()
        assertFalse("Paused" in front("Food"))
        seeing.watchers = emptyList()
        look()
        assertFalse("Paused" in front("Food"))
    }

    @Test
    fun `each worker has a sign behind it, and the last one counts who has none`() {
        found()
        finishHut()
        stand(2)
        val people = colonies.colonistsOf(colony())
        assertEquals("Builder ${people[0].name}", back()[0].first())
        assertEquals(listOf("Has nothing to build", "Food 20 of 20", ""), back()[0].drop(1).let { if (it[0] == "Has nothing to") listOf("${it[0]} ${it[1]}", it[2], "") else it })
        assertTrue(back().drop(1).all { lines -> lines.all { it.isEmpty() } })
        stand(2, other("mine"))
        change(1) { it.copy(food = 6.0) }
        val tool = ItemStack.of(Material.IRON_PICKAXE).apply { editMeta(org.bukkit.inventory.meta.Damageable::class.java) { it.damage = 125 } }
        works = listOf(WorkNow("the miner digs", tool))
        look()
        assertEquals(listOf("Miner ${people[1].name}", "Digs", "Iron pickaxe 50%", "Hungry: 6/20"), back()[1])
        fun mood() = (at(backSignsOf(design)[1]).state as Sign).getSide(Side.FRONT).line(0).color()
        // It is hungry, and only the owner can help it.
        assertEquals(Mood.COULD_DO.colour, mood())
        // In a moment it goes and eats.
        hutChest().addItem(ItemStack.of(Material.BREAD, 8))
        val hungry = Topics(shared).back(colony(), 2)[1]
        assertTrue(hungry.entries.any { "Hungry" in it.words })
        assertEquals(Mood.WELL, hungry.mood)
        hutChest().clear()
        works = listOf(WorkNow("the miner waits: it has none", null, Call("Miner: no pickaxe", "The miner has none.", "Put a pickaxe into the Mine")))
        look()
        assertEquals("Put a pickaxe into the Mine", back()[1].drop(1).dropLast(1).joinToString(" "))
        assertEquals(Mood.NEEDS_OWNER.colour, mood())
        works = listOf(WorkNow("the miner digs", null, Call("Miner: no pickaxe", "The miner works by hand.", "Put a pickaxe into the Mine", stops = false)))
        look()
        assertEquals(Mood.COULD_DO.colour, mood())
        // A long reason keeps its sense: the rest of the sign gets shorter, never the sentence. Nobody has to help, so it is green.
        works = listOf(WorkNow("the miner waits: something is in the way in front of the gate of the mine", tool, brief = "the gate is blocked now"))
        look()
        assertEquals(listOf("The gate is", "blocked now", "Tool 50%, food 6"), back()[1].drop(1))
        works = listOf(WorkNow("the miner waits: ${"something is in the way ".repeat(3)}", tool))
        look()
        assertEquals("Click for more", back()[1][1])
        hutChest().addItem(ItemStack.of(Material.BREAD, 8))
        look()
        assertEquals(Mood.WELL.colour, mood())
        val many = (Topics(shared).back(colony(), 1)).single()
        assertEquals(listOf("Builder ${people[0].name}", "Miner ${people[1].name}"), many.entries.map { it.words })
    }

    @Test
    fun `the best of a trade has a star, and a click names the best one, also when that is somebody else`() {
        found()
        finishHut()
        stand(2, other("mine"))
        val (_, miner, idle) = colonies.colonistsOf(colony())
        fun give(who: graycolonycraft.colony.Colonist, level: Int) = colonies.skills.set(who, Skills(mapOf(Skill.STRENGTH to pointsAt(level)), Skill.MANA, Skill.CREATIVITY))
        fun sign() = Topics(shared).back(colony(), 2)[1]
        fun words() = PlainTextComponentSerializer.plainText().serialize(sign().inFull).lines()
        assertEquals("Miner ${miner.name}", sign().title)
        give(miner, 8)
        // The longest names have no room for it.
        assertEquals("Miner ${miner.name} ★".takeIf(::fits) ?: "Miner ${miner.name}", sign().title)
        assertEquals("Miner ${miner.name}", words().first())
        assertEquals("- The best miner in Alpha, with Strength 8, Stamina 1", words().last())
        give(idle, 9)
        assertEquals("Miner ${miner.name}", sign().title)
        assertEquals("- The best miner in Alpha would be ${idle.name}, with Strength 9, Stamina 1", words().last())
    }

    @Test
    fun `the job is whole on every sign, and a child grows up today or in whole days`() {
        found()
        finishHut()
        stand(3, other("lumberjacks_hut"))
        val (_, second, third) = colonies.colonistsOf(colony())
        val head = back().map { it.first() }.single { it.startsWith("Lumberjack ") }
        assertTrue(head == "Lumberjack ${second.name}" || head == "Lumberjack ${second.name.first()}.", head)
        use(at(backSignsOf(design)[1]))
        assertTrue(generateSequence { said() }.any { it.startsWith("Lumberjack ${second.name}\n") })
        works = listOf(WorkNow("the lumberjack cuts down a tree", ItemStack.of(Material.IRON_AXE)))
        look()
        use(at(backSignsOf(design)[1]))
        assertTrue(generateSequence { said() }.any { it.startsWith("Lumberjack ${second.name}\n") })
        assertEquals("No children", front("Homes").last { it.isNotEmpty() })
        change(2) { it.copy(childSince = Instant.now()) }
        look()
        assertTrue(front("Homes").drop(1).joinToString(" ").matches(Regex("${third.name} grows up in \\d+ days")), "${front("Homes")}")
    }

    @Test
    fun `two guards of one tower have a sign each, and a post that is free is told`() {
        found()
        finishHut()
        val tower = other("guard_tower", 3)
        stand(4, tower)
        val guards = colonies.workersOf(tower)
        assertEquals(2, guards.size)
        val signs = back().map { it.first() }
        for (guard in guards) assertEquals(1, signs.count { it == "Guard ${guard.name}" }, "$signs")
        assertTrue(front("Safety").any { it.startsWith("2 guards, ") }, "${front("Safety")}")
        fun attention() = Topics(shared).front(colony(), world, Diary.of(world, colony().id), 3) { null }.last().entries.map { it.words }
        assertTrue(attention().none { "Guard Tower" in it && "everybody has other work" in it }, "${attention()}")
        // Of four colonists one builds, and two are children now.
        colonies.colonistsOf(colony()).filter { colonies.lifeOf(it).job != Job.BUILDER.id }.drop(1).forEach { who -> colonies.change(who) { it.copy(childSince = Instant.now()) } }
        look()
        assertEquals(1, colonies.workersOf(tower).size)
        assertTrue(front("Safety").any { it.startsWith("1 guard, ") }, "${front("Safety")}")
        assertTrue(attention().any { it.startsWith("Only 1 of 2 work in the Guard Tower: ") }, "${attention()}")
    }

    @Test
    fun `nobody writes on a sign or takes it or the wall behind it away`() {
        found()
        finishHut()
        stand(2)
        for (sign in listOf(frontSignsOf(design).first(), backSignsOf(design).last())) {
            val wall = sign.copy(z = 1)
            for (cell in listOf(sign, wall)) {
                assertTrue(BlockBreakEvent(at(cell), player).also { it.callEvent() }.isCancelled)
                assertTrue(BlockBurnEvent(at(cell), null).also { it.callEvent() }.isCancelled)
                assertTrue("belongs to the Status Board" in said()!!)
            }
            assertTrue(SignChangeEvent(at(sign), player, MutableList<Component>(4) { text("mine") }, Side.FRONT).also { it.callEvent() }.isCancelled)
            assertTrue((at(sign).state as Sign).isWaxed)
        }
        assertFalse(BlockBreakEvent(at(Cell(0, 2, 1)), player).also { it.callEvent() }.isCancelled)
        // A stranger reads it at the first blow.
        val visitor = newPlayer("Visitor")
        while (visitor.nextComponentMessage() != null) Unit
        val blow = PlayerInteractEvent(visitor, Action.LEFT_CLICK_BLOCK, null, at(frontSignsOf(design).first()), BlockFace.SOUTH, EquipmentSlot.HAND)
        assertTrue(blow.also { it.callEvent() }.isCancelled)
        assertTrue("belongs to the Status Board" in visitor.nextMessage()!!)
        // One that has gone all the same is told, and written again when it is back.
        val gone = frontSignsOf(design).first()
        val data = at(gone).blockData
        at(gone).type = Material.AIR
        look()
        assertTrue("missing signs: 1. Please put them back, the first one at 101, 72, -30" in reply("colony info"), reply("colony info"))
        at(gone).setBlockData(data, false)
        look()
        assertEquals(6, front().size)
    }

    @Test
    fun `two boards say the same, each as much as it has signs for, and both are kept`() {
        found()
        finishHut()
        for (x in 1..6) for (z in -7..0) world.loadChunk(x, z)
        val small = Building(UUID.randomUUID(), colony().id, STATUS_BOARD_LEVELS[0].name, 1, BlockPosition(world.key.toString(), 60, 70, -60), Look.SOUTH, BuildingState.FINISHED, Instant.now(), "standard")
        fun of(cell: Cell) = small.site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }
        for ((cell, part) in small.blueprint!!.parts) of(cell).setBlockData(server.createBlockData(small.site.blockString(part)), false)
        stand(4, small)
        // The one of level 1 has no signs in its back.
        fun linesOfSmall() = frontSignsOf(small.blueprint!!).map { cell -> (of(cell).state as Sign).getSide(Side.FRONT).lines().map(PlainTextComponentSerializer.plainText()::serialize) }
        assertEquals(12, front().size)
        assertTrue(back().any { it.first().isNotEmpty() })
        assertEquals(frontSignsOf(design).take(6).map(::linesOf), linesOfSmall())
        assertTrue(colonies.buildingsOf(colony()).filter { it.type == small.type }.all { "it shows what is going on" in builds.state(it) })
        hutChest().addItem(ItemStack.of(Material.BREAD, 8))
        look()
        assertEquals("For 2.0 days", front("Food")[0])
        assertEquals(frontSignsOf(design).take(6).map(::linesOf), linesOfSmall())
        for (block in listOf(at(frontSignsOf(design).first()), of(frontSignsOf(small.blueprint!!).first()))) {
            assertTrue(BlockBreakEvent(block, player).also { it.callEvent() }.isCancelled)
        }
        // Only one of them lacks a sign.
        of(frontSignsOf(small.blueprint!!).first()).type = Material.AIR
        look()
        assertEquals(1, colonies.buildingsOf(colony()).count { it.type == small.type && "missing signs: 1" in builds.state(it) })
        player.inventory.setItemInMainHand(null)
        drain()
        use(of(frontSignsOf(small.blueprint!!)[2]))
        assertTrue(said()!!.startsWith("Attention\n"))
    }

    @Test
    fun `a click opens the page that belongs to the sign, or says all of it in the chat`() {
        found()
        finishHut()
        stand(4)
        fun click(title: String, by: org.mockbukkit.mockbukkit.entity.PlayerMock = player) =
            use(at(frontSignsOf(design).single { linesOf(it).first() == title }), by = by)
        player.inventory.setItemInMainHand(null)
        click("Attention")
        assertEquals("Attention\n- 4 colonists have no bed. Build or upgrade a Residence.", said())
        click("Alpha")
        assertTrue(player.openInventory.topInventory.holder is ColonyMenu)
        for (title in listOf("Missing", "Can be upgraded")) {
            player.closeInventory()
            click(title)
            assertTrue(player.openInventory.topInventory.holder is ClickMenu, title)
        }
        use(at(backSignsOf(design).first()))
        assertTrue(said()!!.startsWith("Builder "))
        use(at(backSignsOf(design).last()))
        assertNull(said())
        val visitor = newPlayer("Visitor")
        click("Alpha", visitor)
        // Who may change any land hears nothing of it either.
        visitor.isOp = true
        click("Attention", visitor)
        assertNull(visitor.nextComponentMessage())
        assertNull(visitor.openInventory.topInventory)
    }

    @Test
    fun `today and the day before are counted by kind, and last over a restart`() {
        found()
        finishHut()
        stand(3)
        fun bring(type: Material, count: Int) = shared.stores.brought(colony().id, type, count)
        world.fullTime = 24000L * 5 + 100
        bring(Material.OAK_LOG, 3)
        bring(Material.COBBLESTONE, 40)
        bring(Material.RAW_IRON, 2)
        bring(Material.APPLE, 4)
        bring(Material.COOKED_BEEF, 9)
        bring(Material.BEETROOT_SOUP, 9)
        bring(Material.DIRT, 9)
        look()
        assertEquals(listOf("Wood 3 (0)", "Stone 40 (0)", "Ore 2 (0)"), front("Today (before)"))
        assertTrue("today: 4" in front("Food").last(), "${front("Food")}")
        world.fullTime = 24000L * 6 + 100
        restart()
        bring(Material.OAK_LOG, 1)
        look()
        assertEquals(listOf("Wood 1 (3)", "Stone 0 (40)", "Ore 0 (2)"), front("Today (before)"))
        world.fullTime = 24000L * 9
        look()
        assertEquals(listOf("Wood 0 (0)", "Stone 0 (0)", "Ore 0 (0)"), front("Today (before)"))
    }

    @Test
    fun `the news tell what was built and who has come, grown up or died, also when it was stored without the board`() {
        found()
        finishHut()
        stand(4)
        val title = Blueprints.all.getValue("status_board").title
        world.fullTime = 24000L * 3
        assertEquals("$title 4 is built", Diary.of(world, colony().id).news.first().what)
        assertTrue(front("News").joinToString(" ").startsWith("Day 0: $title 4 is built"), "${front("News")}")
        change(3) { it.copy(childSince = Instant.now()) }
        look()
        change(3) { it.copy(childSince = null) }
        val dead = colonies.colonistsOf(colony())[2]
        var gone = false
        colonies.lose(dead) { gone = true }
        while (!gone) {
            tick(1)
            Thread.sleep(2)
        }
        look()
        val full = Diary.of(world, colony().id).news.map { "${it.day} ${it.what}" }.take(2)
        assertEquals(setOf("3 ${dead.name} has died", "3 ${colonies.colonistsOf(colony())[2].name} has grown up"), full.toSet())
        val before = Diary.of(world, colony().id).news.size
        restart()
        look()
        assertEquals(before, Diary.of(world, colony().id).news.size)
        assertEquals(Mood.WELL, moodOf("News"))
    }

    /** All at once would take too long for one tick. */
    @Test
    fun `only some signs are looked at in one tick, and each of them every five seconds`() {
        found()
        finishHut()
        stand(4)
        val cells = frontSignsOf(design)
        fun old() = cells.count { linesOf(it)[1] == "old" }
        for (cell in cells) (at(cell).state as Sign).run {
            getSide(Side.FRONT).line(1, text("old"))
            update()
        }
        val left = (1..5).map { tick(20).run { old() } }
        assertEquals(0, left.last())
        assertTrue((listOf(cells.size) + left).zipWithNext().all { (before, after) -> before - after in 1..3 }, "$left")
    }

    @Test
    fun `a sign is written only when it says something else`() {
        found()
        finishHut()
        // At its last level, so that only the Builder's Hut could go up.
        stand(5)
        fun written() = shared.running.filterIsInstance<Boards>().single().written
        // The upgrades are looked at a few at a time.
        repeat(5) { look() }
        assertEquals("The Town Hall has", front("Can be upgraded").first())
        val before = written()
        repeat(5) { look() }
        assertEquals(before, written())
        calls = listOf(Call("a", "b", stops = false))
        look()
        assertEquals(before + 1, written())
    }

    @Test
    fun `a long name of the colony is not cut`() {
        found(player, "The Long Valley of Many Rivers 1")
        finishHut()
        stand(1)
        assertEquals("No Town Hall yet", front("Your colony").first())
        player.inventory.setItemInMainHand(null)
        assertTrue(Topics(shared).front(colony(), world, Diary.of(world, colony().id), 1) { null }.single().entries.first().words.startsWith("The Long Valley of Many Rivers 1: "))
    }
}
