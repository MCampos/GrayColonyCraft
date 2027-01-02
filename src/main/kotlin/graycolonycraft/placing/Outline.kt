package graycolonycraft.placing

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Groundwork
import graycolonycraft.building.Look
import graycolonycraft.building.Side
import graycolonycraft.building.Site
import graycolonycraft.building.Style
import graycolonycraft.building.Styles
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.needs
import graycolonycraft.building.withDirt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.move.MoveOffer
import graycolonycraft.move.RAISE_ICON
import graycolonycraft.move.raiseTitle
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f

/** The switch for the outlines of unfinished buildings, here and on the page of the Builder's Hut. */
internal val OUTLINE_ICON = Material.GLASS

internal fun outlineTitle(isOn: Boolean) = "Outline of unfinished buildings: ${if (isOn) "on" else "off"}"

/** The blocks are shown smaller than real ones, so that nobody takes them for real. */
private const val SIZE = 0.75f

/** The block [data] at this place as a small picture that only [player] sees: a display entity, which has no body and is never saved. */
internal fun World.show(plugin: Plugin, player: Player, at: BlockPosition, data: String): BlockDisplay {
    val display = spawn(Location(this, at.x.toDouble(), at.y.toDouble(), at.z.toDouble()), BlockDisplay::class.java) {
        // Before it is in the world, so that nobody else ever sees it and it is never saved.
        it.isVisibleByDefault = false
        it.isPersistent = false
        it.block = plugin.server.createBlockData(data)
        val margin = (1 - SIZE) / 2
        it.transformation = Transformation(Vector3f(margin), Quaternionf(), Vector3f(SIZE), Quaternionf())
        it.brightness = Display.Brightness(15, 15)
    }
    player.showEntity(plugin, display)
    return display
}

/**
 * Where [player] thinks of building [blueprint]: a picture of it that only this player sees, and the menu to go with it.
 */
