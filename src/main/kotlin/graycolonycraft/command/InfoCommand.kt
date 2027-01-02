package graycolonycraft.command

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Builds
import graycolonycraft.building.jobsOf
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Right
import graycolonycraft.feature.Running
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

internal const val HOW_TO_FOUND = "A colony begins with a Town Hall. Craft one from a lectern with eight planks around it, and use it on the ground."
internal const val NO_COLONY = "You have no colony yet. $HOW_TO_FOUND"

/** The colony that a command of [player] is for, see [ColonyService.meantBy]. */
internal fun ColonyService.meantBy(player: Player, right: Right): Colony? =
    meantBy(player.uniqueId, right, player.location.run { BlockPosition(world.key.toString(), blockX, blockY, blockZ) })

/** Why there is none. */
internal fun ColonyService.whyNone(player: Player): String = all().find { friends.runs(player.uniqueId, it) }
    ?.let { "You have no colony of your own. For the colony \"${it.name}\" go to its land first." } ?: NO_COLONY

private const val NO_TOWN_HALL = "Town Hall: none yet. Craft one from a lectern with eight planks around it, and use it in your claim."

/** As in "176 x 176 blocks", and what towers have won around that. */
internal val Claim.size: String get() = squareSize + outer.size.let { if (it == 0) "" else " and ${squares(it)} around it" }

private val Claim.squareSize get() = "$blocks x $blocks blocks"

/** So many chunks, as in "5 squares of 16 x 16 blocks". */
internal fun squares(chunks: Int) = "${if (chunks == 1) "1 square" else "$chunks squares"} of 16 x 16 blocks"

internal class InfoCommand(
    private val colonies: ColonyService,
    private val builds: Builds,
    private val features: () -> List<Running> = { emptyList() },
) : Subcommand {
    override val name = NAME
    override val permission = PERMISSION

    override fun run(sender: CommandSender, args: List<String>) {
        if (sender !is Player) return sender.refuse("Only a player can have a colony.")
        val colony = colonies.meantBy(sender, Right.MANAGE) ?: return sender.refuse(colonies.whyNone(sender))
        val buildings = colonies.buildingsOf(colony)
        sender.sendMessage(
            text(
                "Colony \"${colony.name}\"\n" +
                    "Level: ${colonies.hallLevelOf(colony).coerceAtLeast(1)}\n" +
                    "Center: ${colony.centre.describe()}\n" +
                    "Claim: ${land(colony)}\n" +
                    describe(colonies.jobsOf(colony)) + "\n" +
                    (if (buildings.any { it.type == Blueprints.TOWN_HALL.name }) "" else "$NO_TOWN_HALL\n") +
                    features().flatMap { it.info(colony) }.joinToString("") { "$it\n" } +
                    (if (buildings.isEmpty()) "Buildings: none" else "Buildings:" + buildings.joinToString("") { "\n- ${builds.describe(it)}" }),
                NamedTextColor.GREEN,
            ),
        )
    }

    private fun land(colony: Colony): String {
        val other = colonies.inTheWayOf(colony)
        val next = colony.level + 1
        return colony.claim.size + when {
            other != null -> ". It cannot grow: the land of the colony \"${other.name}\" is in the way"
            next !in Claim.LEVELS -> ""
            else -> ". With the Town Hall at level $next: ${colony.claimAt(next).squareSize}"
        }
    }

    companion object {
        const val NAME = "info"
        const val PERMISSION = "graycolonycraft.command.info"
    }
}
