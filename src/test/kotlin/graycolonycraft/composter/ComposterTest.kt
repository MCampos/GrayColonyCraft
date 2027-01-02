package graycolonycraft.composter

import graycolonycraft.building.Building
import graycolonycraft.building.designs.COMPOSTER_BINS
import graycolonycraft.colony.Colony
import graycolonycraft.colony.Settings
import graycolonycraft.craft.UseUp
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import org.bukkit.Material
import org.bukkit.block.Block
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.random.Random

private val MEAL = Material.BONE_MEAL
private val SEEDS = Material.WHEAT_SEEDS
private val LEAVES = Material.OAK_LEAVES
private val SAPLING = Material.OAK_SAPLING

/** A Composter at work. Nothing in this world makes a full composter ready but the gardener himself, a little later than the game. */
internal class ComposterTest : HutsWorld() {
    private lateinit var composter: Building

    /** The same numbers in each run. */
    private var chance: () -> Double = Random(1)::nextDouble

    /** What a hut keeps for its work, as the farm its seeds. */
    private var kept: Map<Pair<Building, Material>, Int> = emptyMap()

    override fun features(shared: Shared) = listOf(
        ComposterFeature.start(shared) { chance() },
        object : Running {
            override fun keeps(building: Building, item: Material) = kept.entries.find { it.key.first.id == building.id && it.key.second == item }?.value ?: 0
        },
    )

    private fun newComposter(x: Int = -10, z: Int = 10, level: Int = 1) = building("composter", x, z, level).also { worker(it, "gardener") }
    private fun bins(of: Building = composter): List<Block> =
        COMPOSTER_BINS.filter { of.blueprint!!.parts[it]?.block == "composter" }.map { world.getBlockAt(place(of.site.at(it))) }
    private fun useUp(above: Int, of: Building = composter) {
        set(Settings.USE_UP_ABOVE, above, of)
        set(Settings.USE_UP, 1, of)
    }
    private fun strikeOut(type: Material) = set(Settings.COMPOSTS + type.key, 0, composter)

    // ---- What somebody asks for

    @Test
    fun `bone meal that somebody asks for is made at the composter, and no more of it`() {
        composter = newComposter()
        begin()
        put(house, LEAVES, 600)
        asked = listOf(MEAL to 8)
        until("it is at it") { bins().single().level > 0 }
        rests(composter)
        assertEquals(8, all(MEAL))
        // Seven layers each: the first always comes, the others with a chance of 30 percent.
        val used = 600 - all(LEAVES)
        assertTrue(used in 100..260, "$used")
        assertEquals("the gardener waits: nobody needs anything that can be made here", stateOf(composter))
        assertEquals(0, bins().single().level % 8)
        for (sound in listOf("block.composter.empty", "block.composter.ready")) assertTrue(player.heardSounds.any { it.sound == sound }, sound)
    }

    @Test
    fun `without a wish nothing is touched, and nobody is called for it`() {
        composter = newComposter()
        begin()
        put(house, LEAVES, 600)
        ticks(3000)
        assertEquals(600, all(LEAVES))
        assertEquals(0, bins().single().level)
        val composters = shared.running.first()
        assertTrue(composters.calls(colony).isEmpty() && composters.callsOf(composter).isEmpty() && composters.menu(colony).isEmpty())
        assertEquals(listOf("Use up what is over"), composters.menuOf(composter).map { it.picture.title })
        assertTrue(composters.menuOf(hut).isEmpty())
    }

    @Test
    fun `what is kept in store is made too`() {
        composter = newComposter()
        keep(MEAL to 3)
        begin()
        put(house, LEAVES, 300)
        until("it is there") { all(MEAL) >= 3 }
        rests(composter)
        assertEquals(3, all(MEAL))
    }

    @Test
    fun `it takes the kind of which most is over, and goes on with another one when that is used up`() {
        composter = newComposter()
        begin()
        put(house, LEAVES, 30)
        put(house, Material.SPRUCE_LEAVES, 40)
        asked = listOf(MEAL to 30)
        until("the first kind is at work") { "spruce leaves" in stateOf(composter) }
        rests(composter)
        assertEquals(0, all(LEAVES) + all(Material.SPRUCE_LEAVES))
        assertTrue(all(MEAL) in 1..8, "${all(MEAL)}")
        assertEquals("the gardener waits: somebody needs bone meal, but there are no plants to spare for it", stateOf(composter))
        assertEquals("The Composter makes bone meal, but there are no seeds, leaves or other plants to spare. Bring some.", hint(MEAL)!!.words)
    }