internal class Outline(
    private val plugin: Plugin,
    val player: Player,
    blueprint: Blueprint,
    place: BlockPosition,
    /** The building that is to stand here instead of where it is. Null: it is a new one. */
    val moves: Building? = null,
) : LookOnly {
    private val menu: Inventory = plugin.server.createInventory(
        // Large enough for the materials of every style, and for dirt.
        this, NEEDS + rowsFor(stylesOf(blueprint).maxOf { kindsOf(it) } + 1), text(blueprint.title),
    )
    private val shown = mutableListOf<BlockDisplay>()

    /** In the style that is picked. This is what the outline and its menu show, and what is ordered. */
    var blueprint: Blueprint = blueprint
        private set

    var site: Site = facing(place)
        private set

    /** Ends it after a while. */
    var timer: BukkitTask? = null

    /** What the builder does to the ground first, as the menu has last shown it. */
    var ground: Groundwork? = null
        private set

    /** Whether it stays after the yes until the building is done, see [Ghosts]. */
    var stays = true

    /** What he gets at the new place. Null: it is no move. */
    var offer: MoveOffer? = null

    /** The building goes up again by itself after the move, up to the level in the [offer]. */
    var rises = false

    /** A click waits for the next tick. Until then no other one counts. */
    var clicked = false

    override fun getInventory(): Inventory = menu

    private fun facing(place: BlockPosition) = Site.around(place, Look.ofYaw(player.yaw), blueprint)

    /** To [place], with the front to the player. */
    fun moveTo(place: BlockPosition) {
        site = facing(place)
        draw()
    }

    /** The core stays where it is. */
    fun turn(side: Side) {
        site = Site.around(site.at(blueprint.core!!.cell), site.look.turnedTo(side), blueprint)
        draw()
    }

    /** The style whose picture is in this [slot] of the menu, or null. */
    fun styleAt(slot: Int): Style? = if (slot < STYLES) null else Styles.of(blueprint.name).getOrNull(slot - STYLES)

    /** Shows the building in another [style]. It has the same ground and the same core, so its place stays. */
    fun pick(style: Style) {
        if (style.id == Styles.lookOf(blueprint.style)) return
        blueprint = Blueprints.newest(blueprint.name, style.id) ?: return
        draw()
    }

    fun draw() {
        clear()
        val world = player.world
        if (!world.hasLoaded(site, blueprint)) return
        for ((cell, part) in blueprint.parts) {
            val at = site.at(cell)
            shown += world.show(plugin, player, at, site.blockString(part))
        }
    }

    /** Draws again what the server has dropped with its chunk, or somebody has removed. */
    fun drawIfGone() {
        if (shown.isEmpty() || shown.any { !it.isValid }) draw()
    }

    fun clear() {
        shown.forEach { it.remove() }
        shown.clear()
    }

    /**
     * [refusal] is why the building cannot be here. Null: it can, and [founds] is the name of the colony that begins with it, if one does, and
     * [warning] what else its owner should know, and [promise] what the building brings. [default] is the id of the style of the colony, and [ground] what has to be done there first.
     * [hasHut]: there is a Builder's Hut already, which pays also for another one.
     */
    fun fillMenu(refusal: String?, default: String, founds: String? = null, warning: String? = null, ground: Groundwork? = null, hasHut: Boolean = false, promise: String? = null) {
        this.ground = ground
        menu.setItem(TURN_LEFT, button(Material.ARROW, "Turn left"))
        menu.setItem(TURN_RIGHT, button(Material.ARROW, "Turn right"))
        menu.setItem(
            CONFIRM,
            if (refusal == null) {
                val colony = if (founds == null) "" else "This founds your colony \"$founds\", with its center here. "
                val cost = if (blueprint.name == Blueprints.BUILDERS_HUT.name && !hasHut) {
                    "Below is what you have to put into its chest afterwards."
                } else if (blueprint.isOwnersBox) {
                    "It costs nothing more, and is ready at once."
                } else {
                    "Below is what it costs, paid from the chest of your Builder's Hut."
                }
                val explanation = if (moves == null) "${colony}This uses up one ${blueprint.title}. $cost"
                else "Your ${blueprint.title} moves here. ${offer?.lines.orEmpty().joinToString(" ")} The old one stays until everything has been carried over. Below is what level 1 costs, paid from the chest of your Builder's Hut."
                val more = listOfNotNull(warning, ground?.warning).flatMap { it.inLines() }.map { it.color(NamedTextColor.YELLOW) }
                picture(Material.LIME_CONCRETE, "Build it here", explanation.inLines() + promise?.inLines().orEmpty().map { it.color(NamedTextColor.GREEN) } + ground?.outlook.orEmpty().flatMap { it.inLines() } + more)
            } else {
                button(Material.BARRIER, "It does not fit here", refusal)
            },
        )
        menu.setItem(CANCEL, button(Material.RED_CONCRETE, "Cancel", if (moves == null) "The outline goes away, and you keep the block." else "The outline goes away, and the building stays where it is."))
        val after = if (stays) "After your yes you go on seeing what is still to be built. Each block of the outline goes when the real one is there."
        else "After your yes the outline goes away."
        val click = line(if (stays) "Click to turn it off" else "Click to turn it on", NamedTextColor.YELLOW)
        menu.setItem(SWITCH, picture(OUTLINE_ICON, outlineTitle(stays), after.inLines() + click))
        menu.setItem(RISE, offer?.upTo?.let { level ->
            val then = if (rises) "After the move the next levels are ordered one after another, each when its material is in store. You can turn that off at any time."
            else "After the move it stays as it is at its new place. You can order its upgrades yourself."
            picture(RAISE_ICON, raiseTitle(level, rises), then.inLines() + line(if (rises) "Click to turn it off" else "Click to turn it on", NamedTextColor.YELLOW))
        })
        Styles.of(blueprint.name).take(NEEDS - STYLES).forEachIndexed { i, style -> menu.setItem(STYLES + i, picture(style, default)) }
        val world = player.world
        val needs = if (world.hasLoaded(site, blueprint)) withDirt(world.needs(site, blueprint, null), ground?.dirtNeeded ?: 0, null) else emptyList()
        for (slot in NEEDS until menu.size) {
            menu.setItem(slot, needs.getOrNull(slot - NEEDS)?.let { it.picture(it.needed, listOf(line("Needed: ${it.needed}"))) })
        }
    }

    private fun picture(style: Style, default: String): ItemStack {
        val isMissing = style.id == Blueprint.STYLE && Styles.of(blueprint.name).none { it.id == default }
        val about = when {
            isMissing -> "There is no ${blueprint.title} in the style of your colony, ${Styles.titleOf(default)}."
            style.id == default -> "The style of your colony."
            else -> ""
        }
        val state = if (style.id == Styles.lookOf(blueprint.style)) line("Picked", NamedTextColor.GREEN) else line("Click to pick it", NamedTextColor.YELLOW)
        return picture(Material.matchMaterial(style.block)!!, style.title, about.inLines() + state)
    }

    private fun button(material: Material, name: String, explanation: String = ""): ItemStack =
        picture(material, name, explanation.inLines())

    companion object {
        const val TURN_LEFT = 1
        const val TURN_RIGHT = 2

        /** Whether the outline stays. */
        const val SWITCH = 3
        const val CONFIRM = 5

        /** Of a move: whether the building goes up again by itself. */
        const val RISE = 6
        const val CANCEL = 7

        /** From here on one picture for each style, and in the rows after it the material. */
        const val STYLES = 9
        const val NEEDS = 18

        private fun stylesOf(blueprint: Blueprint) = Styles.of(blueprint.name).mapNotNull { Blueprints.newest(blueprint.name, it.id) }
        private fun kindsOf(blueprint: Blueprint) = blueprint.steps.filter { it !== blueprint.core }.distinctBy { it.item }.size
    }
}
