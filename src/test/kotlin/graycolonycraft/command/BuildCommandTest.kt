package graycolonycraft.command

import graycolonycraft.building.Blueprints
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.WorldCreator
import org.bukkit.entity.Sheep
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockbukkit.mockbukkit.MockBukkit
import java.util.logging.Level
import kotlin.io.path.writeText

class BuildCommandTest : HutTest() {
    @ParameterizedTest
    @CsvSource(
        // yaw, away x and z, right x and z, the four names of: away, right, towards, left
        "0, 0, 1, -1, 0, south, west, north, east",
        "90, -1, 0, 0, -1, west, north, east, south",
        "180, 0, -1, 1, 0, north, east, south, west",
        "270, 1, 0, 0, 1, east, south, west, north",
    )
    fun `the hut stands complete after exactly its steps, in every direction`(
        yaw: Float, ax: Int, az: Int, rx: Int, rz: Int, away: String, right: String, towards: String, left: String,
    ) {
        found()
        lookFrom(100, 70, -21, yaw)
        // How many blocks away from the player, how many to the right.
        fun at(forward: Int, side: Int, y: Int) =
            world.getBlockAt(100 + ax * forward + rx * side, y, -21 + az * forward + rz * side)
        fun data(forward: Int, side: Int, y: Int) = at(forward, side, y).blockData.asString
        val before = world()
        val middle = at(4, 0, 70)

        assertEquals(
            "A hut goes up in front of you, around ${middle.x}, 70, ${middle.z} in ${world.key}: 74 steps, " +
                "about 2 min 28 s. Work stops while you are offline or far away. Nobody is seen building it, " +
                "because the plugin Citizens is not running here.",
            orderHut(),
        )
        assertEquals(before, world())
        tick(STEP * STEPS - 1)
        assertNull(said())
        assertEquals(Material.AIR, at(6, 2, 73).type)
        tick(1)
        assertEquals("Your hut is finished.", said())

        val site = (2..6).flatMap { f -> (-2..2).flatMap { s -> (70..73).map { at(f, s, it).location } } }.toSet()
        val changed = world().filter { before[it.key] != it.value }.keys
        assertTrue(site.containsAll(changed), "a block outside the site has changed")
        assertEquals(75, changed.size)

        assertHas(data(3, 0, 71), "oak_door", "facing=$away", "half=lower")
        assertHas(data(3, 0, 72), "oak_door", "facing=$away", "half=upper")
        assertHas(data(2, 0, 70), "cobblestone_stairs", "facing=$away")
        assertHas(data(5, 0, 72), "wall_torch", "facing=$towards")
        assertEquals(Material.OAK_PLANKS, at(6, 0, 72).type)
        for (forward in 2..6) {
            assertHas(data(forward, -2, 73), "spruce_stairs", "facing=$right")
            assertHas(data(forward, 2, 73), "spruce_stairs", "facing=$left")
        }
        assertEquals(Material.GLASS, at(4, -2, 72).type)
        assertEquals(Material.AIR, at(4, 0, 71).type)

        tick(STEP * 5)
        assertNull(said())
        assertEquals(1, log.count { "is finished" in it.message })
        assertEquals("There is no room for the hut: ", orderHut().take(30))
    }

    /** The API of Citizens is not here, as with a version that does not fit. That it is asked for shows who builds. */
    @Test
    fun `with Citizens a builder is on its way, and one that does not fit does not stop the hut`() {
        MockBukkit.createMockPlugin("Citizens")
        // The first warning may come while the colony is stored: that takes a different number of ticks each time. So the log is not cleared after it.
        found(player, "Alpha")
        val answer = orderHut()
        assertFalse("Citizens" in answer, answer)
        assertFalse("2 min 28 s" in answer, answer)
        tick(STEP * STEPS + 10)
        assertEquals("Your hut is finished.", said())
        val warnings = log.filter { it.level == Level.WARNING }
        assertEquals(2, warnings.size)
        assertTrue("A colonist cannot be shown" in warnings[0].message)
        assertTrue("this version of Citizens does not fit" in warnings[1].message)
    }

