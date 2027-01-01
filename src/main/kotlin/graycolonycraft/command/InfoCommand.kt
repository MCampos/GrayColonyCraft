package graycolonycraft.command

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Builds
import graycolonycraft.building.jobsOf
import graycolonycraft.colony.Claim
import graycolonycraft.colony.ColonyService
import graycolonycraft.feature.Running
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

internal const val HOW_TO_FOUND = "A colony begins with a Town Hall. Craft one from a lectern with eight planks around it, and use it on the ground."
internal const val NO_COLONY = "You have no colony yet. $HOW_TO_FOUND"

private const val NO_TOWN_HALL = "Town Hall: none yet. Craft one from a lectern with eight planks around it, and use it in your claim."

internal class InfoCommand(
    private val colonies: ColonyService,
    private val builds: Builds,
    private val features: () -> List<Running> = { emptyList() },
) : Subcommand {
    override val name = NAME
    override val permission = PERMISSION

    override fun run(sender: CommandSender, args: List<String>) {
        if (sender !is Player) return sender.refuse("Only a player can have a colony.")
        val colony = colonies.ownedBy(sender.uniqueId)
            ?: return sender.refuse(NO_COLONY)
        val buildings = colonies.buildingsOf(colony)
        sender.sendMessage(
            text(
                "Colony \"${colony.name}\"\n" +
                    "Level: ${colony.level}\n" +
                    "Center: ${colony.centre.describe()}\n" +
                    "Claim: ${Claim.SIDE} x ${Claim.SIDE} chunks\n" +
                    describe(colonies.jobsOf(colony)) + "\n" +
                    (if (buildings.any { it.type == Blueprints.TOWN_HALL.name }) "" else "$NO_TOWN_HALL\n") +
                    features().flatMap { it.info(colony) }.joinToString("") { "$it\n" } +
                    (if (buildings.isEmpty()) "Buildings: none" else "Buildings:" + buildings.joinToString("") { "\n- ${builds.describe(it)}" }),
                NamedTextColor.GREEN,
            ),
        )
    }

    companion object {
        const val NAME = "info"
        const val PERMISSION = "graycolonycraft.command.info"
    }
}
