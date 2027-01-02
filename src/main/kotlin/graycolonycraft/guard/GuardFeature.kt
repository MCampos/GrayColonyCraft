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
import graycolonycraft.feature.Wanted
import graycolonycraft.feature.isShotByColonist
import graycolonycraft.feature.whereaboutsOf
import graycolonycraft.feature.whyPaused
import graycolonycraft.life.isFoe
import graycolonycraft.placing.ClickMenu
import graycolonycraft.placing.inLines
import graycolonycraft.placing.line
import graycolonycraft.placing.picture
import graycolonycraft.skill.ARMOUR
import graycolonycraft.skill.Act
import graycolonycraft.skill.SIMPLE
import graycolonycraft.skill.TOP_LEVEL
import graycolonycraft.skill.anyOf
import graycolonycraft.skill.bestMaterialAt
import graycolonycraft.skill.fits
import graycolonycraft.skill.isArmour
import graycolonycraft.skill.levelFor
import graycolonycraft.skill.nextMaterialAfter
import graycolonycraft.skill.tierOf
import graycolonycraft.skill.words
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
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
import org.bukkit.inventory.ItemStack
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
        val armoury = Armoury(shared)
        val orders = Orders(shared)
        return Guards(shared, Crew(shared, TYPE) { place -> Guard(place, shared, armoury, orders).also { guards += it } }, guards, armoury, orders)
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

/** Who can show what somebody wears. */
internal interface ShowsArmour {
    /** Null: [who] is no guard, or its tower is not loaded. */
    fun armourOf(who: Colonist): MenuEntry?
}

/** Who knows whether a guard is one with a bow or one with a sword: each of the two needs other skills. */
internal interface KnowsWeapons {
    /** By the weapon that [who] has and can use. Without one it is what the owner has chosen for its tower, and a sword when he has not. */
    fun isArcher(who: Colonist): Boolean

    /** What the owner has chosen for [tower], for a guard who is not there yet. */
    fun isForArchers(tower: Building): Boolean
}

