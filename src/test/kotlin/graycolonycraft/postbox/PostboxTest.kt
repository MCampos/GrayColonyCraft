package graycolonycraft.postbox

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.isOwnersBox
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.feature.Features
import graycolonycraft.hutsign.hutOfSign
import graycolonycraft.placing.BUTTON_CONFIRM
import graycolonycraft.placing.Clickable
import graycolonycraft.protection.ClaimTest
import graycolonycraft.storage.SqliteColonyStorage
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.ExplosionResult
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Barrel
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.Sign
import org.bukkit.block.sign.Side
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.inventory.InventoryMock
import java.time.Instant
import java.util.UUID

/** The box through the whole plugin: how it comes and goes, its sign and its page. What the couriers do is in their own tests. */
internal class PostboxTest : ClaimTest() {
    private fun colony(): Colony = colonies.ownedBy(player.uniqueId)!!
    private fun boxes(): List<Building> = colonies.buildingsOf(colony()).filter { it.type == POSTBOX }
    private fun plain(what: Component) = PlainTextComponentSerializer.plainText().serialize(what)
    private fun barrel() = (spot.state as Barrel).inventory

    /** Takes one in the hand and puts it on the ground there. What the player reads. */
    private fun put(at: Block = spot): String {
        player.inventory.setItemInMainHand(BuildingItem.of(POSTBOX_DESIGN))
        use(at.getRelative(BlockFace.DOWN))
        press(BUTTON_CONFIRM)
        return next(player)
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        for (i in 1..2000) if (!done()) {
            Thread.sleep(2)
            tick(1)
        }
        assertTrue(done(), what)
    }

    private fun placed(): Building {
        val said = put()
        assertTrue(said.startsWith("Your Postbox is ready. Right-click its sign to order things."), said)
        return boxes().single()
    }

    private fun breaks(by: PlayerMock, block: Block = spot) = call(BlockBreakEvent(block, by)).also { if (!it.isCancelled) block.type = Material.AIR }

    // ---- It comes and goes

    @Test
    fun `it is a barrel with eight sticks, costs nothing else and is ready at once`() {
        val recipe = PostboxFeature.recipes().single()
        assertTrue(recipe.around.test(ItemStack.of(Material.STICK)))
        assertEquals("barrel", POSTBOX_DESIGN.core!!.item)
        // No other building is made in the same way.
        val same = Features.standard.flatMap { it.recipes() }.filter { it.design.core!!.item == "barrel" && it.around.test(ItemStack.of(Material.STICK)) }
        assertEquals(listOf(POSTBOX), same.map { it.design.name })
        val box = placed()
        assertEquals(BuildingState.FINISHED, box.state)
        assertEquals(Material.BARREL, spot.type)
        assertTrue(player.inventory.itemInMainHand.isEmpty)
        assertEquals(box, stored().single { it.type == POSTBOX })
        assertTrue(drain().isEmpty())
    }

