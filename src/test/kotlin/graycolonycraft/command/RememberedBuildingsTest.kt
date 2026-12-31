package graycolonycraft.command

import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.colony.BlockPosition
import graycolonycraft.storage.damageOwnerIndex
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.entity.Sheep
import org.bukkit.event.block.BlockPlaceEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Duration
import java.util.logging.Level

private const val MINUTE = 20 * 60L

/** What the plugin knows about buildings after a restart, and what it does when the database fails. On a real database file. */
class RememberedBuildingsTest : HutTest() {
    @Test
    fun `half a hut, a restart, and the rest goes up once and is stored as finished`() {
        found()
        orderHut()
        tick(STEP * 30)
        val half = world()
        restart {
            tick(STEP * 3)
            assertEquals(half, world())
            val building = stored().single()
            assertEquals(BuildingState.UNDER_CONSTRUCTION, building.state)
            assertEquals(listOf("hut", 1, Look.SOUTH), listOf(building.type, building.level, building.look))
            assertEquals(BlockPosition(world.key.toString(), 102, 70, -19), building.corner)
        }
        val events = countEvents()
        assertTrue(reply("colony info").endsWith("\nBuildings:\n- hut, level 1, at 100, 70, -17 in ${world.key}: under construction"))
        tick(STEP * 10)
        assertEquals(41, built())
        assertTrue(reply("colony info").endsWith(": under construction, 40 of 74 steps"))
        assertEquals("Your colony already has a hut, at 100, 70, -17. There can be only one.", orderHut())
        tick(STEP * 34)

        assertEquals("Your hut is finished.", said())
        assertEquals(44, events.size)
        assertEquals(44, events.map { it.block.location }.toSet().size)
        assertEquals(75, built())
        val finished = "\nBuildings:\n- hut, level 1, at 100, 70, -17 in ${world.key}: finished"
        assertTrue(reply("colony info").endsWith(finished))

        waitUntilStored()
        restart { assertEquals(BuildingState.FINISHED, stored().single().state) }
        tick(STEP * 5)
        assertNull(said())
        assertTrue(reply("colony info").endsWith(finished))
        assertEquals(44, events.size)
    }

