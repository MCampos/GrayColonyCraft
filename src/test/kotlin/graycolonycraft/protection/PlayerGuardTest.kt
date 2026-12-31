package graycolonycraft.protection

import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.type.Chest
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockFertilizeEvent
import org.bukkit.event.block.BlockIgniteEvent
import org.bukkit.event.block.BlockIgniteEvent.IgniteCause
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.EntityBlockFormEvent
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityInteractEvent
import org.bukkit.event.player.PlayerBucketEmptyEvent
import org.bukkit.event.player.PlayerBucketFillEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.metadata.FixedMetadataValue
import org.bukkit.projectiles.BlockProjectileSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.entity.ArrowMock
import org.mockbukkit.mockbukkit.entity.FallingBlockMock
import org.mockbukkit.mockbukkit.entity.HorseMock
import org.mockbukkit.mockbukkit.entity.LightningStrikeMock
import org.mockbukkit.mockbukkit.entity.SheepMock
import org.mockbukkit.mockbukkit.entity.TNTPrimedMock
import org.mockbukkit.mockbukkit.entity.WitherMock
import java.util.UUID

class PlayerGuardTest : ClaimTest() {
    private val stone = ItemStack.of(Material.STONE)

    private fun click(by: Player, block: Block, action: Action = Action.RIGHT_CLICK_BLOCK) =
        // As the server does it: an empty hand is no item.
        PlayerInteractEvent(by, action, by.inventory.itemInMainHand.takeUnless { it.isEmpty }, block, BlockFace.UP, EquipmentSlot.HAND)

    private fun place(by: Player, block: Block) = BlockPlaceEvent(block, block.state, block, stone, by, true, EquipmentSlot.HAND)

    private fun chest(block: Block, type: Chest.Type, facing: BlockFace) {
        block.type = Material.CHEST
        block.blockData = (block.blockData as Chest).also {
            it.type = type
            it.facing = facing
        }
    }

    private fun hold(type: Material) = stranger.inventory.setItemInMainHand(ItemStack.of(type))

    @Test
    fun `only the owner breaks and places`() {
        assertOnlyTheOwner { by, block -> BlockBreakEvent(block, by) }
        assertOnlyTheOwner { by, block -> place(by, block) }
        assertOnlyTheOwner { by, block -> click(by, block, Action.LEFT_CLICK_BLOCK) }
    }

    @Test
    fun `only the owner uses buckets, signs, bone meal, fire and tools`() {
        val item = ItemStack.of(Material.BUCKET)
        assertOnlyTheOwner { by, at -> PlayerBucketEmptyEvent(by, at, at, BlockFace.UP, Material.WATER_BUCKET, item, EquipmentSlot.HAND) }
        assertOnlyTheOwner { by, at -> PlayerBucketFillEvent(by, at, at, BlockFace.UP, Material.BUCKET, item, EquipmentSlot.HAND) }
        assertOnlyTheOwner { by, at -> SignChangeEvent(at, by, listOf(Component.empty())) }
        assertOnlyTheOwner { by, at -> BlockFertilizeEvent(at, by, mutableListOf()) }
        assertOnlyTheOwner { by, at -> BlockIgniteEvent(at, IgniteCause.FLINT_AND_STEEL, by) }
        assertOnlyTheOwner { by, at -> EntityChangeBlockEvent(by, at, Material.DIRT.createBlockData()) }
        assertOnlyTheOwner { by, at -> EntityBlockFormEvent(by, at, at.state) }
    }

    @Test
    fun `only the owner opens containers and what else reacts to a click`() {
        for (type in listOf(
            Material.CHEST, Material.BARREL, Material.FURNACE, Material.HOPPER, Material.LECTERN, Material.SHULKER_BOX, Material.OAK_SIGN,
        )) assertOnlyTheOwner(type) { by, block -> click(by, block) }
    }

    @Test
    fun `everybody uses doors, gates, buttons and levers, and steps on plates`() {
        for (type in listOf(Material.OAK_DOOR, Material.OAK_TRAPDOOR, Material.OAK_FENCE_GATE, Material.STONE_BUTTON, Material.LEVER)) {
            inside.type = type
            assertEquals(Event.Result.ALLOW, call(click(stranger, inside)).useInteractedBlock(), "$type")
        }
        inside.type = Material.OAK_PRESSURE_PLATE
        allowed(click(stranger, inside, Action.PHYSICAL))
        assertNull(bar())
    }