    /** In a day of 24000 ticks nobody works from 12542 to 23459. Here nobody needs time for his ways and his meals: a quarter of the 13083 ticks is for that. */
    @ParameterizedTest
    @ValueSource(ints = [1, 2, 3, 4, 5])
    fun `in a working day about 16 come out at level 1, and five times as many at level 5`(level: Int) {
        composter = newComposter(level = level)
        begin()
        repeat(20) { put(house, LEAVES, 64) }
        val each = listOf(600, 310, 210, 160, 120)[level - 1]
        asked = listOf(MEAL to 24)
        val from = server.currentTick
        until("so much is made") { all(MEAL) >= 24 }
        val ticks = (server.currentTick - from) / 24
        assertTrue(ticks in each * 7 / 10..each * 13 / 10, "$ticks ticks for one at level $level")
    }

    // ---- The composters are those of the world

    @Test
    fun `a composter that is half full after a stop goes on where it was`() {
        composter = newComposter()
        begin()
        put(house, LEAVES, 300)
        asked = listOf(MEAL to 2)
        until("it is half full") { bins().single().level == 4 }
        ends()
        service.close()
        assertEquals(4, bins().single().level)
        begin()
        val before = all(LEAVES)
        until("the next one is there") { bins().single().level == 0 }
        // Three layers more, and not seven.
        assertTrue(before - all(LEAVES) <= 300)
        rests(composter)
        assertEquals(2, all(MEAL))
    }

    @Test
    fun `bone meal that is ready in a composter is brought home, also when nobody asks for any`() {
        composter = newComposter(level = 3)
        begin()
        bins()[1].level = 8
        bins()[2].level = 5
        until("it is at home") { all(MEAL) == 1 }
        rests(composter)
        assertEquals(listOf(0, 0, 5), bins().map { it.level })
        assertEquals(1, count(composter, MEAL))
    }

    @Test
    fun `what a player puts in or takes out does no harm`() {
        composter = newComposter()
        begin()
        put(house, LEAVES, 1000)
        asked = listOf(MEAL to 6)
        var hands = 0
        val bin = bins().single()
        repeat(3000) {
            ticks(20)
            // He takes the bone meal away now and then, and at other times he fills it up.
            if (bin.level == 8 && hands < 5) bin.level = 0.also { hands++ } else if (it % 37 == 0 && bin.level in 1..5) bin.level += 1
        }
        rests(composter)
        assertEquals(6, all(MEAL))
    }

    @Test
    fun `without its composter it says so, and goes on with a new one`() {
        composter = newComposter()
        begin()
        put(house, LEAVES, 300)
        asked = listOf(MEAL to 2)
        until("it is at it") { bins().single().level == 2 }
        bins().single().type = Material.AIR
        until("it says so") { "the composters of the Composter are gone" in stateOf(composter) }
        assertTrue("Put a new one there" in plain(player.nextComponentMessage()!!))
        bins().single().type = Material.COMPOSTER
        until("it goes on") { all(MEAL) == 2 }
    }

    // ---- What it never takes

    @Test
    fun `food and what food is made of is not in the list, and all that is in it the game takes`() {
        for (type in COMPOSTED) assertTrue(type.isCompostable && !type.isEdible, "$type")
        assertEquals(COMPOSTED.size, COMPOSTED.distinct().size)
        val never = listOf(
            Material.WHEAT, Material.HAY_BLOCK, Material.CARROT, Material.POTATO, Material.BEETROOT, Material.APPLE, Material.SWEET_BERRIES, Material.GLOW_BERRIES, Material.MELON_SLICE,
            Material.MELON, Material.PUMPKIN, Material.SUGAR_CANE, Material.COCOA_BEANS, Material.BROWN_MUSHROOM, Material.RED_MUSHROOM, Material.KELP, Material.DRIED_KELP,
            Material.BREAD, Material.COOKIE, Material.CAKE, Material.PUMPKIN_PIE, Material.BAKED_POTATO, Material.NETHER_WART,
        )
        assertEquals(emptyList<Material>(), never.filter { it in COMPOSTED })
    }

