package graycolonycraft.placing

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.jobsOf
import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import graycolonycraft.skill.pointsAt
import graycolonycraft.skill.workFactorAt
import graycolonycraft.storage.damageOwnerIndex
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.entity.PlayerMock
import java.time.Instant
import java.util.UUID
import kotlin.math.roundToInt

/** The page "Who works where" of the Town Hall, through the whole plugin and with the real database. */
class WorkMenuTest : HallTest() {
    private val colony get() = colonies.all().single()
    private val menu: Inventory get() = player.openInventory.topInventory

    private var stored = 0

    private fun name(item: ItemStack) = PlainTextComponentSerializer.plainText().serialize(item.itemMeta.itemName())
    private fun names() = menu.contents.filterNotNull().map(::name)
    private fun words(title: String) = plain(menu.contents.single { it != null && name(it) == title }!!).joinToString(" ")

    private fun click(title: String, by: PlayerMock = player) {
        by.simulateInventoryClick(by.openInventory, ClickType.LEFT, by.openInventory.topInventory.contents.indexOfFirst { it != null && name(it) == title })
        tick(1)
    }

    private fun add(type: String, x: Int) {
        colonies.add(Building(UUID.randomUUID(), colony.id, type, 1, position(world.getBlockAt(x, 70, 20)), Look.SOUTH, BuildingState.FINISHED, Instant.now())) { stored++ }
        // Else a database that is damaged later could still refuse it.
        val before = stored
        val deadline = System.nanoTime() + 20_000_000_000
        while (stored == before) {
            check(System.nanoTime() < deadline) { "not stored" }
            tick(1)
            Thread.sleep(1)
        }
    }

    /** One builds, three work, and nobody is in the Cookhouse. */
    private fun begin() {
        orderHall()
        listOf("farm", "mine", "fishers_hut", "cookhouse").forEachIndexed { i, type -> add(type, 60 + 20 * i) }
        drain()
    }

    private fun who(type: String) = colonies.workerOf(colonies.buildingsOf(colony).single { it.type == type })?.name

    private fun openPage() {
        player.inventory.setItemInMainHand(null)
        use(spot)
        click("Who works where")
    }

    @Test
    fun `three clicks from the Town Hall somebody works elsewhere, also after a restart`() {
        begin()
        val (farmer, miner) = listOf(who("farm")!!, who("mine")!!)
        player.inventory.setItemInMainHand(null)
        use(spot)
        assertEquals("Workers needed: Cookhouse. Click to choose who works where", words("Who works where"))
        click("Who works where")
        // Nobody works there, so it is the first.
        assertEquals(listOf("Cookhouse, level 1", "Farm, level 1", "Mine, level 1", "Fisher's Hut, level 1"), names())
        assertTrue(words("Cookhouse, level 1").endsWith("Nobody works here Click to choose somebody"))
        assertTrue(words("Farm, level 1").endsWith("$farmer works here ★☆☆☆☆ Stamina 1, Athletics 1 Click to choose somebody else"))
        click("Cookhouse, level 1")
        assertEquals(4, names().size)
        assertTrue(words(farmer).startsWith("★☆☆☆☆ Adaptability 1, Knowledge 1 Farmer, in the Farm Right now $farmer "), words(farmer))
        assertTrue(words(farmer).endsWith("Click to send $farmer to the Cookhouse. The Farm will have one fewer worker. ${careful(farmer, "Adaptability")}"), words(farmer))
        click(farmer)
        assertEquals("$farmer now works in the Cookhouse.", answer())
        assertEquals(listOf(null, farmer), listOf(who("farm"), who("cookhouse")))
        // The list is open, as it is now.
        assertTrue("Nobody works here" in words("Farm, level 1"))
        click("Mine, level 1")
        assertTrue(words(farmer).endsWith("Click to send $farmer to the Mine. $miner will move to the Cookhouse. ${careful(farmer, "Strength")} ${careful(miner, "Adaptability")}"), words(farmer))
        click(farmer)
        assertEquals("$farmer now works in the Mine. $miner now works in the Cookhouse.", answer())
        restart()
        assertEquals(listOf(null, farmer, miner), listOf("farm", "mine", "cookhouse").map(::who))
    }

    private fun careful(name: String, skill: String) = "Careful: $name is a beginner at this work, with $skill 1, and will be slow at first."

