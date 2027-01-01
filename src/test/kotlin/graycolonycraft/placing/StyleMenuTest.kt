package graycolonycraft.placing

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Styles
import graycolonycraft.building.designs.FARM_LEVELS
import graycolonycraft.building.designs.LARGE_FARM_LEVELS
import graycolonycraft.colony.Colony
import graycolonycraft.command.STEP
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.feature.Pump
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.storage.SqliteColonyStorage
import graycolonycraft.storage.damageOwnerIndex
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockDropItemEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.time.Instant
import java.util.UUID

private const val STANDARD = BUTTON_STYLES
private const val MEDIEVAL = BUTTON_STYLES + 1
private const val NORDIC = BUTTON_STYLES + 2
private const val PICKED = "New buildings are now shown in the style Nordic first. Existing buildings keep theirs."

/** The styles in the menu of the outline and on the page of the Town Hall, through the whole plugin. */
class StyleMenuTest : HallTest() {
    private val colony get() = colonies.all().single()
    private val menu: Inventory get() = player.openInventory.topInventory
    private val residence = Blueprints.all.getValue("residence")
    private fun styled(type: String, style: String) = Blueprints.of(type, 1, style)!!

    @AfterEach
    fun back() = Features.use(Features.standard)

    /** Before the colony is there, so that nothing is lost. */
    private fun startWith(vararg more: Feature) = restart { Features.use(Features.standard + more) }

    private fun name(item: ItemStack) = PlainTextComponentSerializer.plainText().serialize(item.itemMeta.itemName())
    private fun words(slot: Int) = plain(menu.getItem(slot)!!).joinToString(" ")

    /** The style whose picture says that it is picked. */
    private fun picked() = (STANDARD..NORDIC).filter { menu.getItem(it) != null }.single { words(it).endsWith("Picked") }.let { name(menu.getItem(it)!!) }

    private fun show(blueprint: Blueprint, at: Block = spot) {
        player.inventory.setItemInMainHand(BuildingItem.of(blueprint))
        use(at.getRelative(BlockFace.DOWN))
    }

    private fun outline() = shown().associate { it.location to it.block.asString }

    private fun expected(design: Blueprint, look: Look = Look.SOUTH, at: Block = spot): Map<Location, String> {
        val site = Site.around(position(at), look, design)
        return design.parts.entries.associate { (cell, part) ->
            site.at(cell).let { Location(world, it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) } to server.createBlockData(site.blockString(part)).asString
        }
    }

    private fun material() = (Outline.NEEDS until menu.size).mapNotNull(menu::getItem)
        .associate { it.type to plain(it).single().substringAfter("Needed: ").toInt() }

    private fun costOf(design: Blueprint) =
        design.steps.filter { it !== design.core }.groupingBy { Material.matchMaterial(it.item)!! }.eachCount()

    private fun assertShows(design: Blueprint, look: Look = Look.SOUTH) {
        assertEquals(expected(design, look), outline())
        assertEquals(costOf(design), material())
        assertEquals(Styles.titleOf(design.style), picked())
    }

    @Test
    fun `a click on a style changes the outline and the material at once, and that is what is built`() {
        found()
        finishHut()
        show(residence)
        assertEquals(listOf("Standard", "Medieval", "Nordic"), (STANDARD..NORDIC).map { name(menu.getItem(it)!!) })
        assertNull(menu.getItem(NORDIC + 1))
        assertEquals("The style of your colony. Picked", words(STANDARD))
        assertEquals("Click to pick it", words(MEDIEVAL))
        assertShows(residence)
        press(MEDIEVAL)
        assertShows(styled("residence", "medieval"))
        press(BUTTON_RIGHT)
        assertShows(styled("residence", "medieval"), Look.SOUTH.turnedTo(Side.RIGHT))
        press(NORDIC)
        assertShows(styled("residence", "nordic"), Look.SOUTH.turnedTo(Side.RIGHT))
        press(BUTTON_LEFT)
        press(STANDARD)
        assertShows(residence)
        press(MEDIEVAL)
        // Closing the menu forgets nothing.
        player.closeInventory()
        use(null)
        assertShows(styled("residence", "medieval"))
        val seen = outline()
        val cost = material()
        press(BUTTON_CONFIRM)
        assertTrue(answer().startsWith("The Residence is being built behind its chest at 100, 70, -19"))
        val home = colonies.buildingsOf(colony).last()
        assertEquals("residence" to "medieval", home.type to home.style)
        cost.forEach { (type, count) -> assertTrue(hutChest().addItem(ItemStack.of(type, count)).isEmpty()) }
        tick(STEP * (styled("residence", "medieval").steps.size + 2))
        assertEquals(BuildingState.FINISHED, colonies.buildingsOf(colony).last().state)
        // MockBukkit does not know everything about a state; the block is what counts here.
        assertEquals(seen.mapValues { it.value.substringBefore('[') }, seen.mapValues { it.key.block.blockData.asString.substringBefore('[') })
        assertTrue(hutChest().isEmpty)
        restart { assertEquals(listOf("standard", "medieval"), stored().map { it.style }) }
    }