    @Test
    fun `a wish uses only what is over - the builder, the huts, the minimum stock and the last ones for planting come first`() {
        composter = newComposter()
        // A farm keeps its seeds.
        kept = mapOf((hut to Material.MELON_SEEDS) to 30)
        keep(Material.BIRCH_LEAVES to 50, Material.FERN to 20)
        begin()
        put(house, SEEDS, 64)
        put(house, SAPLING, 16)
        put(house, Material.BIRCH_SAPLING, 20)
        put(house, LEAVES, 40)
        put(house, Material.BIRCH_LEAVES, 50)
        put(house, Material.FERN, 25)
        asked = listOf(LEAVES to 40, MEAL to 20)
        rests(composter, ticks = 1000)
        val left = listOf(SEEDS, SAPLING, Material.BIRCH_SAPLING, LEAVES, Material.BIRCH_LEAVES, Material.FERN).map(::all)
        assertEquals(listOf(64, 16, 16, 40, 50, 20), left)
    }

    @Test
    fun `seeds that a hut keeps for its work are not in reach, and the rest of them is`() {
        composter = newComposter()
        val farm = building("farm", 30, -30)
        worker(farm, "farmer")
        begin()
        kept = mapOf((farm to SEEDS) to 90)
        put(farm, SEEDS, 90)
        put(house, SEEDS, 70)
        asked = listOf(MEAL to 20)
        rests(composter, ticks = 1000)
        assertEquals(90, count(farm, SEEDS))
        assertEquals(64, all(SEEDS) - 90)
    }

    @Test
    fun `what somebody begins to ask for in between is left to him from the next load on`() {
        composter = newComposter()
        begin()
        put(house, LEAVES, 300)
        useUp(above = 0)
        until("it is at it") { bins().single().level > 0 }
        asked = listOf(LEAVES to 200)
        rests(composter, ticks = 1000)
        assertTrue(all(LEAVES) in 200..236, "${all(LEAVES)}")
    }

    // ---- What is over

    @Test
    fun `with the switch it uses up what is over, down to the number and not below`() {
        composter = newComposter()
        begin()
        put(house, LEAVES, 200)
        put(house, SAPLING, 30)
        useUp(above = 100)
        rests(composter, ticks = 1000)
        assertEquals(listOf(100, 30), listOf(all(LEAVES), all(SAPLING)))
        assertTrue(all(MEAL) in 2..8, "${all(MEAL)}")
        // The last saplings stay, whatever the number is.
        set(Settings.USE_UP_ABOVE, 0, composter)
        until("it goes on") { all(LEAVES) < 100 }
        rests(composter, ticks = 1000)
        assertEquals(listOf(0, 16), listOf(all(LEAVES), all(SAPLING)))
    }

    @Test
    fun `a wish goes before the number, and ends the load of what nobody has asked for`() {
        composter = newComposter()
        begin()
        put(house, LEAVES, 300)
        useUp(above = 250)
        until("it is at it") { bins().single().level > 0 }
        asked = listOf(MEAL to 6)
        rests(composter, ticks = 1000)
        assertTrue(all(MEAL) >= 6, "${all(MEAL)}")
        assertTrue(all(LEAVES) in 60..250, "${all(LEAVES)}")
    }

    @Test
    fun `switched off, with a higher number, or with the kind struck out, the load goes home`() {
        // Only the first one makes a layer, so the composter never gets full, and no bone meal comes out of what was put in before.
        chance = { 1.0 }
        composter = newComposter()
        begin()
        put(house, LEAVES, 200)
        for (change in listOf({ set(Settings.USE_UP, 0, composter) }, { set(Settings.USE_UP_ABOVE, 6400, composter) }, { strikeOut(LEAVES) })) {
            val before = all(LEAVES)
            useUp(above = 0)
            until("it is at it") { "puts" in stateOf(composter) }
            ticks(100)
            change()
            rests(composter)
            assertTrue(before - all(LEAVES) in 1..8, "${before - all(LEAVES)}")
            val now = all(LEAVES)
            ticks(1000)
            assertEquals(now, all(LEAVES))
        }
        // For a wish it is not taken either.
        asked = listOf(MEAL to 1)
        ticks(2000)
        assertEquals(0, all(MEAL))
    }