    @Test
    fun `only the owner tramples farmland and turtle eggs, on foot or on a horse`() {
        val horse = HorseMock(server, UUID.randomUUID()).at(inside)
        for (type in listOf(Material.FARMLAND, Material.TURTLE_EGG)) {
            assertOnlyTheOwner(type) { by, block -> click(by, block, Action.PHYSICAL) }
            inside.type = type
            allowed(EntityInteractEvent(horse, inside), "a horse alone")
            horse.addPassenger(stranger)
            refused(EntityInteractEvent(horse, inside))
            horse.removePassenger(stranger)
        }
    }

    @Test
    fun `the half of a double chest outside does not open the one inside`() {
        // The game's rule: the other half of a left one that looks south is in the west.
        chest(outside, Chest.Type.LEFT, BlockFace.SOUTH)
        chest(inside, Chest.Type.RIGHT, BlockFace.SOUTH)
        refused(click(stranger, outside))
        refused(place(stranger, outside), "joins")
        chest(outside, Chest.Type.RIGHT, BlockFace.NORTH)
        refused(click(stranger, outside))
        chest(outside, Chest.Type.LEFT, BlockFace.NORTH)
        allowed(click(stranger, outside), "joined to the other side")
        chest(outside, Chest.Type.SINGLE, BlockFace.SOUTH)
        allowed(click(stranger, outside))
        allowed(place(stranger, outside))
    }

    @Test
    fun `half a bed inside is refused`() {
        fun bed(vararg blocks: Block) =
            BlockMultiPlaceEvent(blocks.map { it.state }, blocks[0], ItemStack.of(Material.RED_BED), stranger, true, EquipmentSlot.HAND)
        refused(bed(outside, inside))
        allowed(bed(outside, outside.getRelative(BlockFace.EAST)))
    }

    @Test
    fun `a block in the hand counts by where it would go`() {
        hold(Material.STONE)
        outside.type = Material.STONE
        inside.type = Material.AIR
        fun against(block: Block, face: BlockFace) =
            call(PlayerInteractEvent(stranger, Action.RIGHT_CLICK_BLOCK, stranger.inventory.itemInMainHand, block, face, EquipmentSlot.HAND))
        assertEquals(Event.Result.DENY, against(outside, BlockFace.WEST).useItemInHand())
        assertEquals(TOLD, bar())
        assertNotEquals(Event.Result.DENY, against(outside, BlockFace.UP).useItemInHand())
        inside.type = Material.STONE
        assertNotEquals(Event.Result.DENY, against(inside, BlockFace.EAST).useItemInHand())
        hold(Material.BRUSH)
        assertEquals(Event.Result.DENY, against(inside, BlockFace.EAST).useItemInHand())
    }

    @Test
    fun `who sneaks with something in the hand uses that and not the block`() {
        inside.type = Material.CHEST
        hold(Material.APPLE)
        stranger.isSneaking = true
        allowed(click(stranger, inside))
        stranger.inventory.clear()
        refused(click(stranger, inside))
        // From the other hand it goes down outside.
        val torch = ItemStack.of(Material.TORCH)
        stranger.inventory.setItemInOffHand(torch)
        allowed(PlayerInteractEvent(stranger, Action.RIGHT_CLICK_BLOCK, torch, inside, BlockFace.EAST, EquipmentSlot.OFF_HAND))
    }

    @Test
    fun `a building block in a foreign claim is answered once and shows nothing`() {
        val block = world.getBlockAt(100, 69, -5).also { it.type = Material.STONE }
        stranger.inventory.setItemInMainHand(graycolonycraft.building.BuildingItem.of(hut))
        use(block, by = stranger)
        tick(1)
        assertEquals(TOLD, bar())
        assertNull(bar())
        assertNull(said(stranger))
        assertEquals(0, countShown())
        assertEquals(1, stranger.inventory.itemInMainHand.amount)
    }

    @Test
    fun `the message comes once a second, and not to the owner or an NPC`() {
        repeat(3) { refused(BlockBreakEvent(inside, stranger)) }
        assertEquals(TOLD, bar())
        assertNull(bar())
        tick(20)
        refused(BlockBreakEvent(inside, stranger))
        assertEquals(TOLD, bar())
        tick(20)
        stranger.setMetadata("NPC", FixedMetadataValue(plugin, true))
        refused(BlockBreakEvent(inside, stranger))
        assertNull(bar())
        allowed(BlockBreakEvent(inside, player))
        assertNull(bar(player))
    }

