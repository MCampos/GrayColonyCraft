package graycolonycraft.protection

import graycolonycraft.placing.PlacingTest
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.damage.DamageSource
import org.bukkit.damage.DamageType
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.mockbukkit.mockbukkit.damage.DamageSourceMock
import org.mockbukkit.mockbukkit.entity.EntityMock
import org.mockbukkit.mockbukkit.entity.PlayerMock

const val TOLD = "This land belongs to the colony \"Alpha\""

/** Colony "Alpha" of the player has the land from x = 16 to 191 and from z = -112 to 63. */
abstract class ClaimTest : PlacingTest() {
    protected lateinit var stranger: PlayerMock

    /** The last block of the claim to the east, and the first one behind it. */
    protected val inside: Block get() = world.getBlockAt(191, 70, 0)
    protected val outside: Block get() = world.getBlockAt(192, 70, 0)

    @BeforeEach
    fun visit() {
        found()
        stranger = newPlayer("Stranger")
        stranger.location = Location(world, 100.5, 70.0, -10.5)
    }

    protected fun <E : Event> call(event: E): E = event.also(server.pluginManager::callEvent)

    protected fun <E> refused(event: E, what: String = "") where E : Event, E : Cancellable =
        assertTrue(call(event).isCancelled, "went through: ${event.eventName} $what")

    protected fun <E> allowed(event: E, what: String = "") where E : Event, E : Cancellable =
        assertFalse(call(event).isCancelled, "refused: ${event.eventName} $what")

    protected fun bar(of: PlayerMock = stranger): String? =
        of.nextActionBar()?.let(PlainTextComponentSerializer.plainText()::serialize)

    // Not from the block's own location: MockBukkit gives out the one that it keeps.
    protected fun <T : EntityMock> T.at(block: Block): T = also { it.location = Location(world, block.x + 0.5, block.y.toDouble(), block.z + 0.5) }

    protected fun source(type: DamageType, by: Entity? = null): DamageSource = DamageSourceMock(type, by, by, null)

    /** One kind of change by a player: who may, on which side of every border and at every height. */
    protected fun <E> assertOnlyTheOwner(type: Material = Material.STONE, change: (Player, Block) -> E) where E : Event, E : Cancellable {
        val heights = listOf(world.minHeight, world.maxHeight - 1)
        fun blocks(vararg places: Pair<Int, Int>) =
            places.flatMap { (x, z) -> heights.map { world.getBlockAt(x, it, z) } }.onEach { it.type = type }
        val within = blocks(16 to 0, 191 to 0, 50 to -112, 50 to 63)
        val beyond = blocks(15 to 0, 192 to 0, 50 to -113, 50 to 64)
        for (block in within) {
            refused(change(stranger, block), "by a stranger at ${block.location}")
            allowed(change(player, block), "by the owner at ${block.location}")
            assertEquals(type, block.type)
        }
        for (block in beyond) allowed(change(stranger, block), "by a stranger at ${block.location}")
        assertTrue(call(change(player, within[0]).also { it.isCancelled = true }).isCancelled, "given back to the owner")
        stranger.isOp = true
        for (block in within) allowed(change(stranger, block), "by an operator at ${block.location}")
        stranger.isOp = false
    }
}
