package graycolonycraft.move

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.Site
import graycolonycraft.building.Styles
import graycolonycraft.command.STEP
import graycolonycraft.feature.Features
import graycolonycraft.hutsign.hutOfSign
import graycolonycraft.hutsign.signPlaces
import graycolonycraft.placing.HallTest
import graycolonycraft.placing.SeeingWorld
import graycolonycraft.storage.SqliteColonyStorage
import net.kyori.adventure.text.Component.text
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.Block
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.UUID

private const val HOUSE = "warehouse"

/** The change-over of a building that moves, through the whole plugin and with the real database. */
class MovesTest : HallTest() {
    private val colony get() = colonies.all().single()
    private val there: Block get() = world.getBlockAt(76, 70, -19)

    private fun begin() {
        (world as SeeingWorld).watchers = emptyList()
        for (x in 50..140) for (z in -44..12) world.getBlockAt(x, 69, z).type = Material.STONE
        for (x in 3..9) for (z in -5..1) world.loadChunk(x, z)
        found()
        finishHut()
    }

    private fun design(type: String, level: Int, style: String = Blueprint.STYLE) = Features.designs.getValue(type).single { it.level == level && it.style == style }

    private fun building(design: Blueprint, at: Block, replaces: UUID? = null, state: BuildingState = BuildingState.FINISHED) = Building(
        UUID.randomUUID(), colony.id, design.name, design.level, Site.around(position(at), Look.SOUTH, design).corner, Look.SOUTH, state,
        Instant.ofEpochMilli(if (replaces == null) 5 else 6), design.style, replaces = replaces,
    )