    private fun arrow(by: org.bukkit.projectiles.ProjectileSource?) = ArrowMock(server, UUID.randomUUID()).also { it.shooter = by }

    private fun hits(by: Entity) = EntityChangeBlockEvent(by, inside, Material.AIR.createBlockData())

    @Test
    fun `an arrow counts as its shooter`() {
        refused(hits(arrow(stranger)))
        assertEquals(TOLD, bar())
        allowed(hits(arrow(player)))
        fun dispenser(at: Block) = object : BlockProjectileSource {
            override fun getBlock() = at
            override fun <T : org.bukkit.entity.Projectile> launchProjectile(type: Class<out T>): T = error("not used")
            override fun <T : org.bukkit.entity.Projectile> launchProjectile(type: Class<out T>, way: org.bukkit.util.Vector?): T = error("not used")
            override fun <T : org.bukkit.entity.Projectile> launchProjectile(
                type: Class<out T>, way: org.bukkit.util.Vector?, function: java.util.function.Consumer<in T>?,
            ): T = error("not used")
        }
        refused(hits(arrow(dispenser(outside))))
        allowed(hits(arrow(dispenser(inside.getRelative(BlockFace.UP)))))
    }

    @Test
    fun `lit TNT, lightning and vehicles count as the player behind them, and mobs as themselves`() {
        class Tnt(private val by: Entity?) : TNTPrimedMock(server, UUID.randomUUID()) {
            override fun getSource() = by
        }
        class Bolt(private val by: Player?) : LightningStrikeMock(server, UUID.randomUUID()) {
            override fun getCausingPlayer() = by
        }
        class Falling(private val from: Block) : FallingBlockMock(server, UUID.randomUUID()) {
            override fun getOrigin(): Location = from.location
        }
        refused(hits(Tnt(arrow(stranger))))
        allowed(hits(Tnt(player)))
        refused(BlockIgniteEvent(inside, IgniteCause.LIGHTNING, Bolt(stranger)))
        allowed(BlockIgniteEvent(inside, IgniteCause.LIGHTNING, Bolt(null)))
        val horse = HorseMock(server, UUID.randomUUID()).also { it.addPassenger(stranger) }
        refused(hits(horse))
        allowed(hits(SheepMock(server, UUID.randomUUID())))
        refused(hits(WitherMock(server, UUID.randomUUID())))
        refused(hits(Falling(outside)))
        allowed(hits(Falling(inside.getRelative(BlockFace.UP))))
    }

    @Test
    fun `stepping on redstone ore is no change`() {
        inside.type = Material.REDSTONE_ORE
        allowed(hits(stranger))
        inside.type = Material.STONE
        refused(hits(stranger))
    }

    @Test
    fun `fire and bone meal outside do not reach inside`() {
        refused(BlockIgniteEvent(inside, IgniteCause.SPREAD, outside))
        allowed(BlockIgniteEvent(outside, IgniteCause.SPREAD, inside))
        allowed(BlockIgniteEvent(inside, IgniteCause.SPREAD, inside.getRelative(BlockFace.WEST)))
        fun grown(at: Block, by: Player?) =
            call(BlockFertilizeEvent(at, by, mutableListOf(inside.state, outside.state))).blocks.map { it.location }
        val operator = newPlayer("Operator").also { it.isOp = true }
        for (by in listOf(null, stranger, player, operator)) assertEquals(listOf(outside.location), grown(outside, by), "by ${by?.name}")
        assertEquals(2, grown(inside, player).size)
        allowed(BlockFertilizeEvent(inside, null, mutableListOf(inside.state)), "a dispenser")
    }

    @Test
    fun `without the database nothing is protected and the log says so`() {
        assertEquals(0, log.count { "not protected" in it.message })
        MockBukkit.unmock()
        val broken = MockBukkit.mock()
        val target = broken.addSimpleWorld("world").getBlockAt(100, 70, 0)
        val plain = MockBukkit.createMockPlugin()
        val said = mutableListOf<String>()
        plain.logger.addHandler(object : java.util.logging.Handler() {
            override fun publish(record: java.util.logging.LogRecord) = said.plusAssign(record.message)
            override fun flush() = Unit
            override fun close() = Unit
        })
        protectClaims(plain, null)
        assertEquals(listOf("The land of the colonies is not protected: the colony database cannot be used"), said)
        val event = BlockBreakEvent(target, broken.addPlayer())
        broken.pluginManager.callEvent(event)
        assertEquals(false, event.isCancelled)
    }
}
