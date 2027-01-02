package graycolonycraft.composter

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.colony.Settings
import graycolonycraft.farm.Crop
import graycolonycraft.farm.FarmFeature
import graycolonycraft.farm.fieldOf
import graycolonycraft.feature.Shared
import graycolonycraft.lumber.LumberFeature
import graycolonycraft.lumber.PlantedTrees
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.data.Ageable
import org.bukkit.entity.Item
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

private val MEAL = Material.BONE_MEAL

/** Who uses bone meal: the farmer on his crops, and the lumberjack on his saplings. What a piece of it does is up to each test: this world knows nothing of it. */
internal class BoneMealTest : HutsWorld() {
    private lateinit var farm: Building
    private lateinit var lodge: Building
    private val given = mutableListOf<Block>()
    private var gives: (Block) -> Boolean = { true }

    override val stands = setOf("chest", "barrel")

    override fun features(shared: Shared) = listOf(
        FarmFeature.start(shared) { block -> gives(block).also { if (it) given += block } },
        LumberFeature.start(shared) { block -> gives(block).also { if (it) given += block } },
    )

    private val field get() = fieldOf(farm.blueprint!!).map { world.getBlockAt(place(farm.site.at(it))) }

    private fun newFarm(age: Int = 0) {
        farm = building("farm", 10, -40)
        worker(farm, "farmer")
        for (crop in field) {
            crop.getRelative(0, -1, 0).type = Material.FARMLAND
            crop.type = Material.WHEAT
            crop.blockData = (crop.blockData as Ageable).also { it.age = age }
        }
    }

    private fun newLodge() {
        lodge = building(Blueprints.LUMBERJACKS_HUT.name, 0, 30)
        worker(lodge, "lumberjack")
        for (x in -40..40) for (z in 0..60) world.getBlockAt(x, 69, z).let { if (it.type == Material.STONE) it.type = Material.GRASS_BLOCK }
    }

    private fun sapling(x: Int, z: Int, kind: Material = Material.OAK_SAPLING, planted: Boolean = true): Block = world.getBlockAt(x, 70, z).also {
        it.type = kind
        PlantedTrees.change(it, planted)
    }

    private fun ages() = field.sumOf { (it.blockData as Ageable).age }

    private fun grows(block: Block): Boolean {
        block.blockData = (block.blockData as Ageable).also { it.age = minOf(it.maximumAge, it.age + 3) }
        return true
    }

    // ---- The switch

    @Test
    fun `it is off at first, and then nobody asks for bone meal, keeps it or uses it`() {
        newFarm()
        newLodge()
        sapling(20, 40)
        begin()
        put(farm, MEAL, 10)
        put(lodge, MEAL, 10)
        ticks(20000)
        assertEquals(20, all(MEAL))
        assertEquals(emptyList<Block>(), given)
        assertTrue(shared.running.flatMap { it.requests(colony) }.none { it.item == "bone_meal" })
        assertEquals(0, shared.running.maxOf { it.keeps(farm, MEAL) })
        for (hut in listOf(farm, lodge)) {
            assertTrue(button(hut, "Use bone meal").picture.words.startsWith("OFF. Click to switch it on."))
            button(hut, "Use bone meal").click!!(player)
            val picture = button(hut, "Use bone meal").picture
            assertTrue(picture.words.startsWith("ON. Click to switch it off.") && picture.words.endsWith("At most 16 pieces a day."), picture.words)
            assertTrue(picture.lore()!!.map(::plain).all { it.length in 1..40 }, picture.words)
            assertEquals(1, service.settingIn(hut, Settings.BONE_MEAL))
            assertEquals(16, shared.running.maxOf { it.keeps(hut, MEAL) })
        }
        assertTrue(shared.running.flatMap { it.menuOf(this.hut) }.isEmpty())
        val stranger = server.addPlayer()
        button(farm, "Use bone meal").click!!(stranger)
        assertEquals("This is no longer your colony.", plain(stranger.nextComponentMessage()!!))
    }

    @Test
    fun `it asks for a few when it has hardly any, and only after all that the builder needs`() {
        newFarm()
        begin()
        set(Settings.BONE_MEAL, 1, farm)
        fun asks() = shared.running.flatMap { it.requests(colony) }.filter { it.item == "bone_meal" }.map { it.count }
        assertEquals(listOf(16), asks())
        val request = shared.running.flatMap { it.requests(colony) }.single { it.item == "bone_meal" }
        assertTrue(request.usesUp && request.isNeeded && request.to!!.id == farm.id)
        put(farm, MEAL, 7)
        assertEquals(listOf(9), asks())
        put(farm, MEAL, 1)
        assertEquals(emptyList<Int>(), asks())
        take(farm, MEAL)
        ends()
        service.close()
        // Nobody works there any more.
        storage.colonists.clear()
        worker(hut, "builder")
        begin()
        assertEquals(emptyList<Int>(), asks())
    }

    // ---- The farmer

    @Test
    fun `the farmer uses one piece after another on the youngest crops, and no more than 16 in a day`() {
        newFarm(age = 1)
        gives = ::grows
        val young = field[40]
        young.blockData = (young.blockData as Ageable).also { it.age = 0 }
        begin()
        set(Settings.BONE_MEAL, 1, farm)
        put(farm, MEAL, 64)
        until("the first piece") { given.isNotEmpty() }
        assertEquals(young, given.first())
        ticks(24000)
        assertTrue(given.size in 15..17, "${given.size}")
        assertEquals(64, all(MEAL) + given.size + carried(farm))
        assertTrue(given.all { it in field })
        assertEquals(given.size, given.distinct().size)
        set(Settings.BONE_MEAL, 0, farm)
        ticks(3000)
        val before = given.size
        ticks(6000)
        assertEquals(before, given.size)
        assertEquals(64, all(MEAL) + given.size)
    }