    @Test
    fun `without Citizens the plugin says once what is missing and builds all the same`() {
        server.pluginManager.disablePlugin(plugin)
        log.clear()
        server.pluginManager.enablePlugin(plugin)
        assertEquals(
            listOf("The plugin Citizens is not running: no colonist is seen, and buildings go up without a builder"),
            log.filter { it.level == Level.WARNING }.map { it.message },
        )
    }

    @Test
    fun `one block goes up every 40 ticks, the first after 40`() {
        found()
        orderHut()
        for (steps in 1..5) {
            tick(STEP - 1)
            assertEquals(steps - 1, built())
            tick(1)
            assertEquals(steps, built())
        }
    }

    @Test
    fun `every step fires one event with the block, what was there and the owner, before it stays`() {
        found()
        world.getBlockAt(100, 70, -19).type = Material.SHORT_GRASS
        val events = mutableListOf<BlockPlaceEvent>()
        onPlace {
            events += it
            assertEquals(it.itemInHand.type.takeIf { type -> type != Material.TORCH } ?: Material.WALL_TORCH, it.block.type)
        }
        orderHut()
        tick(STEP * STEPS)

        assertEquals("Your hut is finished.", said())
        assertEquals(STEPS, events.size)
        assertTrue(events.all { it.player == player })
        assertEquals(Material.SHORT_GRASS, events[0].blockReplacedState.type)
        assertEquals(world.getBlockAt(100, 69, -19), events[0].blockAgainst)
        val door = events.filterIsInstance<BlockMultiPlaceEvent>().single()
        assertEquals(listOf(71, 72), door.replacedBlockStates.map { it.y })
        assertEquals(listOf(Material.AIR, Material.AIR), door.replacedBlockStates.map { it.type })
    }

    @Test
    fun `the command only cancels, and nothing starts by it, also not the free hut`() {
        val before = world()
        server.executeConsole("colony", "build", "hut")
        assertEquals("Only a player can build.", next(server.consoleSender))
        assertEquals(NO_COLONY, reply("colony build cancel"))
        found()
        val titles = Blueprints.all.values.filter { it.core != null }.map { "a ${it.title}" }
        assertTrue(titles.containsAll(listOf("a Town Hall", "a Builder's Hut", "a Lumberjack's Hut")) && "a hut" !in titles, "$titles")
        val usage = "Usage: /colony build cancel. To build, craft ${titles.dropLast(1).joinToString(", ")} or ${titles.last()} and use it on the ground."
        for (words in listOf("", " hut", " builders_hut", " Castle", " cancel now", " hut cancel")) {
            assertEquals(usage, reply("colony build$words"), words)
        }
        assertEquals("Nothing is being built in your colony.", reply("colony build CANCEL"))
        assertEquals("Nothing is being built in your colony.", reply("colony build cancel"))
        assertNothingHappens(before)
    }

    @Test
    fun `building needs its permission`() {
        found()
        player.addAttachment(plugin, "graycolonycraft.command.build", false)
        assertEquals(
            "You do not have permission to use /colony build (graycolonycraft.command.build).",
            reply("colony build cancel"),
        )
        assertEquals(emptyList<String>(), server.getCommandTabComplete(player, "colony build "))
    }

    @Test
    fun `tab completion offers cancel only`() {
        assertEquals(listOf("cancel"), server.getCommandTabComplete(player, "colony build "))
        assertEquals(listOf("cancel"), server.getCommandTabComplete(player, "colony BUILD C"))
        assertEquals(emptyList<String>(), server.getCommandTabComplete(player, "colony build H"))
        assertEquals(emptyList<String>(), server.getCommandTabComplete(player, "colony build cancel "))
    }

    @Test
    fun `without a usable database building is switched off`() {
        server.pluginManager.disablePlugin(plugin)
        plugin.dataPath.resolve("colonies.db").writeText("this is not a database ".repeat(100))
        server.pluginManager.enablePlugin(plugin)
        assertEquals(SWITCHED_OFF, reply("colony build cancel"))
    }

