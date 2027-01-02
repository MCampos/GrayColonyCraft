package graycolonycraft.protection

import graycolonycraft.building.BuildingItem
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Rank
import graycolonycraft.colony.Right
import graycolonycraft.colony.RightOfRank
import graycolonycraft.colony.StoreResult
import net.kyori.adventure.text.Component
import org.bukkit.ExplosionResult
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.damage.DamageType
import org.bukkit.entity.Entity
import org.bukkit.entity.Hanging
import org.bukkit.entity.Player
import org.bukkit.entity.Vehicle
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockFertilizeEvent
import org.bukkit.event.block.BlockIgniteEvent
import org.bukkit.event.block.BlockIgniteEvent.IgniteCause
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent.DamageCause
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.entity.EntityInteractEvent
import org.bukkit.event.entity.EntityPlaceEvent
import org.bukkit.event.hanging.HangingPlaceEvent
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerBucketEmptyEvent
import org.bukkit.event.player.PlayerBucketFillEvent
import org.bukkit.event.player.PlayerFishEvent
import org.bukkit.event.player.PlayerInteractAtEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.vehicle.VehicleDamageEvent
import org.bukkit.event.vehicle.VehicleEntityCollisionEvent
import org.bukkit.event.world.PortalCreateEvent
import org.bukkit.event.world.PortalCreateEvent.CreateReason
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.util.Vector
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.ArmorStandMock
import org.mockbukkit.mockbukkit.entity.ArrowMock
import org.mockbukkit.mockbukkit.entity.CowMock
import org.mockbukkit.mockbukkit.entity.FishHookMock
import org.mockbukkit.mockbukkit.entity.HorseMock
import org.mockbukkit.mockbukkit.entity.ItemFrameMock
import org.mockbukkit.mockbukkit.entity.PaintingMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.entity.StorageMinecartMock
import org.mockbukkit.mockbukkit.inventory.InventoryMock
import java.util.UUID

/** Every kind of thing that a guard hears of, by every rank, with every switch. */
class RankGuardTest : ClaimTest() {
    private val id get() = UUID.randomUUID()
    private val alpha: Colony get() = colonies.ownedBy(player.uniqueId)!!

    /** One kind of event: everything that it needs. [hostile]: a right is not enough, and who is hostile is refused whatever the switches say. */
    private class Kind(val name: String, vararg val needs: Right, val hostile: Boolean = false, val refuses: (Player) -> Boolean)

    private fun <E> gone(event: E): Boolean where E : Event, E : Cancellable = call(event).isCancelled

    private fun click(by: Player, type: Material, action: Action = Action.RIGHT_CLICK_BLOCK): PlayerInteractEvent {
        inside.type = type
        return call(PlayerInteractEvent(by, action, null, inside, BlockFace.UP, EquipmentSlot.HAND))
    }

    private fun use(name: String, type: Material, vararg needs: Right) = Kind(name, *needs) { click(it, type).useInteractedBlock() == Event.Result.DENY }

    private fun block(type: Material): Block = inside.also { it.type = type }

    private fun place(by: Player, type: Material) = block(type).let { BlockPlaceEvent(it, it.state, it, ItemStack.of(type), by, true, EquipmentSlot.HAND) }

    private fun hit(thing: Entity, by: Entity) = EntityDamageByEntityEvent(by, thing, DamageCause.ENTITY_ATTACK, source(DamageType.PLAYER_ATTACK, by), 1.0)

    private fun meet(by: Player, one: Entity) = PlayerInteractAtEntityEvent(by, one, Vector(), EquipmentSlot.HAND)

    private fun arrowOf(by: Player) = ArrowMock(server, id).also { it.shooter = by }

