package graycolonycraft.guard

import graycolonycraft.building.Body
import graycolonycraft.building.Building
import graycolonycraft.building.Store
import graycolonycraft.building.Tool
import graycolonycraft.building.Trip
import graycolonycraft.building.counted
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.isBeside
import graycolonycraft.building.isUsable
import graycolonycraft.building.placeFor
import graycolonycraft.building.placeWith
import graycolonycraft.building.putSafely
import graycolonycraft.building.worth
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.runnerOf
import graycolonycraft.feature.Arrival
import graycolonycraft.feature.Day
import graycolonycraft.feature.LOOK_TICKS
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Way
import graycolonycraft.feature.Workshop
import graycolonycraft.home.homeDesignOf
import graycolonycraft.life.isFoe
import graycolonycraft.life.withArticle
import graycolonycraft.skill.Act
import graycolonycraft.skill.fits
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Creeper
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Villager
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One guard of a tower. It walks from building to building and stands on the platform after each round, unless it has another one of the [orders], and
 * goes for the foe that its [lookout] names.
 * Hurt badly it goes into the tower until it is well. Without a weapon it only raises the alarm, and hides like everybody else. Server thread only.
 */
internal class Guard(at: Workshop, private val shared: Shared, private val armoury: Armoury, private val orders: Orders) : Labourer(at) {
    private enum class Doing(val words: String) {
        PATROL("the guard patrols"),
        PLATFORM("the guard keeps watch on the platform"),
        TO_POST("the guard goes to its place"),
        POST("the guard holds its place"),
        FOLLOW("the guard follows"),
        FIGHT("the guard fights"),
        FETCH("the guard gets a weapon ready"),
        DRESS("the guard fetches armor"),
        REST("the guard is badly hurt and recovers in the tower"),
    }

    private val lookout = Lookout(shared)
    private var now = Doing.PATROL
    private val tick get() = at.plugin.server.currentTick

    val building: Building get() = at.building

    /** Who it is now, and its number among the guards of the tower. */
    val who: Colonist? get() = at.personOf()?.let { me -> shared.colonies.workersOf(building).find { shared.people.personOf(it) === me } }
    private val number get() = shared.colonies.workersOf(building).indexOf(who).coerceAtLeast(0)

    override val doing: String
        get() {
            val foe = lookout.foe?.takeIf { now == Doing.FIGHT }?.let { " ${withArticle(it)}" }.orEmpty()
            val leader = (order as? Order.Follow)?.takeIf { now == Doing.FOLLOW }?.let { " ${it.name}" }.orEmpty()
            return now.words + foe + leader + if (isArmed) "" else ". No weapon, so the guard can only raise the alarm: put a sword, or a bow with arrows, into the chest of the tower"
        }

    override val carried: String? get() = hands.count(Material.ARROW).takeIf { it > 0 }?.let { counted(it, ARROW) }

    // ---- When it is on duty

    private var hidesUntil = 0

    /** It could work now. */
    private fun world(): World? {
        if (shared.colonies.runnerOf(at.colony, at.plugin.server) == null) return null
        val building = building
        val world = at.plugin.server.worlds.find { it.key.toString() == building.corner.world } ?: return null
        return world.takeIf { building.design?.let { design -> it.hasLoaded(building.site, design) } == true }
    }

    /** Of two guards the first has the watch until midnight and the second after it. One alone is awake all night, and so is everybody who follows a player. */
    private fun isMyWatch(world: World): Boolean {
        if (orders.of(building) is Order.Follow) return true
        if (!Day.isNight(world) || shared.colonies.workersOf(building).size < 2) return true
        return (number == 0) == (world.time < MIDNIGHT)
    }

    val isOnDuty: Boolean get() = tick >= hidesUntil && world()?.let(::isMyWatch) == true

    /** It has a foe, gets out of a blast or is badly hurt: nobody stops it now. */
    val isAlert: Boolean get() = lookout.foe != null || retreat != null || now == Doing.REST