    // The centre is in chunk 6, -2, so the claim is x = 16 to 191 and z = -112 to 63. The hut covers x - 2 to x + 2 and
    // z + 2 to z + 6, and one more block on each side must be in the claim.
    @ParameterizedTest
    @CsvSource(
        "188, -21, false", "189, -21, true", "190, -21, true", "300, -21, true", "19, -21, false", "18, -21, true",
        "100, 56, false", "100, 57, true", "100, -113, false", "100, -114, true", "188, 56, false", "189, 57, true",
    )
    fun `the site and one block around it must be inside the claim`(x: Int, z: Int, refused: Boolean) {
        found()
        for (cx in (x shr 4) - 1..(x shr 4) + 1) for (cz in (z shr 4) - 1..(z shr 4) + 1) world.loadChunk(cx, cz)
        for (gx in x - 3..x + 3) for (gz in z..z + 8) world.getBlockAt(gx, 69, gz).type = Material.STONE
        val before = world()
        lookFrom(x, 70, z, 0f)

        val answer = orderHut()
        val edge = "The hut must stand inside your claim, with at least one block between it and the edge."
        assertEquals(refused, answer == edge, answer)
        assertEquals(!refused, answer.startsWith("A hut goes up"), answer)
        if (refused) assertNothingHappens(before)
    }

    @Test
    fun `nothing is built in somebody else's claim, not even partly`() {
        found()
        val other = server.addPlayer()
        // The next chunk after the claim's last one.
        other.location = Location(world, 0.5, 70.0, -20.5)
        foundNear(other, "Beta", 17 * 16 + 1)
        lookFrom(190, 70, -21, 0f)

        assertEquals("This place belongs to the colony \"Beta\".", orderHut())
        assertNothingHappens()
    }

    @Test
    fun `an occupied cell, water and missing ground are named`() {
        found()
        fun refused(x: Int, y: Int, z: Int, type: Material): String {
            val block = world.getBlockAt(x, y, z)
            val old = block.type
            block.type = type
            val answer = orderHut()
            assertNothingHappens()
            block.type = old
            return answer
        }
        assertEquals(
            "There is no room for the hut: chest at 100, 71, -17 is in the way.", refused(100, 71, -17, Material.CHEST),
        )
        assertEquals(
            "There is no room for the hut: water at 98, 73, -15 is in the way.", refused(98, 73, -15, Material.WATER),
        )
        val noGround = "The hut needs flat, solid ground: there is none at 102, 69, -19."
        assertEquals(noGround, refused(102, 69, -19, Material.AIR))
        assertEquals(noGround, refused(102, 69, -19, Material.WATER))
    }

    @ParameterizedTest
    @CsvSource(
        // Left, right, behind, in front, a corner, above the roof; the hut is x = 98 to 102, z = -19 to -15, y = 70 to 73.
        "97, 70, -17, water", "103, 73, -17, water", "100, 71, -14, water", "100, 70, -20, lava",
        "103, 72, -14, lava", "100, 74, -17, lava", "98, 74, -19, water", "97, 71, -16, seagrass",
    )
    fun `water and lava right beside the site are refused and named`(x: Int, y: Int, z: Int, liquid: String) {
        found()
        world.getBlockAt(x, y, z).type = Material.valueOf(liquid.uppercase())
        assertEquals(
            "The hut cannot stand right beside water or lava: $liquid at $x, $y, $z is too close.",
            orderHut(),
        )
        assertNothingHappens()
    }

    @Test
    fun `a block with water in it counts as water, a dry one does not`() {
        found()
        val beside = world.getBlockAt(97, 70, -17)
        beside.blockData = server.createBlockData("minecraft:oak_stairs[waterlogged=true]")
        assertTrue(orderHut().endsWith("oak stairs at 97, 70, -17 is too close."))
        beside.blockData = server.createBlockData("minecraft:oak_stairs[waterlogged=false]")
        assertTrue(orderHut().startsWith("A hut goes up"))
    }

    @ParameterizedTest
    @CsvSource(
        // One block further out: left, behind, above the roof, and level with it but not right above.
        "96, 70, -17, water", "100, 70, -13, water", "100, 75, -17, lava", "97, 74, -17, water",
    )
    fun `water and lava one block further away are fine`(x: Int, y: Int, z: Int, liquid: String) {
        found()
        world.getBlockAt(x, y, z).type = Material.valueOf(liquid.uppercase())
        assertTrue(orderHut().startsWith("A hut goes up"))
    }

