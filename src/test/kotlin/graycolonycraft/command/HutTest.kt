package graycolonycraft.command

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Builds
import graycolonycraft.building.Job
import graycolonycraft.building.Site
import graycolonycraft.building.inFrontOf
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.CreateResult
import graycolonycraft.colony.NOBODY_BETTER
import graycolonycraft.colony.create
import graycolonycraft.hutsign.isHutSign
import graycolonycraft.storage.SqliteColonyStorage
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.data.BlockData
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockPlaceEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.command.MessageTarget
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.time.Duration
import java.util.logging.Handler
import java.util.logging.LogRecord

const val STEPS = 74
const val STEP = 40L
const val KEPT = "The blocks that are already placed stay there."
const val GOES_ON = "Work goes on by itself as soon as possible."

/**
 * Through the whole plugin. The player stands at 100, 70, -21 on a plain of stone and looks south unless a test says
 * otherwise. The hut then has its front row at z = -19, its door at 100, 71, -18 and its corner cell at x = 102.
 */
abstract class HutTest {
    protected lateinit var server: ServerMock
    protected lateinit var plugin: GrayColonyCraftPlugin
    protected lateinit var player: PlayerMock
    protected lateinit var world: WorldMock
    protected val file: Path get() = plugin.dataPath.resolve("colonies.db")
    protected val log = mutableListOf<LogRecord>()

