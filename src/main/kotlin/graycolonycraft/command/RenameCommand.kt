package graycolonycraft.command

import graycolonycraft.colony.ColonyName
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.RenameResult
import graycolonycraft.colony.Right
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

class RenameCommand(private val colonies: ColonyService) : Subcommand {
    override val name = NAME
    override val permission = PERMISSION

    override fun run(sender: CommandSender, args: List<String>) {
        if (sender !is Player) return sender.refuse("Only a player can have a colony.")
        if (args.isEmpty()) return sender.refuse("Usage: /colony rename <name>")
        val colony = colonies.meantBy(sender, Right.MANAGE) ?: return sender.refuse(colonies.whyNone(sender))
        val colonyName = ColonyName.parse(args.joinToString(" ")) ?: return sender.refuse(ColonyName.RULE)
        colonies.rename(colony, colonyName) { result ->
            when (result) {
                is RenameResult.Renamed ->
                    sender.sendMessage(text("Your colony is now called \"${result.colony.name}\".", NamedTextColor.GREEN))
                is RenameResult.Refused -> sender.refuse(result.refusal.explain())
                RenameResult.SwitchedOff -> sender.refuse(SWITCHED_OFF)
                RenameResult.Failed -> sender.refuse("The name could not be saved. Please try again later.")
            }
        }
    }

    companion object {
        const val NAME = "rename"
        const val PERMISSION = "graycolonycraft.command.rename"
    }
}