    @Test
    fun `water that arrives in a cell during the job is not built over`() {
        found()
        orderHut()
        tick(STEP * 2)
        world.getBlockAt(99, 71, -18).type = Material.WATER
        tick(STEP * 30)
        assertTrue(said()!!.contains("water at 99, 71, -18 is in the way"))
        assertEquals(Material.WATER, world.getBlockAt(99, 71, -18).type)
    }

    @Test
    fun `the site must fit between the bottom and the top of the world`() {
        found()
        val answer = "There is no room here between the bottom and the top of the world."
        fun groundAt(y: Int) {
            for (x in 95..105) for (z in -25..-10) world.getBlockAt(x, y, z).type = Material.STONE
        }
        lookFrom(100, world.maxHeight - 3, -21, 0f)
        assertEquals(answer, orderHut())
        lookFrom(100, world.minHeight, -21, 0f)
        assertEquals(answer, orderHut())
        assertNothingHappens()

        groundAt(world.maxHeight - 5)
        lookFrom(100, world.maxHeight - 4, -21, 0f)
        assertTrue(orderHut().startsWith("A hut goes up"))
    }

    @Test
    fun `a place that is not loaded is refused and stays so`() {
        found()
        // The hut is in the chunks 6, -2 and 6, -1; its last row is z = -15, so 6, -1 is touched at the edge as well.
        world.unloadChunk(6, -1)
        assertEquals("This place is not loaded yet. Please try again.", orderHut())
        assertFalse(world.isChunkLoaded(6, -1))
        assertNothingHappens()
    }

    @Test
    fun `a second job is refused, and the first goes on`() {
        found()
        orderHut()
        tick(STEP * 3)
        assertEquals(
            "Your colony already has a hut, at 100, 70, -17. There can be only one.",
            orderHut(),
        )
        tick(STEP * (STEPS - 3))
        assertEquals("Your hut is finished.", said())
        assertEquals(75, built())
    }

    @Test
    fun `a refused event leaves the world as it was, is said once, asked again after 30 seconds, and then it goes on`() {
        found()
        world.getBlockAt(100, 70, -19).type = Material.SHORT_GRASS
        val before = world()
        var events = 0
        var refuses = true
        onPlace {
            events++
            if (refuses) it.isCancelled = true
        }
        orderHut()
        tick(STEP)
        assertEquals(
            "The hut waits: another plugin or a protected area does not allow the block at 100, 70, -19. $GOES_ON", said(),
        )
        tick(599)
        assertEquals(1, events)
        tick(1 + 600 * 9)
        assertEquals(11, events)
        assertEquals(before, world())
        assertNull(said())
        assertTrue("0 of 74 steps, waits: another plugin or" in reply("colony info"))

        refuses = false
        tick(600)
        assertEquals(1, built())
        tick(STEP * 73)
        assertEquals("Your hut is finished.", said())
    }

    @Test
    fun `a refused door is taken back whole, and what stands stays`() {
        found()
        onPlace { if (it is BlockMultiPlaceEvent) it.setBuild(false) }
        orderHut()
        // 21 blocks of the floor, two of the wall, then the door.
        tick(STEP * 24)

        assertEquals(
            "The hut waits: another plugin or a protected area does not allow the block at 100, 71, -18. $GOES_ON", said(),
        )
        assertEquals(Material.AIR, world.getBlockAt(100, 71, -18).type)
        assertEquals(Material.AIR, world.getBlockAt(100, 72, -18).type)
        tick(1000)
        assertEquals(23, built())
        assertNull(said())
    }

    @Test
    fun `what a listener puts there instead stays, does not count, and is in the way afterwards`() {
        found()
        onPlace { it.block.setBlockData(server.createBlockData(Material.GOLD_BLOCK), false) }
        orderHut()
        tick(STEP)
        assertEquals("The hut waits: another plugin has changed the block at 100, 70, -19. $GOES_ON", said())
        tick(600)
        assertEquals("The hut waits: gold block at 100, 70, -19 is in the way. $GOES_ON", said())
        tick(1000)
        assertNull(said())
        assertEquals(Material.GOLD_BLOCK, world.getBlockAt(100, 70, -19).type)
        assertTrue("0 of 74 steps" in reply("colony info"))
    }

