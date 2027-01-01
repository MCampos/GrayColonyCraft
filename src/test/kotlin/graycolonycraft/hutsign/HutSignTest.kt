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
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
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
    fun `a building that stands already gets its sign beside the door, and the Warehouse none`() {
        val mill = new("sawmill", 2, Look.WEST, 90)
        val store = new("warehouse", 1, Look.SOUTH, 40)
        stand(mill, store)
        val place = mill.blueprint!!.signPlaces().first()
        val sign = signOf(mill)!!
        assertEquals(mill.at(place.cell), sign)
        assertTrue("facing=${mill.look.turnedTo(place.faces).name.lowercase()}" in sign.blockData.asString, sign.blockData.asString)
        val lines = linesOf(sign)
        assertEquals("Sawmill 2", lines[0])
        assertEquals(colonies.workersOf(of("sawmill")).single().name, lines[1])
        assertEquals("Right-click me", lines[3])
        assertTrue(lines[2].isNotBlank())
        val end = store.site.at(Cell(store.blueprint!!.width, 6, store.blueprint!!.depth))
        for (x in minOf(store.corner.x, end.x) - 1..maxOf(store.corner.x, end.x) + 1) for (y in 70..76) for (z in minOf(store.corner.z, end.z) - 1..maxOf(store.corner.z, end.z) + 1) {
            assertFalse(world.getBlockAt(x, y, z).isHutSign())
        }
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
}
