package graycolonycraft.growth

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Store
import graycolonycraft.building.counted
import graycolonycraft.building.jobsOf
import graycolonycraft.building.namesFor
import graycolonycraft.building.plain
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Settings
import graycolonycraft.colony.StoreResult
import graycolonycraft.colony.runnerOf
import graycolonycraft.colony.tell
import graycolonycraft.command.refuse
import graycolonycraft.feature.Call
import graycolonycraft.feature.Feature
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.food.hasFoodForAll
import graycolonycraft.food.worldOf
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.placing.rowsFor
import graycolonycraft.school.KnowsPupils
import graycolonycraft.skill.PageMenu
import graycolonycraft.skill.Price
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import graycolonycraft.skill.Traveler
import graycolonycraft.skill.bestTradeFor
import graycolonycraft.skill.icon
import graycolonycraft.skill.ofChild
import graycolonycraft.skill.starsFor
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player
import java.time.Duration
import java.util.Locale
import java.util.UUID

/** Children, travellers who want to stay, and the way back to four colonists. */
internal object GrowthFeature : Feature {
    override fun start(shared: Shared): Running = Growth(shared)
}

/** A day of the game. Everything here is in minutes in which the owner is online. */
internal const val DAY_MINUTES = 20
internal const val CHILDHOOD = 5 * DAY_MINUTES
internal const val BETWEEN_BIRTHS = 2 * DAY_MINUTES

/** From when a traveller has gone, or has stayed, to the next one. The first one comes a day after the start. */
internal const val BETWEEN_TRAVELLERS = 3 * DAY_MINUTES

private const val HAPPY_ENOUGH = 5.0

/**
 * The age of a child in minutes, null for a grown one. What is stored moves back by a minute with each minute that counts. So the time between it
 * and the arrival is the age, also after a restart.
 */
internal fun ColonyService.ageOf(who: Colonist): Int? =
    lifeOf(who).childSince?.let { Duration.between(it, who.createdAt).toMinutes().toInt().coerceAtLeast(0) }

private class Growth(private val shared: Shared) : Running {
    /** Not stored, but for who waits: after a start it begins again. */
    private class Clock {
        /** How long somebody has been needed, see [needsSomebody]. */
        var tooFew = 0
        var sinceBirth = BETWEEN_BIRTHS
        var untilTraveller = DAY_MINUTES

        /** Who waits for an answer, and for how long he still does. Null: there is nobody. */
        var guest: Traveler? = null
        var stays = 0
    }

    private val colonies = shared.colonies
    private val newcomers = Newcomers(colonies)
    private val visitors = Visitors(shared, { clockOf(it).guest != null }, ::showAnswers)

    /** By the id of the colony. */
    private val clocks = HashMap<UUID, Clock>()

    init {
        shared.plugin.server.scheduler.runTaskTimer(shared.plugin, Runnable { colonies.all().forEach(::minute) }, MINUTE_TICKS, MINUTE_TICKS)
    }

    private fun clockOf(colony: Colony) = clocks.getOrPut(colony.id) {
        // Who waited before a restart still does, and has time again.
        Clock().apply {
            guest = hallOfGuest(colony)?.let { colonies.settingIn(it, Settings.TRAVELER) }?.let(::Traveler)
            if (guest != null) stays = DAY_MINUTES
        }
    }

    /** Who waits is stored with the Town Hall. When that fails the log says so, and he would be gone, or there again, after a restart. */
    private fun remember(colony: Colony, guest: Traveler?) {
        if (guest != null) shared.townHallOf(colony)?.let { colonies.setIn(it, Settings.TRAVELER, guest.number) {} }
        else hallOfGuest(colony)?.let { colonies.setIn(it, Settings.TRAVELER, null) {} }
    }

    /** The Town Hall with which it is stored that somebody waits. */
    private fun hallOfGuest(colony: Colony): Building? =
        colonies.buildingsOf(colony).find { it.type == Blueprints.TOWN_HALL.name && colonies.settingIn(it, Settings.TRAVELER) != null }

    private fun minute(colony: Colony) {
        if (colonies.runnerOf(colony, shared.plugin.server) == null) return
        val clock = clockOf(colony)
        growUp(colony)
        comeBack(colony, clock)
        travel(colony, clock)
        beBorn(colony, clock)
    }