    /** Once a second, also while it eats or hides. */
    fun watch() {
        val world = world()?.takeIf(::isMyWatch) ?: return lookout.forget()
        val being = at.personOf()?.body?.being?.takeIf { it.world == world } ?: return lookout.forget()
        lookout.look(area(tower() ?: return, being), at.colony, being, isArmed && shoots)
        val foe = lookout.foe ?: return
        shared.alarm.raise(at.colony)
        if (!isArmed && foe.location.distance(being.location) < DANGER) hidesUntil = tick + HIDE_TICKS
    }

    /** On patrol it looks after all that is near its tower. Otherwise only after what is near its place or the one it follows, or near itself until it is there. */
    private fun area(tower: Tower, being: LivingEntity): Lookout.Area {
        val here = being.location
        val centre = when (val order = orders.of(building)) {
            Order.Patrol -> return Lookout.Area(tower.middle(here.world), tower.range)
            is Order.Hold -> middle(here.world, order.at)
            is Order.Follow -> orders.leaderOf(order)?.location
        }?.takeIf { it.world == here.world && it.distance(here) <= NEARBY }
        return Lookout.Area(centre ?: here, NEARBY, alsoBelow = here.block.lightFromSky.toInt() == 0)
    }

    private fun middle(world: World, place: BlockPosition) = Location(world, place.x + 0.5, place.y.toDouble(), place.z + 0.5)

    /** Every [LOOK_TICKS], also while it pauses in a chase or after a blow: it steps back from a creeper, and goes no further after a foe that has left the claim. */
    fun looksAround() {
        val hasLeft = lookout.foe?.let { lookout.isInClaim(it, at.colony) } == false
        if (hasLeft) lookout.forget()
        val body = at.personOf()?.takeIf { it.calledAway == null }?.body
        retreat = body?.let(::stepsBack)
        if (body == null || retreat != null) return
        val here = body.location ?: return
        if (now == Doing.REST) {
            // A blow of a foe can end its walk home, and after one of its own it would stand there until the pause is over.
            if (!body.walking && tower()?.isInside(here) == false) way?.place?.takeIf { it.distance(here) > THERE }?.let { body.walkTo(it) }
        } else if (hasLeft) body.walkTo(here)
    }

    // ---- Creepers

    private val blast = Blast()

    /** Where it gets out of a blast. Until it is there and the creeper is calm it does nothing else. */
    private var retreat: Location? = null

    /** There is no way out of the blast: it goes on fighting. */
    private var isCornered = false

    /** Null: it need not, or cannot. In its tower it has no room for that, and strikes what stands in the doorway. */
    private fun stepsBack(body: Body): Location? {
        val being = body.being
        val here = being?.location
        val isInside = here == null || tower()?.isInside(here) != false
        val near = if (here == null || !isArmed || isInside) emptyList()
        else here.world.getNearbyEntities(here, Blast.NEAR, Blast.NEAR, Blast.NEAR) { it is Creeper && isFoe(it) }.map { it as Creeper }
        val foe = lookout.foe as? Creeper
        val target = foe?.takeIf { shoots && being?.hasLineOfSight(it) == true }
        val dangers = if (here == null) emptyList() else blast.dangers(here, near, target, foe?.takeIf { !shoots && now == Doing.FIGHT }, tick)
        isCornered = isInside
        if (here == null || dangers.isEmpty()) return null
        fun mayBe(place: Location) = at.colony.claim.containsBlock(place.world.key.toString(), place.blockX, place.blockZ)
        val strays = retreat != null && body.walking && blast.strays(here, ::mayBe)
        retreat?.takeIf { body.walking && !strays && dangers.all { danger -> danger.location.distance(it) >= Blast.SAFE } }?.let { return it }
        val place = blast.wayOut(here, dangers, ::mayBe) { spares(it, being) }
        isCornered = place == null
        if (place != null) {
            blast.goes(here, place)
            body.walkTo(place)
        } else if (strays) body.walkTo(here)
        return place
    }

    /** Nobody else and no building is near [place]. */
    private fun spares(place: Location, being: LivingEntity): Boolean =
        shared.colonies.buildingsOf(at.colony).filter { it.corner.world == place.world.key.toString() }
            .all { it.design?.let { design -> it.site.isBeside(design, place.x, place.z, Blast.SPARED) } != false } &&
            place.world.getNearbyEntities(place, Blast.SPARED, Blast.SPARED, Blast.SPARED) { it != being && (it is Player || it is Villager) }.isEmpty()

