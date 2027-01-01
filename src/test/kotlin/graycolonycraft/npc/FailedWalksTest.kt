package graycolonycraft.npc

import org.bukkit.Location
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import java.util.logging.Handler
import java.util.logging.LogRecord

class FailedWalksTest {
    private lateinit var server: ServerMock

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
    }

    @AfterEach
    fun stop() = MockBukkit.unmock()

    @Test
    fun `there is one line every ten minutes at most, with everybody since the last one`() {
        val plugin = MockBukkit.createMockPlugin()
        val lines = mutableListOf<String>()
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                if ("on foot" in record.message) lines += record.message
            }
            override fun flush() = Unit
            override fun close() = Unit
        })
        val world = server.addSimpleWorld("plain")
        val failed = FailedWalks(plugin)
        fun add(name: String, x: Int) = failed.add(name, Location(world, 0.5, 70.0, -0.5), Location(world, x + 0.5, 64.0, 3.5))

        add("Farmer Ada", 1)
        assertEquals(listOf("Put there because they did not get there on foot: Farmer Ada 1 times, last from 0, 70, -1 to 1, 64, 3"), lines)
        server.scheduler.performTicks(100)
        add("Farmer Ada", 2)
        add("Miner Bo", 3)
        add("Farmer Ada", 4)
        server.scheduler.performTicks(11_800)
        assertEquals(1, lines.size)
        server.scheduler.performTicks(200)
        assertEquals(
            "Put there because they did not get there on foot: Farmer Ada 2 times, last from 0, 70, -1 to 4, 64, 3; Miner Bo 1 times, last from 0, 70, -1 to 3, 64, 3",
            lines.drop(1).single(),
        )
        server.scheduler.performTicks(30_000)
        assertEquals(2, lines.size)
    }
}