    private val kinds = listOf(
        use("a door", Material.OAK_DOOR, Right.DOORS),
        use("a button", Material.STONE_BUTTON, Right.DOORS),
        use("a lever", Material.LEVER, Right.DOORS),
        Kind("a pressure plate", Right.DOORS) { click(it, Material.OAK_PRESSURE_PLATE, Action.PHYSICAL).useInteractedBlock() == Event.Result.DENY },
        Kind("an arrow on a button", Right.DOORS) { gone(EntityInteractEvent(arrowOf(it), block(Material.OAK_BUTTON))) },
        use("a chest", Material.CHEST, Right.CHESTS),
        use("a furnace", Material.FURNACE, Right.CHESTS),
        use("a hopper", Material.HOPPER, Right.CHESTS),
        use("a sign", Material.OAK_SIGN, Right.BLOCKS),
        Kind("a blow at a block", Right.BLOCKS) { click(it, Material.STONE, Action.LEFT_CLICK_BLOCK).useInteractedBlock() == Event.Result.DENY },
        Kind("breaking", Right.BLOCKS) { gone(BlockBreakEvent(block(Material.STONE), it)) },
        Kind("breaking a chest", Right.BLOCKS, Right.CHESTS) { gone(BlockBreakEvent(block(Material.CHEST), it)) },
        Kind("placing", Right.BLOCKS) { gone(place(it, Material.STONE)) },
        Kind("placing a hopper", Right.BLOCKS, Right.CHESTS) { gone(place(it, Material.HOPPER)) },
        // Only the guard itself: in the end the click never places the block, because an outline comes first.
        Kind("a building block", Right.BUILD) {
            inside.type = Material.STONE
            val event = PlayerInteractEvent(it, Action.RIGHT_CLICK_BLOCK, BuildingItem.of(hut), inside, BlockFace.WEST, EquipmentSlot.HAND)
            PlayerGuard(Claims(plugin, colonies)).on(event)
            event.useItemInHand() == Event.Result.DENY
        },
        Kind("lava from a bucket", Right.BLOCKS) { gone(PlayerBucketEmptyEvent(it, inside, inside, BlockFace.UP, Material.LAVA_BUCKET, ItemStack.of(Material.BUCKET), EquipmentSlot.HAND)) },
        Kind("water into a bucket", Right.BLOCKS) { gone(PlayerBucketFillEvent(it, inside, inside, BlockFace.UP, Material.BUCKET, ItemStack.of(Material.BUCKET), EquipmentSlot.HAND)) },
        Kind("writing a sign", Right.BLOCKS) { gone(SignChangeEvent(inside, it, listOf(Component.empty()))) },
        Kind("bone meal", Right.BLOCKS) { gone(BlockFertilizeEvent(inside, it, mutableListOf())) },
        Kind("fire", Right.BLOCKS) { gone(BlockIgniteEvent(inside, IgniteCause.FLINT_AND_STEEL, it)) },
        Kind("an arrow that burns", Right.BLOCKS) { gone(EntityChangeBlockEvent(arrowOf(it), block(Material.TNT), Material.AIR.createBlockData())) },
        Kind("trampling", Right.BLOCKS) { click(it, Material.FARMLAND, Action.PHYSICAL).useInteractedBlock() == Event.Result.DENY },
        Kind("a portal", Right.BLOCKS) { gone(PortalCreateEvent(listOf(inside.state), world, it, CreateReason.FIRE)) },
        Kind("an item frame", Right.BLOCKS, hostile = true) { gone(meet(it, ItemFrameMock(server, id).at(inside))) },
        Kind("a blow at an item frame", Right.BLOCKS, hostile = true) { gone(hit(ItemFrameMock(server, id).at(inside), it)) },
        Kind("hanging a painting", Right.BLOCKS) { gone(HangingPlaceEvent(PaintingMock(server, id).at(inside) as Hanging, it, inside, BlockFace.UP, EquipmentSlot.HAND, null)) },
        Kind("putting up an armor stand", Right.BLOCKS) { gone(EntityPlaceEvent(ArmorStandMock(server, id).at(inside), it, inside, BlockFace.UP, EquipmentSlot.HAND)) },
        Kind("a chest on wheels", Right.CHESTS, hostile = true) { gone(meet(it, StorageMinecartMock(server, id).at(inside))) },
        Kind("breaking a chest on wheels", Right.CHESTS, Right.BLOCKS, hostile = true) {
            gone(VehicleDamageEvent(StorageMinecartMock(server, id).at(inside) as Vehicle, source(DamageType.PLAYER_ATTACK), it, 1.0))
        },
        Kind("pushing a chest on wheels", Right.CHESTS, Right.BLOCKS) { gone(VehicleEntityCollisionEvent(StorageMinecartMock(server, id).at(inside) as Vehicle, it)) },
        Kind("pulling a chest on wheels", Right.CHESTS, Right.BLOCKS, hostile = true) {
            gone(PlayerFishEvent(it, StorageMinecartMock(server, id).at(inside), FishHookMock(server, id), EquipmentSlot.HAND, PlayerFishEvent.State.CAUGHT_ENTITY))
        },
        // What nobody was kept from, and only who is hostile is now.
        Kind("a blow at a cow", hostile = true) { gone(hit(CowMock(server, id).at(inside), it)) },
        Kind("an arrow at a cow", hostile = true) { gone(hit(CowMock(server, id).at(inside), arrowOf(it))) },
        Kind("mounting a horse", hostile = true) { gone(meet(it, HorseMock(server, id).at(inside))) },
    )

    private fun wait(change: ((StoreResult) -> Unit) -> Unit) {
        var result: StoreResult? = null
        change { result = it }
        val deadline = System.nanoTime() + 20_000_000_000
        while (result == null) {
            check(System.nanoTime() < deadline) { "no answer" }
            tick(1)
            Thread.sleep(1)
        }
        assertEquals(StoreResult.STORED, result)
    }

    private fun rank(rank: Rank, who: PlayerMock = stranger) = wait { colonies.friends.give(alpha, who.uniqueId, who.name, rank, it) }

    private fun switch(rank: Rank, right: Right, on: Boolean) = wait { colonies.friends.switch(alpha, RightOfRank(rank, right), on, it) }