    private fun tower(): Tower? = building.let { building -> homeDesignOf(building)?.let { Tower(building, it) } }

    // ---- Its weapon and armour

    private var kind = Tool.SWORD
    private var kindFor = 0
    private var isTold = false

    private fun isKind(item: ItemStack?, kind: Tool) = item != null && kind.all.isTagged(item.type)

    private val isArmed: Boolean
        get() = hands.tool?.takeIf { it.isUsable }?.let { !isKind(it, Tool.BOW) || hands.count(Material.ARROW) > 0 } == true

    val lacksWeapon: Boolean get() = !isArmed

    /** It may use swords that are allowed at this level. */
    val swordLevel: Int get() = limitFor(Tool.SWORD).level

    /** One of these [swords] that lie in its chest is for it: the best that it may use. */
    fun choosesOf(swords: List<ItemStack>): ItemStack? = swords.filter { Tool.SWORD.fits(it, swordLevel) }.maxByOrNull { it.worth }

    val shoots: Boolean get() = isKind(hands.tool, Tool.BOW)

    /** There is a weapon of this [kind] in a chest. */
    private var isThere = false

    /** In a fight it does not go for a better one. Null also when there is none: a guard does not work by hand, and says itself what it lacks. */
    override val tool: Tool? get() = kind.takeIf { (!isArmed || lookout.foe == null) && (isThere || hands.tool != null) }

    private var worn: Map<EquipmentSlot, ItemStack> = emptyMap()
    private var wornUntil = 0

    override val armour: Map<EquipmentSlot, ItemStack>
        get() {
            if (tick < wornUntil) return worn
            wornUntil = tick + ARMOUR_TICKS
            worn = world()?.let { who?.let { me -> armoury.of(it, building, me) } }.orEmpty()
            return worn
        }

    /** A blow of so much [damage] wears its armour as that of a player. [by]: whose it is, also when an arrow was shot. */
    fun isHit(damage: Double, place: Location, by: Entity?) {
        by?.let(lookout::isHitBy)
        unhealed = FULL
        who?.let { armoury.wear(place.world, building, it, (damage / 4).toInt().coerceAtLeast(1), place) }
        wornUntil = 0
    }

    /** Who follows somebody and has a weapon does not leave him for a better one, or for armor. */
    override val seeksTool: Boolean get() = !isArmed || orders.of(building) !is Order.Follow

    /** What its owner has chosen, when that is there. Otherwise the better one; a bow counts for more than a sword of copper, and for less than one of iron. */
    private fun choose(world: World, store: Store) {
        if (tick < kindFor) return
        kindFor = tick + CHOOSE_TICKS
        val arrows = hands.count(Material.ARROW) + store.count(ARROW)
        fun worthOf(kind: Tool): Double? {
            val best = listOfNotNull(hands.tool?.takeIf { isKind(it, kind) && it.isUsable }, store.bestTool(kind, limitFor(kind).level)).maxOfOrNull { it.worth }
            return if (kind == Tool.SWORD) best else best?.takeIf { arrows > 0 }?.let { BOW_WORTH }
        }
        val there = listOf(Tool.SWORD, Tool.BOW).filter { worthOf(it) != null }
        kind = Weapons.of(world, building)?.takeIf { it in there } ?: there.maxByOrNull { worthOf(it)!! } ?: Tool.SWORD
        isThere = kind in there && store.bestTool(kind, limitFor(kind).level) != null
        tooGood = limitFor(kind).tooGoodIn(store, kind, hands.tool?.takeIf { it.isUsable })
    }

    /** True: it is busy with getting its weapon ready. */
    private fun arms(world: World, owner: Player): Boolean {
        val store = store(world)
        choose(world, store)
        val mine = hands.tool
        if (mine != null && !isKind(mine, kind)) return exchanges(world, store, mine)
        val arrows = hands.count(Material.ARROW)
        if (kind == Tool.BOW && mine != null && arrows < FEW_ARROWS) {
            val more = minOf(store.count(ARROW), QUIVER - arrows)
            if (more > 0) {
                fetch(world, store, ARROW, arrows + more)
                return true
            }
        }
        if (kind == Tool.SWORD && arrows > 0 && store.hasRoom(Material.ARROW)) {
            deliver(world, store)
            return true
        }
        if (isArmed) {
            isTold = false
        } else if (!isTold && store.bestTool(kind, limitFor(kind).level) == null) {
            isTold = true
            val why = tooGood?.let { " $it." }.orEmpty()
            val message = "Your guard has no weapon, and can only patrol and raise the alarm.$why Put a sword, or a bow with arrows, into the chest of $house."
            at.says(text(message, NamedTextColor.YELLOW))
        }
        return false
    }