    @Test
    fun `the hut turned the other way goes on turned`() {
        found()
        lookFrom(100, 70, -21, 90f)
        orderHut()
        tick(STEP * 30)
        restart()
        tick(STEP * 44)
        assertEquals("Your hut is finished.", said())
        assertTrue("facing=west" in world.getBlockAt(97, 71, -21).blockData.asString)
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 1, 74])
    fun `after a crash the world counts, whether it is behind the database or ahead of it`(standing: Int) {
        found()
        orderHut()
        tick(STEP * 30)
        val before = (70..73).flatMap { y -> (98..102).flatMap { x -> (-19..-15).map { world.getBlockAt(x, y, it) } } }
        restart {
            when (standing) {
                0 -> before.forEach { it.type = Material.AIR }
                1 -> before.forEach { if (it.location != Location(world, 100.0, 70.0, -19.0)) it.type = Material.AIR }
            }
        }
        if (standing == 74) {
            // All of it stands already, as when only the last word on it was lost.
            tick(STEP * 44)
            assertEquals("Your hut is finished.", said())
            restart()
        }
        val events = countEvents()
        tick(STEP * maxOf(1, STEPS - standing))
        assertEquals("Your hut is finished.", said())
        assertEquals(STEPS - standing, events.size)
        assertEquals(75, built())
        waitUntilStored()
    }

    @Test
    fun `after a restart nothing happens while the owner is away or the place is not loaded, and no chunk is loaded`() {
        found()
        orderHut()
        tick(STEP * 30)
        val stood = built()
        restart {
            player.disconnect()
            drain()
            for (x in 5..7) for (z in -3..0) world.unloadChunk(x, z)
        }
        tick(STEP * 400)
        player.reconnect()
        drain()
        tick(STEP * 400)
        for (x in 5..7) for (z in -3..0) assertFalse(world.isChunkLoaded(x, z))
        assertEquals("The hut waits: nobody is near and the place is not loaded. $GOES_ON", said())
        assertNull(said())
        val info = reply("colony info")
        assertTrue(info.endsWith(": under construction, waits: nobody is near and the place is not loaded"), info)

        for (x in 5..7) for (z in -3..0) world.loadChunk(x, z)
        tick(STEP * 2)
        assertEquals(stood + 2, built())
    }

    @ParameterizedTest
    @ValueSource(strings = ["building", "waiting", "right after a restart", "after a restart, waiting"])
    fun `cancel ends it for good, keeps the blocks and frees the colony`(moment: String) {
        found()
        orderHut()
        tick(STEP * 4)
        if ("restart" in moment) restart()
        if ("waiting" in moment) {
            world.spawn(Location(world, 100.5, 70.0, -17.5), Sheep::class.java).teleport(Location(world, 99.5, 70.0, -17.5))
            tick(STEP * 3)
            assertTrue("in the way" in said()!!)
        }
        val stood = built()
        val steps = if (moment == "right after a restart") "" else " after $stood of 74 steps"
        assertEquals("Building the hut stopped$steps: you cancelled it. $KEPT", reply("colony build cancel"))
        assertTrue(reply("colony info").endsWith("\nBuildings: none"))
        assertEquals("Nothing is being built in your colony.", reply("colony build cancel"))
        restart { assertEquals(emptyList<Any>(), stored()) }
        tick(STEP * 5)
        assertEquals(stood, built())
        assertNull(said())
    }

    @Test
    fun `a cancelled hut can be ordered again at the same place, and the blocks that stand count`() {
        found()
        orderHut()
        tick(STEP * 30)
        reply("colony build cancel")
        val events = countEvents()
        assertTrue(": 44 steps, about 1 min 28 s." in orderHut())
        tick(STEP * 44)
        assertEquals("Your hut is finished.", said())
        assertEquals(44, events.size)
    }

    @Test
    fun `a colony lists all its buildings, and a finished one is never built over`() {
        found()
        assertTrue(reply("colony info").endsWith("\nBuildings: none"))
        orderHut()
        tick(STEP * STEPS)
        said()
        waitUntilStored()
        assertTrue("There is no room for the hut: the place of the hut is in the way." == orderHut())
        lookFrom(100, 70, -21, 180f)
        orderHut()
        tick(STEP * 2)
        restart()
        tick(STEP)
        val lines = reply("colony info").lines().takeLast(3)
        assertEquals(
            listOf(
                "Buildings:",
                "- hut, level 1, at 100, 70, -17 in ${world.key}: finished",
                "- hut, level 1, at 100, 70, -25 in ${world.key}: under construction, 3 of 74 steps",
            ),
            lines,
        )
    }

    @Test
    fun `when the order cannot be stored nothing is built, and later it works`() {
        found()
        whileLocked { assertEquals("The hut could not be saved, so nothing is built. Please try again later.", orderHut()) }
        assertNothingHappens()
        assertTrue(reply("colony info").endsWith("Buildings: none"))
        assertTrue(orderHut().startsWith("A hut goes up"))
    }

    @Test
    fun `an order that is cancelled while storing it fails is answered once, by the cancel`() {
        found()
        whileLocked {
            sendHut()
            player.performCommand("colony build cancel")
            assertEquals("Building the hut stopped after 0 of 74 steps: you cancelled it.", next(player))
        }
        assertNothingHappens()
        assertTrue(reply("colony info").endsWith("Buildings: none"))
        restart { assertEquals(emptyList<Any>(), stored()) }
    }

    @Test
    fun `an order that is cancelled while the database turns out damaged is not called cancelled for good`() {
        found()
        damageOwnerIndex(file, player.uniqueId)
        sendHut()
        player.performCommand("colony build cancel")
        assertEquals(
            "Building the hut stopped after 0 of 74 steps, but the colony database cannot be used: it may go on after the next " +
                "start of the server. Please tell an administrator.",
            next(player),
        )
        assertNothingHappens()
        assertTrue(reply("colony info").endsWith("Buildings: none"))
    }

    @Test
    fun `when the database is damaged nothing is built`() {
        found()
        damageOwnerIndex(file, player.uniqueId)
        repeat(2) {
            assertEquals(
                "Nothing is built: the colony database cannot be used. Please tell an administrator.", orderHut(),
            )
        }
        assertNothingHappens()
        assertTrue(reply("colony info").endsWith("Buildings: none"))
    }

    @Test
    fun `an order cancelled before it is stored leaves nothing`() {
        found()
        sendHut()
        player.performCommand("colony build cancel")
        assertEquals("Building the hut stopped after 0 of 74 steps: you cancelled it.", next(player))
        assertNothingHappens()
        restart { assertEquals(emptyList<Any>(), stored()) }
    }

    @Test
    fun `an order still under way at the stop is stored and goes up after the start`() {
        found()
        sendHut()
        restart { assertEquals(1, stored().size) }
        tick(STEP * 2)
        assertEquals(2, built())
    }

    @Test
    fun `when a cancel cannot be stored nothing more is built, the owner knows, and can cancel again`() {
        found()
        orderHut()
        tick(STEP * 4)
        whileLocked {
            assertEquals(
                "Building the hut stopped after 4 of 74 steps, but that could not be saved: it goes on after the next start of " +
                    "the server. Cancel it again to end it for good. $KEPT",
                reply("colony build cancel"),
            )
        }
        tick(STEP * 5)
        assertEquals(4, built())
        assertTrue(reply("colony info").endsWith("under construction, waits: you cancelled it, but that could not be saved"))
        assertEquals("Building the hut stopped: you cancelled it. $KEPT", reply("colony build cancel"))
        restart { assertEquals(emptyList<Any>(), stored()) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["type", "place"])
    fun `an unknown type or a place outside the claim is left alone with a warning`(what: String) {
        found()
        orderHut()
        tick(STEP * 4)
        val change = if (what == "type") "type = 'castle'" else "corner_x = 5000"
        restart { sql { it.execute("UPDATE building SET $change") } }
        tick(STEP * 5)
        assertEquals(4, built())
        assertNull(said())
        val reason = if (what == "type") "this version of the plugin does not know this type of building" else
            "its place is not inside your claim any more"
        assertTrue(reply("colony info").endsWith("under construction, waits: $reason"))
        assertEquals(1, log.count { it.level == Level.WARNING && it.message.endsWith("does not go on. Its owner reads: $reason") })
        restart { assertEquals(1, stored().size) }
        assertTrue("stopped: you cancelled it" in reply("colony build cancel"))
        assertTrue(orderHut().startsWith("A hut goes up"))
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 1, 2])
    fun `a stop or a crash soon after the end mends what is missing, and the wait begins again`(missing: Int) {
        finishAHut()
        tick(MINUTE * 10)
        restart {
            assertEquals(BuildingState.UNDER_CONSTRUCTION, stored().single().state)
            if (missing > 0) world.getBlockAt(100, 70, -17).type = Material.AIR
            if (missing > 1) world.getBlockAt(98, 71, -15).type = Material.AIR
        }
        val events = countEvents()
        tick(STEP * maxOf(1, missing))
        assertEquals("Your hut is finished.", said())
        assertEquals(missing, events.size)
        assertEquals(75, built())
        tick(MINUTE * 10)
        assertEquals(0, finishedInTheDatabase())
        waitUntilStored()
        assertEquals(missing, events.size)
        assertNull(said())
    }

    @Test
    fun `a stop or a crash after the wait leaves the hut to its owner`() {
        finishAHut()
        waitUntilStored()
        restart { world.getBlockAt(100, 70, -17).type = Material.AIR }
        assertNothingHappens()
        assertEquals(74, built())
        assertTrue(reply("colony info").endsWith(": finished"))
    }

    @ParameterizedTest
    @ValueSource(strings = ["saving is off", "the world is gone"])
    fun `while the server does not write the world the time does not count`(why: String) {
        finishAHut()
        if (why == "saving is off") world.isAutoSave = false else server.removeWorld(world)
        tick(MINUTE * 40)
        if (why == "saving is off") world.isAutoSave = true else server.addWorld(world)
        tick(MINUTE * 10)
        restart { assertEquals(BuildingState.UNDER_CONSTRUCTION, stored().single().state) }
        drain()
        tick(STEP)
        assertEquals("Your hut is finished.", said())
        waitUntilStored()
    }

    @Test
    fun `soon after the end there is nothing to cancel and a new hut goes up, and after a restart both go on`() {
        finishAHut()
        assertEquals("Nothing is being built in your colony.", reply("colony build cancel"))
        lookFrom(100, 70, -31, 0f)
        assertTrue(orderHut().startsWith("A hut goes up"))
        tick(STEP * 10)
        restart { assertEquals(List(2) { BuildingState.UNDER_CONSTRUCTION }, stored().map { it.state }) }
        val events = countEvents()
        tick(STEP * 64)
        assertEquals(listOf("Your hut is finished.", "Your hut is finished."), drain())
        assertEquals(64, events.size)
        waitUntilStored(2)
    }

    @Test
    fun `when a restart soon after the end finds the hut changed, a cancel frees the owner from it`() {
        finishAHut()
        restart { world.getBlockAt(100, 70, -17).type = Material.GOLD_BLOCK }
        tick(STEP * 2)
        assertEquals("The hut waits: gold block at 100, 70, -17 is in the way. $GOES_ON", said())
        assertEquals("Building the hut stopped after 73 of 74 steps: you cancelled it. $KEPT", reply("colony build cancel"))
        assertNothingHappens()
        assertEquals(Material.GOLD_BLOCK, world.getBlockAt(100, 70, -17).type)
        restart { assertEquals(emptyList<Any>(), stored()) }
    }

    @Test
    fun `when the end cannot be stored after the wait, the next start looks at the hut again`() {
        finishAHut()
        whileLocked {
            tick(MINUTE * 12)
            await("no failure") { log.any { it.level == Level.SEVERE && "is finished could not be stored" in it.message } }
        }
        assertTrue(reply("colony info").endsWith(": finished"))
        tick(MINUTE * 3)
        restart { assertEquals(BuildingState.UNDER_CONSTRUCTION, stored().single().state) }
        tick(STEP)
        assertEquals("Your hut is finished.", said())
        waitUntilStored()
    }

    @Test
    fun `saving that is off between two looks at it does not count either`() {
        finishAHut()
        while (server.scheduler.currentTick % MINUTE != MINUTE - 1) tick(1)
        repeat(40) {
            world.isAutoSave = true
            tick(1)
            world.isAutoSave = false
            tick(MINUTE - 1)
        }
        world.isAutoSave = true
        restart { assertEquals(BuildingState.UNDER_CONSTRUCTION, stored().single().state) }
    }

    @Test
    fun `when nobody knows whether a cancel is stored the owner reads that the hut may go on`() {
        found()
        orderHut()
        tick(STEP * 4)
        damageOwnerIndex(file, player.uniqueId)
        assertEquals(
            "Building the hut stopped after 4 of 74 steps, but the colony database cannot be used: it may go on after the next " +
                "start of the server. Please tell an administrator. $KEPT",
            reply("colony build cancel"),
        )
        assertTrue(reply("colony info").endsWith("waits: you cancelled it, but the colony database cannot be used"))
        tick(STEP * 5)
        assertEquals(4, built())
    }

    private fun finishAHut() {
        found()
        orderHut()
        tick(STEP * STEPS)
        assertEquals("Your hut is finished.", said())
    }

    /** Long enough for the server to write the blocks. Then it is stored, on another thread. */
    private fun waitUntilStored(count: Int = 1) {
        tick(MINUTE * 12)
        await("not finished in the database") { finishedInTheDatabase() == count }
    }

    private fun finishedInTheDatabase() = sql {
        it.createStatement().executeQuery("SELECT count(*) FROM building WHERE state = 'FINISHED'").getInt(1)
    }

    private fun await(failure: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { failure }
            Thread.sleep(10)
        }
    }

    private fun countEvents() = mutableListOf<BlockPlaceEvent>().also { events -> onPlace { events += it } }
}
