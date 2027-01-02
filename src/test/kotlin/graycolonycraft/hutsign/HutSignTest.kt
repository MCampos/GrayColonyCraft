package graycolonycraft.hutsign

import com.destroystokyo.paper.event.block.BlockDestroyEvent
import graycolonycraft.board.widthOf
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Look
import graycolonycraft.building.blockAt
import graycolonycraft.building.isFree
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.StoreResult
import graycolonycraft.placing.Clickable
import graycolonycraft.protection.ClaimTest
import graycolonycraft.storage.SqliteColonyStorage
import graycolonycraft.work.WHO_WORKS_WHERE
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.block.Sign
import org.bukkit.block.sign.Side
import org.bukkit.event.Event
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockFromToEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.time.Instant
import java.util.UUID

/** The signs beside the doors, through the whole plugin. */
internal class HutSignTest : ClaimTest() {
    private fun colony() = colonies.ownedBy(player.uniqueId)!!

    private fun running() = graycolonycraft.GrayColonyCraftPlugin::class.java.getDeclaredField("running").apply { isAccessible = true }.get(plugin) as List<*>
    private fun of(type: String): Building = colonies.buildingsOf(colony()).single { it.type == type }

    private fun new(type: String, level: Int = 1, look: Look = Look.SOUTH, x: Int = 60, z: Int = -30) =
        Building(UUID.randomUUID(), colony().id, type, level, BlockPosition(world.key.toString(), x, 70, z), look, BuildingState.FINISHED, Instant.now(), "standard")

    private fun Building.at(cell: Cell): Block = world.blockAt(site.at(cell))

    private fun put(building: Building) {
        for ((cell, part) in building.blueprint!!.parts) building.at(cell).setBlockData(server.createBlockData(building.site.blockString(part)), false)
    }

    /** As they stand when the plugin comes to them for the first time. */
    private fun stand(vararg all: Building, before: () -> Unit = {}) {
        for (x in 0..11) for (z in -7..3) world.loadChunk(x, z)
        restart {
            SqliteColonyStorage(file).use { storage -> all.forEach(storage::add) }
            all.forEach(::put)
            before()
        }
        look()
        drain()
    }

    /** Everything is looked at at least once. */
    private fun look(times: Int = 1) = tick(100L * times + 5)

    /** Lets the storage answer. */
    private fun stored(work: ((StoreResult) -> Unit) -> Unit) {
        var result: StoreResult? = null
        work { result = it }
        for (i in 1..1000) if (result == null) {
            Thread.sleep(2)
            tick(1)
        }
        assertEquals(StoreResult.STORED, result)
    }

    private fun signOf(building: Building): Block? =
        building.blueprint!!.signPlaces().map { building.at(it.cell) }.filter { it.hutOfSign() == building.id }.also { assertTrue(it.size <= 1, "$it") }.singleOrNull()

    /** Somebody else works in the Sawmill from now on: who did, and who does. */
    private fun exchange(): Pair<Colonist, Colonist> {
        val who = colonies.workersOf(of("sawmill")).single()
        val other = colonies.colonistsOf(colony()).first { it.id != who.id && colonies.lifeOf(it).job != "builder" }
        assertEquals(null, colonies.send(other, of("sawmill"), who))
        return who to other
    }

    private fun plain(what: Component) = PlainTextComponentSerializer.plainText().serialize(what)

    private fun linesOf(block: Block) = (block.state as Sign).getSide(Side.FRONT).lines().map(::plain).also { lines -> assertTrue(lines.all { widthOf(it) <= 90 }, "$lines") }

    private fun newsOf(building: Building) = Notebook.of(world.getChunkAt(building.corner.x shr 4, building.corner.z shr 4), building.id).news.map { it.words }

    // ---- The page

    private fun open(sign: Block, by: PlayerMock = player): Clickable {
        by.closeInventory()
        assertTrue(use(sign, BlockFace.SOUTH, by = by).isCancelled)
        return pageOf(by)
    }

    private fun pageOf(by: PlayerMock) = by.openInventory.topInventory.holder as Clickable

    private fun pictures(by: PlayerMock = player): List<Pair<Int, ItemStack>> =
        by.openInventory.topInventory.contents.withIndex().mapNotNull { (slot, item) -> item?.let { slot to it } }

    private fun nameOf(item: ItemStack) = plain(item.itemMeta.itemName())
    private fun wordsOf(item: ItemStack) = item.lore().orEmpty().joinToString(" ", transform = ::plain)
    private fun titleOf(by: PlayerMock = player) = plain(by.openInventory.title())