    private fun give(name: String, vararg levels: Pair<Skill, Int>) = colonies.skills.set(
        colonies.colonistsOf(colony).single { it.name == name }, Skills(levels.associate { (skill, level) -> skill to pointsAt(level) }, Skill.MANA, Skill.CREATIVITY),
    )

    @Test
    fun `who suits a post best comes first, with levels and stars, and only a beginner is warned about`() {
        begin()
        val (farmer, miner, fisher) = listOf("farm", "mine", "fishers_hut").map { who(it)!! }
        give(farmer, Skill.ADAPTABILITY to 8)
        give(miner, Skill.ADAPTABILITY to 8, Skill.KNOWLEDGE to 4)
        give(fisher, Skill.ADAPTABILITY to 7, Skill.KNOWLEDGE to 60)
        val builder = colonies.jobsOf(colony).first { it.second.id == "builder" }.first.name
        give(builder, Skill.ADAPTABILITY to 50)
        openPage()
        click("Cookhouse, level 1")
        assertEquals(listOf(miner, farmer, fisher, builder), names())
        assertTrue(words(miner).startsWith("★★☆☆☆ Adaptability 8, Knowledge 4 "), words(miner))
        assertEquals(listOf(false, false, true), listOf(miner, farmer, fisher).map { "Careful: $it is a beginner" in words(it) })
    }

    @Test
    fun `a clear exchange is proposed, one click makes it, and then there is none`() {
        begin()
        val (farmer, miner) = listOf(who("farm")!!, who("mine")!!)
        give(farmer, Skill.STRENGTH to 8, Skill.STAMINA to 4)
        give(miner, Skill.STRENGTH to 1, Skill.STAMINA to 6)
        openPage()
        assertTrue("A better exchange" !in names())
        give(farmer, Skill.STRENGTH to 23, Skill.STAMINA to 4)
        openPage()
        assertEquals(
            "$farmer to the Mine: Strength 23, Stamina 4. $miner has Strength 1, Stamina 6. " +
                "$miner to the Farm: Stamina 6, Athletics 1. $farmer has Stamina 4, Athletics 1. Click to let them change places",
            words("A better exchange"),
        )
        assertEquals(farmer, who("farm"))
        // It is not what it was any more.
        give(farmer)
        click("A better exchange")
        assertEquals("Something has changed meanwhile. Please look again.", answer())
        assertEquals(farmer, who("farm"))
        give(farmer, Skill.STRENGTH to 23, Skill.STAMINA to 4)
        openPage()
        click("A better exchange")
        assertEquals("$farmer now works in the Mine. $miner now works in the Farm.", answer())
        assertEquals(listOf(miner, farmer), listOf(who("farm"), who("mine")))
        assertTrue("A better exchange" !in names())
    }

    @Test
    fun `from the Town Hall one click opens the page of somebody, and it says what they can and what holds them back`() {
        begin()
        val miner = who("mine")!!
        give(miner, Skill.STRENGTH to 23, Skill.STAMINA to 9)
        player.inventory.setItemInMainHand(null)
        use(spot)
        assertTrue(words(miner).startsWith("Miner "), words(miner))
        assertTrue("★★★☆☆ Strength 23, Stamina 9" in words(miner) && "Athletics" !in words(miner), words(miner))
        click(miner)
        assertEquals(11, names().count { ": level " in it })
        assertEquals("Strength: level 23", name(menu.getItem(19)!!))
        assertEquals(23, menu.getItem(19)!!.amount)
        val strength = words("Strength: level 23")
        assertTrue("0% of the way to level 24 The main skill for this job Main skill for: " in strength, strength)
        assertTrue("Lumberjack" in strength && "Pig herder" in strength && "Guard with a sword" in strength, strength)
        assertTrue("Second skill for: Teacher" in words("Mana: level 1") && "A gift: $miner learns this faster" in words("Mana: level 1"))
        assertEquals("Without a home nobody can learn beyond level 10. Strength cannot rise any further. $miner needs a better home to learn more.", words("No home"))
        val speed = names().single { it.startsWith("Speed of work: ") }
        assertTrue(words(speed).startsWith("Strength 23: ${((workFactorAt(23) - 1) * 100).roundToInt()}% faster Happiness 5 of 10: neither faster nor slower"), words(speed))
        click("Back to everybody")
        assertEquals(colonies.colonistsOf(colony).map { it.name } + "Back to the Town Hall", names())
        assertEquals(23, menu.contents.filterNotNull().single { name(it) == miner }.amount)
        assertEquals("Miner, in the Mine ★★★☆☆ Strength 23, Stamina 9 Gift: Mana Weakness: Creativity Click to see more", words(miner))
        // Whoever has died meanwhile.
        val body = colonies.colonistsOf(colony).single { it.name == miner }
        click(miner)
        var gone = false
        colonies.lose(body) { gone = true }
        while (!gone) {
            tick(1)
            Thread.sleep(1)
        }
        click("Back to everybody")
        assertTrue(miner !in names())
        click("Back to the Town Hall")
        assertTrue(menu.holder is ColonyMenu)
    }

