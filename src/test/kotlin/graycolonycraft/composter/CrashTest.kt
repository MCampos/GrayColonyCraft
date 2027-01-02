package graycolonycraft.composter

import graycolonycraft.building.Building
import graycolonycraft.building.Hands
import graycolonycraft.colony.Settings
import graycolonycraft.farm.FarmFeature
import graycolonycraft.farm.fieldOf
import graycolonycraft.feature.Shared
import graycolonycraft.worlddata.AfterCrash
import graycolonycraft.worlddata.ENDED
import graycolonycraft.worlddata.Entries
import graycolonycraft.worlddata.Journal
import org.bukkit.Chunk
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.Container
import org.bukkit.block.data.Levelled
import org.bukkit.block.data.type.Farmland
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

private val MEAL = Material.BONE_MEAL
private val LEAVES = Material.OAK_LEAVES

/** The server is gone at once while the gardener or the farmer works. The world, the chunks of the Warehouse and all others were saved at one of two moments each. */
internal class CrashTest : HutsWorld() {
    private lateinit var blocks: List<Block>

    /** Each thing that is put into a composter makes a layer, and each piece of bone meal makes the soil a bit wetter, so that it can be counted. */
    override fun features(shared: Shared) = listOf(
        ComposterFeature.start(shared) { 0.0 },
        FarmFeature.start(shared) { block -> true.also { block.getRelative(0, -1, 0).run { blockData = (blockData as Farmland).also { it.moisture++ } } } },
    )

    @AfterEach
    fun forget() = Journal.endAll()

    private fun chunksOf(isHouse: Boolean): List<Chunk> {
        val its = chestBlocks(house).map { it.chunk.chunkKey }.toSet()
        return (-5..5).flatMap { x -> (-5..5).map { z -> world.getChunkAt(x, z) } }.filter { (it.chunkKey in its) == isHouse }
    }

    private fun chestBlocks(of: Building) = stores.containersOf(world, of).map { world.getBlockAt(place(it.chest)) }

    /** What is there now, as a function that puts it back. */
    private fun saved(isHouse: Boolean): () -> Unit {
        val chunks = chunksOf(isHouse)
        val ids = chunks.map { it.chunkKey }.toSet()
        val data = chunks.map { Entries.of(it.persistentDataContainer) }
        val here = blocks.filter { it.chunk.chunkKey in ids }.map { Triple(it, it.blockData.clone(), (it.getState(false) as? Container)?.inventory?.contents?.map { item -> item?.clone() }) }
        return {
            chunks.zip(data).forEach { (chunk, own) -> chunk.persistentDataContainer.run { keys.toList().forEach(::remove); Entries.putInto(this, own) } }
            for ((block, state, things) in here) if (things == null) block.blockData = state else (block.getState(false) as Container).inventory.contents = things.map { it?.clone() }.toTypedArray()
        }
    }

    private fun savedWorld(): () -> Unit {
        Journal.of(world)!!.save()
        val data = Entries.of(world.persistentDataContainer)
        return { world.persistentDataContainer.run { keys.toList().forEach(::remove); Entries.putInto(this, data) } }
    }

    private fun inHands(type: Material) = world.persistentDataContainer.keys.filter { it.key.startsWith(Hands.ITEMS) }
        .sumOf { key -> Hands.lotsIn(world.persistentDataContainer, world, UUID.fromString(key.key.removePrefix(Hands.ITEMS))).filter { it.type == type }.sumOf { it.count } }

    /** For each pair of moments and each choice of what is from the later one. [worth] has to be [whole] then, chests, hands and blocks together. */
    private fun crashes(whole: Int, before: (Int) -> Int, between: Int, worth: () -> Int) {
        repeat(40) {
            ticks(before(it))
            val first = listOf(savedWorld(), saved(true), saved(false))
            ticks(between)
            val second = listOf(savedWorld(), saved(true), saved(false))
            for (late in 0..7) {
                Journal.endAll()
                for (i in 0..2) (if (late shr i and 1 == 1) second else first)[i]()
                // The next start.
                world.persistentDataContainer.remove(ENDED)
                AfterCrash(plugin, world, listOf(colony.claim)).run()
                assertEquals(whole, worth(), "after $it times $between ticks, later are $late")
            }
            ends()
            service.close()
            Journal.endAll()
            second.forEach { it() }
            Journal.begin(world, 12_000)
            begin()
        }
    }

    @Test
    fun `after a crash no plant and no bone meal of the gardener is lost or there twice`() {
        val composter = building("composter", -10, level = 3).also { worker(it, "gardener") }
        Journal.begin(world, 12_000)
        begin()
        put(house, LEAVES, 600)
        keep(MEAL to 60)
        val bins = composter.blueprint!!.parts.filterValues { it.block == "composter" }.keys.map { world.getBlockAt(place(composter.site.at(it))) }
        blocks = chestBlocks(house) + chestBlocks(composter) + chestBlocks(hut) + bins
        set(Settings.USE_UP_ABOVE, 0, composter)
        set(Settings.USE_UP, 1, composter)
        crashes(600, { 0 }, 90) { all(LEAVES) + inHands(LEAVES) + bins.sumOf { minOf(7, it.level) } + 7 * (all(MEAL) + inHands(MEAL)) }
        assertTrue(all(MEAL) > 5, "${all(MEAL)}")
    }

    @Test
    fun `after a crash no bone meal of the farmer is lost or there twice`() {
        val farm = building("farm", 10, -40).also { worker(it, "farmer") }
        val crops = fieldOf(farm.blueprint!!).map { world.getBlockAt(place(farm.site.at(it))) }.onEach { it.type = Material.WHEAT }
        val soil = crops.map { it.getRelative(0, -1, 0) }.onEach { it.type = Material.FARMLAND }
        Journal.begin(world, 12_000)
        begin()
        put(farm, MEAL, 40)
        set(Settings.BONE_MEAL, 1, farm)
        blocks = chestBlocks(house) + chestBlocks(farm) + chestBlocks(hut) + crops + soil
        fun used() = soil.sumOf { (it.blockData as Farmland).moisture }
        // At each start he waits for the first piece.
        crashes(40, { 1480 + 2 * it }, 60) { all(MEAL) + inHands(MEAL) + used() }
        assertTrue(used() > 3, "${used()}")
    }
}