    private fun click(name: String, by: PlayerMock = player) {
        val slot = pictures(by).firstOrNull { (_, item) -> name in nameOf(item) }?.first ?: error("no $name in ${pictures(by).map { nameOf(it.second) }}")
        by.simulateInventoryClick(by.openInventory, ClickType.LEFT, slot)
        tick(1)
    }

    // ---- The sign

    @Test
    fun `a building that stands already gets its sign beside the door`() {
        val mill = new("sawmill", 2, Look.WEST, 90)
        stand(mill)
        val place = mill.blueprint!!.signPlaces().first()
        val sign = signOf(mill)!!
        assertEquals(mill.at(place.cell), sign)
        assertTrue("facing=${mill.look.turnedTo(place.faces).name.lowercase()}" in sign.blockData.asString, sign.blockData.asString)
        val lines = linesOf(sign)
        assertEquals("Sawmill 2", lines[0])
        assertEquals(colonies.workersOf(of("sawmill")).single().name, lines[1])
        assertEquals("Right-click me", lines[3])
        assertTrue(lines[2].isNotBlank())
        // Nothing has happened: it is as it always was.
        assertTrue(newsOf(mill).none { "level" in it || "started" in it || "finished" in it }, "${newsOf(mill)}")
    }

    @Test
    fun `it is written again only when it says something else`() {
        val mill = new("sawmill")
        stand(mill)
        val signs = running().filterIsInstance<HutSigns>().single()
        look(2)
        val written = signs.written
        look(3)
        assertEquals(written, signs.written)
        exchange()
        look()
        assertEquals(written + 1, signs.written)
    }

    @Test
    fun `a sign of a player is never touched, and ours hangs somewhere else`() {
        val mill = new("sawmill")
        val places = mill.blueprint!!.signPlaces()
        val his = mill.at(places.first().cell)
        stand(mill) {
            his.setBlockData(server.createBlockData("minecraft:birch_wall_sign[facing=north]"), false)
            (his.state as Sign).apply { getSide(Side.FRONT).line(0, text("Keep out")) }.update(true, false)
        }
        look(3)
        assertEquals(Material.BIRCH_WALL_SIGN, his.type)
        assertEquals("Keep out", linesOf(his)[0])
        assertEquals(mill.at(places[1].cell), signOf(mill))
        // He can use it as ever.
        assertFalse(use(his, BlockFace.NORTH).isCancelled)
        assertFalse(call(BlockBreakEvent(his, player)).isCancelled)
        // One with a copied mark that hangs elsewhere is his too.
        assertFalse(his.isHutSign())
    }

    @Test
    fun `without a free place the Town Hall says so, and the sign comes when there is one`() {
        val mill = new("sawmill")
        val cells = mill.blueprint!!.signPlaces().map { it.cell }.distinct()
        stand(mill) { cells.forEach { mill.at(it).type = Material.COBWEB } }
        assertEquals(null, signOf(mill))
        assertTrue("No room for a sign outside: Sawmill." in reply("colony info"))
        cells.forEach { assertEquals(Material.COBWEB, mill.at(it).type) }
        mill.at(cells.last()).type = Material.AIR
        look()
        assertEquals(null, signOf(mill))
        tick(1300)
        assertEquals(mill.at(cells.last()), signOf(mill))
        assertFalse("No room for a sign" in reply("colony info"))
    }

    @Test
    fun `it goes before the next level is built and comes back afterwards, and the news tell of it`() {
        stand(new("sawmill"))
        val sign = signOf(of("sawmill"))!!
        assertTrue(sign.isFree())
        stored { colonies.replace(of("sawmill").copy(level = 2, state = BuildingState.UNDER_CONSTRUCTION), it) }
        tick(5)
        assertEquals(Material.AIR, sign.type)
        look(2)
        assertEquals(Material.AIR, sign.type)
        put(of("sawmill"))
        stored { colonies.replace(of("sawmill").copy(state = BuildingState.FINISHED), it) }
        look()
        assertEquals("Sawmill 2", linesOf(signOf(of("sawmill"))!!)[0])
        assertEquals("Upgraded to level 2", newsOf(of("sawmill")).first())
        // Mending is the same.
        stored { colonies.replace(of("sawmill").copy(state = BuildingState.UNDER_REPAIR), it) }
        tick(5)
        assertEquals(null, signOf(of("sawmill")))
        stored { colonies.replace(of("sawmill").copy(state = BuildingState.FINISHED), it) }
        look()
        assertNotNull(signOf(of("sawmill")))
    }