/** [all] are the guards since the start. Server thread only. */
internal class Guards(
    private val shared: Shared,
    private val crew: Crew,
    private val all: MutableList<Guard>,
    private val armoury: Armoury,
    private val orders: Orders,
) :
    Running by crew, Listener, ShowsArmour, KnowsWeapons {
    private val server = shared.plugin.server
    private var failed = false
    private var looks = 0

    init {
        server.pluginManager.registerEvents(this, shared.plugin)
        shared.goods.staying = { place -> if (place.type == GuardFeature.TYPE) worldOf(place)?.let { armoury.staying(it, place) }.orEmpty() else emptyList() }
        server.scheduler.runTaskTimer(shared.plugin, Runnable(::look), LOOK_TICKS.toLong(), LOOK_TICKS.toLong())
    }

    private fun look() {
        val isSecond = ++looks % LOOKS_FOR_FOES == 0
        // A tower that is gone, or taken up anew after its world was away, has other ones.
        if (isSecond) all.removeAll { guard -> shared.colonies.all().flatMap(shared.colonies::buildingsOf).none { it.id == guard.building.id && it.isInUse } }
        if (isSecond) orders.keep(shared.colonies.all().flatMap(::towersOf).mapTo(HashSet()) { it.id }, all)
        if (isSecond) for (colony in shared.colonies.all()) for (tower in towersOf(colony)) try {
            orders.check(colony, tower)
            lookAtArmour(colony, tower)
        } catch (e: Exception) {
            fails(e)
        }
        try {
            orders.look()
        } catch (e: Exception) {
            fails(e)
        }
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

    private fun lookAtArmour(colony: Colony, tower: Building) {
        val world = worldOf(tower) ?: return
        armoury.remember(world, tower)
        if (looks % LOOKS_FOR_ARMOUR == 0 && server.whyPaused(shared.colonies, colony, tower) == null) armoury.asksCouriers(world, tower)
    }

    private fun fails(cause: Throwable) {
        if (!failed) shared.plugin.logger.log(Level.SEVERE, "A guard cannot look for monsters, for its armor or for its order. Further errors are not logged", cause)
        failed = true
    }

    private fun guardOf(who: Colonist): Guard? =
        if (shared.colonies.lifeOf(who).job != GuardFeature.GUARD.id) null else all.findLast { it.who?.id == who.id }

    override fun isArcher(who: Colonist): Boolean {
        guardOf(who)?.takeIf { !it.lacksWeapon }?.let { return it.shoots }
        val place = shared.colonies.lifeOf(who).workplace
        return shared.colonies.all().flatMap(::towersOf).find { it.id == place }?.let(::isForArchers) == true
    }

    override fun isForArchers(tower: Building): Boolean = worldOf(tower)?.let { Weapons.of(it, tower) } == Tool.BOW

    override fun onDuty(who: Colonist): Boolean = guardOf(who)?.isOnDuty == true

    override fun isAlert(who: Colonist): Boolean = guardOf(who)?.isAlert == true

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

    private fun nameOf(tower: Building) = "the ${shared.builds.title(tower)}"

    private fun worldOf(tower: Building) = server.worlds.find { it.key.toString() == tower.corner.world }

    override fun requests(colony: Colony): List<Request> = towersOf(colony).flatMap { tower ->
        val world = worldOf(tower) ?: return@flatMap emptyList()
        val own = shared.stores.containersOf(world, tower)
        if (own.isEmpty()) return@flatMap emptyList()
        val name = nameOf(tower)
        val guards = all.filter { it.building.id == tower.id && it.who != null }
        val wantsBow = Weapons.of(world, tower) == Tool.BOW
        val there = own.flatMap { it.tools() }.toMutableList()
        val bows = if (wantsBow) maxOf(0, guards.count { !it.shoots } - there.count { Tool.BOW.fits(it, TOP_LEVEL) }) else 0
        // One that lies there already is taken from there. Who may use the fewest chooses first. Nobody asks for a sword and for a bow.
        val bare = guards.filter { it.lacksWeapon }.sortedBy { it.swordLevel }.filterNot { guard -> guard.choosesOf(there)?.let(there::remove) == true }.drop(bows)
        val swords = bare.groupBy { tierOf(it.swordLevel) }.map { (level, all) ->
            val why = all.mapNotNull { it.tooGood }.distinct().joinToString("") { ". $it" }
            val item = if (level >= levelFor(Material.IRON_SWORD)) "iron_sword" else "stone_sword"
            Request(item, all.size, "$name. ${anyOf(Tool.SWORD, level)}$why", tower, Tool.SWORD, level = level)
        }
        val arrows = if (guards.any { it.shoots } || wantsBow) ARROWS - own.sumOf { it.count("arrow") } else 0
        val others = listOf(Request("bow", bows, "$name. ${anyOf(Tool.BOW, TOP_LEVEL)}", tower, Tool.BOW), Request("arrow", arrows, name, tower))
        swords + others.filter { it.count > 0 } + armourFor(world, tower)
    }

    /** One of each kind for everybody who has none. A better one is only brought, and not made, see [Armoury.asksCouriers]. */
    private fun armourFor(world: World, tower: Building): List<Request> {
        val wishes = armoury.wishes(world, tower).filter { it.bare.isNotEmpty() }.ifEmpty { return emptyList() }
        val reports = armoury.reports(world, tower)
        return wishes.map { wish ->
            val why = wish.bare.mapNotNull { reports[it.id]?.tooGood?.get(wish.kind) }.distinct().joinToString("") { ". $it" }
            val item = (if (wish.level >= levelFor(Material.IRON_HELMET)) "iron_" else "leather_") + wish.kind.name.lowercase()
            Request(item, wish.bare.size, "${nameOf(tower)}. ${anyOf(wish.kind, wish.level)}$why", tower, wish.kind, level = wish.level)
        }
    }

    /** What nobody wears there any more. */
    override fun givesTool(building: Building, tool: ItemStack): Boolean = building.type == GuardFeature.TYPE && ARMOUR.any { it.all.isTagged(tool.type) }

    // ---- The menu

    override fun menu(colony: Colony): List<MenuEntry> {
        if (towersOf(colony).isEmpty()) return emptyList()
        val lines = "Choose for each Guard Tower whether its guards use a sword or a bow.".inLines()
        return listOf(MenuEntry(picture(Material.SHIELD, "Guards", lines)) { player -> shared.open(player, page(colony)) })
    }

    private fun page(colony: Colony) = ClickMenu(server, "Guards", colony) { towersOf(colony).flatMap(::gearOf) }

    override fun menuOf(building: Building): List<MenuEntry> = if (building.type == GuardFeature.TYPE && building.isInUse) gearOf(building) + orders.entries(building) else emptyList()

    /** The page for all towers has only this: a place to hold is chosen near the tower. */
    private fun gearOf(tower: Building) = listOfNotNull(entry(tower), armourIn(tower))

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
        val lines = listOfNotNull("At ${at.x}, ${at.y}, ${at.z}", words, crew.stateOf(tower).orEmpty().replaceFirstChar(Char::uppercase), "Click to change the weapon.")
        return MenuEntry(picture(icon, "${shared.builds.title(tower)}, level ${tower.level}", lines.flatMap { it.inLines() })) {
            Weapons.choose(world, tower, CHOICES[(CHOICES.indexOf(Weapons.of(world, tower)) + 1) % CHOICES.size])
        }
    }

    // ---- What they wear, for the owner

    private fun armourIn(tower: Building): MenuEntry? {
        val reports = worldOf(tower)?.let { armoury.reports(it, tower) }.orEmpty()
        val guards = shared.colonies.workersOf(tower).filter { it.id in reports }.ifEmpty { return null }
        val lacking = lackingIn(tower)
        val lines = guards.flatMap { who -> listOf(line(who.name, NamedTextColor.AQUA)) + linesOf(reports.getValue(who.id), lacking) }
        return MenuEntry(picture(Material.IRON_CHESTPLATE, "Armor of the guards", lines))
    }

    override fun armourOf(who: Colonist): MenuEntry? {
        val life = shared.colonies.lifeOf(who)
        val tower = shared.colonies.all().flatMap(::towersOf).find { it.id == life.workplace } ?: return null
        val report = worldOf(tower)?.let { armoury.reports(it, tower) }?.get(who.id) ?: return null
        val best = bestMaterialAt(report.limit.level)
        val may = "${who.name} may wear " + if (best == null) "any armor." else if (best == SIMPLE) "armor of leather, gold, copper or chain." else "any armor up to $best."
        val skill = report.limit.skill
        val next = if (skill == null) null else nextMaterialAfter(report.limit.level)?.let { (material, level) -> "Can wear $material from ${skill.title} $level on (now ${report.limit.level})." }
        val lines = may.inLines() + next?.inLines().orEmpty().map { it.color(NamedTextColor.AQUA) } + linesOf(report, lackingIn(tower))
        return MenuEntry(picture(report.worn.values.firstOrNull()?.type ?: Material.LEATHER_CHESTPLATE, "Wears ${report.worn.size} of ${ARMOUR.size} pieces of armor", lines))
    }

    private fun lackingIn(tower: Building): List<Pair<Wanted.Standing, String>> {
        val colony = shared.colonies.all().find { it.id == tower.colony } ?: return emptyList()
        return shared.wanted.lackingIn(colony, tower, age = 20).filter { it.request.kind?.isArmour == true }
            .map { one -> one to shared.whereaboutsOf(colony, one).joinToString(", ") { if (one.request.count > 1) "${it.count} ${it.words}" else it.words } }
    }

    private fun linesOf(report: Armoury.Report, lacking: List<Pair<Wanted.Standing, String>>): List<Component> = ARMOUR.flatMap { kind ->
        val title = kind.words.replaceFirstChar(Char::uppercase)
        val worn = report.worn[kind]
        val where = lacking.find { (one, _) -> one.request.kind == kind && one.request.level == tierOf(report.limit.level) }
        val first = if (worn != null) "$title: ${worn.type.key.key.replace('_', ' ')}".inLines().map { it.color(NamedTextColor.GREEN) }
        else "$title: none${where?.let { (_, words) -> " yet ($words)" }.orEmpty()}".inLines().map { it.color(if (where?.first?.nobody == 0) NamedTextColor.YELLOW else NamedTextColor.RED) }
        first + report.tooGood[kind]?.let { "$it.".inLines() }.orEmpty().map { it.color(NamedTextColor.YELLOW) }
    }

    private companion object {
        /** Every five seconds: the couriers forget after ten what nobody asks for. */
        const val LOOKS_FOR_ARMOUR = 100 / LOOK_TICKS

        /** Once a second. */
        const val LOOKS_FOR_FOES = 20 / LOOK_TICKS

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
