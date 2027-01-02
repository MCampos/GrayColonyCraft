package graycolonycraft.friends

import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Rank
import graycolonycraft.colony.Right
import graycolonycraft.command.Subcommand
import graycolonycraft.command.meantBy
import graycolonycraft.command.refuse
import graycolonycraft.command.whyNone
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

/** /colony friends: the same as the page, with the keyboard. [feature] is null when it does not run. */
internal class FriendsCommand(private val colonies: ColonyService, private val feature: () -> FriendsOf?) : Subcommand {
    override val name = NAME
    override val permission = PERMISSION

    override fun run(sender: CommandSender, args: List<String>) {
        if (sender !is Player) return sender.refuse("Only a player can have a colony.")
        val of = feature() ?: return sender.refuse("This does not work now. Please tell an administrator.")
        val colony = colonies.meantBy(sender, Right.FRIENDS) ?: return sender.refuse(colonies.whyNone(sender))
        val what = args.firstOrNull()?.lowercase() ?: LIST
        val rank = when {
            what == LIST && args.size <= 1 -> return sender.sendMessage(text(listOf(colony), NamedTextColor.GREEN))
            what == ADD && args.size == 2 -> Rank.FRIEND
            what == REMOVE && args.size == 2 -> Rank.NEUTRAL
            what == SET && args.size == 3 -> Rank.GIVEN.find { it.id == args[2].lowercase() }
            else -> null
        } ?: return sender.refuse("Usage: /colony $NAME, or with $ADD <player>, $REMOVE <player>, or $SET <player> <${Rank.GIVEN.joinToString("|") { it.id }}>.")
        // Who is on the list is found by the name there too: he may have been here under it for the last time.
        val one = of.known.named(args[1])?.let { it.id to it.name }
            ?: colonies.friends.listOf(colony).find { it.member.name.equals(args[1], ignoreCase = true) }?.let { it.id to it.member.name }
            ?: return sender.refuse("Nobody called \"${args[1]}\" has been on this server.")
        if (what == ADD && colonies.friends.rankOf(one.first, colony).let { it != Rank.NEUTRAL && it != Rank.HOSTILE }) {
            return sender.refuse("${one.second} is ${FriendsOf.inWords(colonies.friends.rankOf(one.first, colony))} already.")
        }
        of.give(sender, colony, one.first, one.second, rank)
    }

    private fun listOf(colony: Colony): String {
        val all = colonies.friends.listOf(colony).groupBy { it.member.rank }
        if (all.isEmpty()) return "\"${colony.name}\" has no friends yet. Add one with /colony $NAME $ADD <player>."
        return "Ranks in \"${colony.name}\":" + all.entries.joinToString("") { (rank, those) -> "\n${rank.title}: ${those.joinToString { it.member.name }}" }
    }

    override fun complete(sender: CommandSender, args: List<String>): List<String> {
        if (args.size == 1) return listOf(ADD, LIST, REMOVE, SET)
        val what = args[0].lowercase()
        if (args.size == 3 && what == SET) return Rank.GIVEN.map { it.id }
        if (args.size != 2 || sender !is Player) return emptyList()
        val colony = colonies.meantBy(sender, Right.FRIENDS) ?: return emptyList()
        val listed = colonies.friends.listOf(colony)
        val others = feature()?.known?.all().orEmpty().filter { one -> one.id != colony.owner && listed.none { it.id == one.id } }.map { it.name }
        return when (what) {
            ADD -> others
            REMOVE -> listed.map { it.member.name }
            SET -> listed.map { it.member.name } + others
            else -> emptyList()
        }
    }

    companion object {
        const val NAME = "friends"
        const val PERMISSION = "graycolonycraft.command.friends"
        private const val LIST = "list"
        private const val ADD = "add"
        private const val REMOVE = "remove"
        private const val SET = "set"
    }
}
