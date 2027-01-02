package graycolonycraft.request

import graycolonycraft.building.Blueprints
import graycolonycraft.building.BuilderFeature
import graycolonycraft.building.Look
import graycolonycraft.building.Site
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.command.STEP
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.feature.Hint
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.lumber.LumberFeature
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.HALL_MATERIAL
import graycolonycraft.placing.HALL_STEPS
import graycolonycraft.placing.HallTest
import graycolonycraft.placing.MATERIAL
import graycolonycraft.warehouse.SMALL
import graycolonycraft.warehouse.WarehouseWith
import org.bukkit.Material
import org.bukkit.block.Barrel
import org.bukkit.block.Block
import org.bukkit.block.Chest
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The warehouse and the page of the requests through the whole plugin. The barrel comes to [barrelSpot]. */
internal class RequestsTest : HallTest() {
    /** What a made-up feature asks for. */
    private var asked: List<Request> = emptyList()
    private lateinit var ground: Shared
    private var hint: Hint? = null
    private val barrelSpot: Block get() = world.getBlockAt(106, 70, -32)
    private val warehouse = SMALL[0]

    init {
        val asking = object : Feature {
            override fun start(shared: Shared) = object : Running {
                init {
                    ground = shared
                }

                override fun requests(colony: Colony) = asked
                override fun hintFor(colony: Colony, request: Request) = hint.takeIf { request.item == "oak_stairs" }
            }
        }
        // Before the plugin is loaded. Only these, because others may ask for something too, such as food.
        Features.use(listOf(BuilderFeature, LumberFeature, WarehouseWith(SMALL), RequestFeature, asking))
    }

    @AfterEach
    fun back() = Features.use(Features.standard)

    private fun barrel() = (barrelSpot.state as Barrel).inventory

    private fun orderWarehouse() {
        confirm(warehouse, barrelSpot)
        val answer = answer()
        assertTrue(answer.startsWith("The Warehouse is being built"), answer)
    }

    private fun finishWarehouse() {
        orderWarehouse()
        hutChest().addItem(ItemStack.of(Material.COBBLESTONE, 15), ItemStack.of(Material.CHEST, 2))
        tick(STEP * 18)
        assertTrue("Your Warehouse is finished." in drain())
        assertTrue(hutChest().isEmpty)
    }

    private fun name(item: ItemStack) = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(item.itemMeta.itemName())

    /** Opens the menu of the Town Hall and clicks on the requests. Each line is the name, the count and for whom. */
    private fun page(): List<String> {
        use(spot)
        val menu = player.openInventory.topInventory
        val slot = (0 until menu.size).single { menu.getItem(it)?.type == Material.WRITABLE_BOOK }
        player.simulateInventoryClick(player.openInventory, ClickType.LEFT, slot)
        tick(2)
        val top: Inventory = player.openInventory.topInventory
        assertTrue(top.holder is ClickMenu, "${top.holder}")
        return top.contents.filterNotNull().map { (listOf(name(it)) + plain(it)).joinToString(" ") }
    }

    private fun lines(material: Map<Material, Int>, who: String) =
        material.map { (type, count) -> "${type.key.key.replace('_', ' ').replaceFirstChar(Char::uppercase)} Missing: $count For the $who" }.toSet()

    @Test
    fun `the builder is paid from the warehouse as soon as it is finished, to the last item`() {
        found()
        finishHut()
        finishWarehouse()
        assertTrue("81 of 81 slots are empty" in reply("colony info"))
        confirm()
        assertTrue(answer().startsWith("The Town Hall is being built"))
        HALL_MATERIAL.forEach { (type, count) -> assertTrue(barrel().addItem(ItemStack.of(type, count)).isEmpty()) }
        // The chest of the hut goes first.
        hutChest().addItem(ItemStack.of(Material.COBBLESTONE_STAIRS, 1))
        tick(STEP * (HALL_STEPS + 1))
        assertEquals("Your Town Hall is finished.", drain().last())
        assertTrue(hutChest().isEmpty)
        assertEquals(listOf(Material.COBBLESTONE_STAIRS to 1), barrel().contents.filterNotNull().map { it.type to it.amount })
        assertEquals(listOf("Nothing is missing"), page())
    }