    @Test
    fun `there are four in a colony, only on its land, and each has room for a courier`() {
        player.inventory.setItemInMainHand(BuildingItem.of(POSTBOX_DESIGN))
        for (side in listOf(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) spot.getRelative(side).type = Material.STONE
        use(spot.getRelative(BlockFace.DOWN))
        assertTrue("There is no room for a courier beside the Postbox" in confirmSays(), confirmSays())
        player.closeInventory()
        spot.getRelative(BlockFace.EAST).type = Material.AIR
        use(spot.getRelative(BlockFace.DOWN))
        assertTrue("It costs nothing more, and is ready at once." in confirmSays(), confirmSays())
        assertFalse("Builder's Hut" in confirmSays(), confirmSays())
        player.closeInventory()
        for (i in 0..3) assertTrue(put(world.getBlockAt(100 + 3 * i, 70, -19)).startsWith("Your Postbox"))
        assertEquals(4, boxes().size)
        player.inventory.setItemInMainHand(BuildingItem.of(POSTBOX_DESIGN))
        use(world.getBlockAt(100, 69, -14))
        assertTrue("already has" in confirmSays(), confirmSays())
        assertEquals(4, boxes().size)
    }

    @Test
    fun `only the owner of the colony breaks it, and its orders end`() {
        val box = placed()
        barrel().addItem(ItemStack.of(Material.BREAD, 3))
        colonies.order(box, "minecraft:stone", 5) {}
        assertTrue(breaks(stranger).isCancelled)
        // Even an operator does not: it is not his.
        stranger.isOp = true
        assertTrue(breaks(stranger).isCancelled)
        stranger.isOp = false
        drain()
        assertFalse(breaks(player).isCancelled)
        assertEquals("Your Postbox is gone. 1 open order has ended. What was on the way goes back to a Warehouse.", next(player))
        assertEquals(emptyList<Building>(), boxes())
        assertTrue(stored().none { it.type == POSTBOX })
        SqliteColonyStorage(file).use { assertNull(it.loadOrders()[box.id]) }
        // It can stand there again.
        placed()
        tick(500)
        assertTrue(drain().isEmpty())
    }

    @Test
    fun `no explosion, fire or piston takes it away`() {
        placed()
        val blocks = mutableListOf(spot)
        call(BlockExplodeEvent(outside, outside.state, blocks, 1f, ExplosionResult.DESTROY))
        assertEquals(emptyList<Block>(), blocks)
        val others = mutableListOf(spot)
        call(EntityExplodeEvent(stranger, stranger.location, others, 1f, ExplosionResult.DESTROY))
        assertEquals(emptyList<Block>(), others)
        refused(BlockBurnEvent(spot, null))
        refused(BlockPistonExtendEvent(spot.getRelative(BlockFace.WEST), listOf(spot), BlockFace.EAST))
        assertEquals(1, boxes().size)
    }

    @Test
    fun `no hopper from outside the land empties it, and his own may`() {
        // At least one block lies between it and the border.
        val place = inside.getRelative(BlockFace.WEST)
        for (x in 10..12) for (z in -2..2) world.loadChunk(x, z)
        for (x in 188..191) for (y in 66..69) for (z in -2..2) world.getBlockAt(x, y, z).type = Material.DIRT
        put(place).let { assertTrue(it.startsWith("Your Postbox is ready."), it) }
        // MockBukkit does not know where the inventory of a block is.
        fun at(block: Block, type: InventoryType): Inventory = object : InventoryMock(null, type) {
            override fun getLocation(): Location = block.location
        }
        val box = at(place, InventoryType.BARREL)
        fun hopper(block: Block) = at(block, InventoryType.HOPPER)
        refused(InventoryMoveItemEvent(box, ItemStack.of(Material.DIRT), hopper(outside), false))
        allowed(InventoryMoveItemEvent(box, ItemStack.of(Material.DIRT), hopper(place.getRelative(BlockFace.WEST)), false))
    }

    @Test
    fun `a barrel that vanished without a word ends the box`() {
        placed()
        spot.type = Material.AIR
        tick(250)
        assertEquals("Your Postbox is gone.", next(player))
        assertEquals(0, boxes().size)
    }

    @Test
    fun `what was brought is stored when the server stops`() {
        val box = placed()
        // Only now the plugin finds the world there when it starts.
        restart()
        colonies.order(box, "minecraft:stone", 5) {}
        colonies.order(box, "minecraft:dirt", 5) {}
        colonies.hasBrought(world, box, Material.STONE, 5)
        colonies.hasBrought(world, box, Material.DIRT, 2)
        restart()
        assertEquals(mapOf(Material.DIRT to 3), colonies.orderedIn(box))
        SqliteColonyStorage(file).use { assertEquals(listOf(3), it.loadOrders()[box.id]?.map { order -> order.left }) }
        // And what the chunk says goes with the box.
        fun notes() = spot.chunk.persistentDataContainer.keys.filter { it.key.startsWith("orders_") }
        assertEquals(1, notes().size)
        breaks(player)
        assertTrue(next(player).startsWith("Your Postbox is gone."))
        assertEquals(emptyList<Any>(), notes())
    }

    // ---- The sign and the page

    private fun sign(box: Building): Block? = listOf(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST).map(spot::getRelative).singleOrNull { it.hutOfSign() == box.id }
    private fun linesOf(block: Block) = (block.state as Sign).getSide(Side.FRONT).lines().map(::plain)
    private fun nameOf(item: ItemStack) = plain(item.itemMeta.itemName())
    private fun wordsOf(item: ItemStack) = item.lore().orEmpty().joinToString(" ", transform = ::plain)
    private fun pictures(by: PlayerMock = player) = by.openInventory.topInventory.contents.withIndex().mapNotNull { (slot, item) -> item?.let { slot to it } }
    private fun find(name: String, by: PlayerMock = player) =
        pictures(by).firstOrNull { nameOf(it.second) == name } ?: error("no $name in ${pictures(by).map { nameOf(it.second) }}")

    private fun saysOf(name: String) = wordsOf(find(name).second)

    private fun click(name: String, by: PlayerMock = player) {
        by.simulateInventoryClick(by.openInventory, ClickType.LEFT, find(name, by).first)
        tick(1)
    }

    private fun openPage(box: Building, by: PlayerMock = player) {
        by.closeInventory()
        assertTrue(use(sign(box)!!, BlockFace.SOUTH, by = by).isCancelled)
        assertTrue(by.openInventory.topInventory.holder is Clickable)
    }

    /** A Warehouse that stands already, with these things in its first chest. */
    private fun warehouse(vararg things: ItemStack): Building {
        val house = Building(UUID.randomUUID(), colony().id, "warehouse", 1, BlockPosition(world.key.toString(), 60, 70, -30), Look.SOUTH, BuildingState.FINISHED, Instant.now(), "standard")
        for (x in 0..11) for (z in -7..3) world.loadChunk(x, z)
        restart { SqliteColonyStorage(file).use { it.add(house) } }
        for ((cell, part) in house.blueprint!!.parts) world.getBlockAt(house.site.at(cell).x, house.site.at(cell).y, house.site.at(cell).z).setBlockData(server.createBlockData(house.site.blockString(part)), false)
        val chest = house.blueprint!!.parts.filterValues { it.block == "chest" }.keys.first().let(house.site::at)
        (world.getBlockAt(chest.x, chest.y, chest.z).state as Chest).blockInventory.addItem(*things)
        return house
    }

    @Test
    fun `its sign hangs on the barrel, says how many orders are open and opens the page for everybody`() {
        val box = placed()
        tick(210)
        drain()
        val sign = sign(box)
        assertNotNull(sign)
        assertEquals(listOf("Postbox", "No orders", "Order here", "Right-click me"), linesOf(sign!!))
        colonies.order(box, "minecraft:stone", 5) {}
        tick(210)
        assertEquals(listOf("Postbox", "1 order", "No Warehouse", "Right-click me"), linesOf(sign))
        openPage(box, stranger)
        click("Your orders", stranger)
        // His clicks do nothing.
        assertNotNull(find("No Warehouse", stranger))
        // A sneaking player with empty hands needs no sign.
        player.closeInventory()
        player.inventory.setItemInMainHand(null)
        assertFalse(use(spot, BlockFace.UP).isCancelled)
        player.isSneaking = true
        assertTrue(use(spot, BlockFace.UP).isCancelled)
        assertTrue(player.openInventory.topInventory.holder is Clickable)
    }

    @Test
    fun `he sees what is in store, the most first, and orders some of it`() {
        placed()
        val odd = ItemStack.of(Material.STONE, 9).apply { editMeta { it.displayName(Component.text("Mine")) } }
        warehouse(ItemStack.of(Material.DIRT, 5), ItemStack.of(Material.OAK_LOG, 64), ItemStack.of(Material.OAK_LOG, 30), ItemStack.of(Material.IRON_PICKAXE), odd)
        tick(210)
        val box = boxes().single()
        openPage(box)
        assertEquals(listOf("Your orders", "Not in store", "How to order", "Oak log", "Dirt"), pictures().map { nameOf(it.second) })
        assertEquals("In store: 94 Click to order some", saysOf("Oak log"))
        click("Oak log")
        click("16 more")
        click("16 more")
        click("1 less")
        assertTrue("You order: 31" in saysOf("Oak log"), saysOf("Oak log"))
        click("Order 31")
        assertEquals(mapOf(Material.OAK_LOG to 31), colonies.orderedIn(box))
        assertTrue("Ordered: 31" in saysOf("Oak log"))
        click("Your orders")
        assertTrue(saysOf("Oak log").startsWith("Still to come: 31 Waits: no courier is at work."), saysOf("Oak log"))
        // Kept over a restart.
        waitFor("it is stored") { SqliteColonyStorage(file).use { it.loadOrders()[box.id]?.single()?.left } == 31 }
        restart()
        assertEquals(mapOf(Material.OAK_LOG to 31), colonies.orderedIn(boxes().single()))
        tick(210)
        openPage(boxes().single())
        click("Your orders")
        // One click too many cancels nothing.
        click("Oak log")
        assertTrue("Click again to cancel it" in saysOf("Oak log"))
        click("Oak log")
        assertEquals(1, colonies.ordersIn(box).size)
        tick(10)
        click("Oak log")
        assertEquals(0, colonies.ordersIn(box).size)
        assertNotNull(find("No orders"))
    }

    @Test
    fun `what is not there is ordered with an own item, and only plain things are`() {
        placed()
        tick(210)
        val box = boxes().single()
        openPage(box)
        assertNotNull(find("No Warehouse"))
        player.inventory.setItem(9, ItemStack.of(Material.DIAMOND_SWORD))
        player.inventory.setItem(10, ItemStack.of(Material.STONE, 3).apply { editMeta { it.displayName(Component.text("Mine")) } })
        player.inventory.setItem(11, ItemStack.of(Material.GLASS, 3))
        fun own(slot: Int) = player.simulateInventoryClick(player.openInventory, ClickType.LEFT, player.openInventory.topInventory.size + slot - 9).also { tick(1) }
        own(9)
        own(10)
        assertNotNull(find("How to order"))
        own(11)
        click("Order 1")
        assertEquals(mapOf(Material.GLASS to 1), colonies.orderedIn(box))
        assertEquals(3, player.inventory.getItem(11)!!.amount)
        repeat(19) { colonies.order(box, "minecraft:stone", 1) {} }
        click("Not in store")
        assertNotNull(find("Nothing else can be made"))
        own(11)
        click("Order 1")
        assertEquals(20, colonies.ordersIn(box).size)
    }

    // ---- The others leave it alone

    @Test
    fun `no list of buildings to move, upgrade or repair has it, and it is no workplace`() {
        val box = placed()
        assertFalse(box.type in Features.workplaces)
        assertTrue(box.isOwnersBox)
        assertEquals(listOf(POSTBOX), Features.designs.values.flatten().filter { it.isOwnersBox }.map { it.name })
        assertEquals(1, Features.designs.getValue(POSTBOX).size)
        assertFalse(Blueprints.BUILDERS_HUT.isOwnersBox)
        tick(300)
        assertTrue(reply("colony info").let { "No room for a sign" !in it })
    }
}
