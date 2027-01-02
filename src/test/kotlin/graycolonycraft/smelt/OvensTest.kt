package graycolonycraft.smelt

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Hands
import graycolonycraft.building.Look
import graycolonycraft.colony.BlockPosition
import graycolonycraft.cook.COOKHOUSE
import graycolonycraft.cook.COOKS
import graycolonycraft.cook.CookTest
import graycolonycraft.cook.OvenMarks
import graycolonycraft.feature.Request
import graycolonycraft.fuel.Fuel
import org.bukkit.Material
import org.bukkit.block.Furnace
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.inventory.FurnaceInventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import java.time.Instant
import java.util.UUID

/** The ovens of a Smeltery of level 3: two furnaces and a blast furnace. No fire burns in this world: [burn] does what the game would do. */
internal class OvensTest {
    private lateinit var server: ServerMock
    private lateinit var world: CookTest.LiveWorld
    private lateinit var hut: Building
    private val hands = Hands()
    private lateinit var ovens: Ovens
    private var now = 0
    private lateinit var places: List<BlockPosition>
    private val furnace get() = places[0]
    private val blast get() = places.last()

    @BeforeEach
    fun start() {
        server = MockBukkit.mock()
        MockBukkit.load(GrayColonyCraftPlugin::class.java)
        OvenMarks.trades += SMELTS
        world = CookTest.LiveWorld().also(server::addWorld)
        for (x in -1..2) for (z in -1..2) world.loadChunk(x, z)
        hut = Building(UUID.randomUUID(), UUID.randomUUID(), "smeltery", 3, BlockPosition(world.key.toString(), 0, 5, 0), Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        val parts = hut.design!!.parts.filterValues { it.block == "furnace" || it.block == "blast_furnace" }
        for ((cell, part) in parts) block(hut.site.at(cell)).type = Material.matchMaterial(part.block)!!
        places = parts.entries.sortedBy { it.value.block == "blast_furnace" }.map { hut.site.at(it.key) }
        assertEquals(listOf(Material.FURNACE, Material.FURNACE, Material.BLAST_FURNACE), places.map { block(it).type })
        ovens = newOvens()
    }

    @AfterEach
    fun stop() {
        OvenMarks.trades -= SMELTS
        MockBukkit.unmock()
    }

    /** What may burn, and for charcoal the same unless a test says something else. */
    private var may = listOf(Material.COAL, Material.CHARCOAL)
    private fun newOvens() = Ovens(hands, { hut }, { now }) { Fuel.all.filter { it.type in may } }

    /** So much is fetched to be burnt. */
    private fun fuel(type: Material, count: Int) {
        hands.add(type, count)
        ovens.hasToBurn(type, count)
    }

    private fun block(at: BlockPosition) = world.getBlockAt(at.x, at.y, at.z)
    private fun inside(at: BlockPosition): FurnaceInventory = (block(at).getState(false) as Furnace).inventory
    private fun seen(at: BlockPosition) = ovens.look(world).ovens.find { it.place == at }
    private fun ItemStack?.count() = this?.takeUnless { it.isEmpty }?.amount ?: 0

    /** [count] things get done, and the coal for them is gone. */
    private fun burn(at: BlockPosition, count: Int) = inside(at).run {
        val raw = smelting!!
        result = ItemStack.of(SMELTS.makes.getValue(raw.type), result.count() + count)
        smelting = if (raw.amount > count) raw.asQuantity(raw.amount - count) else null
        fuel = null
    }

    @Test
    fun `raw iron and its coal go in, the ingots come out, and nothing is lost or doubled`() {
        hands.add(Material.RAW_IRON, 20)
        fuel(Material.COAL, 5)
        assertEquals(Fire.EMPTY, seen(blast)!!.fire)
        assertEquals(17, ovens.load(world, blast, Material.RAW_IRON, 17))
        assertEquals(mapOf(Material.RAW_IRON to 3, Material.COAL to 2), hands.contents)
        assertEquals(17 to 3, inside(blast).smelting.count() to inside(blast).fuel.count())
        assertEquals(listOf(Fire.BURNS, Material.IRON_INGOT, 17), seen(blast)!!.run { listOf(fire, product, count) })
        // It is in use now.
        assertEquals(0, ovens.load(world, blast, Material.RAW_IRON, 3))
        ovens.empty(world, blast, alsoRaw = true)
        assertEquals(3, hands.count(Material.RAW_IRON))
        burn(blast, 17)
        assertEquals(Fire.DONE to 17, seen(blast)!!.run { fire to count })
        ovens.empty(world, blast)
        ovens.empty(world, blast)
        assertEquals(mapOf(Material.RAW_IRON to 3, Material.COAL to 2, Material.IRON_INGOT to 17), hands.contents)
        val after = ovens.look(world)
        assertEquals(emptyMap<Material, Int>(), after.gone)
        assertTrue(after.ovens.all { it.mayLoad })
    }

    @Test
    fun `no more goes in than there is coal for, and no coal means nothing`() {
        hands.add(Material.SAND, 30)
        assertEquals(0, ovens.load(world, furnace, Material.SAND, 30))
        fuel(Material.CHARCOAL, 2)
        assertEquals(16, ovens.load(world, furnace, Material.SAND, 30))
        assertEquals(mapOf(Material.SAND to 14), hands.contents)
        assertEquals(Material.CHARCOAL, inside(furnace).fuel!!.type)
    }

    /** An empty oven of the smelter in which charcoal is left. */
    private fun leavesCharcoal() {
        hands.add(Material.SAND, 8)
        fuel(Material.CHARCOAL, 1)
        ovens.load(world, furnace, Material.SAND, 8)
        burn(furnace, 8)
        inside(furnace).fuel = ItemStack.of(Material.CHARCOAL, 2)
        ovens.empty(world, furnace)
        hands.take(Material.GLASS, 8)
    }

    @Test
    fun `charcoal burns for charcoal, but what has just been made does not`() {
        leavesCharcoal()
        hands.add(Material.OAK_LOG, 32)
        hands.add(Material.CHARCOAL, 5)
        assertEquals(0, ovens.load(world, places[1], Material.OAK_LOG, 16), "nothing was fetched to be burnt")
        assertEquals(16, ovens.load(world, furnace, Material.OAK_LOG, 16), "but there is some in this one")
        assertEquals(2 to 5, inside(furnace).fuel.count() to hands.count(Material.CHARCOAL))
        fuel(Material.CHARCOAL, 2)
        assertEquals(16, ovens.load(world, places[1], Material.OAK_LOG, 16))
        assertEquals(2 to 5, inside(places[1]).fuel.count() to hands.count(Material.CHARCOAL))
        assertEquals(0, ovens.toBurn(Material.CHARCOAL))
        // Nor in a cold one.
        inside(furnace).fuel = null
        assertFalse(ovens.light(world, furnace))
        assertEquals(mapOf(Material.CHARCOAL to 5), hands.contents)
    }

    @Test
    fun `logs that burn and logs that become charcoal are counted apart`() {
        may = listOf(Material.OAK_LOG)
        hands.add(Material.OAK_LOG, 6)
        fuel(Material.OAK_LOG, 4)
        assertEquals(6, ovens.load(world, furnace, Material.OAK_LOG, 20))
        assertEquals(6 to 4, inside(furnace).run { smelting.count() to fuel.count() })
        assertTrue(hands.isEmpty)
    }

    @Test
    fun `fuel that is too little, or may not burn any more, makes room for another and comes into the hands`() {
        may = listOf(Material.COAL, Material.STICK)
        for (left in listOf(Material.STICK, Material.OAK_PLANKS)) {
            hands.add(Material.SAND, 8)
            fuel(Material.COAL, 1)
            ovens.load(world, furnace, Material.SAND, 8)
            burn(furnace, 8)
            inside(furnace).fuel = ItemStack.of(left, 1)
            ovens.empty(world, furnace)
            hands.take(Material.GLASS, 8)
            hands.add(Material.SAND, 8)
            assertEquals(0, ovens.load(world, furnace, Material.SAND, 8), "$left")
            fuel(Material.COAL, 1)
            assertEquals(8, ovens.load(world, furnace, Material.SAND, 8), "$left")
            assertEquals(ItemStack.of(Material.COAL, 1), inside(furnace).fuel)
            assertEquals(mapOf(left to 1), hands.contents)
            burn(furnace, 8)
            ovens.empty(world, furnace)
            hands.take(Material.GLASS, 8)
            hands.take(left, 1)
        }
    }

    @Test
    fun `of what burns for a short time only whole things go in, and no more than fits`() {
        may = listOf(Material.STICK, Material.BAMBOO)
        hands.add(Material.SAND, 40)
        fuel(Material.STICK, 5)
        assertEquals(2, ovens.load(world, furnace, Material.SAND, 40))
        assertEquals(4 to 1, inside(furnace).fuel.count() to hands.count(Material.STICK))
        hands.take(Material.STICK, 1)
        fuel(Material.BAMBOO, 100)
        assertEquals(16, ovens.load(world, places[1], Material.SAND, 38))
        assertEquals(64 to 36, inside(places[1]).fuel.count() to hands.count(Material.BAMBOO))
    }

    @Test
    fun `the bucket of the lava comes back, and a bucket that somebody else has put in stays his`() {
        may = listOf(Material.LAVA_BUCKET)
        hands.add(Material.SAND, 20)
        fuel(Material.LAVA_BUCKET, 1)
        assertEquals(10, ovens.load(world, furnace, Material.SAND, 10))
        burn(furnace, 10)
        inside(furnace).fuel = ItemStack.of(Material.BUCKET)
        assertEquals(Fire.DONE, seen(furnace)!!.fire)
        ovens.empty(world, furnace)
        assertEquals(mapOf(Material.SAND to 10, Material.GLASS to 10, Material.BUCKET to 1), hands.contents)
        assertNull(inside(furnace).fuel?.takeUnless { it.isEmpty })
        // It is no longer marked.
        inside(furnace).fuel = ItemStack.of(Material.BUCKET)
        assertNull(seen(furnace))
        inside(furnace).fuel = null
        // And when somebody exchanges it, also by a hopper.
        fuel(Material.LAVA_BUCKET, 1)
        ovens.load(world, furnace, Material.SAND, 10)
        server.pluginManager.callEvent(InventoryMoveItemEvent(server.createInventory(null, 9), ItemStack.of(Material.LAVA_BUCKET), inside(furnace), true))
        burn(furnace, 10)
        inside(furnace).fuel = ItemStack.of(Material.BUCKET)
        ovens.empty(world, furnace)
        assertEquals(1, hands.count(Material.BUCKET))
        assertEquals(1, inside(furnace).fuel.count())
    }

    @Test
    fun `charcoal that is left in an oven burns for all else`() {
        leavesCharcoal()
        hands.add(Material.SAND, 16)
        assertEquals(16, ovens.load(world, furnace, Material.SAND, 16))
        assertEquals(2 to 0, inside(furnace).fuel.count() to hands.count(Material.CHARCOAL))
    }

    @Test
    fun `coal that is left in an oven counts`() {
        hands.add(Material.RAW_IRON, 24)
        fuel(Material.COAL, 4)
        ovens.load(world, furnace, Material.RAW_IRON, 8)
        burn(furnace, 8)
        inside(furnace).fuel = ItemStack.of(Material.COAL, 1)
        ovens.empty(world, furnace)
        assertEquals(16, ovens.load(world, furnace, Material.RAW_IRON, 16))
        assertEquals(2 to 2, inside(furnace).fuel.count() to hands.count(Material.COAL))
    }

    @Test
    fun `a blast furnace gets iron only, and iron goes there first`() {
        hands.add(Material.SAND, 8)
        fuel(Material.COAL, 8)
        assertEquals(0, ovens.load(world, blast, Material.SAND, 8))
        val all = ovens.look(world)
        assertEquals(blast, all.freeFor(Material.RAW_IRON).first().place)
        assertEquals(3, all.freeFor(Material.RAW_IRON).size)
        assertEquals(places.dropLast(1).toSet(), all.freeFor(Material.SAND).map { it.place }.toSet())
        // Nothing that it does not smelt.
        hands.add(Material.RAW_GOLD, 8)
        assertEquals(0, ovens.load(world, furnace, Material.RAW_GOLD, 8))
    }

    @Test
    fun `a cold oven gets coal again, or gives back what is raw`() {
        hands.add(Material.COBBLESTONE, 16)
        fuel(Material.COAL, 2)
        ovens.load(world, furnace, Material.COBBLESTONE, 16)
        burn(furnace, 6)
        assertEquals(Fire.COLD to 16, seen(furnace)!!.run { fire to count })
        assertFalse(ovens.light(world, furnace), "there is none in the hands")
        fuel(Material.COAL, 5)
        assertTrue(ovens.light(world, furnace))
        assertEquals(2 to 3, inside(furnace).fuel.count() to hands.count(Material.COAL))
        assertFalse(ovens.light(world, furnace), "it is not cold any more")
        inside(furnace).fuel = null
        ovens.empty(world, furnace, alsoRaw = true)
        assertEquals(6 to 10, hands.count(Material.STONE) to hands.count(Material.COBBLESTONE))
        assertEquals(Fire.EMPTY, seen(furnace)!!.fire)
    }

    @Test
    fun `when somebody takes things out nothing new goes in for ten minutes, but the rest is the smelter's`() {
        hands.add(Material.RAW_IRON, 16)
        fuel(Material.COAL, 4)
        ovens.load(world, furnace, Material.RAW_IRON, 8)
        ovens.look(world)
        burn(furnace, 8)
        inside(furnace).result = ItemStack.of(Material.IRON_INGOT, 5)
        assertEquals(mapOf(Material.IRON_INGOT to 3), ovens.look(world).gone)
        assertEquals(emptyMap<Material, Int>(), ovens.look(world).gone)
        ovens.empty(world, furnace)
        assertEquals(5, hands.count(Material.IRON_INGOT))
        assertFalse(seen(furnace)!!.mayLoad)
        assertEquals(0, ovens.load(world, furnace, Material.RAW_IRON, 8))
        assertTrue(ovens.look(world).freeFor(Material.RAW_IRON).none { it.place == furnace })
        now += Ovens.LEFT_FOR
        assertTrue(seen(furnace)!!.mayLoad)
        assertEquals(8, ovens.load(world, furnace, Material.RAW_IRON, 8))
    }

    @Test
    fun `what a hopper or the owner adds makes the oven his, and nothing of it is touched`() {
        hands.add(Material.RAW_IRON, 16)
        fuel(Material.COAL, 2)
        ovens.load(world, furnace, Material.RAW_IRON, 8)
        server.pluginManager.callEvent(InventoryMoveItemEvent(server.createInventory(null, 9), ItemStack.of(Material.RAW_IRON), inside(furnace), true))
        burn(furnace, 8)
        val all = ovens.look(world)
        assertEquals(1, all.others)
        assertNull(all.ovens.find { it.place == furnace })
        ovens.empty(world, furnace)
        assertEquals(0 to 8, hands.count(Material.IRON_INGOT) to inside(furnace).result.count())
        inside(furnace).result = null
        assertTrue(seen(furnace)!!.mayLoad)
        // What lies in there of somebody else from the start is his too.
        inside(blast).smelting = ItemStack.of(Material.RAW_IRON, 3)
        assertEquals(0, ovens.load(world, blast, Material.RAW_IRON, 8))
        ovens.empty(world, blast, alsoRaw = true)
        assertEquals(3, inside(blast).smelting.count())
    }

    @Test
    fun `after a stop what is in the ovens is found again, and it is not the cook's`() {
        hands.add(Material.RAW_IRON, 8)
        fuel(Material.COAL, 1)
        ovens.load(world, furnace, Material.RAW_IRON, 8)
        ovens = newOvens()
        assertEquals(listOf(Fire.BURNS, Material.IRON_INGOT, 8), seen(furnace)!!.run { listOf(fire, product, count) })
        assertNull(COOKS.ovenAt(world, furnace))
        burn(furnace, 8)
        ovens.empty(world, furnace)
        assertEquals(8, hands.count(Material.IRON_INGOT))
    }

    @Test
    fun `an oven that is gone or not loaded is left out, and what was in it is not looked for`() {
        hands.add(Material.RAW_IRON, 16)
        fuel(Material.COAL, 4)
        ovens.load(world, furnace, Material.RAW_IRON, 8)
        block(furnace).type = Material.AIR
        val all = ovens.look(world)
        assertEquals(listOf(2, 0, 0), listOf(all.ovens.size, all.others, all.gone.size))
        assertEquals(0, ovens.load(world, furnace, Material.RAW_IRON, 8))
        ovens.load(world, blast, Material.RAW_IRON, 8)
        val chunk = world.getChunkAt(blast.x shr 4, blast.z shr 4)
        world.unloadChunk(chunk)
        assertEquals(0, ovens.look(world).ovens.size)
        ovens.empty(world, blast, alsoRaw = true)
        assertEquals(0, hands.count(Material.RAW_IRON))
        assertFalse(world.isChunkLoaded(chunk), "nothing loads it")
        world.loadChunk(chunk)
        assertEquals(8 to emptyMap<Material, Int>(), seen(blast)!!.count to ovens.look(world).gone)
    }

    @Test
    fun `a block that is no oven of the design is none of its business`() {
        val beside = blast.copy(y = blast.y + 9)
        block(beside).type = Material.FURNACE
        hands.add(Material.RAW_IRON, 8)
        fuel(Material.COAL, 1)
        assertEquals(0, ovens.load(world, beside, Material.RAW_IRON, 8))
    }

    // ---- The last coal

    @Test
    fun `while the cook asks for coal the Smeltery takes none and keeps none, and a minute longer`() {
        val kitchen = Building(UUID.randomUUID(), hut.colony, COOKHOUSE, 1, hut.corner, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
        val coal = LastCoal()
        assertFalse(coal.isForCook(0))
        assertEquals(listOf(8, 0, 0), listOf(Material.COAL, Material.CHARCOAL, Material.RAW_IRON).map { coal.keeps(it, 0) })
        // Somebody else, or something else.
        coal.see(5, listOf(Request("coal", 8, "the Smeltery", hut), Request("beef", 8, "the Cookhouse", kitchen), Request("coal", 8, "nobody")))
        assertFalse(coal.isForCook(5))
        coal.see(10, listOf(Request("coal", 8, "the Cookhouse", kitchen)))
        coal.see(500, emptyList())
        assertTrue(coal.isForCook(1210))
        assertEquals(0, coal.keeps(Material.COAL, 1210))
        assertFalse(coal.isForCook(1211))
        assertFalse(coal.leaves(Material.COAL, 1211))
        // What else burns is not his, and coal is not when it may not burn in his ovens.
        coal.see(2000, listOf(Request("coal", 8, "the Cookhouse", kitchen)))
        assertEquals(listOf(true, true, false), listOf(Material.COAL, Material.CHARCOAL, Material.OAK_LOG).map { coal.leaves(it, 2000) })
        coal.see(2001, listOf(Request("charcoal", 8, "the Cookhouse", kitchen)))
        assertEquals(listOf(false, true, false), listOf(Material.COAL, Material.CHARCOAL, Material.OAK_LOG).map { coal.leaves(it, 2001) })
    }
}