    @Test
    fun `the sign goes with its building`() {
        stand(new("sawmill"))
        val mill = of("sawmill")
        val sign = signOf(mill)!!
        stored { colonies.remove(mill, it) }
        tick(5)
        assertEquals(Material.AIR, sign.type)
        assertEquals(Notebook(), Notebook.of(world.getChunkAt(mill.corner.x shr 4, mill.corner.z shr 4), mill.id))
    }

    @Test
    fun `it says that work pauses as soon as the owner goes`() {
        stand(new("sawmill"))
        player.disconnect()
        assertEquals("Paused", linesOf(signOf(of("sawmill"))!!)[2])
    }

    // ---- The Warehouse

    private fun boxes(house: Building): List<Inventory> = house.blueprint!!.parts.filterValues { it.block == "chest" || it.block == "barrel" }.keys.map { cell ->
        (house.at(cell).getState(false) as Container).let { if (it is Chest) it.blockInventory else it.inventory }
    }

    private fun house(level: Int, style: String = "standard", x: Int = 60) = new("warehouse", level, x = x).copy(style = style, createdAt = Instant.EPOCH.plusSeconds(x.toLong()))

    private fun inAll(house: Building) = boxes(house).flatMap { it.contents.filterNotNull() }.groupBy { it.type }.mapValues { (_, all) -> all.sumOf { it.amount } }

    private fun messages(by: PlayerMock = player) = generateSequence { by.nextComponentMessage() }.map(::plain).toList()

    @Test
    fun `every Warehouse of any size, look and level has a place for a sign`() {
        for (design in graycolonycraft.feature.Features.designs.getValue("warehouse")) assertTrue(design.signPlaces().isNotEmpty(), "${design.style} ${design.level}")
    }

    @Test
    fun `the sign of a Warehouse says how full it is, and is written only when that changes`() {
        val small = house(1)
        val large = house(3, "large_standard", 100)
        stand(small, large)
        val slots = boxes(small).sumOf { it.size }
        assertEquals(listOf("Warehouse #1 1", "0 of $slots used", "$slots free", "Right-click me"), linesOf(signOf(small)!!))
        assertEquals("0 of ${boxes(large).sumOf { it.size }} used", linesOf(signOf(large)!!)[1])
        val signs = running().filterIsInstance<HutSigns>().single()
        look(2)
        val written = signs.written
        look(3)
        assertEquals(written, signs.written)
        for (box in boxes(small)) for (slot in 0 until box.size) box.setItem(slot, ItemStack.of(Material.STONE))
        repeat(4) { boxes(small).first().setItem(it, null) }
        look()
        assertEquals(written + 1, signs.written)
        assertEquals(listOf("${slots - 4} of $slots used", "Only 4 free"), linesOf(signOf(small)!!).subList(1, 3))
        repeat(4) { boxes(small).first().setItem(it, ItemStack.of(Material.STONE)) }
        look()
        assertEquals("Full", linesOf(signOf(small)!!)[2])
        // Nobody works there, so nothing of it pauses.
        player.disconnect()
        assertEquals("Full", linesOf(signOf(small)!!)[2])
    }

    @Test
    fun `the sign of a Warehouse is gone before a builder takes a block of it, and comes back when he is done`() {
        val one = house(1)
        stand(one)
        for (state in BuildingState.entries - BuildingState.FINISHED) {
            assertTrue(signOf(one) != null, "$state")
            stored { colonies.replace(one.copy(state = state), it) }
            tick(5)
            assertTrue(one.blueprint!!.signPlaces().none { one.at(it.cell).isHutSign() }, "$state")
            stored { colonies.replace(one, it) }
            look()
        }
        assertTrue(signOf(one) != null)
    }

    @Test
    fun `a Warehouse that moves has no sign at the old place, and one at the new place when it is finished there`() {
        val old = house(1)
        stand(old)
        assertTrue(signOf(old) != null)
        val new = house(1, x = 100).copy(replaces = old.id, state = BuildingState.UNDER_CONSTRUCTION)
        put(new)
        stored { colonies.add(new, it) }
        look()
        // Until all is there it is in use where it was.
        assertTrue(signOf(old) != null)
        assertTrue(new.blueprint!!.signPlaces().none { new.at(it.cell).isHutSign() })
        stored { colonies.replace(new.copy(state = BuildingState.FINISHED), it) }
        for (i in 1..1000) if (colonies.buildingsOf(colony()).single { it.id == old.id }.corner != new.corner) {
            Thread.sleep(2)
            tick(5)
        }
        look()
        val now = colonies.buildingsOf(colony()).single { it.id == old.id }
        assertEquals(new.corner, now.corner)
        assertTrue(signOf(now) != null)
        assertTrue(old.blueprint!!.signPlaces().none { old.at(it.cell).isHutSign() })
    }

