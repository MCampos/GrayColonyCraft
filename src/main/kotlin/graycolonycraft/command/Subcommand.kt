package graycolonycraft.command

import org.bukkit.command.CommandSender

/** One word after `/colony`. Register it in [graycolonycraft.GrayColonyCraftPlugin.onEnable]. */
interface Subcommand {
    /** Lower case, as the player types it. */
    val name: String

    /** Declared in plugin.yml. [ColonyCommand] checks it before [run]. */
    val permission: String

    /** [args] holds what follows the subcommand's own name. */
    fun run(sender: CommandSender, args: List<String>)

    /** Every word that can stand at the last place of [args]. [ColonyCommand] keeps those that fit what is typed. */
    fun complete(args: List<String>): List<String> = emptyList()

    /** The same when it depends on who types. */
    fun complete(sender: CommandSender, args: List<String>): List<String> = complete(args)
}
