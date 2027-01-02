package graycolonycraft.command

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Builds
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Right
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

/** Ends a building. Each one begins with a block that the player puts down, so none can be ordered here. */
class BuildCommand(private val colonies: ColonyService, private val builds: Builds) : Subcommand {
    override val name = NAME
    override val permission = PERMISSION

    override fun run(sender: CommandSender, args: List<String>) {
        if (sender !is Player) return sender.refuse("Only a player can build.")
        val number = args.getOrNull(1)?.toIntOrNull()
        if (args.firstOrNull()?.lowercase() != CANCEL || args.size > 2 || args.size == 2 && number == null) {
            val all = Blueprints.all.values.filter { it.core != null }.map { "a ${it.title}" }
            val one = all.dropLast(1).joinToString() + " or " + all.last()
            return sender.refuse("Usage: /colony build $CANCEL. To build, craft $one and use it on the ground.")
        }
        val colony = colonies.meantBy(sender, Right.BUILD) ?: return sender.refuse(colonies.whyNone(sender))
        // It tells the owner itself, when it is stored.
        builds.cancel(colony, number, sender.uniqueId)?.let(sender::refuse)
    }

    override fun complete(args: List<String>): List<String> = if (args.size == 1) listOf(CANCEL) else emptyList()

    companion object {
        const val NAME = "build"
        const val PERMISSION = "graycolonycraft.command.build"
        private const val CANCEL = "cancel"
    }
}
