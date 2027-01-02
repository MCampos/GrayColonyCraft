package graycolonycraft.feature

import graycolonycraft.board.BoardFeature
import graycolonycraft.border.BorderFeature
import graycolonycraft.border.LandNewsFeature
import graycolonycraft.building.Blueprint
import graycolonycraft.building.BuilderFeature
import graycolonycraft.building.Job
import graycolonycraft.building.Styles
import graycolonycraft.building.Workplace
import graycolonycraft.composter.ComposterFeature
import graycolonycraft.cook.CookFeature
import graycolonycraft.courier.CourierFeature
import graycolonycraft.craft.SawmillFeature
import graycolonycraft.craft.StonemasonFeature
import graycolonycraft.crusher.CrusherFeature
import graycolonycraft.farm.FarmFeature
import graycolonycraft.fisher.FisherFeature
import graycolonycraft.food.FoodFeature
import graycolonycraft.friends.FriendsFeature
import graycolonycraft.growth.GrowthFeature
import graycolonycraft.guard.GuardFeature
import graycolonycraft.herd.HerdFeature
import graycolonycraft.home.HomeFeature
import graycolonycraft.hutsign.HutSignFeature
import graycolonycraft.life.LifeFeature
import graycolonycraft.life.ShelterFeature
import graycolonycraft.lumber.LumberFeature
import graycolonycraft.mine.MineFeature
import graycolonycraft.move.MoveFeature
import graycolonycraft.placing.StyleFeature
import graycolonycraft.postbox.PostboxFeature
import graycolonycraft.repair.RepairFeature
import graycolonycraft.request.RequestFeature
import graycolonycraft.road.RoadFeature
import graycolonycraft.school.SchoolFeature
import graycolonycraft.skill.SkillFeature
import graycolonycraft.smelt.SmeltFeature
import graycolonycraft.smith.SmithFeature
import graycolonycraft.upgrade.UpgradeFeature
import graycolonycraft.warehouse.WarehouseFeature
import graycolonycraft.work.WorkFeature

/** Every feature there is, and what they bring together. */
internal object Features {
    val standard: List<Feature> = listOf(
        BuilderFeature, LumberFeature, WarehouseFeature, HomeFeature, FarmFeature, FoodFeature, MineFeature, UpgradeFeature, RequestFeature,
        GrowthFeature, LifeFeature, ShelterFeature, StyleFeature,
        StayLoaded, BorderFeature, PickUpFeature, GuardFeature, FisherFeature, CookFeature, BoardFeature, CourierFeature,
        RepairFeature, SawmillFeature, StonemasonFeature, SmeltFeature, SmithFeature, CrusherFeature, ComposterFeature, SchoolFeature, HerdFeature, WorkFeature,
        SkillFeature,
        HutSignFeature, FriendsFeature, LandNewsFeature, MoveFeature, PostboxFeature, RoadFeature,
    )

    var all: List<Feature> = emptyList()
        private set

    /** By their name, the lowest level first, and in each level the standard style first. */
    var designs: Map<String, List<Blueprint>> = emptyMap()
        private set

    /** By the type of the building. */
    var workplaces: Map<String, Workplace> = emptyMap()
        private set

    /** By their id. */
    var jobs: Map<String, Job> = emptyMap()
        private set

    init {
        use(standard)
    }

    /** Other ones than [standard] are for tests, before the plugin is loaded. */
    fun use(features: List<Feature>) {
        val designs = features.flatMap { it.designs }.groupBy { it.name }
            .mapValues { (_, levels) -> levels.sortedWith(compareBy({ it.level }, { it.style != Blueprint.STYLE })) }
        for ((name, levels) in designs) {
            require(levels.first().style == Blueprint.STYLE) { "$name is not there in the style ${Blueprint.STYLE}" }
            val large = levels.find { it.style == Styles.largeOf(Blueprint.STYLE) }
            for (other in levels) {
                val isSmall = other.style == Styles.SMALL
                require(isSmall || Styles.all.any { it.id == Styles.lookOf(other.style) }) { "$name has the unknown style ${other.style}" }
                val like = if (Styles.isLarge(other.style)) requireNotNull(large) { "$name is not there in the style ${Styles.largeOf(Blueprint.STYLE)}" } else levels.first()
                require(other.hasCoreOf(levels.first()) && (isSmall || other.hasGroundOf(like))) { "$name, level ${other.level}, ${other.style}: it has another ground or core" }
            }
        }
        for ((look, levels) in designs.values.flatten().groupBy { it.name to it.style }) {
            val name = look.first
            require(levels.map { it.level } == (1..levels.size).toList()) { "$name has the levels ${levels.map { it.level }}" }
            levels.zipWithNext { lower, higher -> higher.whyNotOn(lower)?.let { throw IllegalArgumentException("$name, level ${higher.level}: $it") } }
        }
        all = features
        this.designs = designs
        workplaces = features.flatMap { it.workplaces }.associateBy { it.type }
        jobs = (listOf(Job.BUILDER, Job.LUMBERJACK, Job.FARMER, Job.MINER) + workplaces.values.map { it.job }).associateBy { it.id }
    }

    /** How many buildings of this type a colony may have. */
    fun most(type: String): Int = all.firstNotNullOfOrNull { it.most[type] } ?: 1
}
