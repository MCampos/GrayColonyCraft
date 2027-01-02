package graycolonycraft.placing

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.BuildingItem
import graycolonycraft.command.STEP
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.Chest
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertTrue
import org.mockbukkit.mockbukkit.entity.PlayerMock

/** What a Town Hall costs without its lectern, counted by hand. */
val HALL_MATERIAL = mapOf(
    Material.COBBLESTONE_STAIRS to 3,
    Material.COBBLESTONE to 26,
    Material.SPRUCE_PLANKS to 34,
    Material.OAK_LOG to 24,
    Material.OAK_PLANKS to 72,
    Material.OAK_DOOR to 1,
    Material.GLASS to 10,
    Material.TORCH to 4,
    Material.SPRUCE_STAIRS to 48,
)
const val HALL_STEPS = 222L
const val NOTHING_TAKEN = "Nothing was taken from you."
const val NO_HUT = "this needs a finished Builder's Hut, and there is none. Craft one from a chest with eight planks around it, and use it in your claim"
const val HUT_FIRST = "the builder is building the Builder's Hut first"

/**
 * The lectern of the Town Hall comes to [spot], 100, 70, -19, with the hall behind it: from x = 102 to 94 and z = -19 to -13, in the
 * chunks 5 and 6. The chest of the Builder's Hut comes to 124, 70, -19, with the hut from x = 125 to 121, in chunk 7.
 */
abstract class HallTest : PlacingTest() {
    protected val hall = Blueprints.TOWN_HALL
    protected val hutSpot: Block get() = world.getBlockAt(124, 70, -19)

    /**
     * The next message that is not about the Town Hall waiting: how long the storage takes, and so what it has waited for meanwhile,
     * is different each time. See [hallWaits].
     */
    protected fun answer(): String = generateSequence { next(player) }.first { !it.startsWith("The Town Hall waits: ") }

    /**
     * The message with [words], the answer to what he has just done. How long the storage takes is different each time, and what he is told by itself
     * meanwhile, such as that somebody is hungry, may come before it.
     */
    protected fun answerWith(words: String): String {
        val heard = mutableListOf<String>()
        val deadline = System.nanoTime() + 20_000_000_000
        while (heard.none { words in it }) {
            said()?.let(heard::add) ?: run {
                check(System.nanoTime() < deadline) { "no answer with \"$words\", but $heard" }
                tick(1)
                // As in [next].
                Thread.sleep(2)
            }
        }
        return heard.last()
    }

    /** Why the Town Hall waits now, or null. It has just drained the messages. */
    protected fun hallWaits(): String? {
        drain()
        return reply("colony info").lines().single { it.startsWith("- Town Hall") }.substringAfter(", waits: ", "").ifEmpty { null }
    }

    protected fun waits(reason: String) = "The Town Hall waits: $reason. Work goes on by itself as soon as possible."

    protected fun carries(blueprint: Blueprint, by: PlayerMock = player) =
        by.inventory.contents.filter { BuildingItem.blueprintOf(it) === blueprint }.sumOf { it!!.amount }

    /** Uses the item on the ground at [at] and presses the confirm button. Whatever comes later has not come yet. */
    protected fun confirm(blueprint: Blueprint = hall, at: Block = spot, by: PlayerMock = player) {
        for (x in 116..130) for (z in -36..-6) world.getBlockAt(x, 69, z).type = Material.STONE
        by.inventory.setItemInMainHand(BuildingItem.of(blueprint))
        use(at.getRelative(BlockFace.DOWN), by = by)
        press(BUTTON_CONFIRM, by)
    }

    /** Founds the colony and places the Town Hall. */
    protected fun orderHall() {
        confirm()
        assertTrue(next(player).startsWith("Your colony \"Colony of Player0\" is founded."))
        makeAlike(colonies.all().single())
        assertTrue(next(player).startsWith("The Town Hall is being built"))
    }

    protected fun orderHut2() {
        confirm(hut, hutSpot)
        val answer = answer()
        assertTrue(answer.startsWith("The Builder's Hut is being built"), answer)
    }

    /** As a database from before can have it. */
    protected fun addASecondHut() = sql {
        it.execute(
            "INSERT INTO building SELECT 'aaaaaaaa-0000-4000-8000-000000000000', colony_id, type, level, world, corner_x, corner_y, " +
                "corner_z - 9, direction, 'UNDER_CONSTRUCTION', created_at + 1, style, ordered_at + 1000, replaces FROM building WHERE type = 'builders_hut'",
        )
    }

    protected fun hutChest(): Inventory = (hutSpot.state as Chest).blockInventory

    protected fun finishHut() {
        orderHut2()
        supply(hutSpot)
        tick(STEP * 75)
        assertTrue("Your Builder's Hut is finished." in drain())
    }

    protected fun supplyHall(more: Int = 0) =
        HALL_MATERIAL.forEach { (type, count) -> assertTrue(hutChest().addItem(ItemStack.of(type, count + more)).isEmpty()) }

    /** How many blocks of the Town Hall stand, with its lectern. */
    protected fun hallBlocks() =
        (94..102).sumOf { x -> (-19..-13).sumOf { z -> (70..77).count { !world.getBlockAt(x, it, z).type.isAir } } }

    protected fun plain(item: ItemStack) = item.lore().orEmpty().map(PlainTextComponentSerializer.plainText()::serialize)
}