    /** It puts [mine] away, and fetches the other one with its next steps. Where no chest has room the two change places. */
    private fun exchanges(world: World, store: Store, mine: ItemStack): Boolean {
        val place = store.into.find { it.hasRoom() } ?: store.placeWith(kind, limitFor(kind).level) ?: return false
        if (!isAt(world, place)) return true
        swingAt(world, place.chest)
        // Out first: that makes room for the other one.
        val new = if (place.hasRoom()) null else place.takeTool(kind, limitFor(kind).level)
        if (place.putTool(mine)) hands.tool = new
        else if (new != null && !place.putTool(new)) world.dropItem(at.personOf()?.body?.location ?: tower()!!.middle(world), new)
        // It is seen with the new one from the next step on.
        release()
        goal = null
        return true
    }

    /** Until then it looks for no better armour. */
    private var dressedUntil = 0

    /** The better piece of armour that it has seen at its last look, and who saw it. */
    private var seenPiece: Pair<UUID, Armoury.Goal>? = null

    /**
     * True: it is on its way to a better piece of armour that no courier brings. It goes when it sees the same piece at two looks: what the couriers know of
     * the chests may be a second old, so at the first look they may not have noticed yet that there is something to bring.
     */
    private fun dresses(world: World): Boolean {
        if (tick < dressedUntil) return false
        dressedUntil = tick + CHOOSE_TICKS
        val me = who ?: return false
        val before = seenPiece
        seenPiece = null
        val goalOfArmour = storeOrNull(world)?.let { armoury.goalOf(world, building, me, it) } ?: return false
        seenPiece = me.id to goalOfArmour
        if (before?.first != me.id || !before.second.isSame(goalOfArmour)) return false
        dressedUntil = 0
        now = Doing.DRESS
        try {
            if (!canWalkToChest(world, goalOfArmour.place.building) || !isAt(world, goalOfArmour.place)) return true
        } catch (_: Waits) {
            // It goes on guarding without that.
            dressedUntil = tick + NO_WAY_TICKS
            return false
        }
        swingAt(world, goalOfArmour.place.chest)
        armoury.putsOn(world, building, me, goalOfArmour, at.personOf()?.body?.location ?: tower()!!.middle(world))
        wornUntil = 0
        goal = null
        return true
    }

    // ---- Its work

    override fun work(world: World, owner: Player) {
        val tower = tower() ?: throw Waits("this version of the plugin does not know the building", ticks = Waits.SLOW)
        val body = at.personOf()?.body?.takeIf { it.location?.world == world }
        if (body == null) {
            isAt(world, store(world))
            return
        }
        hears(orders.of(building), body)
        // It may have left the claim since the last look for foes, also before the first step after it. For the pause in a chase see [looksAround].
        val foe = lookout.foe?.takeIf { isArmed && it.isValid && it.world == world && lookout.isInClaim(it, at.colony) }
        val health = body.being?.health ?: FULL
        if (now != Doing.REST && goesHome(health)) {
            now = Doing.REST
            insideSince = 0
        }
        if (retreat != null) {
            forgetsWalk()
            // Hurt badly it stays on its way home: then there is no time for a blow at a creeper.
            if (now != Doing.REST) now = Doing.FIGHT
            return
        }
        if (now == Doing.REST) {
            if (hasRested(world, tower, body, health)) now = Doing.PATROL
            // In there it can go no further, and defends itself. It does not go out to one that is behind the door.
            else if (foe != null && tower.isInRoom(body.location!!) && foe.location.distance(body.location!!) <= BESIDE && body.being?.hasLineOfSight(foe) == true) {
                fight(foe)
                return
            } else {
                rest(world, tower, body)
                if (!tower.isInside(body.location!!)) strikesOnTheWay(world, body)
                return
            }
        }
        if (foe != null) return meet(world, tower, body, foe)
        if (now != Doing.PLATFORM) now = Doing.FETCH
        if (!isUpFor(tower, body) && seeksTool && (arms(world, owner) || dresses(world))) return forgetsWalk()
        if (now == Doing.FETCH || now == Doing.DRESS) now = Doing.PATROL
        when (val order = order) {
            Order.Patrol -> patrol(world, tower, body)
            is Order.Hold -> holds(world, tower, body, order.at)
            is Order.Follow -> follows(world, tower, body, order)
        }
    }

