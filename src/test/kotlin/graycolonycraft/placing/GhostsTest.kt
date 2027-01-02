package graycolonycraft.placing

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.Site
import graycolonycraft.building.Styles
import graycolonycraft.building.isOf
import graycolonycraft.colony.Settings
import graycolonycraft.command.STEP
import graycolonycraft.feature.Features
import graycolonycraft.feature.Running
import graycolonycraft.storage.SqliteColonyStorage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.Instant
import java.util.UUID

/** What is still to be built is seen in outline, from the yes to the last block. */
class GhostsTest : HallTest() {
    @BeforeEach
    fun turnOn() {
        outlinesAtFirst = true
    }

    private fun design(type: String, level: Int, style: String = Blueprint.STYLE) = Features.designs.getValue(type).single { it.level == level && it.style == style }

    private fun building(design: Blueprint, at: Block, state: BuildingState, number: Long = 5) = Building(
        UUID.randomUUID(), colonies.all().single().id, design.name, design.level, Site.around(position(at), Look.SOUTH, design).corner, Look.SOUTH, state, Instant.ofEpochMilli(number), design.style,
    )

    private fun setDown(building: Building, design: Blueprint = building.blueprint!!) = design.steps.forEach { step ->
        step.parts.forEach { (cell, part) -> building.site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }.setBlockData(server.createBlockData(building.site.blockString(part)), false) }
    }

    private fun add(vararg buildings: Building) = restart { SqliteColonyStorage(file).use { storage -> buildings.forEach(storage::add) } }

    /** Each block of the outline is one that is missing there, as it will look, and there is only one of each. */
    private fun assertRight(vararg buildings: Building) {
        val wanted = buildings.flatMap { one -> one.blueprint!!.parts.map { (cell, part) -> one.site.at(cell).let { Location(world, it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) } to (one to part) } }.toMap()
        for (ghost in shown()) {
            val (one, part) = wanted.getValue(ghost.location)
            assertEquals(server.createBlockData(one.site.blockString(part)), ghost.block)
            assertFalse(ghost.location.block.isOf(part), "${ghost.location} stands")
        }
        assertEquals(shown().size, shown().map { it.location }.toSet().size)
        assertEquals(shown().size, countShown(), "somebody else sees some of them")
    }

    private fun hutRow() = colonies.buildingsOf(colonies.all().single()).single()

    @Test
    fun `it stays after the yes, each block goes when the real one is there, and at the end nothing is left`() {
        order()
        tick(20)
        val all = countShown()
        // All but the chest, which stands, and what nobody could see.
        assertTrue(all in 60..75, "$all")
        assertRight(hutRow())
        supply()
        var last = all
        repeat(40) {
            tick(STEP)
            assertRight(hutRow())
            assertTrue(countShown() <= last)
            last = countShown()
        }
        assertTrue(last in 1 until all)
        tick(STEP * 40)
        assertEquals(BuildingState.FINISHED, hutRow().state)
        assertEquals(0, countShown())
    }

    /** It may be the storage that is waited for. */
    private fun gone() {
        for (i in 0 until 200) {
            if (countShown() == 0) return
            tick(20)
            Thread.sleep(10)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["cancel", "leave", "far", "off", "stop"])
    fun `whatever ends it takes all of it away`(end: String) {
        order()
        tick(20)
        assertTrue(countShown() > 0)
        when (end) {
            "cancel" -> player.performCommand("colony build cancel")
            "leave" -> player.disconnect()
            "far" -> lookFrom(200, 70, -21, 0f)
            "off" -> colonies.switchOutlines(player)
            "stop" -> server.pluginManager.disablePlugin(plugin)
        }
        if (end != "stop") gone()
        assertEquals(0, countShown())
        if (end == "far") {
            lookFrom(100, 70, -21, 0f)
            tick(40)
            assertRight(hutRow())
            assertTrue(countShown() > 0)
        }
    }

    @Test
    fun `after a start it is there again, and the switch is kept`() {
        order()
        tick(20)
        val all = countShown()
        restart()
        tick(20)
        assertEquals(all, countShown())
        colonies.switchOutlines(player)
        assertEquals(0, colonies.settingOf(player.uniqueId, Settings.OUTLINE))
        tick(20)
        assertEquals(0, countShown())
        restart()
        tick(40)
        assertEquals(0, countShown())
        colonies.switchOutlines(player)
        tick(40)
        assertEquals(all, countShown())
    }

    @Test
    fun `he turns it off where he says yes, and then all is as it was before`() {
        found()
        take()
        use()
        fun title() = player.openInventory.topInventory.getItem(Outline.SWITCH)!!.itemMeta.itemName().let { PlainTextComponentSerializer.plainText().serialize(it) }
        assertEquals("Outline of unfinished buildings: on", title())
        press(Outline.SWITCH)
        assertEquals("Outline of unfinished buildings: off", title())
        assertEquals(76, countShown())
        press(BUTTON_CONFIRM)
        assertTrue(next(player).startsWith("The Builder's Hut is being built"))
        tick(40)
        assertEquals(0, countShown())
    }

    @Test
    fun `what somebody places goes at once, and what he takes away again comes back`() {
        order()
        tick(20)
        val all = countShown()
        val ghost = shown().first { it.block.material == Material.COBBLESTONE }.location
        ghost.block.type = Material.COBBLESTONE
        BlockPlaceEvent(
            ghost.block, ghost.block.state, ghost.block, ItemStack.of(Material.COBBLESTONE), player, true, EquipmentSlot.HAND,
        ).callEvent()
        tick(1)
        assertEquals(all - 1, countShown())
        ghost.block.type = Material.AIR
        tick(Ghosts.AGAIN + 40L)
        assertEquals(all, countShown())
    }

    @Test
    fun `of an upgrade only what comes new is shown, and of a repair only what is missing`() {
        found()
        for (x in 5..8) for (z in -4..1) world.loadChunk(x, z)
        val lower = design("warehouse", 1)
        val higher = building(design("warehouse", 2), spot, BuildingState.UNDER_CONSTRUCTION)
        setDown(higher, lower)
        add(higher)
        tick(60)
        assertRight(higher)
        val new = higher.blueprint!!.parts.filter { (cell, part) -> lower.parts[cell]?.block != part.block }
        assertTrue(countShown() in 1..new.size, "${countShown()} of ${new.size}")

        setDown(higher)
        val mended = higher.copy(state = BuildingState.UNDER_REPAIR)
        restart { SqliteColonyStorage(file).use { it.remove(higher); it.add(mended) } }
        val hole = mended.blueprint!!.steps.last { it.item == "oak_planks" }.cell.let(mended.site::at)
        world.getBlockAt(hole.x, hole.y, hole.z).type = Material.AIR
        tick(Ghosts.AGAIN + 40L)
        assertEquals(listOf(Location(world, hole.x.toDouble(), hole.y.toDouble(), hole.z.toDouble())), shown().map { it.location })
    }

    @Test
    fun `there are never more than the most, the nearest building and the lowest blocks first, and the rest comes as they are built`() {
        (world as SeeingWorld).watchers = emptyList()
        found()
        for (x in 2..10) for (z in -6..3) world.loadChunk(x, z)
        val large = Features.designs.getValue("warehouse").filter { Styles.isLarge(it.style) }.maxBy { it.level }
        val near = building(large, spot, BuildingState.UNDER_CONSTRUCTION)
        val far = building(large, world.getBlockAt(140, 70, -19), BuildingState.UNDER_CONSTRUCTION, 6)
        add(near, far)
        tick(200)
        assertTrue(large.parts.size < Ghosts.MOST && large.parts.size * 2 > Ghosts.MOST, "${large.parts.size}")
        assertEquals(Ghosts.MOST, countShown())
        assertRight(near, far)
        fun ofFar() = shown().filter { it.location.blockX > 120 }
        // All of the near one is there, and of the far one only the lowest layers.
        val before = ofFar()
        assertTrue(before.isNotEmpty())
        assertEquals(near.blueprint!!.parts.keys.maxOf { it.y } + near.corner.y, shown().minus(before.toSet()).maxOf { it.location.blockY })
        assertTrue(before.maxOf { it.location.blockY } < far.blueprint!!.parts.keys.maxOf { it.y } + far.corner.y)
        // The lowest layer of the near one is built, and more of the far one comes for it.
        near.blueprint!!.parts.filter { it.key.y == 0 }.forEach { (cell, part) ->
            near.site.at(cell).let { world.getBlockAt(it.x, it.y, it.z) }.setBlockData(server.createBlockData(near.site.blockString(part)), false)
        }
        tick(Ghosts.AGAIN + 200L)
        assertTrue(countShown() <= Ghosts.MOST)
        assertRight(near, far)
        assertTrue(ofFar().size > before.size, "${ofFar().size} after ${before.size}")
        // He goes over to the other one.
        lookFrom(140, 70, -21, 0f)
        tick(Ghosts.AGAIN + 400L)
        assertTrue(countShown() <= Ghosts.MOST)
        assertEquals(far.blueprint!!.parts.keys.maxOf { it.y } + far.corner.y, ofFar().maxOf { it.location.blockY })
        assertRight(near, far)
    }

    @Test
    fun `the page of the Builder's Hut has the switch, and each player has his own`() {
        order()
        val running = GrayColonyCraftPlugin::class.java.getDeclaredField("running").apply { isAccessible = true }.get(plugin) as List<*>
        val other = newPlayer("Other")
        fun entryFor(viewer: Player) = running.filterIsInstance<Running>().flatMap { it.menuFor(hutRow(), viewer) }
            .single { "Outline of unfinished buildings" in PlainTextComponentSerializer.plainText().serialize(it.picture.itemMeta.itemName()) }
        entryFor(other).click!!(other)
        assertEquals(listOf(true, false), listOf(player, other).map { colonies.seesOutlines(it.uniqueId) })
        entryFor(player).click!!(player)
        assertFalse(colonies.seesOutlines(player.uniqueId))
    }
}