    private fun tell(colony: Colony, message: String, also: Player? = null) = colonies.tell(colony, shared.plugin.server, text(message, NamedTextColor.GREEN), also)

    // ---- Children

    private fun ageOf(who: Colonist): Int? = colonies.ageOf(who)

    private fun growUp(colony: Colony) {
        for (who in colonies.colonistsOf(colony)) {
            val age = ageOf(who) ?: continue
            val grown = age + 1 >= CHILDHOOD
            // The service gives it a job in the same call.
            colonies.change(who) { it.copy(childSince = if (grown) null else it.childSince?.minus(Duration.ofMinutes(1))) }
            if (!grown) continue
            val job = colonies.jobsOf(colony).find { it.first.id == who.id }?.second ?: Job.NONE
            val work = if (job == Job.NONE) "has no job yet" else "is a ${job.title.lowercase()} now"
            val school = shared.running.firstNotNullOfOrNull { (it as? KnowsPupils)?.farewell(who) }?.let { " $it" }.orEmpty()
            tell(colony, "${who.name} has grown up and $work.$school")
        }
    }

    private fun beBorn(colony: Colony, clock: Clock) {
        clock.sinceBirth++
        val people = colonies.colonistsOf(colony)
        // The youngest child still knows it after a restart.
        val last = minOf(clock.sinceBirth, people.mapNotNull(::ageOf).minOrNull() ?: BETWEEN_BIRTHS)
        if (last < BETWEEN_BIRTHS || people.isEmpty() || !newcomers.hasBed(colony)) return
        if (people.map { colonies.lifeOf(it).happiness }.average() < HAPPY_ENOUGH || !shared.hasFoodForAll(colony)) return
        val family = newcomers.familyIn(colony)
        val skills = Skills.ofChild(family.parents.map(colonies.skills::of))
        newcomers.join(colony, child = true, skills = skills, home = family.home) { child ->
            if (child == null) return@join
            clock.sinceBirth = 0
            val trade = bestTradeFor(skills)?.let { " ${child.name} may become a good ${it.title.lowercase()}." }.orEmpty()
            tell(colony, "${child.name} was born in ${colony.name}!$trade Ready to work in ${CHILDHOOD / DAY_MINUTES} days.")
        }
    }

    // ---- Back to four

    /** Also when there are only children: nobody would work until the first one is grown up. */
    private fun needsSomebody(colony: Colony): Boolean {
        val people = colonies.colonistsOf(colony)
        return people.size < Colonist.FIRST || people.all { colonies.lifeOf(it).childSince != null }
    }

    /** Without food or price: a colony that has lost its people could have none of them. Only the limit counts, and with fewer than four there is room. */
    private fun comeBack(colony: Colony, clock: Clock) {
        if (!needsSomebody(colony)) {
            clock.tooFew = 0
            return
        }
        if (++clock.tooFew < DAY_MINUTES) return
        newcomers.join(colony, child = false) { new ->
            // Not stored: it is tried again a minute later.
            if (new == null) return@join
            clock.tooFew = 0
            tell(colony, "${new.name} heard that ${colony.name} needs people and has joined the colony.")
        }
    }

    // ---- Travellers

    private fun travel(colony: Colony, clock: Clock) {
        if (clock.guest != null) {
            if (--clock.stays > 0) return
            sendAway(colony, clock)
            tell(colony, "The traveler at the Town Hall of ${colony.name} has moved on.")
            return
        }
        if (clock.untilTraveller > 0) clock.untilTraveller--
        if (clock.untilTraveller > 0 || newcomers.isBusy(colony) || !newcomers.hasRoom(colony)) return
        val hall = shared.townHallOf(colony) ?: return
        val guest = Traveler.comingTo(colonies.hallLevelOf(colony))
        clock.guest = guest
        clock.stays = DAY_MINUTES
        remember(colony, guest)
        val at = hall.lectern()?.let { " at ${it.x}, ${it.y}, ${it.z}" }.orEmpty()
        val how = if (visitors.look(colony)) "Right-click the traveler near the lectern$at, or use the lectern," else "Use the lectern$at"
        tell(
            colony,
            "A traveler has arrived at the Town Hall of ${colony.name} and would like to stay, in exchange for ${describe(guest.price)}. ${bestOf(guest)}. " +
                "$how to answer within $DAY_MINUTES minutes.",
        )
    }

