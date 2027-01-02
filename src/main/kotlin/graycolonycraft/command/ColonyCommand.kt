package graycolonycraft.command

import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.command.TabExecutor
import org.bukkit.entity.Entity

/** `/colony`: finds the subcommand, checks its permission and runs it. */
class ColonyCommand(subcommands: List<Subcommand>) : TabExecutor {
    private val byName = subcommands.associateBy { it.name }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        val typed = args.firstOrNull()
        val subcommand = typed?.let { byName[it.lowercase()] }
        when {
            // An NPC is a player to the server. It must never found a colony or build.
            sender is Entity && sender.hasMetadata("NPC") -> sender.refuse("An NPC cannot use /$label.")
            typed == null -> sender.sendMessage(text(usage(sender, label), NamedTextColor.YELLOW))
            subcommand == null -> sender.refuse("Unknown subcommand \"$typed\". ${usage(sender, label)}")
            !sender.hasPermission(subcommand.permission) ->
                sender.refuse("You do not have permission to use /$label ${subcommand.name} (${subcommand.permission}).")
            else -> subcommand.run(sender, args.drop(1))
        }
        return true
    }

    override fun onTabComplete(
        sender: CommandSender,
        command: Command,
        alias: String,
        args: Array<out String>,
    ): List<String> {
        val words = if (args.size == 1) {
            namesFor(sender)
        } else {
            byName[args[0].lowercase()]?.takeIf { sender.hasPermission(it.permission) }?.complete(sender, args.drop(1)).orEmpty()
        }
        return words.filter { it.startsWith(args.last(), ignoreCase = true) }
    }

    private fun usage(sender: CommandSender, label: String): String {
        val names = namesFor(sender)
        return if (names.isEmpty()) {
            "You do not have permission to use any /$label subcommand."
        } else {
            "Usage: /$label <${names.joinToString("|")}>"
        }
    }

    private fun namesFor(sender: CommandSender): List<String> =
        byName.values.filter { sender.hasPermission(it.permission) }.map { it.name }.sorted()
}

internal fun CommandSender.refuse(message: String) = sendMessage(text(message, NamedTextColor.RED))