    @Test
    fun `the refusal is that of the picked style`() {
        found()
        val medieval = styled("residence", "medieval")
        // In a cell above the roof of the standard one, where only the box of the other one reaches.
        assertTrue(medieval.height > residence.height)
        spot.getRelative(0, medieval.height - 1, 0).type = Material.BEDROCK
        show(residence)
        assertEquals(Material.LIME_CONCRETE, menu.getItem(BUTTON_CONFIRM)!!.type)
        press(MEDIEVAL)
        val reason = "There is no room for the Residence: bedrock at 100, ${70 + medieval.height - 1}, -19 is in the way. It is not taken down, because it cannot be taken down."
        assertEquals(reason, confirmSays())
        press(BUTTON_CONFIRM)
        assertEquals(reason, said())
        assertEquals("Medieval", picked())
        press(STANDARD)
        assertEquals(Material.LIME_CONCRETE, menu.getItem(BUTTON_CONFIRM)!!.type)
    }

    @Test
    fun `two clicks in one tick are the first one, so nothing is ordered that has not been seen`() {
        found()
        show(residence)
        for (button in listOf(NORDIC, BUTTON_CONFIRM)) player.simulateInventoryClick(player.openInventory, ClickType.LEFT, button)
        tick(1)
        assertEquals("Nordic", picked())
        assertEquals(emptyList<Any>(), colonies.buildingsOf(colony))
    }

    @Test
    fun `when the database cannot be used any more a click on a style orders nothing, and the menu says why`() {
        found()
        show(residence)
        damageOwnerIndex(file, player.uniqueId)
        colonies.restyle(colony, "nordic") {}
        val deadline = System.nanoTime() + 20_000_000_000
        while (colonies.canWrite()) {
            check(System.nanoTime() < deadline) { "no answer" }
            tick(1)
            Thread.sleep(2)
        }
        press(MEDIEVAL)
        assertEquals("Nothing is built: the colony database cannot be used. Please tell an administrator.", confirmSays())
        press(BUTTON_CONFIRM)
        assertEquals(1, carries(residence))
        assertTrue(spot.isEmpty)
    }

    @Test
    fun `a colony can begin with a Town Hall of another style`() {
        show(hall)
        assertEquals("Standard", picked())
        press(NORDIC)
        assertTrue(confirmSays().startsWith("This founds your colony \"Colony of Player0\""), confirmSays())
        press(BUTTON_CONFIRM)
        assertTrue(next(player).startsWith("Your colony \"Colony of Player0\" is founded."))
        val answer = next(player)
        assertTrue(answer.startsWith("The Town Hall is being built behind its lectern") && answer.contains("Use the lectern to see the progress."), answer)
        assertEquals("nordic", colonies.buildingsOf(colony).single().style)
        use(spot)
        assertTrue(menu.holder is ColonyMenu)
    }

    @Test
    fun `a Builder's Hut of another style is paid from its own chest, and says so`() {
        found()
        show(hut)
        press(MEDIEVAL)
        assertEquals("This uses up one Builder's Hut. Below is what you have to put into its chest afterwards.", confirmSays())
        press(BUTTON_CONFIRM)
        assertTrue("Put the material into the chest." in next(player))
    }

    /** What its owner gets when he breaks the core at [spot]. */
    private fun breakCore(): ItemStack {
        assertFalse(BlockBreakEvent(spot, player).also(server.pluginManager::callEvent).isCancelled)
        val before = spot.state
        val item = world.dropItem(spot.location, ItemStack.of(spot.type))
        spot.type = Material.AIR
        server.pluginManager.callEvent(BlockDropItemEvent(spot, before, player, mutableListOf(item)))
        return item.itemStack
    }