    /** On its way up and up there it does not think of its chest. */
    private fun isUpFor(tower: Tower, body: Body) = now == Doing.PLATFORM && body.location?.let(tower::isInside) == true

    /** Its health when it came out although it had not healed: only a further blow sends it in again, see also [isHit]. */
    private var unhealed = FULL

    private fun goesHome(health: Double): Boolean {
        if (health >= FULL / 2) unhealed = FULL
        return health < FULL / 2 && health < unhealed
    }

    /** Since when it is inside, 0: it is not yet; and since when its health is the same as [healthThen]. */
    private var insideSince = 0
    private var healthThen = 0.0
    private var sameSince = 0

    /**
     * It is well and no foe is at the door. After [REST_TICKS] two thirds of its health are enough, whoever is at the door, and one that does not heal,
     * because it is hungry for one, comes out as it is: it must not stay in for ever.
     */
    private fun hasRested(world: World, tower: Tower, body: Body, health: Double): Boolean {
        if (!tower.isInRoom(body.location!!)) return health >= FULL
        if (insideSince == 0) insideSince = tick
        if (health != healthThen || insideSince == tick) {
            healthThen = health
            sameSince = tick
        }
        if (health >= FULL && !isFoeAtDoor(world, tower)) return true
        if (tick - insideSince < REST_TICKS) return false
        if (health >= FULL * 2 / 3) return true
        if (tick - sameSince < HEALS_TICKS) return false
        unhealed = health
        return true
    }

    /** Also one that its lookout has given up, because nobody hurts it. */
    private fun isFoeAtDoor(world: World, tower: Tower): Boolean {
        val door = tower.house.beforeDoor(world) ?: return false
        return world.getNearbyEntities(door, AT_DOOR, 2.0, AT_DOOR) { it is Mob && isFoe(it) && it.location.distance(door) <= AT_DOOR }.isNotEmpty()
    }

    override fun hasHurt() = learns(Act.BLOW)

    /** What is beside it on its way home gets a blow, and it does not stop for that. No creeper: it would swell. */
    private fun strikesOnTheWay(world: World, body: Body) {
        val being = body.being?.takeIf { isArmed && !shoots } ?: return
        val here = being.location
        world.getNearbyEntities(here, BESIDE, BESIDE, BESIDE) { it is Mob && it !is Creeper && isFoe(it) && it.location.distance(here) <= BESIDE && being.hasLineOfSight(it) }
            .minByOrNull { it.location.distanceSquared(here) }?.let { fight(it as Mob) }
    }

    private fun rest(world: World, tower: Tower, body: Body) {
        if (entersTower(world, tower, body)) {
            shared.doors.forget(body)
            shared.doors.shutAfter(tower.house, world)
            pause(20)
        }
    }

    private fun meet(world: World, tower: Tower, body: Body, foe: Mob) {
        now = Doing.FIGHT
        forgetsWalk()
        val isInReach = body.being?.hasLineOfSight(foe) == true && body.location!!.distance(foe.location) <= if (shoots) SHOT else CORNERED
        // From the platform it shoots over the fence. For everything else it has to come down.
        if (!isInReach && !leavesTower(world, tower, body)) return
        way = null
        if (foe is Creeper && !shoots && !isCornered && blast.awaits(foe)) return
        val before = foe.health
        val goesOn = fight(foe)
        // Told by the blow itself, and not by how near it stands: one that lands from the end of its reach counts, and one that does nothing does not.
        if (foe is Creeper && !shoots && foe.health < before) blast.strikes(tick)
        if (!goesOn) lookout.forget()
    }

