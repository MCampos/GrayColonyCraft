package graycolonycraft.placing

import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.Builds
import graycolonycraft.building.Job
import graycolonycraft.building.jobsOf
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.Right
import graycolonycraft.command.describe
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.skill.ShowsPeople
import net.kyori.adventure.text.Component.text
import org.bukkit.Material
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory

/** The most buildings on one page: two rows. When there are more, the last slot of them is for the arrow to the next page. Of the pictures of the features a row more. */
private const val BUILDINGS = 18
private const val ENTRIES = 27

/** The most colonists that are shown: the first row without the colony and a gap. */
private const val COLONISTS = 7

/** No menu of the game is larger. */
private const val SLOTS = 54

/**
 * What a player reads at the lectern of a Town Hall, as it was at that moment: in the first row the colony and its colonists, each with a page of
 * its own behind it, then the buildings, the oldest first and on several pages when there are many, then what the [features] show, then what the building that goes up still needs. [world] is the one of the colony.
 */
internal class ColonyMenu(
    private val server: Server,
    private val colonies: ColonyService,
    private val builds: Builds,
    private val features: () -> List<Running>,
    override val colony: Colony,
    private val world: World,
    /** Which of the pages of buildings is shown, by its index. */
    private var page: Int = 0,
) : Clickable {
    private val menu: Inventory
    private val entries: List<MenuEntry> = features().flatMap { it.menu(colony) }.take(ENTRIES)
    private val firstEntry: Int

    /** What a click on the first row opens, and the one on the arrow does. */
    private val clicks = HashMap<Int, (Player) -> Unit>()

    init {
        val all = colonies.buildingsOf(colony)
        val parts = if (all.size > BUILDINGS) all.chunked(BUILDINGS - 1) else listOf(all)
        page = page.coerceIn(parts.indices)
        val buildings = parts[page]
        // The same on each page, so that the arrow stays under the hand.
        firstEntry = 9 + rowsFor(parts.first().size)
        val firstNeed = firstEntry + if (entries.isEmpty()) 0 else rowsFor(entries.size)
        val needs = builds.current(colony)?.let { builds.needs(world, it) }.orEmpty().take(SLOTS - firstNeed)
        menu = server.createInventory(this, firstNeed + if (needs.isEmpty()) 0 else rowsFor(needs.size), text(colony.name))

        val owner = server.getOfflinePlayer(colony.owner).name ?: "unknown"
        val about = listOf("Owner: $owner", "Level: ${colonies.hallLevelOf(colony).coerceAtLeast(1)}", "Center: ${colony.centre.describe()}")
        menu.setItem(0, picture(Material.LECTERN, colony.name, about.map { line(it) }))
        // No heads: for those the client or the server would ask for a skin.
        val colonists = colonies.jobsOf(colony)
        val shown = if (colonists.size > COLONISTS) COLONISTS - 1 else COLONISTS
        val pages = features().firstNotNullOfOrNull { it as? ShowsPeople }
        colonists.take(shown).forEachIndexed { i, (colonist, job) ->
            menu.setItem(2 + i, picture(colonist, job))
            if (pages != null) clicks[2 + i] = { pages.show(it, colony, colonist) }
        }
        colonists.drop(shown).takeIf { it.isNotEmpty() }?.let { more ->
            val names = more.joinToString { (who, job) -> if (job == Job.NONE) who.name else "${who.name} (${job.title.lowercase()})" }
            menu.setItem(2 + shown, picture(Material.PAPER, "And ${more.size} more", names.inLines()))
            if (pages != null) clicks[2 + shown] = { pages.showAll(it, colony) }
        }
        buildings.forEachIndexed { i, building -> menu.setItem(9 + i, picture(building)) }
        if (parts.size > 1) turnPage(page, parts.size) { page = it }.let { arrow ->
            val slot = 9 + BUILDINGS - 1
            menu.setItem(slot, arrow.picture)
            clicks[slot] = arrow.click!!
        }
        entries.forEachIndexed { i, entry -> menu.setItem(firstEntry + i, entry.picture) }
        needs.forEachIndexed { i, need -> menu.setItem(firstNeed + i, need.missingPicture()) }
    }

    private fun picture(colonist: Colonist, job: Job) =
        picture(job.icon, colonist.name, listOf(line(job.title)) + features().flatMap { it.about(colonist) }.flatMap { it.inLines() })

    private fun picture(building: Building) = picture(
        Blueprints.all[building.type]?.core?.let { Material.matchMaterial(it.item) } ?: Material.OAK_DOOR,
        builds.title(building),
        listOf(line("Level: ${building.level}")) + builds.state(building).replaceFirstChar(Char::uppercase).inLines(),
    )

    override fun at(slot: Int): ((Player) -> Unit)? = clicks[slot] ?: entries.getOrNull(slot - firstEntry)?.click

    override fun rightAt(slot: Int): Right = if (slot in clicks) Right.MANAGE else entries.getOrNull(slot - firstEntry)?.right ?: Right.MANAGE

    override fun again() = ColonyMenu(server, colonies, builds, features, colony, world, page)

    override fun getInventory(): Inventory = menu
}