    @Test
    fun `a building block from a cancelled building has no style`() {
        found()
        show(residence)
        press(NORDIC)
        press(BUTTON_CONFIRM)
        assertTrue(answer().startsWith("The Residence is being built"))
        assertTrue("Building the Residence stopped" in reply("colony build cancel"))
        val item = breakCore()
        assertEquals(BuildingItem.of(residence), item)
        player.inventory.setItemInMainHand(item)
        use()
        assertShows(residence)
    }

    // The page of the Town Hall

    private fun slotOf(title: String, by: PlayerMock = player) =
        by.openInventory.topInventory.contents.indexOfFirst { it != null && name(it) == title }

    private fun click(title: String, by: PlayerMock = player) {
        by.simulateInventoryClick(by.openInventory, ClickType.LEFT, slotOf(title, by))
        tick(1)
    }

    private fun openPage(by: PlayerMock = player) {
        by.inventory.setItemInMainHand(null)
        use(spot, by = by)
        assertTrue(by.openInventory.topInventory.holder is ColonyMenu)
        click("Building style", by)
    }

    private fun pickNordic() {
        openPage()
        click("Nordic")
        assertEquals(PICKED, answer())
    }

    @Test
    fun `the page of the Town Hall changes what is picked first, for new buildings only, and that is stored`() {
        orderHall()
        openPage()
        assertEquals(listOf("Standard", "Medieval", "Nordic"), menu.contents.filterNotNull().map(::name))
        val rule = "New buildings are shown in this style first. Existing buildings keep theirs, even when they are upgraded."
        assertEquals("$rule The style of your colony", words(0))
        assertEquals("$rule Click to pick it", words(2))
        click("Nordic")
        assertEquals(PICKED, answer())
        assertEquals("$rule The style of your colony", words(2))
        assertEquals("$rule Click to pick it", words(0))
        assertEquals("standard", colonies.buildingsOf(colony).single().style)
        restart()
        assertEquals("nordic", colonies.styleOf(colony))
        use(spot)
        assertTrue("Now: Nordic" in words(slotOf("Building style")))
        player.closeInventory()

        show(hut, hutSpot.also { for (x in 116..130) for (z in -36..-6) world.getBlockAt(x, 69, z).type = Material.STONE })
        assertEquals("Nordic", picked())
        assertEquals("The style of your colony. Picked", words(NORDIC))
        assertEquals("Click to pick it", words(STANDARD))
        assertEquals(expected(styled("builders_hut", "nordic"), at = hutSpot), outline())
    }

    @Test
    fun `a style that cannot be saved is not picked, and the owner reads it`() {
        orderHall()
        openPage()
        whileLocked {
            click("Nordic")
            assertEquals("The style could not be saved, so nothing has changed. Please try again later.", answer())
        }
        assertEquals("standard", colonies.styleOf(colony))
        assertTrue(words(0).endsWith("The style of your colony"))
    }

    @Test
    fun `a visitor cannot open the page or change the style`() {
        orderHall()
        val visitor = newPlayer("Visitor")
        visitor.location = Location(world, 100.5, 70.0, -21.5)
        openPage(visitor)
        assertTrue(visitor.openInventory.topInventory.holder is ColonyMenu)
        assertEquals("standard", colonies.styleOf(colony))
    }

    @Test
    fun `a type that is not there in the style of the colony is shown in the standard one, and the menu says so`() {
        startWith(Pump)
        orderHall()
        pickNordic()
        player.closeInventory()
        lookFrom(110, 70, -32, 0f)
        show(Pump.level1, world.getBlockAt(110, 70, -30))
        assertEquals("There is no Pump in the style of your colony, Nordic. Picked", words(STANDARD))
        assertNull(menu.getItem(MEDIEVAL))
        assertNull(menu.getItem(NORDIC))
        assertEquals(Pump.level1.parts.size, countShown())
    }

    // What the owner should know before

    private class Warner(val words: String?) : Feature {
        val asked = mutableListOf<Triple<Site, Blueprint, Colony>>()

        override fun start(shared: Shared) = object : Running {
            override fun warning(world: World, site: Site, blueprint: Blueprint, colony: Colony): String? {
                asked += Triple(site, blueprint, colony)
                return words
            }
        }
    }

