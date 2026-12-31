package graycolonycraft.command

import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.command.CommandSender

class HelloCommand(private val pluginName: String, private val pluginVersion: String) : Subcommand {
    override val name = "hello"
    override val permission = "graycolonycraft.command.hello"

    override fun run(sender: CommandSender, args: List<String>) {
        sender.sendMessage(text("Hello from $pluginName $pluginVersion", NamedTextColor.GREEN))
    }
}