    @Test
    fun `the page says what is missing for whom, the building that goes up first, and counts nothing for two`() {
        orderHall()
        orderHut2()
        asked = listOf(Request("bread", 3, "Anna"), Request("wheat", 0, "Bert"), Request("something new", 1, "the farmer"))
        val asks = listOf("Bread Missing: 3 For Anna", "Something new Missing: 1 For the farmer")
        val before = page()
        assertEquals(lines(MATERIAL, "Builder's Hut"), before.take(9).toSet())
        assertEquals(asks, before.subList(9, 11))
        assertEquals(lines(HALL_MATERIAL, "Town Hall"), before.drop(11).toSet())

        supply(hutSpot)
        tick(STEP * 75)
        assertTrue("Your Builder's Hut is finished." in drain())
        orderWarehouse()
        hutChest().addItem(ItemStack.of(Material.COBBLESTONE, 30))
        val after = page()
        assertFalse(after.any { it.startsWith("Cobblestone Missing") && "Town Hall" in it })
        assertEquals(asks, after.subList(8, 10))
        assertEquals(setOf("Cobblestone Missing: 11 For the Warehouse", "Chest Missing: 2 For the Warehouse"), after.drop(10).toSet())
        assertEquals(30, hutChest().contents.filterNotNull().sumOf { it.amount })
    }

    @Test
    fun `the page says who makes what, and what the owner can do so that somebody does`() {
        found()
        finishHut()
        confirm()
        assertTrue(answer().startsWith("The Town Hall is being built"))
        // What the Town Hall lacks is another matter.
        fun shown() = page().filter { "Town Hall" !in it }
        var taught = 0
        hint = Hint("Nobody has taught the Sawmill to make oak stairs. Click to teach it.") { taught++ }
        val hut = colonies.buildingsOf(colonies.all().single()).single { it.type == Blueprints.BUILDERS_HUT.name }
        asked = listOf(Request("bread", 12, "Anna", hut), Request("oak_stairs", 2, "the pen"))
        assertTrue(ground.wanted.promise(hut, asked[0], 8) != null)
        val stairs = "Oak stairs Missing: 2 For the pen Nobody has taught the Sawmill to make oak stairs. Click to teach it."
        assertEquals(listOf("Bread Missing: 4 For Anna", stairs, "Bread The Builder's Hut makes 8 For Anna"), shown())
        val slot = page().indexOf(stairs)
        player.simulateInventoryClick(player.openInventory, ClickType.LEFT, slot)
        tick(2)
        assertEquals(1, taught)
        asked = asked.take(1)
        assertTrue(ground.wanted.promise(hut, asked[0]) != null)
        assertEquals(listOf("Bread The Builder's Hut makes 8 For Anna", "Bread The Builder's Hut makes 4 For Anna"), shown())
    }

    @Test
    fun `what the builder carries is not missing`() {
        found()
        finishHut()
        confirm()
        assertTrue(answer().startsWith("The Town Hall is being built"))
        assertEquals(lines(HALL_MATERIAL, "Town Hall"), page().toSet())
        val hands = builds.handsAt(world, Site(BlockPosition(world.key.toString(), spot.x, spot.y, spot.z), Look.SOUTH))!!
        HALL_MATERIAL.forEach { (type, count) -> hands.add(type, count) }
        assertEquals(listOf("Nothing is missing"), page())
        val type = HALL_MATERIAL.keys.first()
        assertTrue(hands.take(type, 1))
        assertEquals(1, page().size)
        hutChest().addItem(ItemStack.of(type, 1))
        assertEquals(listOf("Nothing is missing"), page())
    }

    @Test
    fun `what the builder carries for the first Builder's Hut is not there for the Town Hall too`() {
        orderHall()
        orderHut2()
        val type = MATERIAL.keys.first { it in HALL_MATERIAL }
        val hands = builds.handsAt(world, Site(BlockPosition(world.key.toString(), hutSpot.x, hutSpot.y, hutSpot.z), Look.SOUTH))!!
        hands.add(type, MATERIAL.getValue(type))
        assertEquals(lines(MATERIAL - type, "Builder's Hut") + lines(HALL_MATERIAL, "Town Hall"), page().toSet())
        hands.add(type, HALL_MATERIAL.getValue(type))
        assertEquals(lines(MATERIAL - type, "Builder's Hut") + lines(HALL_MATERIAL - type, "Town Hall"), page().toSet())
    }

