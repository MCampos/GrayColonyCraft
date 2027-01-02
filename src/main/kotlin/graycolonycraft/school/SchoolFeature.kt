package graycolonycraft.school

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Workplace
import graycolonycraft.building.designs.SCHOOL_LEVELS
import graycolonycraft.colony.Colonist
import graycolonycraft.feature.Activity
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Feature
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import org.bukkit.Material
import org.bukkit.inventory.RecipeChoice

/** Who knows what somebody has learnt as a child. */
internal interface KnowsPupils {
    /** In one sentence, for who has just grown up: the place at the School is free from now on. Null: there is nothing to tell. */
    fun farewell(who: Colonist): String?
}

/** The School, where the children of a colony learn from a teacher by day. */
internal object SchoolFeature : Feature {
    const val TYPE = "school"

    override val designs = SCHOOL_LEVELS
    override val workplaces = listOf(Workplace(TYPE, Job.TEACHER))
    override val most = mapOf(TYPE to 3)

    override fun recipes() = listOf(CoreRecipe(designs.first(), RecipeChoice.MaterialChoice(Material.BOOK)))

    override fun start(shared: Shared): Running {
        val classes = Classes(shared)
        val page = SchoolPage(shared, classes)
        val crew = Crew(shared, TYPE) { place -> Teacher(place, classes) }
        return object : Running by crew, KnowsPupils {
            override val activities = listOf<Activity>(AtSchool(shared, classes))

            override fun menuOf(building: Building): List<MenuEntry> = if (building.type == TYPE) page.entries(building) else emptyList()
            override fun about(colonist: Colonist): List<String> = page.about(colonist)
            override fun farewell(who: Colonist): String? = classes.farewell(who)

            override fun keeps(building: Building, item: Material): Int = if (item == Material.PAPER && classes.usesPaper(building)) Classes.STOCK else 0

            /** Less than half of the stock. Without children, or without a teacher, nobody writes. */
            override fun runsShortOf(building: Building, there: (Material) -> Int): Map<Material, Int> {
                if (!classes.usesPaper(building) || classes.pupilsIn(building).isEmpty() || shared.colonies.workerOf(building) == null) return emptyMap()
                val has = there(Material.PAPER)
                return if (has * 2 >= Classes.STOCK) emptyMap() else mapOf(Material.PAPER to Classes.STOCK - has)
            }

            override fun hasMoved(before: Building, now: Building) {
                crew.hasMoved(before, now)
                classes.forget(now)
            }
        }
    }
}