    @Test
    fun `the page of a Warehouse shows each group, and sorting only from level 3 on`() {
        val one = house(2)
        stand(one)
        boxes(one)[0].addItem(ItemStack.of(Material.OAK_LOG, 64), ItemStack.of(Material.STICK, 3), ItemStack.of(Material.BREAD, 5))
        open(signOf(one)!!)
        fun words(name: String) = pictures().first { (_, item) -> nameOf(item) == name }.second.let(::wordsOf)
        assertEquals("67 items in 2 slots", words("Wood"))
        assertEquals("5 items in 1 slot", words("Food and farm"))
        assertEquals("Nothing", words("Tools and armor"))
        assertTrue(pictures().any { (_, item) -> nameOf(item) == "3 of ${boxes(one).sumOf { it.size }} slots used" })
        assertEquals("Works from level 3 on.", words("Sort the chests"))
        assertTrue(pictures().none { (_, item) -> "Nobody works" in nameOf(item) })
        // Nothing falls out of its row.
        assertTrue(pictures().count { it.first < 9 } == 8, "${pictures().map { it.first to nameOf(it.second) }}")
        val before = boxes(one).map { it.contents.toList() }
        click("Sort the chests")
        tick(20)
        click("Sort the chests")
        assertEquals(before, boxes(one).map { it.contents.toList() })
    }

    @Test
    fun `two clicks of the owner sort one Warehouse, and not while a chest is open or somebody builds there`() {
        val one = house(3, "large_standard")
        val two = house(3, x = 100)
        stand(one, two)
        for (house in listOf(one, two)) boxes(house).forEachIndexed { i, box -> box.setItem(i % 27, ItemStack.of(if (i % 2 == 0) Material.COBBLESTONE else Material.OAK_LOG, 10)) }
        val (all, other) = inAll(one) to boxes(two).map { it.contents.toList() }
        val before = boxes(one).map { it.contents.toList() }
        fun now() = boxes(one).map { it.contents.toList() }
        // A stranger only looks.
        open(signOf(one)!!, stranger)
        repeat(2) {
            click("Sort the chests", stranger)
            tick(20)
        }
        assertEquals(before, now())
        // Somebody has the other half of a double chest open.
        stranger.openInventory(boxes(one).last())
        open(signOf(one)!!)
        messages()
        repeat(2) {
            click("Sort the chests")
            tick(20)
        }
        assertEquals(before, now())
        assertTrue(messages().all { it == "Somebody has a chest of the Warehouse #1 open." })
        stranger.closeInventory()
        click("Sort the chests")
        // A double click is no second one.
        click("Sort the chests")
        assertEquals(before, now())
        tick(20)
        stored { colonies.replace(one.copy(state = BuildingState.UNDER_REPAIR), it) }
        click("Sort the chests")
        assertEquals(before, now())
        stored { colonies.replace(one, it) }
        messages()
        click("Sort the chests")
        tick(20)
        click("Sort the chests")
        assertTrue(messages().single().startsWith("The Warehouse #1 is sorted. "))
        assertEquals(all, inAll(one))
        assertEquals(other, boxes(two).map { it.contents.toList() })
        assertTrue(boxes(one).none { box -> box.contains(Material.COBBLESTONE) && box.contains(Material.OAK_LOG) })
    }

    @Test
    fun `a Warehouse of which a part is not loaded is not sorted, and its sign stays as it was`() {
        val one = house(3, "large_standard")
        stand(one)
        boxes(one).last().addItem(ItemStack.of(Material.STONE, 5))
        look()
        val lines = linesOf(signOf(one)!!)
        open(signOf(one)!!)
        click("Sort the chests")
        tick(20)
        val signChunk = signOf(one)!!.chunk
        val corner = one.site.at(Cell(0, 0, 0))
        val away = one.blueprint!!.parts.keys.map { one.site.at(it) }.map { (it.x shr 4) to (it.z shr 4) }.distinct()
            .first { it != signChunk.x to signChunk.z && it != (corner.x shr 4) to (corner.z shr 4) }
        world.unloadChunk(away.first, away.second)
        messages()
        click("Sort the chests")
        assertEquals(listOf("Not all of the Warehouse is loaded. Go nearer to it."), messages())
        look()
        assertEquals(lines, linesOf(world.getBlockAt(signOf(one)!!.location)))
        assertFalse(world.isChunkLoaded(away.first, away.second))
    }

