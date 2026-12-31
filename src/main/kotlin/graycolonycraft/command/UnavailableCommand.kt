package graycolonycraft.command

import org.bukkit.command.CommandSender

internal const val SWITCHED_OFF =
    "Colonies are switched off: the colony database cannot be used. Please tell an administrator."

/** Stands in for a colony command while the colony database cannot be used. */
class UnavailableCommand(override val name: String, override val permission: String) : Subcommand {
    override fun run(sender: CommandSender, args: List<String>) = sender.refuse(SWITCHED_OFF)
}