    override fun canWalkToChest(world: World, of: Building): Boolean {
        // The chest may be upstairs in the tower itself.
        if (worksInside && of.id == building.id) return true
        val body = at.personOf()?.body ?: return true
        return tower()?.let { leavesTower(world, it, body) } ?: true
    }

    /** It is called away, or cannot go on: it climbs down when it is sent somewhere. Where it cannot, it is put behind the door, and that is open. */
    override fun waits(why: Waits): Boolean {
        val told = super.waits(why)
        way = null
        goal = null
        forgetsWalk()
        orders.leaves(this)
        if (now == Doing.PLATFORM) now = Doing.PATROL
        val body = at.personOf()?.body
        if (order is Order.Follow) body?.hurries(at.personOf()?.walkingSpeed ?: 1.0)
        val here = body?.location ?: return told
        val tower = tower()?.takeIf { it.isInside(here) && it.house.isLoaded(here.world) } ?: return told
        if (body.climbsTo(here)) return told
        if (tower.isUp(here)) tower.house.behindDoor(here.world)?.let { body.putSafely(it, orNear = true) }
        shared.doors.open(tower.house, here.world, body)
        return told
    }

    // ---- Walking

    private var way: Way? = null

    /** To [place], which is a few steps away unless it is [far]. */
    private fun goesTo(place: Location, body: Body, far: Boolean = false): Boolean {
        val way = way?.takeIf { it.place == place && it.hurried != far } ?: Way(place, hurried = !far).also { way = it }
        return when (way.look(body, LOOK_TICKS)) {
            Arrival.THERE -> true
            Arrival.ON_THE_WAY -> false
            Arrival.STUCK -> throw Waits(way.whyNot ?: "the guard can neither walk nor be moved. Please tell an administrator", told = true, ticks = Waits.SLOW)
        }
    }

    /** Takes the colonist and moves nobody. While it stands it also gets its weapon into the hand and its armour on. */
    private fun takes(world: World, body: Body) {
        val here = body.location!!
        if (body.walking || tower()?.isUp(here) == true) isAt(world, building.corner) { null }
        // On a path or a slab its feet are in that block, and it is not to go down into it.
        else BlockPosition(world.key.toString(), here.blockX, here.y.roundToInt(), here.blockZ).let { place -> isAt(world, place) { place } }
    }

    /** True: it is behind the door. */
    private fun entersTower(world: World, tower: Tower, body: Body): Boolean {
        takes(world, body)
        val here = body.location ?: return false
        if (tower.isUp(here)) return climbs(world, tower, body, here, up = false)
        if (tower.isInRoom(here)) return true
        val outside = tower.house.beforeDoor(world)
        val inside = tower.house.behindDoor(world) ?: throw Waits("something is blocking the way behind the door of the tower", told = true)
        if (!tower.house.isNearDoor(here) && outside != null) {
            // Who is badly hurt must not be out there for long.
            goesTo(outside, body, far = now != Doing.REST)
            return false
        }
        shared.doors.open(tower.house, world, body)
        return goesTo(inside, body)
    }

    /** True: it is outside. */
    private fun leavesTower(world: World, tower: Tower, body: Body): Boolean {
        val here = body.location ?: return true
        val outside = tower.house.beforeDoor(world)
        // In the doorway it goes on until it is out.
        val isOnTheWay = way != null && way?.place == outside && tower.house.isNearDoor(here)
        if (!tower.isInside(here) && !isOnTheWay) return true
        takes(world, body)
        if (tower.isUp(here)) {
            climbs(world, tower, body, here, up = false)
            return false
        }
        shared.doors.open(tower.house, world, body)
        if (!goesTo(outside ?: throw Waits("something is blocking the way in front of the door of the tower", told = true), body)) return false
        way = null
        return true
    }

    /** How high it was put on the ladder: the game lets it sink between two looks. */
    private var rung = 0.0

    /** True: it is on the platform, or down on the ground. */
    private fun climbs(world: World, tower: Tower, body: Body, here: Location, up: Boolean): Boolean {
        if (abs(rung - here.y) > SINKS) rung = here.y
        val next = tower.climb(world, rung, up)
        if (next != null) rung = next.y
        body.putAt(next ?: if (up) tower.platform(world) else tower.footOfLadder(world))
        way = null
        return next == null
    }