    // ---- The news

    @Test
    fun `the news outlive a restart, and a broken entry harms nothing`() {
        stand(new("sawmill"))
        val mill = of("sawmill")
        stored { colonies.teach(mill, "minecraft:oak_fence", it) }
        look()
        assertEquals("Recipe taught: oak fence", newsOf(mill).first())
        val before = newsOf(mill)
        restart()
        look(2)
        assertEquals(before, newsOf(mill).takeLast(before.size))
        val data = world.getChunkAt(mill.corner.x shr 4, mill.corner.z shr 4).persistentDataContainer
        val key = data.keys.single { it.key == "hut_${mill.id}" }
        data.set(key, org.bukkit.persistence.PersistentDataType.STRING, "sign;a;b\nlevel;x\nnews;1;1;Old\nnews;;")
        look()
        assertEquals(listOf("Old"), newsOf(mill))
        assertNotNull(signOf(mill))
        data.set(key, org.bukkit.persistence.PersistentDataType.INTEGER, 5)
        look()
        assertNotNull(signOf(mill))
    }

    @Test
    fun `who comes and who goes is in the news`() {
        stand(new("sawmill"))
        val (who, other) = exchange()
        look()
        assertEquals(setOf("${who.name} stopped working here", "${other.name} started working here"), newsOf(of("sawmill")).take(2).toSet())
    }

    @Test
    fun `damage and that it was mended are told once each`() {
        stand(new("sawmill"))
        val mill = of("sawmill")
        val roof = mill.blueprint!!.steps.last().cell
        val data = mill.at(roof).blockData
        mill.at(roof).setType(Material.AIR, false)
        tick(1300)
        assertEquals("The Sawmill is damaged: 1 block is missing", newsOf(mill).first())
        mill.at(roof).setBlockData(data, false)
        tick(1300)
        assertEquals("The damage was repaired", newsOf(mill).first())
        assertEquals(1, newsOf(mill).count { "damaged" in it })
    }

    @Test
    fun `a second building of a kind gives both a number, and that is no news`() {
        val first = new("sawmill")
        stand(first)
        first.at(first.blueprint!!.steps.last().cell).setType(Material.AIR, false)
        tick(1300)
        val news = newsOf(first)
        assertEquals("The Sawmill is damaged: 1 block is missing", news.first())
        assertEquals("Sawmill 1", linesOf(signOf(first)!!).first())
        val second = new("sawmill", z = -80).copy(createdAt = first.createdAt.plusSeconds(5))
        for (x in 0..11) for (z in -14..-4) world.loadChunk(x, z)
        put(second)
        stored { colonies.add(second, it) }
        tick(1300)
        assertEquals(news, newsOf(first).filterNot { "working here" in it })
        assertEquals(listOf("Sawmill #1 1", "Sawmill #2 1"), listOf(first, second).map { linesOf(signOf(it)!!).first() })
        open(signOf(second)!!)
        assertEquals("Sawmill #2", titleOf())
        assertTrue(pictures().any { (_, item) -> nameOf(item) == "Sawmill #2: recipes" }, "${pictures().map { nameOf(it.second) }}")
    }

    // ---- The hand of a player

    @Test
    fun `the page shows the worker, the recipes and the news, and leads on`() {
        stand(new("sawmill"))
        val mill = of("sawmill")
        val who = colonies.workersOf(mill).single()
        open(signOf(mill)!!)
        assertEquals("Sawmill", titleOf())
        assertEquals("Sawmill, level 1", nameOf(pictures().first().second))
        assertTrue(pictures().any { (_, item) -> nameOf(item) == "No news yet" || nameOf(item) == "Just now" }, "${pictures().map { nameOf(it.second) }}")
        click(who.name)
        assertEquals(who.name, titleOf())
        // Taught at the sign.
        open(signOf(mill)!!)
        click("Sawmill: recipes")
        assertEquals("Sawmill: recipes", titleOf())
        click("Stick")
        for (i in 1..1000) if (colonies.taughtIn(mill).isEmpty()) {
            Thread.sleep(2)
            tick(1)
        }
        assertEquals(setOf("minecraft:stick"), colonies.taughtIn(mill))
        look()
        open(signOf(mill)!!)
        assertTrue(pictures().any { (_, item) -> wordsOf(item) == "Recipe taught: stick" })
    }

