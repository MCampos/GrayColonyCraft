package graycolonycraft.building

import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Features
import org.bukkit.Material

/**
 * What a colonist does. The database holds the [id]: never change one. [above] comes before the name above its head. The game shows 16
 * characters there and a name has up to 8 letters, so "Lumberjack" is too long for it. [icon] is its picture in the menu.
 */
data class Job(val id: String, val title: String, val above: String, val icon: Material) {
    companion object {
        val BUILDER = Job("builder", "Builder", "Builder ", Material.IRON_AXE)
        val LUMBERJACK = Job("lumberjack", "Lumberjack", "Woodman ", Material.OAK_LOG)
        val FARMER = Job("farmer", "Farmer", "Farmer ", Material.WHEAT)
        val MINER = Job("miner", "Miner", "Miner ", Material.IRON_PICKAXE)

        // Each of these is known to the game as soon as a feature has a workplace for it.
        val SAWYER = Job("sawyer", "Sawyer", "Sawyer ", Material.OAK_PLANKS)
        val STONEMASON = Job("stonemason", "Stonemason", "Mason ", Material.STONECUTTER)
        val SMELTER = Job("smelter", "Smelter", "Smelter ", Material.BLAST_FURNACE)
        val BLACKSMITH = Job("blacksmith", "Blacksmith", "Smith ", Material.ANVIL)
        val GRINDER = Job("grinder", "Grinder", "Grinder ", Material.GRINDSTONE)
        val GARDENER = Job("gardener", "Gardener", "Garden ", Material.COMPOSTER)
        val HERDER = Job("herder", "Herder", "Herder ", Material.LEAD)
        val TEACHER = Job("teacher", "Teacher", "Teacher ", Material.LECTERN)

        // Nobody has one of these two stored. They are what the others are shown as.
        val CHILD = Job("child", "Child", "Child ", Material.EGG)
        val NONE = Job("none", "Colonist", "", Material.NAME_TAG)
    }
}

/** So many with [job] as [workers] says for its level work in each building of this [type] as soon as it is finished. */
class Workplace(val type: String, val job: Job, val workers: (level: Int) -> Int = { 1 })

/** How many can work here now, one at each post. While it goes up those of the level below. */
internal val Building.posts: Int get() = Features.workplaces[type]?.workers?.invoke(if (isUpgraded) level - 1 else level) ?: 1

/** The one place that says who does what, in the order of [ColonyService.colonistsOf]. */
fun ColonyService.jobsOf(colony: Colony): List<Pair<Colonist, Job>> = colonistsOf(colony).map { who ->
    val life = lifeOf(who)
    // A job that this version does not know stays stored.
    who to if (life.childSince != null) Job.CHILD else life.job?.let(Features.jobs::get) ?: Job.NONE
}