    private fun carried(hut: Building) = service.workersOf(hut).sumOf { who -> shared.running.sumOf { it.carriedBy(who)?.goods?.get(MEAL) ?: 0 } }

    @Test
    fun `it never uses it where nothing grows, and what is refused stays in its hands and goes home`() {
        newFarm(age = 7)
        begin()
        set(Settings.BONE_MEAL, 1, farm)
        put(farm, MEAL, 20)
        // All is ripe, or stone where it was harvested.
        field.forEach { it.type = Material.STONE }
        ticks(5000)
        assertEquals(20, all(MEAL))
        for (crop in field.take(3)) crop.type = Material.POTATOES
        gives = { false }
        ticks(6000)
        assertEquals(20, all(MEAL) + carried(farm))
        assertEquals(Crop.POTATOES.block, field.first().type)
        gives = { true }
        // Ten minutes later it tries again. They are tended meanwhile, and would be ripe.
        repeat(13) {
            ticks(1000)
            for (crop in field.take(3)) crop.run { type = Material.POTATOES; blockData = (blockData as Ageable).also { it.age = 0 } }
        }
        assertTrue(given.isNotEmpty())
        assertEquals(20, all(MEAL) + given.size + carried(farm))
    }

    // ---- The lumberjack

    @Test
    fun `the lumberjack uses it on a sapling that he has planted, until it is a tree, and leaves all others alone`() {
        newLodge()
        val own = sapling(20, 40)
        sapling(24, 50, planted = false)
        begin()
        set(Settings.BONE_MEAL, 1, lodge)
        put(lodge, MEAL, 30)
        gives = { block -> if (given.count { it == block } == 4) block.type = Material.OAK_LOG; true }
        until("it is a tree") { !Tag.SAPLINGS.isTagged(own.type) }
        ticks(8000)
        assertEquals(setOf(own), given.toSet())
        assertEquals(5, given.size)
        assertEquals(30, all(MEAL) + given.size + carried(lodge))
    }

    @Test
    fun `a sapling without room gets none - below a roof, beside a building, or one alone of a kind that needs four`() {
        newLodge()
        val roofed = sapling(20, 40)
        world.getBlockAt(20, 75, 40).type = Material.STONE
        val beside = sapling(-9, 30)
        building("residence", -20, 30)
        sapling(28, 40, Material.DARK_OAK_SAPLING)
        begin()
        set(Settings.BONE_MEAL, 1, lodge)
        put(lodge, MEAL, 30)
        ticks(15000)
        assertEquals(emptyList<Block>(), given)
        assertEquals(30, all(MEAL))
        world.getBlockAt(20, 75, 40).type = Material.AIR
        until("now it has room") { given.isNotEmpty() }
        assertEquals(setOf(roofed), given.toSet())
        assertFalse(beside in given)
    }

    @Test
    fun `four dark oaks in a square get it, and one that never grows gets no more than twelve`() {
        newLodge()
        val square = listOf(25 to 40, 26 to 40, 25 to 41, 26 to 41).map { (x, z) -> sapling(x, z, Material.DARK_OAK_SAPLING) }
        begin()
        set(Settings.BONE_MEAL, 1, lodge)
        repeat(3) { put(lodge, MEAL, 64) }
        until("twelve are used") { given.size >= 13 }
        assertTrue(given.all { it in square })
        assertEquals(12, given.count { it == given.first() })
    }

    @Test
    fun `beside the saplings of somebody else no thick tree is made, whichever square the game would choose`() {
        newLodge()
        val own = listOf(25 to 40, 26 to 40, 25 to 41, 26 to 41).map { (x, z) -> sapling(x, z, Material.SPRUCE_SAPLING) }
        val others = listOf(27 to 40, 27 to 41).map { (x, z) -> sapling(x, z, Material.SPRUCE_SAPLING, planted = false) }
        begin()
        set(Settings.BONE_MEAL, 1, lodge)
        put(lodge, MEAL, 64)
        until("some is used") { given.size >= 6 }
        // The two in the middle belong to both squares.
        assertTrue(given.all { it == own[0] || it == own[2] }, "$given")
        others.forEach { it.type = Material.AIR }
        until("now the others get some too") { given.any { it == own[1] || it == own[3] } }
    }

    // ---- Whoever hears of it may end the work

    private fun lying() = world.entities.filterIsInstance<Item>().filter { it.itemStack.type == MEAL }.sumOf { it.itemStack.amount }

    private fun endsWhileItIsGiven(hut: Building, does: Boolean) {
        put(hut, MEAL, 20)
        var times = 0
        gives = {
            times++
            ends()
            does
        }
        until("a piece is given") { times == 1 }
        service.close()
        gives = { false }
        begin()
        // What was in the hands comes back at the first look.
        ticks(200)
        assertEquals(if (does) 19 else 20, all(MEAL) + carried(hut) + lying())
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `no piece of the farmer is lost or doubled when the work ends while he gives it`(does: Boolean) {
        newFarm()
        begin()
        set(Settings.BONE_MEAL, 1, farm)
        endsWhileItIsGiven(farm, does)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `no piece of the lumberjack is lost or doubled when the work ends while he gives it`(does: Boolean) {
        newLodge()
        sapling(20, 40)
        begin()
        set(Settings.BONE_MEAL, 1, lodge)
        endsWhileItIsGiven(lodge, does)
    }
}