    @Test
    fun `the page of a Guard Tower gives the orders, the news tell them, and a place to hold outlives a restart`() {
        stand(new("guard_tower"))
        open(signOf(of("guard_tower"))!!)
        assertEquals(listOf("Patrol (now)", "Hold", "Follow me"), pictures().map { nameOf(it.second) }.filter { name -> listOf("Patrol", "Hold", "Follow me").any(name::startsWith) })
        val stranger = server.addPlayer()
        open(signOf(of("guard_tower"))!!, stranger)
        click("Hold", stranger)
        assertTrue(messages(stranger).none { "Right-click" in it })
        click("Hold")
        tick(2)
        assertTrue(player.openInventory.topInventory == null || player.openInventory.topInventory.holder !is Clickable)
        val corner = of("guard_tower").corner
        val at = corner.copy(x = corner.x + 4, z = corner.z + 12)
        for (x in corner.x - 12..corner.x + 12) for (z in corner.z + 1..corner.z + 16) world.getBlockAt(x, at.y - 1, z).type = Material.GRASS_BLOCK
        val ground = world.blockAt(at.copy(y = at.y - 1))
        assertTrue(use(ground, BlockFace.UP).isCancelled)
        for (i in 1..1000) if (newsOf(of("guard_tower")).isEmpty()) {
            Thread.sleep(2)
            tick(1)
        }
        assertEquals(at, colonies.holdOf(of("guard_tower"))) { "${messages()}" }
        val news = "Order: hold at ${at.x}, ${at.y}, ${at.z}"
        assertEquals(news, newsOf(of("guard_tower")).first())
        restart()
        assertEquals(at, colonies.holdOf(of("guard_tower"))) { "${messages()}" }
        open(signOf(of("guard_tower"))!!)
        assertTrue(pictures().any { nameOf(it.second) == "Hold (now)" })
        click("Patrol")
        for (i in 1..1000) if (colonies.holdOf(of("guard_tower")) != null || newsOf(of("guard_tower")).first() == news) {
            Thread.sleep(2)
            tick(1)
        }
        assertNull(colonies.holdOf(of("guard_tower")))
        assertEquals("Order: patrol", newsOf(of("guard_tower")).first())
    }

    @Test
    fun `an empty post leads to the page on which somebody is chosen`() {
        // More work than people.
        val all = listOf("sawmill", "smeltery", "stonemasons_hut", "blacksmiths_hut", "cookhouse").mapIndexed { i, type -> new(type, 1, Look.SOUTH, 40 + 25 * i, -40) }
        stand(*all.toTypedArray())
        val empty = all.first { colonies.workersOf(it).isEmpty() }
        assertEquals(listOf("Nobody is here", "Needs a worker"), linesOf(signOf(empty)!!).subList(1, 3))
        open(signOf(empty)!!)
        click("Nobody works here")
        assertEquals(WHO_WORKS_WHERE, titleOf())
    }

    @Test
    fun `a stranger reads the page and changes nothing, there or beside it`() {
        stand(new("sawmill"))
        val mill = of("sawmill")
        val sign = signOf(mill)!!
        stranger.inventory.setItemInMainHand(ItemStack.of(Material.STONE))
        val page = open(sign, stranger)
        assertEquals("Sawmill", titleOf(stranger))
        click("Sawmill: recipes", stranger)
        assertEquals(page, pageOf(stranger))
        stranger.closeInventory()
        // Nor does what he has in the hand go anywhere.
        assertEquals(Event.Result.DENY, use(sign, BlockFace.SOUTH, by = stranger).useItemInHand())
        stranger.closeInventory()
        stranger.isSneaking = true
        assertEquals(Event.Result.DENY, use(sign, BlockFace.SOUTH, by = stranger).useItemInHand())
        stranger.isSneaking = false
        assertTrue((stranger.openInventory.topInventory as Inventory?)?.holder !is Clickable)
        refused(BlockBreakEvent(sign, stranger))
        refused(SignChangeEvent(sign, stranger, List(4) { text("mine") }, Side.FRONT))
        val beside = sign.getRelative(BlockFace.UP)
        refused(BlockPlaceEvent(beside, beside.state, sign, ItemStack.of(Material.STONE), stranger, true, EquipmentSlot.HAND))
        for ((cell, part) in mill.blueprint!!.parts) {
            val block = mill.at(cell)
            if (part.block.endsWith("chest") || part.block == "barrel" || part.block == "crafting_table") {
                assertEquals(Event.Result.DENY, use(block, BlockFace.UP, by = stranger).useInteractedBlock(), part.block)
            }
            if (block.type.isSolid) refused(BlockBreakEvent(block, stranger))
        }
        // A sign of the owner is not ours: it stays shut.
        val other = mill.blueprint!!.signPlaces().map { mill.at(it.cell) }.first { it.isEmpty }
        other.type = Material.OAK_WALL_SIGN
        assertEquals(Event.Result.DENY, use(other, BlockFace.SOUTH, by = stranger).useInteractedBlock())
    }

