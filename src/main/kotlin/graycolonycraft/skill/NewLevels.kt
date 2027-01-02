package graycolonycraft.skill

import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.hearersOf
import graycolonycraft.colony.tell
import graycolonycraft.feature.Shared
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Particle
import org.bukkit.Sound
import java.util.UUID

/** Whoever is near sees and hears that a colonist has a new level. The owner reads only of each tenth one of a grown one, at most once a minute. */
internal class NewLevels(private val shared: Shared) {
    private class News(val who: Colonist, val skill: Skill, val level: Int)

    /** The highest level that was shown since the start: a skill may fall a little and come back. */
    private val shown = HashMap<Pair<UUID, Skill>, Int>()

    /** By the id of the colony: what its owner has not read yet, and in which tick he has read something. */
    private val waiting = HashMap<UUID, MutableList<News>>()
    private val told = HashMap<UUID, Int>()

    fun learnt(who: Colonist, before: Skills, after: Skills) {
        var isNew = false
        // What a child has learnt its owner reads once, when it grows up.
        val isChild = shared.colonies.lifeOf(who).childSince != null
        for (skill in Skill.entries) {
            val level = after.levelOf(skill)
            val last = maxOf(before.levelOf(skill), shown[who.id to skill] ?: 0)
            if (level <= last) continue
            isNew = true
            shown[who.id to skill] = level
            if (isChild || level / TENTH == last / TENTH) continue
            val news = waiting.getOrPut(who.colony, ::mutableListOf)
            news.removeAll { it.who.id == who.id && it.skill == skill }
            news += News(who, skill, level / TENTH * TENTH)
        }
        if (!isNew) return
        sparkle(who)
        shared.colonies.all().find { it.id == who.colony }?.let(::tell)
    }

    private fun sparkle(who: Colonist) {
        val place = shared.people.personOf(who)?.body?.location ?: return
        val world = place.world ?: return
        world.spawnParticle(Particle.HAPPY_VILLAGER, place.clone().add(0.0, 1.2, 0.0), 15, 0.4, 0.6, 0.4, 0.0)
        world.playSound(place, Sound.ENTITY_PLAYER_LEVELUP, 0.3f, 1.5f)
    }

    /** What waits for the owner of [colony], when it is time. Asked again every few seconds. */
    fun tell(colony: Colony) {
        if (colony.id !in waiting) return
        val now = shared.plugin.server.currentTick
        if (told[colony.id]?.let { now - it < MINUTE } == true) return
        if (shared.colonies.hearersOf(colony, shared.plugin.server).isEmpty()) return
        val there = shared.colonies.colonistsOf(colony).map { it.id }.toSet()
        val news = waiting.remove(colony.id).orEmpty().filter { it.who.id in there }
        if (news.isEmpty()) return
        told[colony.id] = now
        val first = news.first().run { "${who.name} has reached level $level in ${skill.title}" }
        val others = news.drop(1).take(MOST - 1).joinToString("") { ", ${it.who.name} level ${it.level} in ${it.skill.title}" }
        val more = if (news.size > MOST) ", and there are ${news.size - MOST} more new levels" else ""
        shared.colonies.tell(colony, shared.plugin.server, text("$first$others$more.", NamedTextColor.GREEN))
    }

    private companion object {
        const val TENTH = 10
        const val MINUTE = 1200

        /** So many are named in one message. */
        const val MOST = 3
    }
}