    @BeforeEach
    fun start() {
        // MockBukkit takes neither how a lantern hangs nor where a ladder faces or a pane joins, nor a shelf. Only a real server shows whether these are right.
        server = MockBukkit.mock(object : ServerMock() {
            override fun createBlockData(data: String): BlockData = super.createBlockData(data.replace(Regex("(?<=:(lantern|ladder|glass_pane|oak_shelf))\\[.*"), ""))
        })
        plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
        plugin.logger.addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                log += record
            }
            override fun flush() = Unit
            override fun close() = Unit
        })
        world = newWorld()
        for (x in 4..8) for (z in -4..1) world.loadChunk(x, z)
        for (x in 85..115) for (z in -36..-6) world.getBlockAt(x, 69, z).type = Material.STONE
        player = newPlayer("Player0")
        lookFrom(100, 70, -21, 0f)
    }

    /** MockBukkit cannot save a world, and leaves a test out without a word when somebody wants it to. */
    protected open fun newWorld(): WorldMock = object : WorldMock() {
        override fun save(flush: Boolean) = Unit
    }.also { it.name = "world"; server.addWorld(it) }

    protected open fun newPlayer(name: String): PlayerMock = server.addPlayer(name)

    @AfterEach
    fun stop() {
        MockBukkit.unmock()
    }

    protected fun found() {
        found(player, "Alpha")
        log.clear()
    }

    /** As a Town Hall founds one, with its centre where [who] stands. */
    protected fun found(who: PlayerMock, name: String) {
        var result: CreateResult? = null
        val at = who.location
        colonies.create(who.uniqueId, name, BlockPosition(at.world.key.toString(), at.blockX, at.blockY, at.blockZ)) { result = it }
        val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
        while (result == null) {
            check(System.nanoTime() < deadline) { "no answer" }
            tick(1)
            // As in [next].
            Thread.sleep(2)
        }
        assertTrue(result is CreateResult.Created, "$result")
        val colony = (result as CreateResult.Created).colony
        makeAlike(colony)
        // Nothing of it is on its way any more when the test goes on.
        var isStored = false
        colonies.restyle(colony, colony.style) { isStored = true }
        while (!isStored) {
            check(System.nanoTime() < deadline) { "not stored" }
            tick(1)
            Thread.sleep(2)
        }
    }

    /** The colony of [who] is nearer to another one than a new one may be: both are from before there was a distance. Its centre comes to [x]. */
    protected fun foundNear(who: PlayerMock, name: String, x: Int) {
        who.location = who.location.add(100_000.0, 0.0, 0.0)
        found(who, name)
        restart { sql { it.execute("UPDATE colony SET center_x = $x WHERE name = '$name'") } }
    }

    /** From now on nobody in the new [colony] suits anything better than the others: the first one builds, and each post goes to the next one. */
    protected fun makeAlike(colony: Colony) {
        val people = colonies.colonistsOf(colony)
        people.forEach { colonies.skills.set(it, NOBODY_BETTER) }
        colonies.change(people.single { colonies.lifeOf(it).job == Job.BUILDER.id }) { it.copy(job = null) }
        assertEquals(Job.BUILDER.id, colonies.lifeOf(people.first()).job)
    }

    protected fun lookFrom(x: Int, y: Int, z: Int, yaw: Float) {
        player.location = Location(world, x + 0.5, y.toDouble(), z + 0.5, yaw, 0f)
    }

    protected fun onPlace(work: (BlockPlaceEvent) -> Unit) = server.pluginManager.registerEvents(
        object : Listener {
            @EventHandler
            fun on(event: BlockPlaceEvent) = work(event)
        },
        plugin,
    )

    protected fun tick(count: Long) = server.scheduler.performTicks(count)

    /** Everything from the ground up, around the player's place. */
    protected fun world() = (85..115).flatMap { x ->
        (-36..-6).flatMap { z -> (69..75).map { world.getBlockAt(x, it, z) } }
    }.associate { it.location to it.blockData.asString }

    /** How many blocks stand above the ground, without the sign that a finished building gets by itself. */
    protected fun built() = world().count { it.key.blockY >= 70 && it.value != "minecraft:air" && !it.key.block.isHutSign() }

    protected fun assertNothingHappens(before: Map<Location, String> = world()) {
        tick(STEP * 3)
        assertEquals(before, world())
        assertNull(said())
    }

    protected fun assertHas(data: String, block: String, vararg states: String) {
        assertTrue(data.startsWith("minecraft:$block["), data)
        states.forEach { assertTrue(it in data, "$data lacks $it") }
    }

    protected fun reply(command: String): String {
        assertTrue(player.performCommand(command))
        val answer = next(player)
        assertNull(said(), "more than one answer to /$command")
        return answer
    }

    private inline fun <reified T> part(name: String): T =
        GrayColonyCraftPlugin::class.java.getDeclaredField(name).apply { isAccessible = true }.get(plugin) as T

    protected val builds: Builds get() = part("builds")
    protected val colonies: ColonyService get() = part("colonies")

    /**
     * Orders the plain hut, which has no chest and is free, in front of the player. In the game nobody can do that any more, but
     * databases hold such huts, and most of what a job does is the same for every design. The answer comes as a message.
     */
    protected fun sendHut() {
        val hut = Blueprints.HUT
        val colony = colonies.ownedBy(player.uniqueId)!!
        builds.start(player, colony, hut, Site.inFrontOf(player, hut), { player.sendMessage(text(it)) }) { job ->
            val place = job.site.middle(hut).describe()
            player.sendMessage(text("A hut goes up in front of you, around $place: ${job.outlook()}"))
        }
    }

    protected fun orderHut(): String {
        sendHut()
        val answer = next(player)
        assertNull(said(), "more than one answer to an order")
        return answer
    }

    protected fun restart(whileOff: () -> Unit = {}) {
        server.pluginManager.disablePlugin(plugin)
        whileOff()
        server.pluginManager.enablePlugin(plugin)
    }

    /** What the database holds. Only while the plugin is off. */
    protected fun stored(): List<Building> = SqliteColonyStorage(file).use { it.loadBuildings() }

    protected fun <T> sql(work: (Connection) -> T): T = DriverManager.getConnection("jdbc:sqlite:$file").use(work)

    protected fun Connection.execute(sql: String) = createStatement().use { it.execute(sql) }

    /** Another program holds the file: a failure that passes. */
    protected fun whileLocked(work: () -> Unit) = sql {
        it.execute("BEGIN IMMEDIATE")
        work()
        it.execute("ROLLBACK")
    }

    protected fun said(target: MessageTarget = player): String? =
        target.nextComponentMessage()?.let(PlainTextComponentSerializer.plainText()::serialize)

    protected fun drain(): List<String> = generateSequence { said() }.toList()

    /**
     * Lets the server tick until a message is there: whatever is stored answers later. Slowly: in the 20 seconds at most 10000 ticks,
     * fewer than the 13200 after which a building counts as saved.
     */
    protected fun next(target: MessageTarget): String {
        val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
        while (true) {
            said(target)?.let { return it }
            check(System.nanoTime() < deadline) { "no answer" }
            tick(1)
            Thread.sleep(2)
        }
    }
}