    @Test
    fun `when a listener replaces one half of the door the other half is taken back`() {
        found()
        val upper = world.getBlockAt(100, 72, -18)
        onPlace { if (it is BlockMultiPlaceEvent) upper.setBlockData(server.createBlockData(Material.GOLD_BLOCK), false) }
        orderHut()
        tick(STEP * 24)
        assertTrue(said()!!.contains("waits: another plugin has changed the block at 100, 72, -18."))
        assertEquals(Material.GOLD_BLOCK, upper.type)
        assertEquals(Material.AIR, world.getBlockAt(100, 71, -18).type)
    }

    @Test
    fun `when a listener removes the block again the step does not count`() {
        found()
        onPlace { it.block.setBlockData(server.createBlockData(Material.AIR), false) }
        orderHut()
        tick(STEP)
        assertEquals(0, built())
        assertTrue(said()!!.contains("another plugin has changed the block at 100, 70, -19"))
        assertTrue("0 of 74 steps" in reply("colony info"))
    }

    @Test
    fun `cancelling from inside the very last event is not a finished hut`() {
        found()
        var events = 0
        onPlace { if (++events == STEPS) player.performCommand("colony build cancel") }
        orderHut()
        tick(STEP * STEPS)
        assertEquals(75, built())
        assertEquals("Building the hut stopped after 74 of 74 steps: you cancelled it. $KEPT", next(player))
        assertNull(said())
        assertTrue(reply("colony info").endsWith("Buildings: none"))
    }

    @Test
    fun `a foreign block in the way is not overwritten, also above a door, and it goes on when it is gone`() {
        found()
        orderHut()
        tick(STEP * 2)
        world.getBlockAt(100, 72, -18).type = Material.DIAMOND_BLOCK
        tick(STEP * 30)

        val reason = "diamond block at 100, 72, -18 is in the way"
        assertEquals("The hut waits: $reason. $GOES_ON", said())
        assertNull(said())
        assertEquals(Material.DIAMOND_BLOCK, world.getBlockAt(100, 72, -18).type)
        assertEquals(Material.AIR, world.getBlockAt(100, 71, -18).type)
        assertEquals(24, built())
        assertTrue(reply("colony info").endsWith("under construction, 23 of 74 steps, waits: $reason"))

        world.getBlockAt(100, 72, -18).type = Material.AIR
        tick(STEP * (STEPS - 23))
        assertEquals("Your hut is finished.", said())
        assertNull(said())
    }

    @Test
    fun `when the block below the door is gone it comes back before the door`() {
        found()
        orderHut()
        tick(STEP * 23)
        world.getBlockAt(100, 70, -18).type = Material.AIR
        tick(STEP)
        assertEquals(Material.COBBLESTONE, world.getBlockAt(100, 70, -18).type)
        assertEquals(Material.AIR, world.getBlockAt(100, 71, -18).type)
        tick(STEP)
        assertEquals(Material.OAK_DOOR, world.getBlockAt(100, 71, -18).type)
        assertNull(said())
    }

    @Test
    fun `blocks broken on the way come back, and a replaced one holds the hut up until it is gone`() {
        found()
        orderHut()
        tick(STEP * 40)
        world.getBlockAt(100, 70, -18).type = Material.AIR
        world.getBlockAt(100, 70, -19).type = Material.AIR
        tick(STEP * (STEPS - 40))
        assertNull(said())
        world.getBlockAt(98, 70, -18).type = Material.GOLD_BLOCK
        tick(STEP * 100)
        assertEquals("The hut waits: gold block at 98, 70, -18 is in the way. $GOES_ON", said())
        assertNull(said())

        world.getBlockAt(98, 70, -18).type = Material.AIR
        tick(STEP * 3)
        assertEquals("Your hut is finished.", said())
        assertEquals(75, built())
        assertEquals("Nothing is being built in your colony.", reply("colony build cancel"))
    }