    @Test
    fun `the builder and a child stay, and the page says why`() {
        begin()
        add("builders_hut", 140)
        colonies.settle(colony, child = true) {}
        while (colonies.colonistsOf(colony).size < 5) {
            tick(1)
            Thread.sleep(1)
        }
        val (builder, child) = colonies.jobsOf(colony).run { first { it.second.id == "builder" }.first.name to last().first.name }
        openPage()
        val stays = "The builder stays: there is only one, and nothing gets built without them."
        assertTrue(words("Builder's Hut, level 1").endsWith("$builder works here $stays"))
        click("Builder's Hut, level 1")
        assertTrue("Farm, level 1" in names())
        click("Farm, level 1")
        assertEquals(setOf(builder, child), names().takeLast(2).toSet())
        assertTrue(words(builder).endsWith(stays))
        assertTrue(words(child).endsWith("A child cannot work yet."))
        val before = who("farm")
        for (one in listOf(builder, child)) click(one)
        assertEquals(before, who("farm"))
    }

    @Test
    fun `what has changed since the page was drawn is refused in words, and two clicks in one tick are one`() {
        begin()
        val all = listOf("farm", "mine", "fishers_hut").map { who(it)!! }
        val (farmer, miner, fisher) = all
        openPage()
        click("Mine, level 1")
        // Somebody else is there by now.
        val people = colonies.colonistsOf(colony).associateBy { it.name }
        val mine = colonies.buildingsOf(colony).single { it.type == "mine" }
        assertNull(colonies.send(people.getValue(fisher), mine, people.getValue(miner)))
        click(farmer)
        assertEquals("$miner no longer works there. Please choose again.", answer())
        assertEquals(farmer, who("farm"))
        click("Cookhouse, level 1")
        val slots = listOf(farmer, miner).map { one -> menu.contents.indexOfFirst { it != null && name(it) == one } }
        for (slot in slots) player.simulateInventoryClick(player.openInventory, ClickType.LEFT, slot)
        tick(1)
        assertEquals(farmer, who("cookhouse"))
        assertEquals(miner, who("fishers_hut"))
    }

    @Test
    fun `when nothing can be stored any more nobody is sent, and a visitor sends nobody`() {
        begin()
        val farmer = who("farm")!!
        val visitor = newPlayer("Visitor")
        visitor.location = org.bukkit.Location(world, 100.5, 70.0, -21.5)
        visitor.inventory.setItemInMainHand(null)
        use(spot, by = visitor)
        click("Who works where", visitor)
        assertTrue(visitor.openInventory.topInventory.holder is ColonyMenu)

        openPage()
        click("Cookhouse, level 1")
        damageOwnerIndex(file, player.uniqueId)
        colonies.restyle(colony, "nordic") {}
        val deadline = System.nanoTime() + 20_000_000_000
        while (colonies.canWrite()) {
            check(System.nanoTime() < deadline) { "no answer" }
            Thread.sleep(2)
        }
        drain()
        click(farmer)
        assertEquals(SWITCHED_OFF, answer())
        assertEquals(listOf(farmer, null), listOf(who("farm"), who("cookhouse")))
    }

    @Test
    fun `the page of the builder says how fast he places and how fast he digs`() {
        begin()
        add("builders_hut", 140)
        val builder = colonies.jobsOf(colony).first { it.second.id == "builder" }.first.name
        give(builder, Skill.ADAPTABILITY to 40, Skill.ATHLETICS to 20)
        player.inventory.setItemInMainHand(null)
        use(spot)
        click(builder)
        fun faster(level: Int) = "${((workFactorAt(level) - 1) * 100).roundToInt()}% faster"
        val speed = names().single { it.startsWith("Speed of work: ") }
        assertTrue(words(speed).startsWith("Adaptability 40: ${faster(40)} Digs by Athletics 20: ${faster(20)} Happiness"), words(speed))
    }
}