    private fun assertMay(rank: Rank, rights: Set<Right>, by: Player = stranger) {
        for (kind in kinds) {
            val isKept = kind.hostile && rank == Rank.HOSTILE || kind.needs.any { it !in rights }
            assertEquals(isKept, kind.refuses(by), "${kind.name} by $rank with $rights")
        }
    }

    @Test
    fun `without a switch each rank may what the list says, and a neutral one no more than ever`() {
        assertMay(Rank.NEUTRAL, setOf(Right.DOORS))
        rank(Rank.FRIEND)
        assertMay(Rank.FRIEND, setOf(Right.DOORS, Right.CHESTS, Right.BLOCKS))
        rank(Rank.OFFICER)
        assertMay(Rank.OFFICER, Right.entries.toSet())
        rank(Rank.HOSTILE)
        assertMay(Rank.HOSTILE, emptySet())
        rank(Rank.NEUTRAL)
        assertMay(Rank.NEUTRAL, setOf(Right.DOORS))
        assertMay(Rank.OWNER, Right.entries.toSet(), player)
    }

    @Test
    fun `one switch allows what it says and nothing else`() {
        for (rank in listOf(Rank.NEUTRAL, Rank.FRIEND, Rank.HOSTILE)) {
            rank(rank)
            val rights = Right.entries.filter(rank::canHave)
            for (right in rights) switch(rank, right, false)
            assertMay(rank, emptySet())
            for (right in rights) {
                switch(rank, right, true)
                assertMay(rank, setOf(right))
                switch(rank, right, false)
            }
            switch(rank, Right.BLOCKS, true)
            switch(rank, Right.CHESTS, true)
            assertMay(rank, setOf(Right.BLOCKS, Right.CHESTS))
        }
        assertMay(Rank.OWNER, Right.entries.toSet(), player)
    }

    @Test
    fun `a rank counts in its own colony only`() {
        rank(Rank.OFFICER)
        val neighbor = newPlayer("Neighbor")
        neighbor.location = org.bukkit.Location(world, 3000.5, 70.0, 0.5)
        found(neighbor, "Beta")
        val there = world.getBlockAt(3000, 70, 0)
        allowed(BlockBreakEvent(inside, stranger))
        refused(BlockBreakEvent(there, stranger))
        refused(BlockBreakEvent(there, player))
        refused(BlockBreakEvent(inside, neighbor))
    }

    @Test
    fun `an admin may what he could, also when he is hostile`() {
        rank(Rank.HOSTILE)
        stranger.isOp = true
        assertMay(Rank.OFFICER, Right.entries.toSet())
    }

    /** MockBukkit does not know where the inventory of a block is. */
    private fun chest(at: Block): Inventory = object : InventoryMock(null, InventoryType.CHEST) {
        override fun getLocation() = at.location
    }

    @Test
    fun `nobody is behind a hopper, a piston and an explosion, so no switch opens the border for them`() {
        for (right in Right.entries.filter(Rank.NEUTRAL::canHave)) switch(Rank.NEUTRAL, right, true)
        val friend = newPlayer("Friend")
        rank(Rank.OFFICER, friend)
        refused(InventoryMoveItemEvent(chest(inside), ItemStack.of(Material.DIRT), chest(outside), false))
        outside.type = Material.PISTON
        refused(BlockPistonExtendEvent(outside, listOf(inside), BlockFace.WEST))
        for (by in listOf(player, friend, stranger)) {
            val event = EntityExplodeEvent(by, outside.location, mutableListOf(inside, outside), 1f, ExplosionResult.DESTROY)
            allowed(event)
            assertEquals(listOf(outside), event.blockList())
        }
    }

    @Test
    fun `the people of a colony work on its land whatever the one may in whose name they do it, and never on another one`() {
        rank(Rank.OFFICER)
        switch(Rank.OFFICER, Right.BLOCKS, false)
        refused(BlockBreakEvent(inside, stranger))
        OwnWork.of(alpha.id) { allowed(BlockBreakEvent(inside, stranger)) }
        refused(BlockBreakEvent(inside, stranger), "when the work is over")
        player.isOp = true
        OwnWork.of(UUID.randomUUID()) { refused(BlockBreakEvent(inside, player), "by the people of another colony, also for an admin") }
        runCatching { OwnWork.of(alpha.id) { error("made up") } }
        assertEquals(null, OwnWork.colony)
    }

    @Test
    fun `who strikes something reads that he may not break it, unless he may`() {
        val strangers = Strangers(plugin, colonies)
        assertTrue(strangers.mayRead(stranger, alpha))
        assertFalse(strangers.mayRead(stranger, alpha))
        rank(Rank.FRIEND)
        tick(100)
        assertFalse(strangers.mayRead(stranger, alpha))
        switch(Rank.FRIEND, Right.BLOCKS, false)
        assertTrue(strangers.mayRead(stranger, alpha))
    }
}
