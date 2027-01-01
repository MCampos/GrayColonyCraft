package graycolonycraft.command

import graycolonycraft.building.Job
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Claim
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Refusal
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.command.CommandSender

/** Founds nothing: a colony begins with a Town Hall. This tells how. Its permission is needed to found one. */
class CreateCommand : Subcommand {
    override val name = NAME
    override val permission = PERMISSION

    override fun run(sender: CommandSender, args: List<String>) = sender.sendMessage(text(HOW_TO_FOUND, NamedTextColor.YELLOW))

    companion object {
        const val NAME = "create"
        const val PERMISSION = "graycolonycraft.command.create"
    }
}

internal fun Refusal.explain(): String = when (this) {
    is Refusal.OwnerHasColony -> "You already have a colony: \"${existing.name}\"."
    is Refusal.NameTaken -> "The name \"${existing.name}\" is already taken."
    is Refusal.TooClose -> "This place is too close to the colony \"${existing.name}\": there would be " +
        "${if (distance == 0) "no blocks" else "only $distance blocks"} between its land and yours, and there must be ${Claim.APART}. " +
        "Go at least $blocks blocks $way."
}

internal fun describe(colonists: List<Pair<Colonist, Job>>) = "Colonists: " +
    colonists.joinToString { (who, job) -> if (job == Job.NONE) who.name else "${who.name} (${job.title.lowercase()})" }

internal fun BlockPosition.describe() = "$x, $y, $z in $world"