    // ---- Its order

    /** What it is doing, as far as it has heard of it. */
    private var order: Order = Order.Patrol

    private fun hears(new: Order, body: Body) {
        if (new == order) return
        order = new
        orders.leaves(this)
        forgetsWalk()
        misses = 0
        goal = null
        trip = null
        staysUntil = 0
        if (now != Doing.REST) now = Doing.PATROL
        body.hurries(at.personOf()?.walkingSpeed ?: 1.0)
    }

    /** The way to where it holds, and whether it is there. */
    private var post: Way? = null
    private var isAtPost = false
    private val escort = Escort(orders, this)

    /** Something else has moved it: it sets off anew. */
    private fun forgetsWalk() {
        post = null
        isAtPost = false
        escort.stops()
    }

    private var lastInside: Location? = null
    private var isGoingBack = false

    /** False: it has come over the border on its way, and goes back. */
    private fun staysInClaim(body: Body, here: Location): Boolean {
        if (at.colony.claim.containsBlock(here.world.key.toString(), here.blockX, here.blockZ)) {
            lastInside = here
            isGoingBack = false
            return true
        }
        if (!isGoingBack || !body.walking) (lastInside?.takeIf { it.world == here.world } ?: tower()?.house?.beforeDoor(here.world))?.let { body.walkTo(it) }
        isGoingBack = true
        return false
    }

    private fun holds(world: World, tower: Tower, body: Body, at: BlockPosition) {
        val place = orders.placeAt(this, building, world, at)?.let { middle(world, it) } ?: return patrol(world, tower, body)
        now = if (isAtPost) Doing.POST else Doing.TO_POST
        if (!leavesTower(world, tower, body)) return
        takes(world, body)
        if (tick < staysUntil) return
        val here = body.location!!
        if (isAtPost && !body.walking && max(abs(here.x - place.x), abs(here.z - place.z)) < AT_POST && abs(here.y - place.y) < 1) return
        isAtPost = false
        val isInside = staysInClaim(body, here)
        val way = post?.takeIf { it.place == place } ?: Way(place, mayBePut = false).also { post = it }
        when (if (isInside) way.look(body, LOOK_TICKS) else Arrival.STUCK) {
            Arrival.ON_THE_WAY -> Unit
            Arrival.THERE -> {
                isAtPost = true
                orders.reached(this)
                now = Doing.POST
                misses = 0
                // With the back to the tower.
                val middle = tower.middle(world)
                body.lookAt(here.clone().add(here.x - middle.x, EYES, here.z - middle.z))
            }
            Arrival.STUCK -> {
                post = null
                staysUntil = tick + STAY_TICKS
                misses++
                if (misses == MISSES / 2) tower.house.beforeDoor(world)?.let { if (body.putSafely(it, orNear = true)) body.hasFailedToWalk(here, it) }
                if (misses >= MISSES) {
                    misses = 0
                    orders.cannotReach(this, building)
                }
            }
        }
    }

    private fun follows(world: World, tower: Tower, body: Body, order: Order.Follow) {
        now = Doing.FOLLOW
        if (!leavesTower(world, tower, body)) return
        takes(world, body)
        val leader = orders.leaderOf(order)?.takeIf { it.world == world } ?: return
        if (!staysInClaim(body, body.location!!)) return escort.stops(pause = true)
        escort.look(body, leader, at.colony, at.personOf()?.walkingSpeed ?: 1.0)
    }

    // ---- The patrol

    /** The buildings where it was in this round. */
    private val seen = HashSet<UUID>()
    private var stop: Building? = null
    private var goal: Location? = null
    private var trip: Trip? = null
    private var misses = 0
    private var staysUntil = 0