    private fun blockAt(building: Building, cell: Cell): Block = building.site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }

    private fun setDown(building: Building) = building.blueprint!!.steps.forEach { step ->
        step.parts.forEach { (cell, part) -> blockAt(building, cell).setBlockData(server.createBlockData(building.site.blockString(part)), false) }
    }

    /** Every container of the design that stands there, furnaces too. */
    private fun chests(building: Building): List<Inventory> = building.blueprint!!.parts.keys.map { blockAt(building, it).getState(false) }.filterIsInstance<Container>()
        .map { if (it is Chest) it.blockInventory else it.inventory }

    private fun things(vararg buildings: Building): Map<ItemStack, Int> =
        buildings.flatMap(::chests).flatMap { it.contents.filterNotNull() }.filterNot { it.isEmpty }.groupBy { it.asOne() }.mapValues { (_, all) -> all.sumOf { it.amount } }

    private fun sword(name: String) = ItemStack.of(Material.DIAMOND_SWORD).apply {
        addUnsafeEnchantment(Enchantment.SHARPNESS, 5)
        editMeta { it.displayName(text(name)) }
    }

    /** Nothing that somebody of the colony would take away. */
    private fun named(type: Material, name: String, count: Int) = ItemStack.of(type, count).apply { editMeta { it.displayName(text(name)) } }

    private fun fill(building: Building) = chests(building).forEachIndexed { i, chest ->
        for (slot in 0 until chest.size) chest.setItem(slot, if (slot == 0) sword("No $i") else named(Material.DIAMOND, "Gem ${(i + slot) % 7}", 1 + (i + slot) % 64))
    }

    private fun row(id: UUID) = colonies.buildingsOf(colony).find { it.id == id }

    private fun add(vararg buildings: Building) = restart { SqliteColonyStorage(file).use { storage -> buildings.forEach(storage::add) } }

    private fun until(what: String, isSo: () -> Boolean) {
        repeat(4000) {
            if (isSo()) return
            tick(5)
            Thread.sleep(1)
        }
        error("never: $what. ${colonies.buildingsOf(colony).map(builds::describe)} ${log.takeLast(8).map { it.message to it.thrown }}")
    }

    private fun hasMoved(old: Building) = row(old.id)!!.corner != old.corner

    /** [old] stands, and [new] too, finished. */
    private fun bothStand(old: Building, new: Building) {
        setDown(old)
        setDown(new)
        fill(old)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            HOUSE, "residence", "builders_hut", "couriers_hut", "cookhouse", "sawmill", "stonemasons_hut", "smeltery", "blacksmiths_hut", "lumberjacks_hut", "fishers_hut", "guard_tower",
        ],
    )
    fun `each kind goes over with its id, and every item that lay in it`(type: String) {
        begin()
        val design = design(type, 1)
        val old = building(design, spot)
        val new = building(design, there, old.id)
        bothStand(old, new)
        // Only the chests of the new place take things, so there is room for those of the ovens as well.
        chests(old).first().run { for (slot in 0 until minOf(size, 9)) setItem(slot, null) }
        val before = things(old)
        add(old, new)
        until("moved") { hasMoved(old) }
        val now = row(old.id)!!
        assertEquals(old.copy(corner = new.corner), now.copy(orderedAt = old.orderedAt))
        assertEquals(BuildingState.TAKEN_DOWN, row(new.id)!!.state)
        assertEquals(old.corner, row(new.id)!!.corner)
        assertEquals(emptyMap<ItemStack, Int>(), things(old))
        assertEquals(before, things(now).filterKeys(before::containsKey))
        tick(200)
        assertEquals(before, things(now).filterKeys(before::containsKey))
        // And it is so after the next start.
        restart()
        tick(200)
        assertEquals(now.corner, row(old.id)!!.corner)
        assertEquals(before, things(now).filterKeys(before::containsKey))
        assertTrue(log.none { it.level.intValue() >= 1000 }, "${log.filter { it.level.intValue() >= 1000 }.map { it.message to it.thrown }}")
    }

    @Test
    fun `while the new one goes up the old one is in use and the other is not, and it costs no item and is no second one`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        setDown(old)
        fill(old)
        val before = things(old)
        add(old)
        val large = design(HOUSE, 1, Styles.largeOf(Blueprint.STYLE))
        val site = Site.around(position(there), Look.SOUTH, large)
        var isStarted = false
        builds.start(player, colony, large, site, null, { error(it) }, row(old.id)!!) { isStarted = true }
        until("started") { isStarted }
        val new = colonies.otherPlaceOf(old)!!
        assertEquals(listOf(true, false), listOf(row(old.id)!!.isInUse, new.isInUse))
        assertEquals("Warehouse" to "Warehouse (new place)", builds.title(old) to builds.title(new))
        assertEquals("The Warehouse is moving already.", builds.whyNotMove(old))
        assertEquals("The Warehouse is moving. It can be upgraded at its new place.", builds.upgradeRefusal(world, old))
        builds.needs(world, new)!!.forEach { need ->
            var left = need.needed
            while (left > 0) minOf(left, 64).let { hutChest().addItem(ItemStack.of(need.picture().type, it)); left -= it }
            // What has no room comes with the next piece.
        }
        repeat(6000) {
            if (hasMoved(old)) return@repeat
            tick(STEP)
            if (it % 50 == 0) builds.needs(world, row(new.id)!!)?.find { need -> need.missing > 0 }?.let { need -> hutChest().addItem(ItemStack.of(need.picture().type, minOf(64, need.missing))) }
            if (it % 200 == 0) Thread.sleep(1)
        }
        until("moved") { hasMoved(old) }
        assertEquals(large.style, row(old.id)!!.style)
        assertEquals(before, things(row(old.id)!!))
        assertEquals(emptyMap<ItemStack, Int>(), things(old))
        assertTrue(drain().any { it.startsWith("The Warehouse has moved to its new place. Everything that lay there is at the new place, ") })
    }

    @Test
    fun `what does not fit keeps the old place in use, and the owner reads how much that is, once`() {
        begin()
        val old = building(design(HOUSE, 1, Styles.largeOf(Blueprint.STYLE)), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        bothStand(old, new)
        val before = things(old)
        add(old, new)
        drain()
        tick(400)
        assertFalse(hasMoved(old))
        assertEquals(before, things(old))
        assertEquals(emptyMap<ItemStack, Int>(), things(new))
        val said = drain().filter { "cannot take over yet" in it }
        assertEquals(1, said.size, "$said")
        assertTrue("stacks of what lies at the old place would find no room in the ${chests(new).sumOf { it.size }} slots of the new one" in said.single(), said.single())
        assertTrue("waits: " in builds.state(row(new.id)!!))
        // He makes room, and it goes on by itself.
        chests(old).drop(3).forEach { it.clear() }
        val left = things(old)
        until("moved") { hasMoved(old) }
        assertEquals(left, things(row(old.id)!!))
    }

    @Test
    fun `it waits for the level of the old one where somebody works, and orders the next one itself at the end of the list`() {
        begin()
        val old = building(design("sawmill", 2), spot)
        val new = building(design("sawmill", 1), there, old.id)
        bothStand(old, new)
        add(old, new)
        until("ordered") { row(new.id)!!.state == BuildingState.UNDER_CONSTRUCTION }
        assertEquals(2, row(new.id)!!.level)
        assertFalse(hasMoved(old))
        assertEquals(new.id, builds.inTurn(colony).last().id)
        assertEquals(listOf(true, false), listOf(row(old.id)!!.isInUse, row(new.id)!!.isInUse))
    }

    @Test
    fun `a new place with a hole does not take over, and neither does one while the old one is under repair`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        bothStand(old, new)
        val hole = new.blueprint!!.steps.last { it.item == "oak_planks" }
        hole.parts.keys.forEach { blockAt(new, it).type = Material.AIR }
        add(old, new)
        tick(200)
        assertFalse(hasMoved(old))
        assertTrue(drain().any { "the new place is damaged" in it })
        hole.parts.forEach { (cell, part) -> blockAt(new, cell).setBlockData(server.createBlockData(new.site.blockString(part)), false) }
        until("moved") { hasMoved(old) }
    }

    @Test
    fun `when the server stops between the database and the chests, the things go over after the next start`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        bothStand(old, new)
        val before = things(old)
        restart { SqliteColonyStorage(file).use { storage -> listOf(old, new).forEach(storage::add); storage.changeOver(old, new, Instant.ofEpochMilli(9)) } }
        assertTrue(hasMoved(old))
        until("carried") { things(old).isEmpty() }
        assertEquals(before, things(row(old.id)!!))
        // What somebody puts into an old chest later comes after it.
        chests(old).last().addItem(named(Material.EMERALD, "Late", 5))
        tick(40)
        assertEquals(before + (named(Material.EMERALD, "Late", 1) to 5), things(row(old.id)!!))
    }

    @Test
    fun `after a stop in the middle of the saving the owner reads how many items are wrong`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        bothStand(old, new)
        add(old, new)
        until("moved") { hasMoved(old) }
        val key = NamespacedKey("graycolonycraft", "carried_${new.id}")
        fun marks() = world.loadedChunks.mapNotNull { it.persistentDataContainer.get(key, PersistentDataType.INTEGER) }
        assertEquals(0, marks().sum())
        assertTrue(marks().any { it > 0 })
        restart()
        drain()
        tick(60)
        assertTrue(drain().none { "broke off" in it })
        // The chunks of the old place are as they were before.
        val lost = marks().filter { it < 0 }.sum()
        restart { world.loadedChunks.filter { (it.persistentDataContainer.get(key, PersistentDataType.INTEGER) ?: 0) < 0 }.forEach { it.persistentDataContainer.remove(key) } }
        tick(60)
        assertTrue(drain().any { it == "The server broke off while the Warehouse moved: ${-lost} items may be there twice." })
        restart()
        tick(60)
        assertTrue(drain().none { "broke off" in it })
    }

    @Test
    fun `who looks into a chest of it sees it shut, and his own chest beside one is never touched`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        bothStand(old, new)
        val own = world.getBlockAt(spot.x, 70, 4).also { it.type = Material.CHEST }
        (own.getState(false) as Chest).blockInventory.addItem(ItemStack.of(Material.GOLD_INGOT, 7))
        add(old, new)
        val seen = chests(old).first()
        player.openInventory(seen)
        assertEquals(listOf(player), seen.viewers)
        until("moved") { hasMoved(old) }
        assertTrue(seen.viewers.isEmpty())
        assertEquals(7, (own.getState(false) as Chest).blockInventory.contents.filterNotNull().sumOf { it.amount })
    }

    @Test
    fun `two buildings move at once, and each gets its own things`() {
        begin()
        val house = building(design(HOUSE, 1), spot)
        val newHouse = building(design(HOUSE, 1), there, house.id)
        val tower = building(design("guard_tower", 1), world.getBlockAt(100, 70, -4))
        val newTower = building(design("guard_tower", 1), world.getBlockAt(76, 70, -4), tower.id)
        bothStand(house, newHouse)
        bothStand(tower, newTower)
        val before = listOf(house, tower).map { things(it) }
        add(house, newHouse, tower, newTower)
        until("moved") { hasMoved(house) && hasMoved(tower) }
        assertEquals(before, listOf(house, tower).map { things(row(it.id)!!) })
    }

    @Test
    fun `the only Builder's Hut moves, and the builder goes on with what is ordered out of its new chest`() {
        begin()
        val old = colonies.buildingsOf(colony).single()
        val new = building(design(old.type, 1), there, old.id)
        setDown(new)
        val site = building(design(HOUSE, 1), spot, state = BuildingState.UNDER_CONSTRUCTION)
        hutChest().clear()
        add(new, site)
        val chest = chests(new).first()
        until("moved") { hasMoved(old) }
        builds.needs(world, row(site.id)!!)!!.forEach { need -> repeat(need.needed / 64 + 1) { chest.addItem(ItemStack.of(need.picture().type, minOf(64, need.needed))) } }
        repeat(1500) { if (row(site.id)!!.state != BuildingState.FINISHED) tick(STEP) }
        assertEquals(BuildingState.FINISHED, row(site.id)!!.state, builds.state(row(site.id)!!))
    }

    @Test
    fun `its sign and its news come along, and the old sign is gone`() {
        begin()
        val old = building(design("sawmill", 1), spot)
        setDown(old)
        add(old)
        fun signs(building: Building) = building.blueprint!!.signPlaces().map { blockAt(building, it.cell) }.filter { it.hutOfSign() == old.id }
        until("a sign") { signs(old).isNotEmpty() }
        val new = building(design("sawmill", 1), there, old.id)
        setDown(new)
        add(new)
        until("moved") { hasMoved(old) }
        until("a sign at the new place") { signs(new).isNotEmpty() }
        assertTrue(signs(old).isEmpty())
        val key = NamespacedKey("graycolonycraft", "hut_${old.id}")
        fun notes(at: Building) = world.getChunkAt(at.corner.x shr 4, at.corner.z shr 4).persistentDataContainer.get(key, PersistentDataType.STRING)
        assertNull(notes(old))
        assertNotNull(notes(new))
        assertTrue("Moved to a new place" in notes(new)!!)
    }

    @Test
    fun `nothing of this is there for who never moves a building`() {
        begin()
        assertEquals(Blueprints.BUILDERS_HUT.name, colonies.buildingsOf(colony).single().type)
        tick(200)
        assertNull(colonies.buildingsOf(colony).single().replaces)
        assertFalse("place" in reply("colony info").substringAfter("Buildings:"))
    }
}
