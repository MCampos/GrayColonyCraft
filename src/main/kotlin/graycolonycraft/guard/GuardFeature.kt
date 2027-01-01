package graycolonycraft.guard

import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Tool
import graycolonycraft.building.Workplace
import graycolonycraft.building.designs.GUARD_TOWER_LEVELS
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.feature.CoreRecipe
import graycolonycraft.feature.Crew
import graycolonycraft.feature.Feature
import graycolonycraft.feature.LOOK_TICKS
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Request
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.isShotByColonist
import graycolonycraft.life.isFoe
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.picture
import graycolonycraft.skill.Act
import graycolonycraft.skill.TOP_LEVEL
import graycolonycraft.skill.anyOf
import graycolonycraft.skill.fits
import graycolonycraft.skill.levelFor
import graycolonycraft.skill.tierOf
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.entity.AbstractArrow
import org.bukkit.entity.Entity
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDamageEvent.DamageCause
import org.bukkit.inventory.RecipeChoice
import org.bukkit.persistence.PersistentDataType
import java.util.logging.Level

/** The Guard Tower and its guards. */
internal object GuardFeature : Feature {
    /** The database holds both: never change them. */
    const val TYPE = "guard_tower"
    val GUARD = Job("guard", "Guard", "Guard ", Material.SHIELD)

    override val designs = GUARD_TOWER_LEVELS
    override val workplaces = listOf(Workplace(TYPE, GUARD) { level -> if (level >= 3) 2 else 1 })
    override val most = mapOf(TYPE to 6)

    override fun recipes() = listOf(CoreRecipe(designs.first(), RecipeChoice.MaterialChoice(Material.IRON_INGOT)))

    override fun start(shared: Shared): Running {
        val guards = mutableListOf<Guard>()
        val armoury = Armoury(shared.stores)
        return Guards(shared, Crew(shared, TYPE) { place -> Guard(place, shared, armoury).also { guards += it } }, guards)
    }
}

/** Which weapon the owner has chosen for a tower, in the data of its world. Null: the better one. */
internal object Weapons {
    /** Worlds hold it: never change it. */
    private fun keyOf(tower: Building) = NamespacedKey("graycolonycraft", "weapon_${tower.id}")

    fun of(world: World, tower: Building): Tool? =
        world.persistentDataContainer.get(keyOf(tower), PersistentDataType.STRING)?.let { name -> listOf(Tool.SWORD, Tool.BOW).find { it.name == name } }

    fun choose(world: World, tower: Building, weapon: Tool?) {
        val data = world.persistentDataContainer
        if (weapon == null) data.remove(keyOf(tower)) else data.set(keyOf(tower), PersistentDataType.STRING, weapon.name)
    }
}

/** [all] are the guards since the start. Server thread only. */
internal class Guards(private val shared: Shared, private val crew: Crew, private val all: MutableList<Guard>) : Running by crew, Listener {
    private val server = shared.plugin.server
    private var failed = false
    private var looks = 0

    init {
        server.pluginManager.registerEvents(this, shared.plugin)
        server.scheduler.runTaskTimer(shared.plugin, Runnable(::look), LOOK_TICKS.toLong(), LOOK_TICKS.toLong())
    }

    private fun look() {
        val isSecond = ++looks % LOOKS_FOR_FOES == 0
        // A tower that is gone, or taken up anew after its world was away, has other ones.
        if (isSecond) all.removeAll { guard -> shared.colonies.all().flatMap(shared.colonies::buildingsOf).none { it.id == guard.building.id && it.isInUse } }
        for (guard in all) {
            try {
                guard.looksAround()
                if (isSecond) guard.watch()
            } catch (e: Exception) {
                fails(e)
            } catch (e: LinkageError) {
                // Another version of Citizens than the one this was compiled against.
                fails(e)
            }
        }
    }

    private fun fails(cause: Throwable) {
        if (!failed) shared.plugin.logger.log(Level.SEVERE, "A guard cannot look for monsters. Further errors are not logged", cause)
        failed = true
    }

    private fun guardOf(who: Colonist): Guard? =
        if (shared.colonies.lifeOf(who).job != GuardFeature.GUARD.id) null else all.findLast { it.who?.id == who.id }

    override fun onDuty(who: Colonist): Boolean = guardOf(who)?.isOnDuty == true

