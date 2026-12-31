package graycolonycraft.border

import graycolonycraft.command.SWITCHED_OFF
import graycolonycraft.command.Subcommand
import graycolonycraft.command.refuse
import graycolonycraft.feature.Running
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

/** `/colony border`: shows the borders to the player, and hides them again. The [features] are those that run just now. */
internal class BorderCommand(private val features: () -> List<Running>) : Subcommand {
    override val name = NAME
    override val permission = PERMISSION

    override fun run(sender: CommandSender, args: List<String>) {
        if (sender !is Player) return sender.refuse("Only a player can see a border.")
        val borders = features().filterIsInstance<Borders>().firstOrNull() ?: return sender.refuse(SWITCHED_OFF)
        val message = if (borders.toggle(sender)) {
            "You see the borders of the colonies near you now: yours is orange, those of others are grey. Use /colony border again to hide them."
        } else {
            "The borders are hidden again. You still see them while you hold a building block."
        }
        sender.sendMessage(text(message, NamedTextColor.GREEN))
    }

    companion object {
        const val NAME = "border"
        const val PERMISSION = "graycolonycraft.command.border"
    }
}