    private fun yellow() = menu.getItem(BUTTON_CONFIRM)!!.lore()!!.filter { it.color() == NamedTextColor.YELLOW }
        .joinToString(" ", transform = PlainTextComponentSerializer.plainText()::serialize)

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `the first warning of a feature is behind what the button does, in yellow, and the button works all the same`(warns: Boolean) {
        val silent = Warner(null)
        val warner = Warner(if (warns) "There is no water near." else null)
        startWith(silent, warner, Warner(if (warns) "Another one." else null))
        found()
        show(residence)
        assertEquals(if (warns) "There is no water near." else "", yellow())
        assertTrue(confirmSays().startsWith("This uses up one Residence. "))
        assertEquals(if (warns) confirmSays().substringBefore(" There is no water near.") + " There is no water near." else confirmSays(), confirmSays())
        // Asked again for what is shown now, and not in between.
        val asked = warner.asked.size
        tick(100)
        assertEquals(asked, warner.asked.size)
        press(BUTTON_LEFT)
        assertEquals(Look.EAST, warner.asked.last().first.look)
        press(MEDIEVAL)
        assertEquals(styled("residence", "medieval") to colony, warner.asked.last().run { second to third })
        assertEquals(asked + 2, warner.asked.size)
        player.closeInventory()
        player.isSneaking = true
        use(world.getBlockAt(100, 69, -18))
        assertEquals(asked + 3, warner.asked.size)
        val bar = PlainTextComponentSerializer.plainText().serialize(player.nextActionBar()!!)
        assertEquals(if (warns) "There is no water near." else "The Residence fits here", bar)
        player.isSneaking = false
        use(null)
        press(BUTTON_CONFIRM)
        assertTrue(next(player).startsWith("The Residence is being built"))
    }

    @Test
    fun `where the building cannot be there is no warning`() {
        startWith(Warner("There is no water near."))
        found()
        world.getBlockAt(100, 71, -17).type = Material.BEDROCK
        show(residence)
        assertTrue(confirmSays().endsWith("because it cannot be taken down."), confirmSays())
    }

    // The farms of before

    @Test
    fun `a small farm keeps its place, is not counted, and a large one stands right beside it`() {
        found()
        val small = FARM_LEVELS.first()
        val large = LARGE_FARM_LEVELS.first()
        val corner = position(world.getBlockAt(114, 70, -19))
        val farm = Building(UUID.randomUUID(), colony.id, "farm", 1, corner, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH, Styles.SMALL)
        colonies.add(farm) {}
        tick(5)
        assertEquals(listOf(14, 9), listOf(small.width, small.depth))
        assertEquals(small, farm.blueprint)
        assertEquals(FARM_LEVELS, (1..4).map { Blueprints.of("farm", it, Styles.SMALL) })
        assertEquals(position(world.getBlockAt(114, 70, -19)), builds.coreOf(farm))
        drain()
        assertTrue("- Farm, level 1, at 107, 70, -15 in" in reply("colony info"))

        show(large, spot)
        assertEquals(listOf("Standard", "Medieval", "Nordic"), (9 until 18).mapNotNull(menu::getItem).map(::name))
        assertEquals(large.parts.size, countShown())
        assertEquals("This uses up one Farm. Below is what it costs, paid from the chest of your Builder's Hut.", confirmSays())
        press(BUTTON_CONFIRM)
        assertTrue(next(player).startsWith("The Farm is being built"))
        assertEquals(listOf(Styles.SMALL, Blueprint.STYLE), colonies.buildingsOf(colony).map { it.style })
        assertEquals(BuildingState.FINISHED, colonies.buildingsOf(colony).first().state)
        // Another large one may stand beside it: there may be 8, see NumbersTest.
        lookFrom(100, 70, -21, 180f)
        show(large, world.getBlockAt(100, 70, -23))
        assertTrue(confirmSays().startsWith("This uses up one Farm."), confirmSays())
    }

    @Test
    fun `a small farm that goes up goes on as one, and gives back one Farm, which is a large one from then on`() {
        found()
        val small = FARM_LEVELS.first()
        val site = Site.around(position(spot), Look.SOUTH, small)
        val farm = Building(UUID.randomUUID(), colony.id, "farm", 1, site.corner, Look.SOUTH, BuildingState.UNDER_CONSTRUCTION, Instant.EPOCH, Styles.SMALL)
        restart { SqliteColonyStorage(file).use { it.add(farm) } }
        tick(STEP)
        assertEquals(Material.BARREL, spot.type)
        assertTrue("1 of ${small.steps.size} steps" in reply("colony info"))
        assertTrue("Building the Farm stopped after 1 of ${small.steps.size} steps" in reply("colony build cancel"))
        val item = breakCore()
        assertEquals(BuildingItem.of(LARGE_FARM_LEVELS.first()), item)
        player.inventory.setItemInMainHand(item)
        use()
        assertShows(LARGE_FARM_LEVELS.first())
    }
}