    private fun sendAway(colony: Colony, clock: Clock) {
        remember(colony, null)
        leave(colony, clock)
    }

    private fun leave(colony: Colony, clock: Clock) {
        clock.guest = null
        clock.untilTraveller = BETWEEN_TRAVELLERS
        visitors.leave(colony.id)
    }

    private fun describe(price: Price) = counted(price.count, price.item.key.key)

    /** As in "Best skills: Strength 18, Focus 11. Best job: lumberjack". */
    private fun bestOf(guest: Traveler): String =
        listOfNotNull("Best skills: ${twoBestOf(guest)}", bestTradeFor(guest.skills)?.let { "Best job: ${it.title.lowercase()}" }).joinToString(". ")

    private fun twoBestOf(guest: Traveler) = guest.skills.best(2).joinToString { "${it.title} ${guest.skills.levelOf(it)}" }

    /** [guest] is who was on the page: meanwhile another one may wait, with another price. */
    private fun takeIn(player: Player, colony: Colony, guest: Traveler) {
        val clock = clockOf(colony)
        val stays = clock.stays
        val price = guest.price
        if (clock.guest !== guest) return player.refuse("The traveler is no longer there.")
        if (!colonies.canWrite()) return player.refuse("Nobody can join now: the colony data cannot be saved. The server log says why.")
        if (newcomers.isBusy(colony)) return player.refuse("Somebody is already joining ${colony.name}. Try again in a moment.")
        if (!newcomers.hasRoom(colony)) {
            return player.refuse("${colony.name} is full: it has room for ${newcomers.limitOf(colony)} colonists. Build or upgrade a Residence for more beds.")
        }
        val world = shared.worldOf(colony)
        val store = world?.let { shared.stores.ofColony(it, colony) }
            ?: return player.refuse("There is no store to pay from. Build a Builder's Hut first.")
        store.whyNot?.let { return player.refuse("Nothing can be paid: $it.") }
        val item = price.item.key.key
        if (!store.take(item, price.count)) {
            val there = store.count(item)
            return player.refuse("You need ${price.count - there} more ${namesFor(price.count - there, item)}: the traveler wants ${price.count}, and there are only $there in ${store.name}.")
        }
        val hall = hallOfGuest(colony)
        // From here on nobody can pay for the same one again. That he waits is taken out of the storage in the step that stores him as a colonist.
        leave(colony, clock)
        var result = StoreResult.STORED
        val comes = newcomers.join(colony, child = false, failed = { result = it }, skills = guest.skills, waitedAt = hall) { new ->
            if (new != null) {
                tell(colony, "${new.name} has joined ${colony.name} for ${describe(price)}.", again(player))
            } else if (result != StoreResult.SWITCHED_OFF) {
                // The traveller is not stored for sure.
                giveBack(world, store, price)
                clock.guest = guest
                clock.stays = stays
                again(player)?.refuse("The traveler could not join ${colony.name}, and what was paid is back in the store. Try again later.")
            } else {
                // It may be stored all the same, and would then be there after the next start.
                again(player)?.refuse("The colony data can no longer be saved. You will see after the next server restart whether the traveler has joined.")
            }
        }
        check(comes) { "there was room a moment ago" }
    }

    /** The [player] as he is there now: after leaving and coming back he is another object. */
    private fun again(player: Player) = shared.plugin.server.getPlayer(player.uniqueId)

    /** What does not fit any more lies at the store. */
    private fun giveBack(world: World, store: Store, price: Price) {
        val left = store.put(price.item, price.count)
        if (left == 0) return
        val at = store.chest
        world.dropItem(Location(world, at.x + 0.5, at.y + 1.0, at.z + 0.5), plain(price.item.key.key).apply { amount = left })
    }

    // ---- For the owner

    override fun menu(colony: Colony): List<MenuEntry> {
        val clock = clockOf(colony)
        val guest = clock.guest ?: return emptyList()
        val lines = "${bestOf(guest)}.".inLines() + "Would like to stay, and will wait ${minutes(clock.stays)}. Click to answer.".inLines()
        return listOf(
            MenuEntry(picture(Material.LEATHER_BOOTS, "A traveler", lines)) { showAnswers(it, colony) },
        )
    }