    private fun patrol(world: World, tower: Tower, body: Body) {
        if (now == Doing.PLATFORM) return platform(world, tower, body)
        if (!leavesTower(world, tower, body)) return
        takes(world, body)
        if (tick < staysUntil) return
        val here = body.location!!
        if (goal == null && body.walking) {
            // It was on its way somewhere else.
            body.walkTo(here)
            return
        }
        val to = goal ?: return setsOff(world, tower, here)
        val isThere = here.distance(to) < THERE
        if (!isThere && (trip ?: Trip(to).also { trip = it }).goesOn(body, here, LOOK_TICKS)) return
        stop?.let { seen += it.id }
        goal = null
        misses = if (isThere) 0 else misses + 1
        if (misses >= MISSES) {
            // In a pit or behind a wall.
            misses = 0
            tower.house.beforeDoor(world)?.let { if (body.putSafely(it, orNear = true)) body.hasFailedToWalk(here, it) }
        }
        staysUntil = tick + if (isThere) STAY_TICKS else 0
        if (isThere) turnTo(world, building.corner)
    }

    /**
     * To the nearest building where it was not yet, and when it was at all of them, onto the platform. The second guard begins its round at the farthest
     * one: otherwise the two would walk as one after each start.
     */
    private fun setsOff(world: World, tower: Tower, here: Location) {
        val from = BlockPosition(world.key.toString(), here.blockX, here.blockY, here.blockZ)
        fun away(it: Building, x: Double, z: Double) = (it.corner.x - x) * (it.corner.x - x) + (it.corner.z - z) * (it.corner.z - z)
        val centre = tower.middle(world)
        val sign = if (number > 0 && seen.isEmpty()) -1 else 1
        val next = shared.colonies.buildingsOf(at.colony)
            .filter { it.id !in seen && it.corner.world == from.world && away(it, centre.x, centre.z) <= tower.range * tower.range }
            .sortedBy { sign * away(it, here.x, here.z) }
            .firstNotNullOfOrNull { building ->
                val design = building.design?.takeIf { world.hasLoaded(building.site, it) }
                design?.let { world.placeFor(building.corner, building.site, it, from) }?.let { building to it }
            }
        trip = null
        if (next == null) {
            seen.clear()
            if (tower.hasWayUp(world)) now = Doing.PLATFORM else staysUntil = tick + STAY_TICKS
            staysOnPlatformUntil = 0
            return
        }
        stop = next.first
        goal = next.second.run { Location(world, x + 0.5, y.toDouble(), z + 0.5) }
    }

    /** 0: it is not up there yet. */
    private var staysOnPlatformUntil = 0

    private fun platform(world: World, tower: Tower, body: Body) {
        val here = body.location!!
        if (staysOnPlatformUntil != 0) {
            takes(world, body)
            if (tick < staysOnPlatformUntil) return
            now = Doing.PATROL
            return
        }
        when {
            tower.isOnPlatform(here) -> staysOnPlatformUntil = tick + PLATFORM_TICKS
            tower.isUp(here) -> {
                takes(world, body)
                climbs(world, tower, body, here, up = true)
            }
            entersTower(world, tower, body) && goesTo(tower.footOfLadder(world), body) -> {
                shared.doors.forget(body)
                climbs(world, tower, body, here.apply { y = tower.footOfLadder(world).y + ONTO }, up = true)
            }
        }
    }

    private companion object {
        const val ARROW = "arrow"
        const val QUIVER = 32
        const val FEW_ARROWS = 8
        const val BOW_WORTH = 5.5

        const val FULL = 20.0

        /** By the clock of the world. */
        const val MIDNIGHT = 18000L

        // In ticks.
        const val ARMOUR_TICKS = 20
        const val CHOOSE_TICKS = 100
        const val NO_WAY_TICKS = 1200
        const val HIDE_TICKS = 200
        const val REST_TICKS = 1200

        /** Who heals has a point more after 80. */
        const val HEALS_TICKS = 200
        const val STAY_TICKS = 100
        const val PLATFORM_TICKS = 600

        /** So many places in a row it may miss. */
        const val MISSES = 4

        // In blocks.
        const val THERE = 2.5
        const val AT_POST = 0.9
        const val EYES = 1.62

        /** So far from its place, or from the one it follows, it goes for a foe: as far as it shoots. */
        const val NEARBY = 16.0
        const val SHOT = 16.0
        const val CORNERED = 3.0
        const val BESIDE = 2.7
        const val AT_DOOR = 4.0
        const val DANGER = 16.0
        const val ONTO = 0.5
        const val SINKS = 1.0
    }
}