    @Test
    fun `what the Town Hall needs is not taken off the chest of a hut that still goes up`() {
        orderHall()
        orderHut2()
        restart { addASecondHut() }
        tick(STEP * 2)
        val type = Material.OAK_PLANKS
        (world.getBlockAt(124, 70, -28).state as Chest).blockInventory.addItem(ItemStack.of(type, MATERIAL.getValue(type)))
        // The second one is the newer one.
        val expected = lines(MATERIAL, "Builder's Hut #1").toList() + lines(HALL_MATERIAL, "Town Hall") + lines(MATERIAL - type, "Builder's Hut #2")
        assertEquals(expected.sorted(), page().sorted())
    }

    @Test
    fun `what is not loaded is not known, and is not loaded for it`() {
        orderHall()
        finishHut()
        world.unloadChunk(7, -2)
        assertEquals(1, page().size)
        assertTrue(page().single().startsWith("Not known the Town Hall: the chest of the Builder's Hut at 124, 70, -19 is not loaded"))
        assertFalse(world.isChunkLoaded(7, -2))
    }

    @Test
    fun `a barrel with eight planks is one, and there are four for each colony`() {
        found()
        finishHut()
        orderWarehouse()
        confirm(warehouse, world.getBlockAt(114, 70, -32))
        assertTrue("already has" !in answer())
        assertEquals(4, Features.most("warehouse"))
        assertEquals("barrel", Blueprints.all.getValue("warehouse").core!!.item)
        val recipe = WarehouseWith(SMALL).recipes().single()
        assertTrue(recipe.around.test(ItemStack.of(Material.CHERRY_PLANKS)))
        assertFalse(recipe.around.test(ItemStack.of(Material.OAK_LOG)))
    }

    @Test
    fun `what is only kept in store stands behind all else and is not missing`() {
        found()
        finishHut()
        finishWarehouse()
        confirm()
        assertTrue(answer().startsWith("The Town Hall is being built"))
        HALL_MATERIAL.forEach { (type, count) -> assertTrue(barrel().addItem(ItemStack.of(type, count)).isEmpty()) }
        tick(STEP * (HALL_STEPS + 1))
        assertEquals("Your Town Hall is finished.", drain().last())
        val colony = colonies.all().single()
        colonies.keepInStore(colony, "minecraft:oak_log", 20) {}
        colonies.keepInStore(colony, "minecraft:stick", 9) {}
        barrel().addItem(ItemStack.of(Material.STICK, 9))
        asked = listOf(Request("bread", 3, "Anna"))
        val store = "Oak log Kept in store Still to get: 20"
        assertEquals(listOf("Bread Missing: 3 For Anna", store), page())
        asked = emptyList()
        assertEquals(listOf(store), page())
        use(spot)
        val book = player.openInventory.topInventory.contents.filterNotNull().single { it.type == Material.WRITABLE_BOOK }
        assertEquals("Nothing is missing Click to see what the store lacks", plain(book).joinToString(" "))
    }

    @Test
    fun `what the owner has ordered stands between what is missing and what is kept in store, and is not missing`() {
        found()
        finishHut()
        finishWarehouse()
        confirm()
        assertTrue(answer().startsWith("The Town Hall is being built"))
        HALL_MATERIAL.forEach { (type, count) -> assertTrue(barrel().addItem(ItemStack.of(type, count)).isEmpty()) }
        tick(STEP * (HALL_STEPS + 1))
        assertEquals("Your Town Hall is finished.", drain().last())
        val colony = colonies.all().single()
        colonies.keepInStore(colony, "minecraft:oak_log", 20) {}
        val house = colonies.buildingsOf(colony).single { it.type == warehouse.name }
        val wish = Request("glass", 4, "the Postbox", house, isWish = true)
        asked = listOf(wish, Request("bread", 3, "Anna"))
        val ordered = "Glass You ordered it Still to get: 4 For the Postbox"
        val store = "Oak log Kept in store Still to get: 20"
        assertEquals(listOf("Bread Missing: 3 For Anna", ordered, store), page())
        asked = listOf(wish)
        assertEquals(listOf(ordered, store), page())
        use(spot)
        val book = player.openInventory.topInventory.contents.filterNotNull().single { it.type == Material.WRITABLE_BOOK }
        assertEquals("Nothing is missing Click to see what you have ordered", plain(book).joinToString(" "))
    }
}