    @Test
    fun `a stranger who strikes it reads once why it stays, and so does the owner who breaks it`() {
        stand(new("sawmill"), new("sawmill", x = 90))
        val sign = signOf(colonies.buildingsOf(colony()).first { it.type == "sawmill" })!!
        fun strike(by: PlayerMock) = call(PlayerInteractEvent(by, Action.LEFT_CLICK_BLOCK, null, sign, BlockFace.SOUTH, EquipmentSlot.HAND))
        fun read(by: PlayerMock) = generateSequence { by.nextComponentMessage() }.map(::plain).toList()
        read(stranger)
        val why = "This sign belongs to the Sawmill #1 and cannot be broken."
        repeat(3) { assertTrue(strike(stranger).isCancelled) }
        assertEquals(listOf(why), read(stranger))
        tick(100)
        strike(stranger)
        assertEquals(listOf(why), read(stranger))
        read(player)
        strike(player)
        assertEquals(emptyList<String>(), read(player))
        refused(BlockBreakEvent(sign, player))
        assertEquals(listOf(why), read(player))
    }

    @Test
    fun `nobody breaks it, and when its wall goes it leaves nothing and hangs elsewhere`() {
        stand(new("sawmill"))
        val mill = of("sawmill")
        val sign = signOf(mill)!!
        refused(BlockBreakEvent(sign, player))
        refused(SignChangeEvent(sign, player, List(4) { text("mine") }, Side.FRONT))
        refused(BlockBurnEvent(sign, null))
        refused(BlockFromToEvent(sign.getRelative(BlockFace.UP), sign))
        val place = mill.blueprint!!.signPlaces().first()
        val wall = mill.at(place.wall)
        allowed(BlockBreakEvent(wall, player))
        val falls = BlockDestroyEvent(sign, Material.AIR.createBlockData(), sign.blockData, 0, true)
        server.pluginManager.callEvent(falls)
        assertFalse(falls.willDrop())
        assertFalse(falls.isCancelled)
        wall.setType(Material.AIR, false)
        sign.setType(Material.AIR, false)
        look()
        val new = signOf(mill)!!
        assertTrue(new != sign)
    }

    @Test
    fun `every kind of building with workers gets one`() {
        val types = graycolonycraft.feature.Features.workplaces.keys.filter { Blueprints.all[it] != null }
        for (group in types.chunked(4)) {
            val all = group.mapIndexed { i, type -> new(type, 1, Look.entries[i], 40 + 35 * i, -40) }
            stand(*all.toTypedArray()) {}
            for (one in all) {
                val lines = linesOf(signOf(one) ?: error("no sign at ${one.type}"))
                assertTrue(lines.none { it.isBlank() } && "Click for more" !in lines, "$lines")
                open(signOf(one)!!)
                assertTrue(pictures().size >= 3, one.type)
            }
            for (one in all) stored { colonies.remove(one, it) }
        }
    }

    // ---- What is kept in store

    private fun clickOwn(slot: Int, by: PlayerMock = player, how: ClickType = ClickType.LEFT) {
        val view = by.openInventory
        // Below the menu come the three rows of the inventory, then the bar.
        assertTrue(by.simulateInventoryClick(view, how, view.topInventory.size + if (slot < 9) 27 + slot else slot - 9).isCancelled)
        tick(1)
    }

    private fun kept() = colonies.minimumStockOf(colony())

    private fun untilStored(list: Map<String, Int>) {
        for (i in 1..1000) if (SqliteColonyStorage(file).use { it.loadMinimumStock()[colony().id].orEmpty() } != list) {
            Thread.sleep(5)
            tick(1)
        }
        assertEquals(list, kept())
    }