    private fun showAnswers(player: Player, colony: Colony) =
        shared.open(player, ClickMenu(shared.plugin.server, "A traveler", colony) { answers(colony) })

    override fun close() = visitors.close()

    override fun calls(colony: Colony): List<Call> {
        val clock = clockOf(colony)
        if (clock.guest == null) return emptyList()
        val words = "A traveler would like to stay, and will wait at the Town Hall for ${minutes(clock.stays)}. Use the lectern there to answer."
        return listOf(Call("A traveler waits", words, "Answer the traveler at the Town Hall"))
    }

    private fun answers(colony: Colony): List<MenuEntry> {
        val guest = clockOf(colony).guest ?: return listOf(MenuEntry(picture(Material.LEATHER_BOOTS, "Nobody is waiting", emptyList())))
        return listOf(
            MenuEntry(picture(Material.NAME_TAG, "What the traveler can do", skillsOf(guest))) { showSkills(it, colony, guest) },
            MenuEntry(picture(guest.price.item, "Take in for ${describe(guest.price)}", "Paid from the colony's store".inLines())) { takeIn(it, colony, guest) },
            MenuEntry(picture(Material.BARRIER, "Send away", emptyList())) {
                val clock = clockOf(colony)
                if (clock.guest === guest) sendAway(colony, clock)
            },
        )
    }

    private fun skillsOf(guest: Traveler): List<Component> {
        val best = "Best skills: ${twoBestOf(guest)}".inLines()
        val trade = bestTradeFor(guest.skills)?.let { "Best job: ${it.title} ${starsFor(guest.skills.levelOf(it.skills.main))}".inLines() }.orEmpty()
        return best + trade + line("Click to see all skills", NamedTextColor.YELLOW)
    }

    /** All skills of [guest], the best first. The number at a picture is the level. */
    private fun showSkills(player: Player, colony: Colony, guest: Traveler) = shared.open(
        player,
        PageMenu(shared.plugin.server, "A traveler", colony) {
            val skills = guest.skills
            val all = skills.best(Skill.entries.size).map { skill ->
                val notes = listOfNotNull(
                    line("A gift: learns this faster", NamedTextColor.GREEN).takeIf { skill == skills.gift },
                    line("A weakness: learns this more slowly", NamedTextColor.RED).takeIf { skill == skills.weakness },
                )
                val level = skills.levelOf(skill)
                MenuEntry(picture(skill.icon, "${skill.title}: level $level", notes).apply { amount = level })
            }
            val back = MenuEntry(picture(Material.ARROW, "Back to the answers", emptyList())) { showAnswers(it, colony) }
            all.withIndex().associate { (slot, entry) -> slot to entry } + (rowsFor(all.size) to back)
        },
    )

    /** Only what there is to say. */
    override fun info(colony: Colony): List<String> {
        val clock = clockOf(colony)
        val people = colonies.colonistsOf(colony)
        val ages = people.mapNotNull(::ageOf)
        return listOfNotNull(
            ages.maxOrNull()?.let { "Children: ${ages.size}, the oldest grows up in ${days(CHILDHOOD - it)} days" },
            when {
                !needsSomebody(colony) -> null
                newcomers.hasRoom(colony) -> "Somebody will join the colony in ${(DAY_MINUTES - clock.tooFew).coerceAtLeast(1)} minutes"
                else -> "There are no adults, and nobody can join: all ${newcomers.limitOf(colony)} places are taken"
            },
            clock.guest?.let { "A traveler will wait at the Town Hall for ${minutes(clock.stays)}" },
        )
    }

    override fun about(colonist: Colonist): List<String> = listOfNotNull(ageOf(colonist)?.let { "Grows up in ${days(CHILDHOOD - it)} days" })

    private fun minutes(left: Int) = if (left == 1) "1 more minute" else "$left more minutes"

    private fun days(minutes: Int) = "%.1f".format(Locale.ROOT, minutes.toDouble() / DAY_MINUTES)

    private companion object {
        const val MINUTE_TICKS = 1200L
    }
}
