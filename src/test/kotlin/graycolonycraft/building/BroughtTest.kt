package graycolonycraft.building

import graycolonycraft.feature.Workshop
import graycolonycraft.placing.HallTest
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What counts as brought into the colony. */
internal class BroughtTest : HallTest() {
    private fun colony() = colonies.all().single()

    /** What a worker brings counts; what comes out of a chest and goes into another one does not, nor what the player puts in. */
    @Test
    fun `an item counts for today when it comes into the colony for the first time, and only once`() {
        found()
        finishHut()
        val stores = Stores(colonies)
        val colony = colony()
        val counted = mutableListOf<Pair<Material, Int>>()
        stores.brought = { id, type, count ->
            assertEquals(colony.id, id)
            counted += type to count
        }
        fun workshop(hands: Hands) = Workshop(plugin, colonies, stores, colony, colonies.buildingsOf(colony).first(), hands, { null }) {}.hands
        val store = stores.ofColony(world, colony)!!
        val hands = workshop(Hands())
        store.put(Material.COBBLESTONE, 30)
        assertTrue(hands.takeOutOf(store, "cobblestone", 30))
        hands.putInto(store, Material.COBBLESTONE)
        assertEquals(emptyList<Any>(), counted)
        hands.takeOutOf(store, "cobblestone", 10)
        hands.add(Material.COBBLESTONE, 5)
        hands.putInto(store, Material.COBBLESTONE)
        assertEquals(listOf(Material.COBBLESTONE to 5), counted)
        counted.clear()
        // Sown and used up is gone: what grows of it is new.
        hands.takeOutOf(store, "cobblestone", 10)
        hands.take(Material.COBBLESTONE, 10)
        hands.add(Material.COBBLESTONE, 12)
        store.put(Material.DIRT, 3)
        hands.takeOutOf(store, "dirt", 3)
        // Over a stop it counts when it is laid down, and not again when somebody brings it. What came out of a store does not count there either.
        hands.saveTo(world, colony.id)
        assertEquals(listOf(Material.COBBLESTONE to 12), counted)
        val after = workshop(Hands.takeFrom(world, colony.id)!!)
        after.putInto(store, Material.COBBLESTONE)
        assertEquals(listOf(Material.COBBLESTONE to 12), counted)
        // Another one goes on with what somebody has left.
        after.takeOutOf(store, "cobblestone", 9)
        workshop(Hands().apply { addAll(after) }).putInto(store, Material.COBBLESTONE)
        assertEquals(listOf(Material.COBBLESTONE to 12), counted)
        // Nothing gets into a full chest, and nothing counts.
        hutChest().contents = Array(27) { ItemStack.of(Material.DIRT, 64) }
        after.add(Material.COBBLESTONE, 7)
        after.putInto(store, Material.COBBLESTONE)
        assertEquals(12, counted.sumOf { it.second })
        hutChest().setItem(0, ItemStack.of(Material.COBBLESTONE, 60))
        after.putInto(store, Material.COBBLESTONE)
        assertEquals(16, counted.sumOf { it.second })
        hutChest().setItem(1, null)
        after.putInto(store, Material.COBBLESTONE)
        assertEquals(19, counted.sumOf { it.second })
    }
}
