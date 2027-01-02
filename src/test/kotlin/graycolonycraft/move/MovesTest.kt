package graycolonycraft.move

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.board.fits
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.BuildJob
import graycolonycraft.building.Builder
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Hands
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.OtherLevel
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Runs
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Step
import graycolonycraft.building.Stores
import graycolonycraft.building.Styles
import graycolonycraft.building.Supply
import graycolonycraft.building.TakingDown
import graycolonycraft.building.isOf
import graycolonycraft.building.itemOf
import graycolonycraft.colony.BlockPosition
import graycolonycraft.command.STEP
import graycolonycraft.feature.Features
import graycolonycraft.feature.Shared
import graycolonycraft.hutsign.hutOfSign
import graycolonycraft.hutsign.signPlaces
import graycolonycraft.placing.HallTest
import graycolonycraft.placing.Outline
import graycolonycraft.placing.SeeingWorld
import graycolonycraft.storage.SqliteColonyStorage
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Chunk
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.block.data.Directional
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Item
import org.bukkit.event.block.Action
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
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
        if (comesIn(20_000, 5, isSo)) return
        error("never: $what. ${colonies.buildingsOf(colony).map(builds::describe)} ${log.takeLast(8).map { it.message to it.thrown }}")
    }

    /**
     * Whether it comes to that within so many [ticks], [each] at a time. The storage needs its time whatever the server does, and the ticks of a test go by
     * much faster than in the game: so it has 20 seconds too before this gives up.
     */
    private fun comesIn(ticks: Int, each: Long, isSo: () -> Boolean): Boolean {
        val last = server.currentTick + ticks
        val deadline = System.nanoTime() + 20_000_000_000
        while (!isSo()) {
            if (server.currentTick >= last && System.nanoTime() >= deadline) return false
            tick(each)
            Thread.sleep(1)
        }
        return true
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
            HOUSE, "residence", "builders_hut", "couriers_hut", "cookhouse", "sawmill", "stonemasons_hut", "smeltery", "blacksmiths_hut", "crusher", "composter", "school", "lumberjacks_hut", "fishers_hut", "guard_tower",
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

    /** All that is in the chest of the Builder's Hut. */
    private fun inHut() = hutChest().contents.filterNotNull().groupBy { it.type }.mapValues { (_, all) -> all.sumOf { it.amount } }

    /** What the builder brings back: one item for each step, but not for the core. */
    private fun worthOf(steps: List<Step>, design: Blueprint) =
        steps.filter { it !== design.core && it.item != "water_bucket" }.groupingBy { Material.matchMaterial(it.item)!! }.eachCount()

    private fun standing(building: Building) = building.blueprint!!.parts.count { (cell, part) -> blockAt(building, cell).isOf(part) }

    private fun untilGone(row: Building) {
        if (comesIn(40_000, STEP) { row(row.id) == null }) return
        error("still there: ${row(row.id)?.let(builds::describe)}, ${standing(row)} blocks. ${drain()}")
    }

    private fun move(type: String = HOUSE, things: Boolean = true): Pair<Building, Building> {
        begin()
        val old = building(design(type, 1), spot)
        val new = building(design(type, 1), there, old.id)
        bothStand(old, new)
        if (!things) chests(old).forEach { it.clear() }
        hutChest().clear()
        drain()
        return old to new
    }

    @ParameterizedTest
    @ValueSource(strings = [HOUSE, "residence", "couriers_hut", "cookhouse", "sawmill", "stonemasons_hut", "smeltery", "blacksmiths_hut", "crusher", "composter", "school", "lumberjacks_hut", "fishers_hut", "guard_tower"])
    fun `the old place is taken down to the ground, its blocks come back, and it is free again`(type: String) {
        val (old, new) = move(type, things = false)
        fun dropped() = world.entities.filterIsInstance<Item>().size
        fun ground() = (85..115).flatMap { x -> (-36..-6).map { world.getBlockAt(x, 69, it).type } }
        val (before, ground) = dropped() to ground()
        add(old, new)
        until("moved") { hasMoved(old) }
        val left = row(new.id)!!
        untilGone(left)
        assertEquals(0, standing(left))
        val worth = worthOf(old.blueprint!!.steps, old.blueprint!!)
        assertEquals(worth, inHut().filterKeys(worth::containsKey))
        assertEquals(before, dropped())
        assertEquals(ground, ground())
        assertTrue(drain().any { "is taken down." in it && "because" !in it })
        assertNull(builds.look(world, old.site, old.blueprint!!, colony, row(old.id)).first)
    }

    @Test
    fun `what carries something of his stays, and what keeps water out, and he reads where`() {
        val (old, new) = move(things = false)
        val design = old.blueprint!!
        val free = design.cells.first { it !in design.parts && it.y > 0 && it + Cell(0, -1, 0) in design.parts }
        val own = blockAt(old, free).also { it.type = Material.CHEST }
        (own.getState(false) as Chest).blockInventory.addItem(sword("Mine"))
        val wet = design.parts.keys.filter { it.x == 0 && it.y == 1 && blockAt(old, it).type.isSolid }.map { it to blockAt(old, it + Cell(-1, 0, 0)) }.first { (_, beside) -> beside.type.isAir }
        wet.second.type = Material.WATER
        add(old, new)
        until("moved") { hasMoved(old) }
        val left = row(new.id)!!
        untilGone(left)
        val below = blockAt(left, free + Cell(0, -1, 0))
        assertFalse(below.isEmpty)
        assertFalse(blockAt(left, wet.first).isEmpty)
        assertEquals(2, standing(left))
        assertEquals(listOf(sword("Mine")), (own.getState(false) as Chest).blockInventory.contents.filterNotNull())
        val said = drain().single { "is taken down." in it }
        assertTrue("1 block stays because ${TakingDown.CARRIES}: ${below.x}, ${below.y}, ${below.z}." in said, said)
        assertTrue("1 block stays because ${TakingDown.LIQUID}: " in said, said)
    }

    @Test
    fun `with no room for the blocks the builder waits, nothing drops, and it goes on when there is room`() {
        val (old, new) = move(things = false)
        for (slot in 0 until hutChest().size) hutChest().setItem(slot, named(Material.DIAMOND, "Full $slot", 1))
        for ((i, chest) in chests(new).withIndex()) for (slot in 0 until chest.size) chest.setItem(slot, named(Material.EMERALD, "Full $i $slot", 1))
        add(old, new)
        until("moved") { hasMoved(old) }
        val stood = standing(row(new.id)!!)
        tick(STEP * 20)
        assertEquals(stood, standing(row(new.id)!!))
        val said = drain()
        assertTrue(said.any { "is full" in it }, "$said")
        assertTrue(world.entities.filterIsInstance<Item>().isEmpty())
        hutChest().clear()
        untilGone(row(new.id)!!)
        assertEquals(worthOf(old.blueprint!!.steps, old.blueprint!!), inHut())
    }

    @Test
    fun `it goes on after a stop in the middle, and a chest goes only when it is empty`() {
        val (old, new) = move()
        val before = things(old)
        add(old, new)
        until("moved") { hasMoved(old) }
        tick(STEP * 20)
        val half = standing(row(new.id)!!)
        assertTrue(half in 1 until old.blueprint!!.parts.size, "$half")
        val (chest, slot, taken) = chests(row(old.id)!!).firstNotNullOf { chest -> (0 until chest.size).firstOrNull { chest.getItem(it)?.type == Material.DIAMOND_SWORD }?.let { Triple(chest, it, chest.getItem(it)!!) } }
        for (one in chests(row(old.id)!!)) for (i in 0 until one.size) if (one.getItem(i) == null) one.setItem(i, named(Material.EMERALD, "Full $i", 64))
        restart()
        chests(row(new.id)!!).first().setItem(0, sword("Late"))
        repeat(200) { tick(STEP) }
        assertEquals(mapOf(sword("Late") to 1), things(row(new.id)!!))
        val said = drain()
        assertTrue(said.any { "finds no room where the building is now" in it }, "$said")
        // He makes room.
        chest.setItem(slot, null)
        untilGone(row(new.id)!!)
        val now = things(row(old.id)!!)
        assertEquals(1, now[sword("Late")])
        assertEquals(before - taken, now.filterKeys { it in before })
    }

    @Test
    fun `called off while the new place goes up, it is taken down again, and the building stays as it was`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        setDown(old)
        fill(old)
        val before = things(old)
        add(old)
        val design = design(HOUSE, 1)
        hutChest().clear()
        design.steps.drop(1).take(40).groupingBy { it.item }.eachCount().forEach { (item, count) -> hutChest().addItem(ItemStack.of(Material.matchMaterial(item)!!, count)) }
        val paid = inHut()
        // It is in the list at once, but nobody builds before the database has it.
        var isStarted = false
        builds.start(player, colony, design, Site.around(position(there), Look.SOUTH, design), null, { error(it) }, row(old.id)!!) { isStarted = true }
        until("started") { isStarted }
        val new = colonies.otherPlaceOf(old)!!
        tick(STEP * 30)
        assertTrue(standing(new) > 10)
        assertNull(builds.cancel(colony))
        until("called off") { row(new.id)?.state == BuildingState.TAKEN_DOWN }
        untilGone(new)
        assertEquals(0, standing(new))
        assertEquals(paid, inHut())
        assertEquals(old.corner, row(old.id)!!.corner)
        assertEquals(before, things(old))
        assertNull(builds.whyNotMove(row(old.id)!!))
        assertTrue(drain().any { it.startsWith("The Warehouse stays where it is: you called its move off.") })
    }

    @Test
    fun `called off in the middle of its next level, nothing of the level below stays either`() {
        begin()
        val old = building(design("sawmill", 2), spot)
        val new = building(design("sawmill", 1), there, old.id)
        bothStand(old, new)
        hutChest().clear()
        add(old, new)
        until("ordered") { row(new.id)!!.level == 2 }
        assertNull(builds.callOff(row(new.id)!!))
        until("called off") { row(new.id)?.state == BuildingState.TAKEN_DOWN }
        untilGone(new)
        assertEquals(0, standing(new))
        assertTrue(row(old.id)!!.isInUse)
    }

    @Test
    fun `called off when it is finished, what lies in the new chests goes to the building`() {
        begin()
        val old = building(design(HOUSE, 1, Styles.largeOf(Blueprint.STYLE)), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        bothStand(old, new)
        add(old, new)
        tick(100)
        chests(new).last().addItem(sword("New"))
        chests(old).first().setItem(0, null)
        val before = things(old, new)
        assertNull(builds.cancel(colony))
        until("called off") { row(new.id)?.state == BuildingState.TAKEN_DOWN }
        untilGone(new)
        assertEquals(before, things(old).filterKeys(before::containsKey))
        assertFalse(hasMoved(old))
    }

    @Test
    fun `called off while the old place is taken down, the rest are ordinary blocks, and it gives no second building`() {
        val (old, new) = move()
        val core = blockAt(old, old.blueprint!!.core!!.cell)
        BuildingItem.markBlock(core, old.blueprint!!)
        add(old, new)
        until("moved") { hasMoved(old) }
        tick(STEP * 10)
        val left = row(new.id)!!
        assertNotNull(BuildingItem.blueprintOf(core))
        assertNull(builds.cancel(colony))
        val stood = standing(left)
        assertTrue(stood > 0)
        untilGone(left)
        assertEquals(stood, standing(left))
        assertNull(BuildingItem.blueprintOf(core))
        assertNull(builds.withCore(core))
    }

    @Test
    fun `an old place with a hole, and with something else in another one, is taken down all the same`() {
        val (old, new) = move(things = false)
        val (hole, other) = old.blueprint!!.steps.filter { it.item == "oak_planks" }.take(2)
        blockAt(old, hole.cell).type = Material.AIR
        blockAt(old, other.cell).type = Material.GOLD_BLOCK
        add(old, new)
        until("moved") { hasMoved(old) }
        val left = row(new.id)!!
        untilGone(left)
        assertEquals(Material.GOLD_BLOCK, blockAt(left, other.cell).type)
        assertTrue(drain().any { "is taken down." in it })
    }

    @Test
    fun `an old place that is not loaded asks for nothing, and one that goes up asks for all of it`() {
        val (old, new) = move(things = false)
        val site = building(design(HOUSE, 1), world.getBlockAt(76, 70, 4), state = BuildingState.UNDER_CONSTRUCTION)
        add(old, new)
        until("moved") { hasMoved(old) }
        tick(STEP * 20)
        val running = GrayColonyCraftPlugin::class.java.getDeclaredField("running").apply { isAccessible = true }.get(plugin) as List<*>
        val shared = Moves::class.java.getDeclaredField("shared").apply { isAccessible = true }.get(running.filterIsInstance<Moves>().single()) as Shared
        hutChest().clear()
        hutChest().addItem(ItemStack.of(Material.OAK_PLANKS, 64))
        val hut = colonies.buildingsOf(colony).single { it.type == "builders_hut" }
        val chunk = world.getChunkAt(blockAt(old, Cell(0, 0, 0)))
        world.unloadChunk(chunk.x, chunk.z)
        assertEquals(BuildingState.TAKEN_DOWN, builds.inTurn(colony).single().state)
        assertEquals(64, shared.goods.spare(world, hut)[Material.OAK_PLANKS])
        // The same place, as if it went up.
        world.loadChunk(chunk.x, chunk.z)
        add(site)
        val (x, z) = blockAt(site, Cell(0, 0, 0)).let { (it.x shr 4) to (it.z shr 4) }
        world.unloadChunk(x, z)
        val again = (GrayColonyCraftPlugin::class.java.getDeclaredField("running").apply { isAccessible = true }.get(plugin) as List<*>).filterIsInstance<Moves>().single()
        val now = Moves::class.java.getDeclaredField("shared").apply { isAccessible = true }.get(again) as Shared
        val planks = site.blueprint!!.steps.count { it.item == "oak_planks" }
        assertEquals(64 - planks, now.goods.spare(world, hut)[Material.OAK_PLANKS] ?: 0)
    }

    private fun click(name: String) {
        val menu = player.openInventory.topInventory
        val slot = (0 until menu.size).first { menu.getItem(it)?.itemMeta?.itemName()?.let(PlainTextComponentSerializer.plainText()::serialize) == name }
        player.simulateInventoryClick(player.openInventory, ClickType.LEFT, slot)
        tick(1)
    }

    private fun linesOf(name: String): String = player.openInventory.topInventory.contents.filterNotNull()
        .single { PlainTextComponentSerializer.plainText().serialize(it.itemMeta.itemName()) == name }.let(::plain).joinToString(" ")

    /** An empty hand on the ground at [block]. */
    private fun point(block: Block, hand: EquipmentSlot = EquipmentSlot.HAND) =
        PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null, block.getRelative(BlockFace.DOWN), BlockFace.UP, hand).also(server.pluginManager::callEvent)

    private fun openPage(name: String = "Move a building") {
        val entry = (GrayColonyCraftPlugin::class.java.getDeclaredField("running").apply { isAccessible = true }.get(plugin) as List<*>)
            .filterIsInstance<Moves>().single().menu(colony).single()
        assertEquals(name, PlainTextComponentSerializer.plainText().serialize(entry.picture.itemMeta.itemName()))
        entry.click!!(player)
    }

    @Test
    fun `he asks for it on the page, says yes once more, shows the place and orders it, and calls it off there again`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        setDown(old)
        add(old)
        drain()
        openPage()
        val lines = linesOf("Warehouse")
        assertTrue("stays in use here until that is ready" in lines && "It costs as much as a new one" in lines && "Click to move it." in lines, lines)
        click("Warehouse")
        assertTrue("Click again to choose the new place." in linesOf("Warehouse"))
        // A double click.
        click("Warehouse")
        assertNull(said())
        tick(10)
        // Nothing happens before he has said yes.
        point(there)
        assertFalse(menuIsOpen())
        click("Warehouse")
        tick(1)
        assertTrue(said()!!.startsWith("Right-click the ground with an empty hand where the Warehouse shall stand."))
        assertTrue(point(there).isCancelled)
        assertTrue(menuIsOpen())
        assertTrue("Your Warehouse moves here. Today: level 1, " in confirmSays() && "New place: level 1, " in confirmSays(), confirmSays())
        // At level 1 there is nothing to go up to again.
        assertNull(player.openInventory.topInventory.getItem(Outline.RISE))
        assertTrue(shown().isNotEmpty())
        press(Outline.CONFIRM)
        answerWith("The Warehouse gets a new place at ")
        assertFalse(menuIsOpen())
        val new = colonies.otherPlaceOf(old)!!
        assertEquals(old.id, new.replaces)
        assertTrue(shown().isEmpty())
        // That was it: the ground is the ground again.
        assertFalse(point(there).isCancelled)
        // And off again.
        openPage()
        assertTrue("It is moving. The new place: under construction" in linesOf("Warehouse"), linesOf("Warehouse"))
        click("Warehouse")
        tick(10)
        click("Warehouse")
        until("called off") { row(new.id)?.state == BuildingState.TAKEN_DOWN }
        untilGone(new)
        assertEquals(old.corner, row(old.id)!!.corner)
    }

    @Test
    fun `the outline can be put away, and the old place of the building itself is no place for it`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        setDown(old)
        add(old)
        openPage()
        click("Warehouse")
        tick(10)
        click("Warehouse")
        tick(1)
        drain()
        point(world.getBlockAt(spot.x, 70, spot.z - 2))
        assertTrue(menuIsOpen())
        assertTrue("Your Warehouse moves here" !in confirmSays(), confirmSays())
        press(Outline.CONFIRM)
        assertNull(colonies.otherPlaceOf(old))
        press(Outline.CANCEL)
        assertFalse(menuIsOpen())
        assertFalse(point(there).isCancelled)
    }

    @Test
    fun `each kind says whether it can move, and every kind there is has an answer`() {
        for (type in Features.designs.keys) assertEquals(type in movableTypes(), whyItStays(type) == null, type)
        assertEquals(14, movableTypes().size)
        begin()
        val sawmill = building(design("sawmill", 2), spot)
        // Level 1 and what level 2 has besides, and never less than the whole of level 2 in kinds.
        val cost = costOfMoving(sawmill)
        assertTrue(design("sawmill", 1).steps.size - 1 < cost.values.sum())
        assertTrue(cost.keys.containsAll(design("sawmill", 2).steps.filter { it !== design("sawmill", 2).core }.map { it.item }))
    }

    /** With hands, as a builder has them who is seen. */
    @Test
    fun `what a builder takes down he carries, and with full hands he empties them first`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        setDown(old)
        add(old)
        fun signs() = old.blueprint!!.signPlaces().map { blockAt(old, it.cell) }.filter { it.hutOfSign() == old.id }
        until("a sign") { signs().isNotEmpty() }
        // As the plugin stores what is taken down. It sends no builder of its own, because this one replaces nothing.
        colonies.replace(old.copy(state = BuildingState.TAKEN_DOWN)) {}
        until("its sign has gone") { row(old.id)!!.state == BuildingState.TAKEN_DOWN && signs().isEmpty() }
        val hands = Hands()
        hands.add(Material.DIRT, 36 * 64)
        hutChest().clear()
        val store = Stores(colonies).of(world, colonies.buildingsOf(colony).single { it.type == "builders_hut" })!!
        val trips = mutableListOf<BlockPosition>()
        val builder = object : Builder by InstantBuilder {
            override val hands = hands
            override fun goToChest(chest: BlockPosition, building: Building, answer: (Boolean) -> Unit) {
                trips += chest
                answer(true)
            }
        }
        val down = TakingDown(old.site, old.blueprint!!)
        var done = false
        val job = BuildJob(plugin, Runs(colony.id, { player }), old.blueprint!!, old.site, { Supply.From(store) }, { _, _, _ -> builder }, {}, { done = true }, down = down)
        job.start()
        repeat(400) { if (!done) tick(STEP) }
        // Only the plugin itself can take the core away: everybody else may not, and nobody has asked it here.
        assertFalse(done)
        assertEquals(down.steps.size - 1, job.done)
        job.stop()
        assertTrue(trips.isNotEmpty())
        val worth = worthOf(old.blueprint!!.steps, old.blueprint!!) + (Material.DIRT to 36 * 64)
        assertEquals(worth, worth.keys.associateWith { hands.count(it) + (inHut()[it] ?: 0) })
        assertTrue(world.entities.filterIsInstance<Item>().isEmpty())
        assertEquals(1, standing(old))
    }

    @Test
    fun `nobody falls, and nothing of his loses its hold`() {
        begin()
        val old = building(design("guard_tower", 1), spot)
        setDown(old)
        val design = old.blueprint!!
        val top = design.steps.last { step -> step.parts.size == 1 && step.cell.y > 3 && blockAt(old, step.cell).type.isSolid }
        val down = TakingDown(old.site, design)
        // Only this one is left, so it is its turn.
        design.parts.keys.filter { it != top.cell }.forEach { blockAt(old, it).type = Material.AIR }
        val block = blockAt(old, top.cell)
        assertEquals(top, down.next(world))
        player.teleport(block.location.clone().add(0.5, 1.0, 0.5))
        assertNull(down.next(world))
        assertTrue(down.waiting!!.startsWith("${player.name} is on "), down.waiting)
        player.teleport(there.location)
        assertEquals(top, down.next(world))
        for ((face, type) in listOf(BlockFace.UP to Material.SAND, BlockFace.UP to Material.TORCH, BlockFace.UP to Material.OAK_PLANKS, BlockFace.EAST to Material.LAVA, BlockFace.NORTH to Material.FIRE)) {
            block.getRelative(face).type = type
            assertNull(down.next(world), "$type")
            assertNull(down.waiting, "$type")
            assertTrue((if (type == Material.LAVA || type == Material.FIRE) TakingDown.LIQUID else TakingDown.CARRIES) in down.whatStays()!!, "$type")
            block.getRelative(face).type = Material.AIR
        }
        // Beside it a block of his stands by itself.
        block.getRelative(BlockFace.EAST).type = Material.STONE
        assertEquals(top, down.next(world))
        // A torch on its wall does not.
        val torch = server.createBlockData(Material.WALL_TORCH) as Directional
        torch.facing = BlockFace.WEST
        block.getRelative(BlockFace.WEST).setBlockData(torch, false)
        assertNull(down.next(world))
        assertTrue(TakingDown.CARRIES in down.whatStays()!!)
        torch.facing = BlockFace.NORTH
        block.getRelative(BlockFace.WEST).setBlockData(torch, false)
        assertEquals(top, down.next(world))
    }

    @Test
    fun `it goes on after a stop while the new place goes up, and while it waits for room`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        setDown(old)
        fill(old)
        val before = things(old)
        add(old)
        val design = design(HOUSE, 1)
        hutChest().clear()
        // It is in the list at once, but nobody builds before the database has it.
        var isStarted = false
        builds.start(player, colony, design, Site.around(position(there), Look.SOUTH, design), null, { error(it) }, row(old.id)!!) { isStarted = true }
        until("started") { isStarted }
        val new = colonies.otherPlaceOf(old)!!
        fun supplySome() = builds.needs(world, row(new.id)!!)!!.filter { it.missing > 0 }.forEach { need -> hutChest().addItem(ItemStack.of(need.picture().type, minOf(64, need.missing))) }
        supplySome()
        tick(STEP * 20)
        val half = standing(new)
        assertTrue(half in 1 until design.parts.size, "$half")
        restart()
        assertTrue(standing(new) >= half)
        // Somebody lays something into the new chests, so there is no room for all.
        repeat(400) {
            if (row(new.id)!!.state == BuildingState.FINISHED) return@repeat
            supplySome()
            tick(STEP)
        }
        assertEquals(BuildingState.FINISHED, row(new.id)!!.state)
        chests(new).forEachIndexed { i, chest -> for (slot in 0 until chest.size) chest.setItem(slot, named(Material.EMERALD, "Mine $i $slot", 1)) }
        until("written") { builds.isWritten(row(new.id)!!) }
        tick(100)
        restart()
        tick(100)
        assertFalse(hasMoved(old))
        assertEquals(before, things(old))
        chests(new).forEach { it.clear() }
        until("moved") { hasMoved(old) }
        assertEquals(before, things(row(old.id)!!))
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `when the new place is damaged while the database writes, the old one stays until it is mended, or he leaves it`(isMended: Boolean) {
        val (old, new) = move()
        val before = things(old)
        add(old, new)
        val moves = (GrayColonyCraftPlugin::class.java.getDeclaredField("running").apply { isAccessible = true }.get(plugin) as List<*>).filterIsInstance<Moves>().single()
        val asked = Moves::class.java.getDeclaredField("asked").apply { isAccessible = true }.get(moves) as Set<*>
        repeat(200) { if (asked.isEmpty()) tick(1) }
        // The answer comes with a later tick.
        assertEquals(setOf(new.id), asked)
        assertFalse(hasMoved(old))
        val hole = new.blueprint!!.steps.last { it.item == "oak_planks" }
        hole.parts.keys.forEach { blockAt(new, it).type = Material.AIR }
        until("moved") { hasMoved(old) }
        val stood = standing(row(new.id)!!)
        tick(STEP * 30)
        assertEquals(stood, standing(row(new.id)!!))
        assertEquals(before, things(row(old.id)!!))
        assertTrue(drain().any { "but that was damaged just then" in it })
        // Nor after the next start.
        restart()
        tick(STEP * 30)
        assertEquals(stood, standing(row(new.id)!!))
        assertEquals("stays until the damage at the new place is repaired", builds.state(row(new.id)!!))
        if (!isMended) {
            assertNull(builds.callOff(row(new.id)!!))
            val left = row(new.id)!!
            untilGone(left)
            assertEquals(stood, standing(left))
            return
        }
        hole.parts.forEach { (cell, part) -> blockAt(new, cell).setBlockData(server.createBlockData(new.site.blockString(part)), false) }
        untilGone(row(new.id)!!)
        assertEquals(before, things(row(old.id)!!))
    }

    /** Called off, it is the chest at the new place that is his. */
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `a barrel that he has put where the design has a chest is his, and is never emptied`(isCalledOff: Boolean) {
        begin()
        val large = design(HOUSE, 1, Styles.largeOf(Blueprint.STYLE))
        val old = building(if (isCalledOff) large else design(HOUSE, 1), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        bothStand(old, new)
        val at = if (isCalledOff) new else old
        val cell = at.blueprint!!.parts.entries.first { (cell, part) -> part.block == "chest" && cell != at.blueprint!!.core!!.cell }.key
        val barrel = blockAt(at, cell).also { it.type = Material.BARREL }
        (barrel.getState(false) as Container).inventory.addItem(sword("Mine"))
        add(old, new)
        if (isCalledOff) {
            tick(100)
            assertNull(builds.callOff(row(new.id)!!))
            until("called off") { row(new.id)?.state == BuildingState.TAKEN_DOWN }
        } else until("moved") { hasMoved(old) }
        untilGone(row(new.id)!!)
        assertEquals(Material.BARREL, barrel.type)
        assertEquals(listOf(sword("Mine")), (barrel.getState(false) as Container).inventory.contents.filterNotNull().filterNot { it.isEmpty })
    }

    // ---- The server ends in the middle of the saving

    private val numbers = listOf("carried", "copies", "emptied")

    /** One chunk as it is on the disk: what is in its containers, and what the move has written into its data. */
    private inner class Saved(private val chunk: Chunk, private val inventories: List<Inventory>, private val row: UUID) {
        private val things = inventories.map { one -> one.contents.map { it?.clone() } }
        private val marks = numbers.associateWith { read(it) }

        private fun key(name: String) = NamespacedKey("graycolonycraft", "${name}_$row")

        private fun read(name: String): Any? = chunk.persistentDataContainer.let {
            if (name == "copies") it.get(key(name), PersistentDataType.INTEGER_ARRAY)?.toList() else it.get(key(name), PersistentDataType.INTEGER)
        }

        fun bringBack() {
            inventories.forEachIndexed { i, one -> things[i].forEachIndexed { slot, stack -> one.setItem(slot, stack?.clone()) } }
            for ((name, value) in marks) chunk.persistentDataContainer.run {
                @Suppress("UNCHECKED_CAST")
                when (value) {
                    null -> remove(key(name))
                    is Int -> set(key(name), PersistentDataType.INTEGER, value)
                    else -> set(key(name), PersistentDataType.INTEGER_ARRAY, (value as List<Int>).toIntArray())
                }
            }
        }
    }

    /** Every chunk in which one of the two has a container. */
    private fun saved(row: UUID, vararg buildings: Building): List<Saved> = buildings.flatMap { at ->
        at.blueprint!!.parts.keys.map { blockAt(at, it) }.mapNotNull { block -> (block.getState(false) as? Container)?.let { block.chunk to (if (it is Chest) it.blockInventory else it.inventory) } }
    }.groupBy({ it.first.x to it.first.z }, { it }).values.map { all -> Saved(all.first().first, all.map { it.second }, row) }

    /** What the disk was before the move, and what each saving would write. The flag says whether the server waited until it was there. */
    private class Savings(val before: List<Any>, val after: List<Pair<Boolean, List<Any>>>)

    @Suppress("UNCHECKED_CAST")
    private fun List<Any>.bringBack() = (this as List<Saved>).forEach { it.bringBack() }

    private fun moveAndWatch(old: Building, new: Building): Savings {
        // The plugin is off in between, so the containers are as they stay.
        add(old, new)
        val before = saved(new.id, old, new)
        val after = mutableListOf<Pair<Boolean, List<Any>>>()
        (world as SeeingWorld).onSave = { waits -> if (hasMoved(old)) after += waits to saved(new.id, old, new) }
        until("moved") { hasMoved(old) && after.isNotEmpty() }
        (world as SeeingWorld).onSave = {}
        return Savings(before, after)
    }

    /** The next start, with the disk as [disk] leaves it. The database has the change-over in any case: it was written before. */
    private fun startWith(rows: ByteArray, disk: () -> Unit) {
        restart {
            file.toFile().writeBytes(rows)
            disk()
        }
        drain()
        log.clear()
        tick(2)
    }

    private fun rows(): ByteArray {
        var bytes = ByteArray(0)
        restart { bytes = file.toFile().readBytes() }
        return bytes
    }

    /** Some are in the new chests already, so that stacks are put together. */
    private fun fillSome(new: Building) = chests(new).forEachIndexed { i, chest -> chest.setItem(0, named(Material.DIAMOND, "Gem ${i % 7}", 5)) }

    @ParameterizedTest
    @ValueSource(strings = [HOUSE, "sawmill", "smeltery", "cookhouse"])
    fun `wherever the server ends while it writes the chunks, each thing is there once after the next start`(type: String) {
        begin()
        val old = building(design(type, 1), spot)
        val new = building(design(type, 1), there, old.id)
        bothStand(old, new)
        chests(old).first().run { for (slot in 0 until minOf(size, 14)) setItem(slot, null) }
        fillSome(new)
        val before = things(old, new)
        val savings = moveAndWatch(old, new)
        val rows = rows()
        val wrong = mutableListOf<String>()
        var last = savings.before
        for ((i, saving) in savings.after.withIndex()) {
            val (_, after) = saving
            assertTrue(after.size in 2..6, "${after.size} chunks")
            for (written in 0 until (1 shl after.size)) {
                startWith(rows) {
                    last.bringBack()
                    after.filterIndexed { chunk, _ -> written shr chunk and 1 == 1 }.bringBack()
                }
                val now = things(old, new)
                if (now.filterKeys(before::containsKey) != before) wrong += "saving $i, chunks ${written.toString(2)}: ${now.values.sum()} instead of ${before.values.sum()}"
                tick(20)
                if (things(old).isNotEmpty() && things(old, new).filterKeys(before::containsKey) != before) wrong += "later: saving $i, chunks ${written.toString(2)}"
                if (drain().any { "broke off" in it }) wrong += "told: saving $i, chunks ${written.toString(2)}"
            }
            last = after
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `wherever the server ends while it writes what was carried a second time, nothing is lost and nothing is there twice`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        bothStand(old, new)
        chests(old).first().run { for (slot in 0 until 9) setItem(slot, null) }
        val before = things(old)
        add(old, new)
        val savings = mutableListOf<Pair<Boolean, List<Saved>>>()
        (world as SeeingWorld).onSave = { waits -> if (hasMoved(old)) savings += waits to saved(new.id, old, new) }
        until("moved") { hasMoved(old) && savings.isNotEmpty() }
        val first = savings.size
        // One of them comes to a stack that has just been carried.
        val late = listOf(named(Material.EMERALD, "Late", 5), named(Material.DIAMOND, "Gem 1", 2))
        late.forEach { assertTrue(chests(row(new.id)!!).last().addItem(it).isEmpty()) }
        until("carried again") { things(row(new.id)!!).isEmpty() }
        (world as SeeingWorld).onSave = {}
        val all = things(row(old.id)!!)
        assertEquals(before.values.sum() + 7, all.values.sum())
        val rows = rows()
        val wrong = mutableListOf<String>()
        for (i in first until savings.size) {
            val after = savings[i].second
            val last = savings[i - 1]
            // When nobody has waited for it, each chunk may still be as it was before that.
            for (from in listOfNotNull(last, if (last.first) null else savings[i - 2])) for (written in 0 until (1 shl after.size)) {
                startWith(rows) {
                    from.second.forEach { it.bringBack() }
                    after.filterIndexed { chunk, _ -> written shr chunk and 1 == 1 }.forEach { it.bringBack() }
                }
                val now = things(old, new)
                // As long as the first saving of the second time is not done, what he has just laid there may not be on the disk at all.
                val isRight = now == all || i == first && all.keys.all { kind -> now.getOrDefault(kind, 0) in setOf(all.getValue(kind), before[kind] ?: 0) }
                if (!isRight) wrong += "saving $i from ${savings.indexOf(from)}, chunks ${written.toString(2)}: ${now.values.sum()} instead of ${all.values.sum()}"
            }
        }
        assertEquals(emptyList<String>(), wrong)
        assertEquals(listOf(true, true, false), savings.drop(first).map { it.first })
    }

    @Test
    fun `before anything is taken out of the old chests, the copies are on the disk, and both is in one tick`() {
        val (old, new) = move()
        val before = things(old)
        add(old, new)
        val seen = mutableListOf<Triple<Boolean, Int, Pair<Int, Int>>>()
        (world as SeeingWorld).onSave = { waits -> if (hasMoved(old)) seen += Triple(waits, server.currentTick, things(old).values.sum() to things(row(old.id)!!).values.sum()) }
        until("moved") { hasMoved(old) }
        val all = before.values.sum()
        assertEquals(listOf(true to (all to all), false to (0 to all)), seen.map { it.first to it.third })
        assertEquals(1, seen.map { it.second }.distinct().size)
    }

    @Test
    fun `a stack that was changed since is not touched at either place, and the owner reads how many may be there twice`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        bothStand(old, new)
        val before = things(old)
        val savings = moveAndWatch(old, new)
        val rows = rows()
        for (change in listOf<(ItemStack) -> ItemStack?>({ sword("Another") }, { null }, { it.clone().apply { editMeta { meta -> meta.lore(listOf(text("Old"))) } } })) {
            startWith(rows) {
                savings.after.first().second.bringBack()
                val chest = chests(new).first { chest -> chest.contents.any { it?.type == Material.DIAMOND_SWORD } }
                val slot = (0 until chest.size).first { chest.getItem(it)?.type == Material.DIAMOND_SWORD }
                chest.setItem(slot, change(chest.getItem(slot)!!))
            }
            // All of the others are known, and the one sword is still at the old place.
            assertEquals(1, things(old).values.sum())
            val sword = things(old).keys.single()
            tick(40)
            assertEquals(before, things(row(old.id)!!).filterKeys(before::containsKey))
            assertEquals(1, things(row(old.id)!!)[sword])
            assertEquals(listOf("The server broke off while the Warehouse moved: 1 items may be there twice."), drain().filter { "broke off" in it })
        }
    }

    @Test
    fun `a stack of another count is not taken for the copy`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        setDown(old)
        setDown(new)
        chests(old).first().setItem(3, ItemStack.of(Material.IRON_INGOT, 40))
        val savings = moveAndWatch(old, new)
        val rows = rows()
        startWith(rows) {
            savings.after.first().second.bringBack()
            chests(new).flatMap { it.contents.filterNotNull() }.single().amount
            chests(new).first { !it.isEmpty }.run { setItem(first(Material.IRON_INGOT), ItemStack.of(Material.IRON_INGOT, 30)) }
        }
        assertEquals(70, things(old, new).values.sum())
        assertEquals(40, things(old).values.sum())
    }

    @Test
    fun `what he lays into an old chest after the move is no copy, also when it is the same`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        setDown(old)
        setDown(new)
        chests(old).first().setItem(3, ItemStack.of(Material.IRON_INGOT, 40))
        add(old, new)
        until("moved") { hasMoved(old) }
        restart { chests(old).first().setItem(3, ItemStack.of(Material.IRON_INGOT, 40)) }
        tick(60)
        assertEquals(80, things(old, new).values.sum())
    }

    @Test
    fun `when the copies cannot be saved everything stays where it was, and it is tried again`() {
        val (old, new) = move()
        val before = things(old)
        add(old, new)
        var tries = 0
        (world as SeeingWorld).onSave = { waits -> if (waits) { tries++; error("the disk is full") } }
        until("moved") { hasMoved(old) }
        tick(100)
        assertEquals(1, tries)
        assertEquals(before, things(old))
        assertEquals(emptyMap<ItemStack, Int>(), things(row(old.id)!!))
        (world as SeeingWorld).onSave = {}
        tick(LATER_TICKS + 40L)
        assertEquals(before, things(row(old.id)!!))
        assertEquals(emptyMap<ItemStack, Int>(), things(old))
    }

    @Test
    fun `who lays something into the old chests again and again does not stop the server each time, and nothing is carried unsaved`() {
        val (old, new) = move()
        chests(new).forEach { it.clear() }
        chests(old).forEach { it.clear() }
        chests(old).last().addItem(sword("First"))
        add(old, new)
        val waited = HashSet<Int>()
        (world as SeeingWorld).onSave = { if (it) waited += server.currentTick }
        until("moved") { hasMoved(old) }
        var laid = 1
        repeat(LATER_TICKS / 20 * 2) {
            chests(old).lastOrNull()?.let { chest -> if (chest.addItem(named(Material.EMERALD, "More", 1)).isEmpty()) laid++ }
            tick(20)
            assertEquals(laid, things(old, new).values.sum())
        }
        assertTrue(waited.size in 3..4, "$waited")
    }

    // ---- Blocks of two levels

    /** As a builder does it: first what has no place any more, and then the first [count] steps. */
    private fun raise(at: Building, from: Blueprint, to: Blueprint, count: Int) {
        from.parts.keys.filter { it !in to.parts }.forEach { blockAt(at, it).type = Material.AIR }
        to.steps.filter { step -> step.parts.any { (cell, part) -> !blockAt(at, cell).isOf(part) } }.take(count).forEach { step ->
            step.parts.forEach { (cell, part) -> blockAt(at, cell).setBlockData(server.createBlockData(at.site.blockString(part)), false) }
        }
    }

    private fun blocksIn(at: Building, design: Blueprint) = design.cells.map { blockAt(at, it) }.filterNot { it.isEmpty }

    /** What the blocks that stand there are worth, without the core. What may be of both levels is of [high]: a bed stands where a slab may be one too. */
    private fun worthAt(at: Building, high: Blueprint, low: Blueprint): Map<Material, Int> {
        fun standing(design: Blueprint) = design.steps.filter { it !== design.core && it.item != "water_bucket" && blockAt(at, it.cell).isOf(it.parts.getValue(it.cell)) }
        return (standing(high) + standing(low).filterNot { blockAt(at, it.cell).isOf(high.parts[it.cell]) }).groupingBy { Material.matchMaterial(it.item)!! }.eachCount()
    }

    @ParameterizedTest
    @ValueSource(ints = [10, 50, 90])
    fun `called off while blocks of the next level stand, those of both are taken down, and each comes back once`(percent: Int) {
        begin()
        val (low, high) = design("sawmill", 2) to design("sawmill", 3)
        val old = building(high, spot)
        val new = building(low, there, old.id)
        bothStand(old, new)
        hutChest().clear()
        add(old, new)
        until("ordered") { row(new.id)!!.level == 3 }
        // In many cells both have a block, and not the same one.
        assertTrue(high.parts.count { (cell, part) -> low.parts[cell].let { it != null && it.block != part.block } } > 10)
        val changes = high.steps.count { step -> step.parts.any { (cell, part) -> low.parts[cell]?.block != part.block } }
        raise(new, low, high, changes * percent / 100)
        val worth = worthAt(new, high, low)
        hutChest().clear()
        assertNull(builds.callOff(row(new.id)!!))
        until("called off") { row(new.id)?.state == BuildingState.TAKEN_DOWN }
        untilGone(new)
        assertEquals(emptyList<Block>(), blocksIn(new, high))
        assertEquals(worth, inHut())
        assertTrue(drain().any { "is taken down." in it && "because" !in it })
    }

    /** The walls are of the next level by then, and some of the roof is of the old one. */
    @Test
    fun `a Sawmill that is called off at step 136 of 212 of level 3 goes as a whole, and nobody reads that something of it is not his`() {
        begin()
        val (low, high) = design("sawmill", 2) to design("sawmill", 3)
        val old = building(high, spot)
        val new = building(low, there, old.id)
        bothStand(old, new)
        hutChest().clear()
        add(old, new)
        until("ordered") { row(new.id)!!.level == 3 }
        fun stand() = high.steps.count { step -> step.parts.all { (cell, part) -> blockAt(new, cell).isOf(part) } }
        raise(new, low, high, 0)
        raise(new, low, high, 136 - stand())
        assertEquals(136 to 212, stand() to high.steps.size)
        val roof = low.parts.count { (cell, part) -> blockAt(new, cell).isOf(part) && high.parts[cell].let { it != null && it.block != part.block } }
        assertEquals(14, roof)
        val worth = worthAt(new, high, low)
        hutChest().clear()
        drain()
        assertNull(builds.callOff(row(new.id)!!))
        until("called off") { row(new.id)?.state == BuildingState.TAKEN_DOWN }
        untilGone(new)
        assertEquals(emptyList<Block>(), blocksIn(new, high))
        assertEquals(worth, inHut())
        val said = drain()
        assertTrue("What stood at the other place of the Sawmill is taken down." in said, "$said")
        assertTrue(said.none { TakingDown.CARRIES in it }, "$said")
    }

    private fun put(block: Block, data: String) = block.setBlockData(server.createBlockData("minecraft:$data"), false)

    /** A bed of the first versions lies where the design has two pieces of furniture by now. */
    @Test
    fun `an old bed comes back as one bed, and not as the furniture that the design has there`() {
        begin()
        val design = design("residence", 1)
        // The design turns with the building, and so does the bed in it.
        val feet = listOf(Cell(1, 1, 4), Cell(5, 1, 4)).filter { foot -> listOf(foot, foot + Cell(0, 0, 1)).all { "white_bed" in design.parts.getValue(it).alsoFine } }
        val later = design("residence", 4)
        val (level, all) = if (feet.isNotEmpty()) design to feet else later to later.parts.keys.filter { foot -> "white_bed" in later.parts.getValue(foot).alsoFine && later.parts[foot + Cell(0, 0, 1)]?.let { "white_bed" in it.alsoFine } == true }
        assertTrue(all.isNotEmpty())
        val old = building(level, spot)
        val new = building(level, there, old.id)
        bothStand(old, new)
        chests(old).forEach { it.clear() }
        val worth = worthOf(level.steps, level).toMutableMap()
        for (foot in all) {
            for ((cell, half) in listOf(foot to "foot", foot + Cell(0, 0, 1) to "head")) {
                put(blockAt(old, cell), "white_bed[facing=south,part=$half]")
                worth.merge(Material.matchMaterial(level.steps.single { it.cell == cell }.item)!!, -1, Int::plus)
            }
            worth.merge(Material.WHITE_BED, 1, Int::plus)
        }
        hutChest().clear()
        add(old, new)
        until("moved") { hasMoved(old) }
        val left = row(new.id)!!
        untilGone(left)
        assertEquals(emptyList<Block>(), blocksIn(left, level))
        assertEquals(worth.filterValues { it > 0 }, inHut())
        assertTrue(world.entities.filterIsInstance<Item>().isEmpty())
    }

    @Test
    fun `both halves of a bed in cells of two steps go at once, whichever comes first`() {
        begin()
        val level = design("residence", 4)
        val foot = level.parts.keys.first { foot -> "white_bed" in level.parts.getValue(foot).alsoFine && level.parts[foot + Cell(0, 0, 1)]?.let { "white_bed" in it.alsoFine } == true }
        for (first in listOf(foot, foot + Cell(0, 0, 1))) {
            val at = building(level, spot)
            setDown(at)
            put(blockAt(at, foot), "white_bed[facing=south,part=foot]")
            put(blockAt(at, foot + Cell(0, 0, 1)), "white_bed[facing=south,part=head]")
            val down = TakingDown(at.site, level)
            val step = level.steps.single { it.cell == first }
            assertEquals("white_bed", step.itemOf(blockAt(at, first)))
            assertNull(down.take(world, step, player))
            assertTrue(blockAt(at, foot).isEmpty && blockAt(at, foot + Cell(0, 0, 1)).isEmpty)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["anvil", "chipped_anvil", "damaged_anvil"])
    fun `an anvil comes back as used as it is`(type: String) {
        begin()
        val level = Features.designs.getValue("blacksmiths_hut").first { design -> design.style == Blueprint.STYLE && design.parts.values.any { it.block == "anvil" } }
        val old = building(level, spot)
        val new = building(level, there, old.id)
        bothStand(old, new)
        chests(old).forEach { it.clear() }
        put(blockAt(old, level.parts.entries.single { it.value.block == "anvil" }.key), type)
        hutChest().clear()
        add(old, new)
        until("moved") { hasMoved(old) }
        untilGone(row(new.id)!!)
        val anvils = listOf(Material.ANVIL, Material.CHIPPED_ANVIL, Material.DAMAGED_ANVIL).associateWith { inHut()[it] ?: 0 }
        assertEquals(mapOf(Material.matchMaterial(type)!! to 1), anvils.filterValues { it > 0 })
    }

    private fun small(level: Int, vararg rows: String) = Blueprint(
        "shop", listOf(rows.toList()),
        mapOf(
            'C' to Piece(Part("chest")), 'd' to Piece(Part("dirt", alsoFine = setOf("grass_block", "farmland"))), 's' to Piece(Part("stone")),
            'B' to Piece(mapOf(Cell(0, 0, 0) to Part("white_bed", mapOf("part" to "foot"), Side.AWAY), Cell(0, 0, 1) to Part("white_bed", mapOf("part" to "head"), Side.AWAY))),
            'Z' to Piece(Part("anvil", alsoFine = setOf("chipped_anvil", "damaged_anvil"))), 'S' to Piece(Part("oak_slab", alsoFine = setOf("white_bed"))),
        ),
        core = 'C', level = level,
    )

    /** What a job brings back that goes from [from] to [to], or takes [from] away without one. */
    private fun bringsBack(from: Blueprint, to: Blueprint?, vararg there: Pair<Cell, String>): Map<Material, Int> {
        begin()
        val site = Site(position(spot), Look.SOUTH)
        fun at(cell: Cell) = site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }
        from.parts.forEach { (cell, part) -> at(cell).setBlockData(server.createBlockData(site.blockString(part)), false) }
        there.forEach { (cell, data) -> put(at(cell), data) }
        hutChest().clear()
        hutChest().addItem(ItemStack.of(Material.STONE, 10))
        val store = Stores(colonies).of(world, colonies.buildingsOf(colony).single { it.type == "builders_hut" })!!
        var done = false
        val down = if (to == null) TakingDown(site, from) else null
        val job = BuildJob(plugin, Runs(colony.id, { player }), to ?: from, site, { Supply.From(store) }, { _, _, _ -> InstantBuilder }, {}, { done = true }, old = if (to == null) null else from, down = down)
        job.start()
        repeat(40) { if (!done) tick(STEP) }
        job.stop()
        assertTrue(world.entities.filterIsInstance<Item>().isEmpty())
        return inHut() - Material.STONE
    }

    /** One row where the next level has something else, one where it has nothing. */
    @ParameterizedTest
    @ValueSource(strings = ["replaced", "left over", "taken down"])
    fun `a used anvil and earth come back right at an upgrade and at a move`(how: String) {
        val low = small(1, "CdddZZ")
        val high = when (how) { "replaced" -> small(2, "Csssss"); "left over" -> small(2, "C....."); else -> null }
        val back = bringsBack(low, high, Cell(1, 0, 0) to "grass_block", Cell(2, 0, 0) to "farmland", Cell(4, 0, 0) to "chipped_anvil", Cell(5, 0, 0) to "damaged_anvil")
        assertEquals(mapOf(Material.DIRT to 3, Material.CHIPPED_ANVIL to 1, Material.DAMAGED_ANVIL to 1), back)
    }

    @ParameterizedTest
    @ValueSource(strings = ["replaced", "left over", "taken down"])
    fun `a bed in two cells comes back once at an upgrade and at a move`(how: String) {
        val back = bringsBack(
            small(1, "C.S", "..S"), when (how) { "replaced" -> small(2, "C.s", "..s"); "left over" -> small(2, "C..", "..."); else -> null },
            Cell(2, 0, 0) to "white_bed[facing=south,part=foot]", Cell(2, 0, 1) to "white_bed[facing=south,part=head]",
        )
        assertEquals(mapOf(Material.WHITE_BED to 1), back)
    }

    @ParameterizedTest
    @ValueSource(strings = ["s..", "..s"])
    fun `a bed of the design comes back once when the next level needs one half of its place`(rows: String) {
        val (foot, head) = rows.map { it.toString() }.let { it.first() to it.last() }
        assertEquals(mapOf(Material.WHITE_BED to 1), bringsBack(small(1, "C.B", "..."), small(2, "C.$foot", "..$head")))
    }

    /** Somebody has put it there. One half cannot stay without the other. */
    @ParameterizedTest
    @ValueSource(strings = ["replaced", "left over", "taken down"])
    fun `a bed that reaches out of the building stays whole`(how: String) {
        val halves = listOf(Cell(2, 0, 0) to "white_bed[facing=south,part=foot]", Cell(2, 0, 1) to "white_bed[facing=south,part=head]")
        val back = bringsBack(
            small(1, "C.S"), when (how) { "replaced" -> small(2, "C.s"); "left over" -> small(2, "C.."); else -> null }, *halves.toTypedArray(),
        )
        assertEquals(emptyMap<Material, Int>(), back)
        for ((cell, data) in halves) assertEquals("minecraft:$data", Site(position(spot), Look.SOUTH).at(cell).let { world.getBlockAt(it.x, it.y, it.z) }.blockData.asString.replace("occupied=false,", ""))
    }

    /** In the designs there is no such upgrade, or this would say where. */
    @Test
    fun `no upgrade takes the place of an anvil or of an old bed`() {
        val taken = Features.designs.values.flatten().groupBy { it.name to it.style }.values.flatMap { all ->
            all.sortedBy { it.level }.zipWithNext().flatMap { (low, high) ->
                low.parts.filter { (cell, part) -> part.alsoFine.isNotEmpty() && part.block != "dirt" && high.parts[cell].let { next -> next == null || (part.alsoFine + part.block).any { it != next.block && it !in next.alsoFine } } }
                    .filterNot { (cell, _) -> high.parts[cell]?.block == "white_bed" }.map { (cell, part) -> "${high.name}, ${high.style}, ${high.level}: ${part.block} at $cell" }
            }
        }
        assertEquals(emptyList<String>(), taken)
    }

    @Test
    fun `in the middle of each level of each kind that moves, in every style, all that stands is taken down`() {
        begin()
        val fractions = listOf(0.5, 0.1, 0.9, 0.3, 0.7)
        var i = 0
        for (type in movableTypes().sorted()) for (high in Features.designs.getValue(type).filter { it.level > 1 }) {
            val low = design(type, high.level - 1, high.style)
            // Chests keep their place and their kind, or what lies in them would not be found.
            low.parts.filterValues { it.block in setOf("chest", "barrel") }.forEach { (cell, part) -> assertEquals(part.block, high.parts[cell]?.block, "$type ${high.style} ${high.level} $cell") }
            val at = building(high, there)
            high.cells.forEach { blockAt(at, it).type = Material.AIR }
            low.steps.forEach { step -> step.parts.forEach { (cell, part) -> blockAt(at, cell).setBlockData(server.createBlockData(at.site.blockString(part)), false) } }
            val what = "$type, ${high.style}, to level ${high.level}"
            raise(at, low, high, (high.steps.count { step -> step.parts.any { (cell, part) -> low.parts[cell]?.block != part.block } } * fractions[i++ % fractions.size]).toInt())
            val down = TakingDown(at.site, high, listOf(OtherLevel(low)))
            // Each block that stands belongs to one step, and to no other.
            val theirs = down.steps.flatMap { step -> down.cellsOf(world, step) }
            assertEquals(theirs.size, theirs.toSet().size, what)
            assertEquals(blocksIn(at, high).size, theirs.size, what)
            val worth = worthAt(at, high, low)
            assertEquals(worth, down.steps.filter { it !== high.core && it.item != "water_bucket" && it.cell in down.cellsOf(world, it) }.groupingBy { Material.matchMaterial(it.item)!! }.eachCount(), what)
        }
        assertTrue(i >= 12 * 3, "$i")
    }

    @Test
    fun `what the builder has set of a cancelled upgrade goes too when the building moves, and what the owner has put there stays`() {
        begin()
        val (low, high) = design("sawmill", 1) to design("sawmill", 2)
        val old = building(low, spot)
        setDown(old)
        add(old)
        until("nothing is ordered") { builds.inTurn(colony).isEmpty() }
        hutChest().clear()
        builds.upgrade(world, row(old.id)!!, { error(it) }) {}
        until("ordered") { row(old.id)!!.level == 2 }
        val changes = high.steps.count { step -> step.parts.any { (cell, part) -> low.parts[cell]?.block != part.block } }
        raise(old, low, high, changes / 2)
        hutChest().clear()
        assertNull(builds.cancel(colony))
        assertEquals(1, row(old.id)!!.level)
        // The cancelling gives nothing back.
        assertEquals(emptyMap<Material, Int>(), inHut())
        until("written") { builds.isWritten(row(old.id)!!) }
        // One more of the next level, but by himself: the highest one, which lies on nothing of his.
        val own = high.steps.filter { step -> step.parts.size == 1 && step.cell !in low.parts && blockAt(old, step.cell).isEmpty && Material.matchMaterial(step.item)!!.isSolid }.maxBy { it.cell.y }
        val worth = worthAt(old, high, low)
        blockAt(old, own.cell).setBlockData(server.createBlockData(old.site.blockString(own.parts.getValue(own.cell))), false)
        val new = building(low, there, old.id)
        setDown(new)
        add(new)
        hutChest().clear()
        until("moved") { hasMoved(old) }
        untilGone(row(new.id)!!)
        assertEquals(listOf(blockAt(old, own.cell)), blocksIn(old, high))
        assertEquals(worth, inHut())
        assertTrue(world.persistentDataContainer.keys.none { it.key.startsWith("cancelled_") })
    }

    @Test
    fun `after a cancelled upgrade that was done later, nothing of it is remembered`() {
        begin()
        val (low, high) = design("sawmill", 1) to design("sawmill", 2)
        val old = building(low, spot)
        setDown(old)
        add(old)
        until("nothing is ordered") { builds.inTurn(colony).isEmpty() }
        fun isRemembered() = world.persistentDataContainer.keys.any { it.key.startsWith("cancelled_") }
        fun upgrade() {
            builds.upgrade(world, row(old.id)!!, { error(it) }) {}
            until("ordered") { row(old.id)!!.level == 2 }
        }
        hutChest().clear()
        upgrade()
        raise(old, low, high, 20)
        assertNull(builds.cancel(colony))
        assertTrue(isRemembered())
        upgrade()
        raise(old, low, high, high.steps.size)
        until("finished") { row(old.id)!!.state == BuildingState.FINISHED }
        assertFalse(isRemembered())
    }

    @Test
    fun `a mark of a calling off that never was does nothing, and goes when the level is finished`() {
        begin()
        val (low, high) = design("sawmill", 1) to design("sawmill", 2)
        val old = building(high, spot)
        val new = building(low, there, old.id)
        bothStand(old, new)
        chests(old).forEach { it.clear() }
        add(old, new)
        until("ordered") { row(new.id)!!.level == 2 }
        val key = NamespacedKey("graycolonycraft", "called_off_${new.id}")
        // The server ended after it was saved, and before the database heard of it.
        restart { world.persistentDataContainer.set(key, PersistentDataType.BYTE, 1) }
        tick(40)
        assertEquals(BuildingState.UNDER_CONSTRUCTION, row(new.id)!!.state)
        assertTrue(blocksIn(new, low).size >= low.parts.size - low.parts.keys.count { it !in high.parts })
        raise(new, low, high, high.steps.size)
        until("finished") { row(new.id)!!.state == BuildingState.FINISHED }
        assertFalse(world.persistentDataContainer.has(key))
    }

    @Test
    fun `the calling off is marked on the disk before the database knows of it, and it goes on after a crash right then`() {
        begin()
        val (low, high) = design("sawmill", 1) to design("sawmill", 2)
        val old = building(high, spot)
        val new = building(low, there, old.id)
        bothStand(old, new)
        hutChest().clear()
        add(old, new)
        until("ordered") { row(new.id)!!.level == 2 }
        val key = NamespacedKey("graycolonycraft", "called_off_${new.id}")
        val marked = mutableListOf<Pair<Boolean, BuildingState>>()
        (world as SeeingWorld).onSave = { waits -> if (waits) marked += world.persistentDataContainer.has(key) to row(new.id)!!.state }
        assertNull(builds.callOff(row(new.id)!!))
        assertEquals(listOf(true to BuildingState.UNDER_CONSTRUCTION), marked)
    }

    @Test
    fun `nothing of this is there for who never moves a building`() {
        begin()
        assertEquals(Blueprints.BUILDERS_HUT.name, colonies.buildingsOf(colony).single().type)
        tick(200)
        assertNull(colonies.buildingsOf(colony).single().replaces)
        assertFalse("place" in reply("colony info").substringAfter("Buildings:"))
    }

    // ---- What he gets, and how long it takes

    private fun moves() = (GrayColonyCraftPlugin::class.java.getDeclaredField("running").apply { isAccessible = true }.get(plugin) as List<*>).filterIsInstance<Moves>().single()

    @Test
    fun `he reads what the new place has beside what he has today`() {
        begin()
        val two = building(design(HOUSE, 2), spot)
        val large = design(HOUSE, 1, Styles.largeOf(Blueprint.STYLE))
        for (design in listOf(two.blueprint!!, large)) {
            val boxes = design.parts.values.count { it.block == "chest" || it.block == "barrel" }
            assertTrue(roomOf(design).startsWith("level ${design.level}, ") && roomOf(design).endsWith("with room for ${boxes * 27} stacks"), roomOf(design))
        }
        val offer = offerOf(two, large)
        assertEquals("Today: ${roomOf(two.blueprint!!)}." to "New place: ${roomOf(large)}.", offer.lines[0] to offer.lines[1])
        assertEquals(2, offer.upTo)
        // Where somebody works it goes up before it takes over, so there is nothing to choose.
        val sawmill = offerOf(building(design("sawmill", 2), spot), design("sawmill", 1))
        assertEquals("The builder takes it up to level 2 before it takes over.", sawmill.lines.last())
        assertNull(sawmill.upTo)
        assertTrue("1 worker" in sawmill.lines[0], sawmill.lines[0])
        val house = offerOf(building(design("residence", 2), spot), design("residence", 1))
        assertTrue("bed" in house.lines[0] && "bed" in house.lines[1], "${house.lines}")
    }

    @Test
    fun `when the builder is done he reads once how long it takes, and the page and the sign say it too`() {
        begin()
        val old = building(design(HOUSE, 1), spot)
        val new = building(design(HOUSE, 1), there, old.id, BuildingState.UNDER_CONSTRUCTION)
        bothStand(old, new)
        add(old, new)
        assertNull(builds.minutesUntilWritten(new))
        drain()
        until("finished") { row(new.id)!!.state == BuildingState.FINISHED }
        tick(40)
        assertEquals(11, builds.minutesUntilWritten(row(new.id)!!))
        assertNull(builds.minutesUntilWritten(old))
        tick(1200)
        assertEquals(10, builds.minutesUntilWritten(row(new.id)!!))
        val said = drain().filter { it.startsWith("The new place of the Warehouse is ready.") }
        assertEquals(1, said.size, "$said")
        assertTrue("in about 11 minutes" in said.single() && "Both places have to be loaded" in said.single(), said.single())
        assertTrue("waits: the server saves the new place first, and then it moves in about 10 minutes" in builds.state(row(new.id)!!), builds.state(row(new.id)!!))
        val call = moves().callsOf(row(old.id)!!).single()
        assertEquals("Warehouse: Moves in 10 min" to false, call.brief to call.stops)
        assertTrue(fits("Moves in 10 min") && fits("Go to new place"))
        assertTrue(moves().calls(colony).isEmpty())
        // No time runs while nothing is saved, so he reads none.
        world.isAutoSave = false
        tick(40)
        assertTrue("its automatic saving is off" in builds.state(row(new.id)!!), builds.state(row(new.id)!!))
        world.isAutoSave = true
        tick(9 * 1200)
        val (x, z) = blockAt(new, Cell(0, 0, 0)).let { (it.x shr 4) to (it.z shr 4) }
        world.unloadChunk(x, z)
        tick(1500)
        assertTrue("nobody is near the new place" in builds.state(row(new.id)!!), builds.state(row(new.id)!!))
        assertEquals("Warehouse: Go to new place" to true, moves().callsOf(row(old.id)!!).single().run { brief to stops })
        world.loadChunk(x, z)
        until("moved") { hasMoved(old) }
        assertTrue(moves().callsOf(row(old.id)!!).isEmpty())
    }

    /** A Warehouse of level 2 that has just moved to one of level 1, and goes up by itself. Nothing for that is in store. */
    private fun rises(): Pair<Building, Building> {
        begin()
        val old = building(design(HOUSE, 2), spot)
        val new = building(design(HOUSE, 1), there, old.id)
        setDown(old)
        setDown(new)
        // No building may be higher than these two.
        add(old, new, building(design("town_hall", 2), world.getBlockAt(76, 70, 4)), building(design("builders_hut", 2), world.getBlockAt(100, 70, 4)))
        moves().goesUp(row(old.id)!!, 2)
        until("moved") { hasMoved(old) }
        return old to new
    }

    private fun bring() = builds.needs(world, row(colonies.buildingsOf(colony).single { it.type == HOUSE && it.replaces == null }.id)!!.copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION))!!
        .filter { it.missing > 0 }.forEach { need -> repeat((need.missing + 63) / 64) { hutChest().addItem(ItemStack.of(need.picture().type, 64)) } }

    @Test
    fun `the next level is ordered when its material is there, and it ends at the old level`() {
        val (old, _) = rises()
        tick(400)
        assertEquals(1 to BuildingState.FINISHED, row(old.id)!!.run { level to state })
        val entry = moves().menuOf(row(old.id)!!).last().picture
        assertEquals("Go up to level 2 again by itself: on", PlainTextComponentSerializer.plainText().serialize(entry.itemMeta.itemName()))
        assertTrue("not in store yet" in plain(entry).joinToString(" "), "${plain(entry)}")
        // The choice is kept over a stop.
        restart()
        tick(400)
        assertEquals(1, row(old.id)!!.level)
        bring()
        until("ordered") { row(old.id)!!.isUpgraded }
        assertEquals(old.id, builds.inTurn(colony).last().id)
        assertEquals(2, moves().run { colonies.settingIn(row(old.id)!!, "goes_up_to") })
        setDown(row(old.id)!!)
        until("level 2") { row(old.id)!!.run { level == 2 && state == BuildingState.FINISHED } }
        until("over") { colonies.settingIn(row(old.id)!!, "goes_up_to") == null }
        assertEquals(1, moves().menuOf(row(old.id)!!).size)
    }

    @Test
    fun `he takes it back by a click, or by cancelling the upgrade, and then it is not ordered again`() {
        val (old, new) = rises()
        bring()
        until("ordered") { row(old.id)!!.isUpgraded }
        // The rest of the old place is left as it is, so the upgrade is the only order.
        builds.callOff(row(new.id)!!)
        // The answer may be the list: he then says which one.
        if (builds.cancel(colony) != null) assertNull(builds.cancel(colony, builds.inTurn(colony).indexOfFirst { it.id == old.id } + 1, colony.owner))
        until("cancelled") { row(old.id)!!.state == BuildingState.FINISHED }
        tick(600)
        assertEquals(1 to BuildingState.FINISHED, row(old.id)!!.run { level to state })
        assertNull(colonies.settingIn(row(old.id)!!, "goes_up_to"))
        assertTrue(drain().any { it == "The Warehouse no longer goes up by itself, because its upgrade was cancelled." })

        moves().goesUp(row(old.id)!!, 2)
        moves().menuOf(row(old.id)!!).last().click!!(player)
        tick(600)
        assertEquals(1, row(old.id)!!.level)
        assertNull(colonies.settingIn(row(old.id)!!, "goes_up_to"))
    }

    @Test
    fun `he chooses it before the yes, off at first, and it is stored with the order`() {
        begin()
        val old = building(design(HOUSE, 2), spot)
        setDown(old)
        add(old)
        openPage()
        click("Warehouse")
        tick(10)
        click("Warehouse")
        tick(1)
        point(there)
        fun name() = PlainTextComponentSerializer.plainText().serialize(player.openInventory.topInventory.getItem(Outline.RISE)!!.itemMeta.itemName())
        assertEquals("Go up to level 2 again by itself: off", name())
        press(Outline.RISE)
        assertEquals("Go up to level 2 again by itself: on", name())
        drain()
        press(Outline.CONFIRM)
        assertTrue("After that it goes up to level 2 again by itself." in answerWith("The Warehouse gets a new place at "))
        assertEquals(2, colonies.settingIn(row(old.id)!!, "goes_up_to"))
        // Called off, the building is as it was, and there is nothing left to do.
        builds.callOff(colonies.otherPlaceOf(old)!!)
        until("forgotten") { colonies.settingIn(row(old.id)!!, "goes_up_to") == null }
        assertEquals(2, row(old.id)!!.level)
    }
}