    /** Not a blow that was refused. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: EntityDamageEvent) {
        if (event.cause !in ON_ARMOUR) return
        shared.people.whoIs(event.entity)?.let(::guardOf)?.isHit(event.damage, event.entity.location, event.damageSource.causingEntity)
    }

    /** An arrow of a guard that hurts a foe teaches it. When it hits somebody else it does not. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun on(event: EntityDamageByEntityEvent) {
        val arrow = event.damager as? AbstractArrow ?: return
        if (!isShotByColonist(arrow) || event.finalDamage <= 0 || !isFoe(event.entity)) return
        val who = (arrow.shooter as? Entity)?.let(shared.people::whoIs) ?: return
        if (guardOf(who) != null) shared.colonies.skills.learns(who, Act.ARROW_HIT)
    }

    // ---- Goods

    override fun keeps(building: Building, item: Material): Int = if (building.type == GuardFeature.TYPE && item == Material.ARROW) ARROWS else 0

    private fun towersOf(colony: Colony) = shared.colonies.buildingsOf(colony).filter { it.type == GuardFeature.TYPE && it.isInUse }

    private fun worldOf(tower: Building) = server.worlds.find { it.key.toString() == tower.corner.world }

    override fun requests(colony: Colony): List<Request> = towersOf(colony).flatMap { tower ->
        val world = worldOf(tower) ?: return@flatMap emptyList()
        val own = shared.stores.containersOf(world, tower)
        if (own.isEmpty()) return@flatMap emptyList()
        val guards = all.filter { it.building.id == tower.id && it.who != null }
        val wantsBow = Weapons.of(world, tower) == Tool.BOW
        val there = own.flatMap { it.tools() }.toMutableList()
        val bows = if (wantsBow) maxOf(0, guards.count { !it.shoots } - there.count { Tool.BOW.fits(it, TOP_LEVEL) }) else 0
        // One that lies there already is taken from there. Who may use the fewest chooses first. Nobody asks for a sword and for a bow.
        val bare = guards.filter { it.lacksWeapon }.sortedBy { it.swordLevel }.filterNot { guard -> guard.choosesOf(there)?.let(there::remove) == true }.drop(bows)
        val swords = bare.groupBy { tierOf(it.swordLevel) }.map { (level, all) ->
            val why = all.mapNotNull { it.tooGood }.distinct().joinToString("") { ". $it" }
            val item = if (level >= levelFor(Material.IRON_SWORD)) "iron_sword" else "stone_sword"
            Request(item, all.size, "$NAME. ${anyOf(Tool.SWORD, level)}$why", tower, Tool.SWORD, level = level)
        }
        val arrows = if (guards.any { it.shoots } || wantsBow) ARROWS - own.sumOf { it.count("arrow") } else 0
        val others = listOf(Request("bow", bows, "$NAME. ${anyOf(Tool.BOW, TOP_LEVEL)}", tower, Tool.BOW), Request("arrow", arrows, NAME, tower))
        swords + others.filter { it.count > 0 }
    }

    // ---- The menu

    override fun menu(colony: Colony): List<MenuEntry> {
        if (towersOf(colony).isEmpty()) return emptyList()
        val lines = "Choose for each Guard Tower whether its guards use a sword or a bow.".inLines()
        return listOf(MenuEntry(picture(Material.SHIELD, "Guards", lines)) { player -> shared.open(player, page(colony)) })
    }

    private fun page(colony: Colony) = ClickMenu(server, "Guards", colony.owner) { towersOf(colony).flatMap(::menuOf) }

    override fun menuOf(building: Building): List<MenuEntry> = if (building.type == GuardFeature.TYPE && building.isInUse) listOfNotNull(entry(building)) else emptyList()

    private fun entry(tower: Building): MenuEntry? {
        val world = worldOf(tower) ?: return null
        val chosen = Weapons.of(world, tower)
        val words = when (chosen) {
            null -> "Weapon: the better one of those in the chest."
            Tool.SWORD -> "Weapon: a sword, if there is one."
            else -> "Weapon: a bow, if there is one with arrows."
        }
        val icon = when (chosen) {
            null -> Material.CHEST
            Tool.SWORD -> Material.IRON_SWORD
            else -> Material.BOW
        }
        val at = tower.corner
        val lacksArmour = all.any { it.building.id == tower.id && it.who != null && it.lacksArmour }
        val armour = "There is not enough armor in the chest for a full set. Guards put on what they find there.".takeIf { lacksArmour }
        val lines = listOfNotNull("At ${at.x}, ${at.y}, ${at.z}", words, crew.stateOf(tower).orEmpty().replaceFirstChar(Char::uppercase), armour, "Click to change the weapon.")
        return MenuEntry(picture(icon, "Guard Tower, level ${tower.level}", lines.flatMap { it.inLines() })) {
            Weapons.choose(world, tower, CHOICES[(CHOICES.indexOf(Weapons.of(world, tower)) + 1) % CHOICES.size])
        }
    }

    private companion object {
        /** Once a second. */
        const val LOOKS_FOR_FOES = 20 / LOOK_TICKS
        const val NAME = "the Guard Tower"

        /** Two stacks. */
        const val ARROWS = 128
        val CHOICES = listOf(null, Tool.SWORD, Tool.BOW)

        /** What armour helps against, and is worn by. */
        val ON_ARMOUR = setOf(
            DamageCause.ENTITY_ATTACK, DamageCause.ENTITY_SWEEP_ATTACK, DamageCause.PROJECTILE, DamageCause.ENTITY_EXPLOSION, DamageCause.BLOCK_EXPLOSION,
            DamageCause.CONTACT, DamageCause.FIRE, DamageCause.LAVA, DamageCause.HOT_FLOOR,
        )
    }
}
