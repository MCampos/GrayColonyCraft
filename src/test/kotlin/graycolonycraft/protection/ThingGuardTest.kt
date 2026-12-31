package graycolonycraft.protection

import io.papermc.paper.event.entity.EntityBreakByEntityEvent
import io.papermc.paper.event.entity.EntityBreakEvent
import io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.damage.DamageType
import org.bukkit.entity.Entity
import org.bukkit.entity.EntityType
import org.bukkit.entity.Hanging
import org.bukkit.entity.Vehicle
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDamageEvent.DamageCause
import org.bukkit.event.entity.EntityPlaceEvent
import org.bukkit.event.hanging.HangingBreakByEntityEvent
import org.bukkit.event.hanging.HangingBreakEvent
import org.bukkit.event.hanging.HangingBreakEvent.RemoveCause
import org.bukkit.event.hanging.HangingPlaceEvent
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerFishEvent
import org.bukkit.event.player.PlayerInteractAtEntityEvent
import org.bukkit.event.vehicle.VehicleDamageEvent
import org.bukkit.event.vehicle.VehicleEntityCollisionEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.util.Vector
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.ArmorStandMock
import org.mockbukkit.mockbukkit.entity.CopperGolemMock
import org.mockbukkit.mockbukkit.entity.CowMock
import org.mockbukkit.mockbukkit.entity.CreeperMock
import org.mockbukkit.mockbukkit.entity.CushionMock
import org.mockbukkit.mockbukkit.entity.EnderCrystalMock
import org.mockbukkit.mockbukkit.entity.EntityMock
import org.mockbukkit.mockbukkit.entity.FishHookMock
import org.mockbukkit.mockbukkit.entity.HopperMinecartMock
import org.mockbukkit.mockbukkit.entity.ItemFrameMock
import org.mockbukkit.mockbukkit.entity.PaintingMock
import org.mockbukkit.mockbukkit.entity.RideableMinecartMock
import org.mockbukkit.mockbukkit.entity.StorageMinecartMock
import org.mockbukkit.mockbukkit.inventory.InventoryMock
import java.util.UUID

class ThingGuardTest : ClaimTest() {
    private val id get() = UUID.randomUUID()
    private val creeper by lazy { CreeperMock(server, id) }

    private fun things(at: Block): List<EntityMock> = listOf(
        ItemFrameMock(server, id), PaintingMock(server, id), ArmorStandMock(server, id), EnderCrystalMock(server, id), CushionMock(server, id),
        StorageMinecartMock(server, id), HopperMinecartMock(server, id), world.spawnEntity(at.location, EntityType.OAK_CHEST_BOAT) as EntityMock,
    ).onEach { it.at(at) }

    private fun others(at: Block): List<EntityMock> = listOf(
        RideableMinecartMock(server, id), CowMock(server, id), world.spawnEntity(at.location, EntityType.OAK_BOAT) as EntityMock,
    ).onEach { it.at(at) }

    private fun click(by: org.bukkit.entity.Player, on: Entity) = PlayerInteractAtEntityEvent(by, on, Vector(), EquipmentSlot.HAND)

    private fun hit(thing: Entity, by: Entity, cause: DamageCause = DamageCause.ENTITY_ATTACK) =
        EntityDamageByEntityEvent(by, thing, cause, source(DamageType.PLAYER_ATTACK, by), 1.0)

    @Test
    fun `only the owner uses what stands and hangs inside`() {
        for (thing in things(inside)) {
            refused(click(stranger, thing), "${thing.type}")
            allowed(click(player, thing), "${thing.type}")
        }
        for (thing in things(outside) + others(inside)) allowed(click(stranger, thing), "${thing.type}")
        assertEquals(TOLD, bar())
    }

    @Test
    fun `only the owner hits it, and no mob or explosion does`() {
        for (thing in things(inside)) {
            refused(hit(thing, stranger), "${thing.type}")
            refused(hit(thing, creeper, DamageCause.ENTITY_EXPLOSION), "${thing.type}")
            refused(EntityDamageEvent(thing, DamageCause.BLOCK_EXPLOSION, source(DamageType.BAD_RESPAWN_POINT), 1.0), "${thing.type}")
            refused(EntityDamageEvent(thing, DamageCause.CUSTOM, source(DamageType.EXPLOSION), 1.0), "${thing.type}")
            allowed(hit(thing, player), "${thing.type}")
            allowed(EntityDamageEvent(thing, DamageCause.LAVA, source(DamageType.LAVA), 1.0), "${thing.type}")
        }
        for (being in others(inside)) allowed(hit(being, stranger), "${being.type}")
        for (thing in things(outside)) allowed(hit(thing, stranger), "${thing.type}")
    }