    @Test
    fun `two Composters share a wish, and together they do not go below the number`() {
        composter = newComposter()
        val other = newComposter(x = 30, z = -30)
        begin()
        put(house, LEAVES, 500)
        asked = listOf(MEAL to 7)
        rests(composter)
        rests(other)
        assertEquals(7, all(MEAL))
        asked = emptyList()
        val above = all(LEAVES) - 70
        useUp(above)
        useUp(above, other)
        until("they go on") { all(LEAVES) <= above }
        rests(composter)
        rests(other)
        assertEquals(above, all(LEAVES))
    }

    // ---- What the owner reads

    @Test
    fun `who lacks bone meal reads that a Composter makes it, also when there is none`() {
        begin()
        assertEquals("A Composter makes bone meal out of seeds, leaves and other plants, and there is none yet. Build one, or bring some bone meal.", hint(MEAL)!!.words)
        assertNull(hint(LEAVES))
        ends()
        service.close()
        composter = building("composter", -10)
        // The only one there is the builder.
        storage.colonists.clear()
        worker(hut, job = "builder")
        begin()
        assertEquals("The Composter makes bone meal, but nobody works there.", hint(MEAL)!!.words)
        ends()
        service.close()
        worker(composter, "gardener")
        begin()
        assertNull(hint(MEAL))
    }

    @Test
    fun `its page has the switch, the number and the kinds, and says what it would take now`() {
        composter = newComposter()
        begin()
        put(house, LEAVES, 300)
        put(house, SAPLING, 290)
        assertEquals("OFF Click to see and to change it", button(composter, "Use up what is over").picture.words)
        button(composter, "Use up what is over").click!!(player)
        assertTrue(pictures.first().words.endsWith("He would use up now: 44 oak leaves and 34 oak saplings"), pictures.first().words)
        assertEquals(
            listOf("Use up what is over", "OFF", "Keep 256 of each kind", "256 less", "64 less", "16 less", "16 more", "64 more", "256 more", "Choose the kinds"), pictures.map { it.title },
        )
        fun short() = pictures.forEach { picture -> picture.lore().orEmpty().map(::plain).forEach { assertTrue(it.length in 1..40, it) } }
        short()
        repeat(2) { click("256 less") }
        put(house, Material.FERN, 7)
        put(house, Material.POPPY, 6)
        click("OFF")
        assertTrue(pictures.first().words.endsWith("To use up now: 300 oak leaves, 274 oak saplings and 7 ferns and 1 more kind"), pictures.first().words)
        short()
        assertEquals("ON Makes bone meal and keeps 0 of each kind Click to see and to change it", button(composter, "Use up what is over").picture.words)
        click("Choose the kinds")
        assertEquals(listOf("What becomes bone meal", "Oak leaves", "Oak sapling", "Fern", "Poppy"), pictures.take(5).map { it.title })
        assertEquals("ON Too many now: 274 The last 16 always stay Click to leave it alone", pictures[2].words)
        assertEquals(54, pictures.size)
        short()
        click("Oak sapling")
        assertEquals("OFF The last 16 always stay Click to use it", pictures[2].words)
        assertEquals(0, service.settingIn(composter, Settings.COMPOSTS + SAPLING.key))
        val seen = pictures.drop(1).dropLast(1).map { it.type }
        click("Page 1 of 2")
        assertEquals(COMPOSTED.toSet(), (seen + pictures.drop(1).dropLast(1).map { it.type }).toSet())
        click("What becomes bone meal")
        assertEquals("1 of ${COMPOSTED.size} kinds are left alone Click to see and to change it", pictures.last().words)
        click("Choose the kinds")
        click("Oak sapling")
        assertNull(service.settingIn(composter, Settings.COMPOSTS + SAPLING.key))
        val stranger = server.addPlayer()
        page!!.at(1)!!(stranger)
        assertEquals("This is no longer your colony.", plain(stranger.nextComponentMessage()!!))
        assertEquals(UseUp.AT_FIRST, 256)
    }

    /** The same count decides what the page says and what it takes. */
    @Test
    fun `it never counts more than what is over in the colony`() {
        composter = newComposter()
        keep(SEEDS to 90)
        begin()
        put(house, SEEDS, 100)
        val tally = shared.goods.Tally(world, colony)
        assertEquals(mapOf(SEEDS to 10), Composting(service).open(tally, composter, isAsked = true))
        assertEquals(shared.goods.over(world, composter, SEEDS), tally.free(composter, SEEDS, Purpose.SURPLUS))
    }
}