    @Test
    fun `the owner keeps items in store with clicks in his own inventory, and nothing is taken from him`() {
        val one = house(1)
        stand(one)
        boxes(one)[0].addItem(ItemStack.of(Material.OAK_LOG, 30))
        player.inventory.setItem(9, ItemStack.of(Material.OAK_LOG, 7))
        player.inventory.setItem(10, ItemStack.of(Material.IRON_PICKAXE))
        player.inventory.setItem(11, ItemStack.of(Material.STONE).apply { editMeta { it.displayName(text("mine")) } })
        player.inventory.setItem(0, ItemStack.of(Material.WHITE_BED))
        val mine = player.inventory.contents.map { it?.clone() }
        open(signOf(one)!!)
        // Such a click counts on the page that asks for it, and nowhere else.
        clickOwn(9)
        assertEquals(emptyMap<String, Int>(), kept())
        click("Keep in store")
        assertEquals("Keep in store", titleOf())
        messages()
        clickOwn(10)
        clickOwn(11)
        clickOwn(12)
        assertEquals(2, messages().size)
        assertEquals(emptyMap<String, Int>(), kept())
        clickOwn(9)
        assertEquals(mapOf("minecraft:oak_log" to 16), kept())
        click("64 more")
        click("1 less")
        assertEquals(mapOf("minecraft:oak_log" to 79), kept())
        click("Back to the list")
        clickOwn(0)
        click("Back to the list")
        val logs = pictures().first { (_, item) -> nameOf(item) == "Oak log" }.second
        assertEquals("Keep: 79 In store now: 30 Click to change the number", wordsOf(logs))
        untilStored(mapOf("minecraft:oak_log" to 79, "minecraft:white_bed" to 1))
        click("White bed")
        click("64 less")
        assertEquals(mapOf("minecraft:oak_log" to 79), kept())
        assertTrue(pictures().any { (_, item) -> nameOf(item) == "1 of 27 kinds" })
        assertEquals(mine, player.inventory.contents.toList())
    }

    @Test
    fun `no kind of click or drag on that page moves anything or changes the list by mistake`() {
        val one = house(1)
        stand(one)
        player.inventory.setItem(9, ItemStack.of(Material.OAK_LOG, 7))
        player.inventory.setItem(3, ItemStack.of(Material.STICK, 5))
        open(signOf(one)!!)
        click("Keep in store")
        val view = player.openInventory
        fun both() = listOf(view.topInventory, player.inventory).map { all -> all.contents.map { it?.clone() } }
        val before = both()
        for (how in ClickType.entries - setOf(ClickType.CREATIVE, ClickType.LEFT, ClickType.RIGHT)) {
            for (slot in listOf(9, 3)) clickOwn(slot, how = how)
            for (slot in 0 until view.topInventory.size) assertTrue(player.simulateInventoryClick(view, how, slot).isCancelled)
            tick(1)
        }
        val drag = InventoryDragEvent(view, null, ItemStack.of(Material.DIRT), false, mapOf(view.topInventory.size + 3 to ItemStack.of(Material.DIRT)))
        server.pluginManager.callEvent(drag)
        assertTrue(drag.isCancelled)
        assertEquals(before, both())
        assertEquals(emptyMap<String, Int>(), kept())
    }

    @Test
    fun `others only look, a 28th kind is refused, and both Warehouses show one list`() {
        val one = house(1)
        val two = house(1, x = 100)
        stand(one, two, before = {})
        val kinds = Material.entries.filter { !it.isLegacy && it.isItem && it.maxDurability <= 0 && !it.isAir }.take(28)
        for (type in kinds.take(27)) stored { colonies.keepInStore(colony(), type.key.toString(), 5, it) }
        player.inventory.setItem(9, ItemStack.of(kinds.last()))
        stranger.inventory.setItem(9, ItemStack.of(kinds.last()))
        open(signOf(two)!!)
        click("Keep in store")
        assertEquals(28, pictures().size)
        messages()
        clickOwn(9)
        assertEquals(listOf("The list is full: 27 kinds of items. Take one off first."), messages())
        assertEquals(27, kept().size)
        open(signOf(one)!!, stranger)
        click("Keep in store", stranger)
        clickOwn(9, stranger)
        assertEquals(27, kept().size)
        // The page of somebody else, open before both of them.
        stranger.closeInventory()
        open(signOf(one)!!)
        click("Keep in store")
        stranger.openInventory(player.openInventory.topInventory)
        clickOwn(9, stranger)
        assertEquals(27, kept().size)
    }

    @Test
    fun `what the store lacks is no matter for the sign of the Warehouse`() {
        val one = house(1)
        stand(one)
        val lines = linesOf(signOf(one)!!)
        stored { colonies.keepInStore(colony(), "minecraft:diamond", 5, it) }
        look(3)
        assertEquals(lines, linesOf(signOf(one)!!))
        open(signOf(one)!!)
        assertTrue(pictures().none { (_, item) -> "Missing" in nameOf(item) })
        assertTrue(messages().none { "iamond" in it })
    }
}
