package graycolonycraft.life

import graycolonycraft.colony.BlockPosition
import org.bukkit.GameRules
import org.bukkit.World

/** The weather by which colonists go inside. */
internal object Weather {
    /** The game counts the time to the next thunder in clear weather too, so [World.isThundering] alone does not mean that there is any. */
    fun isThunder(world: World): Boolean = world.environment == World.Environment.NORMAL && world.hasStorm() && world.isThundering

    /**
     * Whether it rains or snows around [centre], or will in at most [soon] ticks. In the biomes of the overworld without rain and snow, such as
     * the desert, the humidity is 0, and it is in no other.
     */
    fun isWet(world: World, centre: BlockPosition, soon: Int = 0): Boolean {
        if (world.environment != World.Environment.NORMAL || !(world.hasStorm() || isRainWithin(world, soon))) return false
        return world.getHumidity(centre.x, centre.y, centre.z) > 0
    }

    /** After a time of clear weather that somebody has ordered, the game lets it rain at once. */
    private fun isRainWithin(world: World, ticks: Int): Boolean =
        world.getGameRuleValue(GameRules.ADVANCE_WEATHER) != false && (world.clearWeatherDuration.takeIf { it > 0 } ?: world.weatherDuration) in 1..ticks
}