    @Test
    fun `only the owner takes down what hangs`() {
        val frame = ItemFrameMock(server, id).at(inside) as Hanging
        val blow = source(DamageType.PLAYER_ATTACK)
        refused(HangingBreakByEntityEvent(frame, stranger, blow, RemoveCause.ENTITY))
        refused(HangingBreakByEntityEvent(frame, creeper, blow, RemoveCause.EXPLOSION))
        refused(HangingBreakEvent(frame, RemoveCause.EXPLOSION))
        allowed(HangingBreakByEntityEvent(frame, player, blow, RemoveCause.ENTITY))
        allowed(HangingBreakEvent(frame, RemoveCause.PHYSICS))
        val cushion = CushionMock(server, id).at(inside)
        refused(EntityBreakByEntityEvent(cushion, stranger, blow, EntityBreakEvent.RemoveCause.ENTITY))
        refused(EntityBreakEvent(cushion, EntityBreakEvent.RemoveCause.EXPLOSION))
        allowed(EntityBreakByEntityEvent(cushion, player, blow, EntityBreakEvent.RemoveCause.ENTITY))
        allowed(EntityBreakEvent(cushion, EntityBreakEvent.RemoveCause.PHYSICS))
    }

    @Test
    fun `only the owner breaks, pushes and pulls a minecart with a chest`() {
        val cart = StorageMinecartMock(server, id).at(inside) as Vehicle
        val empty = RideableMinecartMock(server, id).at(inside)
        val hook = FishHookMock(server, id)
        fun pull(by: org.bukkit.entity.Player, caught: Entity?) =
            PlayerFishEvent(by, caught, hook, EquipmentSlot.HAND, PlayerFishEvent.State.CAUGHT_ENTITY)
        refused(VehicleDamageEvent(cart, source(DamageType.PLAYER_ATTACK), stranger, 1.0))
        refused(VehicleDamageEvent(cart, source(DamageType.EXPLOSION), null, 1.0))
        refused(VehicleEntityCollisionEvent(cart, stranger))
        refused(pull(stranger, cart))
        allowed(VehicleDamageEvent(cart, source(DamageType.PLAYER_ATTACK), player, 1.0))
        allowed(VehicleDamageEvent(cart, source(DamageType.LAVA), null, 1.0))
        allowed(VehicleEntityCollisionEvent(cart, player))
        allowed(pull(player, cart))
        allowed(pull(stranger, null))
        allowed(VehicleDamageEvent(empty, source(DamageType.PLAYER_ATTACK), stranger, 1.0))
        allowed(VehicleEntityCollisionEvent(empty, stranger))
    }

    @Test
    fun `only the owner puts things up`() {
        fun hang(by: org.bukkit.entity.Player, at: Block) =
            HangingPlaceEvent(PaintingMock(server, id).at(at) as Hanging, by, at, BlockFace.UP, EquipmentSlot.HAND, null)
        fun stand(by: org.bukkit.entity.Player, thing: EntityMock) = EntityPlaceEvent(thing, by, inside, BlockFace.UP, EquipmentSlot.HAND)
        refused(hang(stranger, inside))
        allowed(hang(player, inside))
        allowed(hang(stranger, outside))
        refused(stand(stranger, ArmorStandMock(server, id).at(inside)))
        allowed(stand(player, ArmorStandMock(server, id).at(inside)))
        allowed(stand(stranger, RideableMinecartMock(server, id).at(inside)))
    }

    /** MockBukkit does not know where the inventory of a block is. */
    private fun chest(at: Block): Inventory = object : InventoryMock(null, InventoryType.CHEST) {
        override fun getLocation(): Location = at.location
    }

    private inner class Cart(private val from: Block, at: Block) : HopperMinecartMock(server, id) {
        init {
            at(at)
        }

        override fun getOrigin(): Location = from.location

        /** MockBukkit makes one that does not know whose it is. */
        override fun getInventory(): Inventory = InventoryMock(this, InventoryType.HOPPER)
    }

    @Test
    fun `no hopper carries over the border from outside`() {
        val (own, second) = chest(inside) to chest(inside.getRelative(BlockFace.WEST))
        val (foreign, other) = chest(outside) to chest(outside.getRelative(BlockFace.EAST))
        fun move(from: Inventory, to: Inventory, pulls: Boolean) = InventoryMoveItemEvent(from, ItemStack.of(Material.DIRT), to, pulls)
        refused(move(own, foreign, false))
        allowed(move(own, foreign, true), "a hopper inside pushes out")
        refused(move(foreign, own, true))
        allowed(move(foreign, own, false), "a hopper inside pulls in")
        allowed(move(own, second, true))
        allowed(move(foreign, other, true))
        fun cart(from: Block, at: Block) = Cart(from, at).inventory
        refused(move(own, cart(outside, inside), false), "a cart from outside")
        allowed(move(own, cart(inside, inside), false), "a cart from inside")
        allowed(move(foreign, cart(inside, outside), false), "on nobody's land")
    }

    @Test
    fun `a copper golem made outside takes nothing inside`() {
        class Golem(private val from: Block?) : CopperGolemMock(server, id) {
            override fun getOrigin(): Location? = from?.location
        }
        fun mayUse(golem: EntityMock, chest: Block) = call(ItemTransportingEntityValidateTargetEvent(golem, chest)).isAllowed
        assertEquals(false, mayUse(Golem(outside).at(inside), inside))
        assertEquals(true, mayUse(Golem(inside).at(inside), inside))
        assertEquals(false, mayUse(Golem(inside).at(inside), outside))
        assertEquals(true, mayUse(Golem(outside).at(outside), outside))
        assertEquals(true, mayUse(Golem(null).at(inside), inside))
    }
}