    @Test
    fun `half a door is no door, and holds the hut up until it is gone`() {
        found()
        orderHut()
        tick(STEP * 40)
        world.getBlockAt(100, 72, -18).type = Material.AIR
        tick(STEP * 2)
        assertEquals("The hut waits: oak door at 100, 71, -18 is in the way. $GOES_ON", said())
        assertNull(said())

        world.getBlockAt(100, 71, -18).type = Material.AIR
        tick(STEP * (STEPS - 38))
        assertEquals("Your hut is finished.", said())
        assertEquals(75, built())
    }

    @Test
    fun `a door that somebody has opened is not a changed block`() {
        found()
        orderHut()
        tick(STEP * 40)
        val door = world.getBlockAt(100, 71, -18)
        door.blockData = server.createBlockData(door.blockData.asString.replace("open=false", "open=true"))
        assertTrue("open=true" in door.blockData.asString)
        tick(STEP * (STEPS - 40))
        assertEquals("Your hut is finished.", said())
    }

    @Test
    fun `when the place is unloaded at the end the hut is finished once somebody can look`() {
        found()
        var events = 0
        onPlace { if (++events == STEPS) world.unloadChunk(6, -1) }
        orderHut()
        tick(STEP * (STEPS + 5))
        assertEquals("The hut waits: nobody is near and the place is not loaded. $GOES_ON", said())
        assertNull(said())
        assertFalse(world.isChunkLoaded(6, -1))
        world.loadChunk(6, -1)
        tick(STEP)
        assertEquals("Your hut is finished.", said())
        assertEquals(STEPS, events)
    }

    @Test
    fun `cancel stops the job, leaves the blocks and frees the colony`() {
        found()
        orderHut()
        tick(STEP * 4)
        assertEquals(
            "Building the hut stopped after 4 of 74 steps: you cancelled it. $KEPT",
            reply("colony build cancel"),
        )
        tick(STEP * 3)
        assertEquals(4, built())
        assertEquals("Nothing is being built in your colony.", reply("colony build cancel"))
        lookFrom(100, 70, -21, 180f)
        assertTrue(orderHut().startsWith("A hut goes up"))
    }

    @Test
    fun `cancelling from inside the event ends the job after that step, and the step counts`() {
        found()
        onPlace { player.performCommand("colony build cancel") }
        orderHut()
        tick(STEP)
        assertEquals("Building the hut stopped after 1 of 74 steps: you cancelled it. $KEPT", next(player))
        tick(STEP * 3)
        assertEquals(1, built())
        assertNull(said())
        assertEquals("Nothing is being built in your colony.", reply("colony build cancel"))
    }

    @Test
    fun `cancelling from inside an event that is then refused leaves nothing`() {
        found()
        val before = world()
        onPlace {
            player.performCommand("colony build cancel")
            it.isCancelled = true
        }
        orderHut()
        tick(STEP)
        assertEquals("Building the hut stopped after 0 of 74 steps: you cancelled it.", next(player))
        assertNothingHappens(before)
    }

    @Test
    fun `stopping the plugin from inside the event keeps the step, and the next start goes on after it`() {
        found()
        onPlace { server.pluginManager.disablePlugin(plugin) }
        orderHut()
        tick(STEP * 3)
        assertEquals(1, built())
        assertNull(said())
        server.pluginManager.enablePlugin(plugin)
        tick(STEP)
        assertEquals(2, built())
    }

    @Test
    fun `while the owner is away the job waits without a word, much longer than 10 minutes, then it goes on`() {
        found()
        orderHut()
        tick(STEP * 2)
        player.disconnect()
        drain()
        tick(STEP * 1000)
        assertEquals(2, built())
        assertEquals(1, log.count { "waits. The owner was told: you are away" in it.message })
        player.reconnect()
        assertEquals(emptyList<String>(), drain().filter { "hut" in it })
        tick(STEP * 2)
        assertEquals(4, built())
        assertNull(said())
    }
    @Test
    fun `the job waits while the owner stands in the cell, says so once, and goes on`() {
        found()
        orderHut()
        tick(STEP * 2)
        // The body is 0.6 wide: the feet are in the cell beside it, the shoulder is in the cell of step 3.
        player.location = Location(world, 101.2, 70.0, -17.5)
        tick(STEP * 3)
        assertEquals(2, built())
        assertEquals("The hut waits: you are in the way at 101, 70, -18. $GOES_ON", said())
        tick(STEP * 50)
        assertNull(said())
        assertEquals(2, built())

        lookFrom(100, 70, -21, 0f)
        tick(STEP)
        assertEquals(3, built())
        assertNull(said())
    }

    @Test
    fun `an animal in the cell holds the job up, and a new wait is told again`() {
        found()
        val sheep = world.spawn(Location(world, 100.5, 70.0, -18.5), Sheep::class.java)
        orderHut()
        tick(STEP * 3)
        assertEquals(0, built())
        val waits = "The hut waits: something alive (sheep) is in the way at"
        assertEquals("$waits 100, 70, -19. $GOES_ON", said())
        assertNull(said())

        sheep.teleport(Location(world, 102.5, 70.0, -17.5))
        tick(STEP * 3)
        assertEquals(1, built())
        assertEquals("$waits 102, 70, -18. $GOES_ON", said())
        sheep.remove()
        tick(STEP)
        assertEquals(2, built())
    }

    @Test
    fun `who stands in the upper half of the door holds it up, who stands on a finished block does not`() {
        found()
        orderHut()
        val sheep = world.spawn(Location(world, 100.5, 71.0, -18.5), Sheep::class.java)
        tick(STEP * 23)
        assertEquals(23, built())
        sheep.teleport(Location(world, 100.5, 72.0, -17.5))
        tick(STEP)
        assertEquals(23, built())
        assertTrue(said()!!.contains("in the way at 100, 72, -18"))
    }

    @Test
    fun `a spectator does not hold the job up`() {
        found()
        orderHut()
        player.gameMode = GameMode.SPECTATOR
        player.location = Location(world, 100.5, 70.0, -18.5)
        drain()
        tick(STEP * 2)
        assertEquals(2, built())
        assertNull(said())
    }

    @Test
    fun `somebody who does not leave for an hour is named once, and the hut goes on afterwards`() {
        found()
        val sheep = world.spawn(Location(world, 100.5, 70.0, -18.5), Sheep::class.java)
        orderHut()
        tick(STEP * 1800)
        assertEquals(1, drain().size)
        assertTrue(reply("colony info").endsWith("0 of 74 steps, waits: something alive (sheep) is in the way at 100, 70, -19"))
        sheep.remove()
        tick(STEP)
        assertEquals(1, built())
        assertFalse("waits" in reply("colony info"))
    }

    @Test
    fun `a job never loads a chunk, waits, and goes on when the place is loaded again`() {
        found()
        orderHut()
        tick(STEP * 2)
        // Only touched by the edge: the neighbour's neighbour of the last row.
        world.unloadChunk(6, -1)
        tick(STEP * 500)
        assertFalse(world.isChunkLoaded(6, -1))
        assertEquals(2, built())
        assertEquals("The hut waits: nobody is near and the place is not loaded. $GOES_ON", said())
        assertNull(said())
        world.loadChunk(6, -1)
        tick(STEP)
        assertEquals(3, built())

        // The same reason once more, after a block: that is a new wait.
        world.unloadChunk(6, -1)
        tick(STEP * 3)
        assertEquals("The hut waits: nobody is near and the place is not loaded. $GOES_ON", said())
        assertNull(said())
    }

    @Test
    fun `an unloaded world holds the job up until it is back`() {
        found()
        orderHut()
        tick(STEP)
        val refuge = server.createWorld(WorldCreator(NamespacedKey("test", "refuge")))!!
        player.location = Location(refuge, 0.0, 70.0, 0.0)
        server.removeWorld(world)
        tick(STEP * 500)
        assertEquals("The hut waits: its world is not loaded. $GOES_ON", said())
        assertNull(said())
        server.addWorld(world)
        tick(STEP)
        assertEquals(2, built())
    }
}
