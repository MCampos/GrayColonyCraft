package graycolonycraft.colony

import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Look
import graycolonycraft.building.changedOver
import graycolonycraft.road.Road
import graycolonycraft.road.StoredRoads
import graycolonycraft.skill.Skill
import graycolonycraft.skill.Skills
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

fun colony(
    name: String = "Alpha",
    owner: UUID = UUID.randomUUID(),
    world: String = "minecraft:overworld",
    x: Int = 0,
    z: Int = 0,
) = Colony(UUID.randomUUID(), owner, name, BlockPosition(world, x, 64, z), 1, Instant.ofEpochMilli(1_800_000_000_123))

fun building(colony: Colony, type: String = "hut", createdAt: Long = 1_800_000_000_456) = Building(
    UUID.randomUUID(), colony.id, type, 2, BlockPosition("minecraft:the_end", -1234, -60, 29_999_999), Look.WEST,
    BuildingState.UNDER_CONSTRUCTION, Instant.ofEpochMilli(createdAt),
)

/** For tests that are not about colonists. */
fun ColonyStorage.create(colony: Colony): Refusal? = create(colony, emptyList())

fun ColonyService.create(owner: UUID, name: String, centre: BlockPosition, answer: (CreateResult) -> Unit) =
    create(plan(owner, name, centre).copy(name = name), answer)

/**
 * Waits until [storage] has done everything that it was given so far. Its answers come in the next tick, and until then there is none: what somebody
 * works, or how many ticks a test counts, does not depend on how long the storage takes.
 */
fun ColonyService.untilStored(storage: MemoryStorage) {
    // The storage's thread does one thing after the other and hands over the answer of each before it begins the next. So when it is at this one,
    // all answers before it come in the next tick. The answer to this one may come later: nothing waits for it.
    val nobody = Colonist(UUID.randomUUID(), UUID.randomUUID(), "Nobody", Instant.EPOCH)
    lose(nobody) {}
    val end = System.nanoTime() + 20_000_000_000
    while (nobody.id !in storage.removed) {
        assertTrue(System.nanoTime() < end, "the storage has not done it")
        Thread.sleep(1)
    }
}

/** Everything at level 1. */
internal val NOBODY_BETTER = Skills(Skill.entries.associateWith { 0.0 }, gift = Skill.INTELLIGENCE, weakness = Skill.MANA)

/** Keeps in memory what it is given. */
open class MemoryStorage(vararg colonies: Colony) : ColonyStorage {
    val stored = CopyOnWriteArrayList(colonies)
    val buildings = CopyOnWriteArrayList<Building>()

    override fun loadAll() = stored.toList()
    val roads = CopyOnWriteArrayList<Road>()
    override fun loadRoads() = StoredRoads(roads.toList(), 0)
    override fun add(road: Road) = late().run { roads += road }
    override fun update(road: Road) = late().run { roads.replaceAll { if (it.id == road.id) road else it } }
    override fun remove(road: Road) = late().run { roads.removeAll { it.id == road.id }; Unit }
    val colonists = CopyOnWriteArrayList<Colonist>()

    override fun loadBuildings() = buildings.toList()
    override fun loadColonists() = colonists.toList()
    override fun create(colony: Colony, colonists: List<Colonist>) = Colonies(stored).refusalFor(colony).also {
        late()
        if (it == null) {
            stored += colony
            this.colonists += colonists
        }
    }
    override fun rename(colony: Colony): Refusal? = Colonies(stored).nameRefusalFor(colony).also {
        late()
        if (it == null) stored.replaceAll { old -> if (old.id == colony.id) old.copy(name = colony.name) else old }
    }
    override fun grow(colony: UUID, hall: Int, towers: Collection<TowerLand>): Colony {
        late()
        val now = stored.single { it.id == colony }
        return Colonies(stored).grown(now, hall, towers).also { larger -> stored.replaceAll { if (it.id == colony) larger else it } }
    }
    override fun restyle(colony: UUID, style: String) = late().run { stored.replaceAll { if (it.id == colony) it.copy(style = style) else it } }
    val deadNames = ConcurrentHashMap<UUID, Set<String>>()

    val keptFood = ConcurrentHashMap<UUID, Set<String>>()

    override fun loadKeptFood() = keptFood.toMap()
    override fun keepFood(colony: UUID, item: String, keep: Boolean) {
        late()
        val before = keptFood[colony].orEmpty()
        keptFood[colony] = if (keep) before + item else before - item
    }
    override fun loadDeadNames() = deadNames.toMap()
    override fun add(colonists: List<Colonist>) {
        late()
        this.colonists += colonists
    }
    val lives = ConcurrentHashMap<UUID, Life>()

    override fun changeOver(old: Building, new: Building, at: Instant) {
        late()
        for (one in listOf(old, new)) if (buildings.single { it.id == one.id }.run { !isAtPlaceOf(one) || state != one.state || level != one.level }) throw PassingStorageException(IllegalStateException("stored otherwise"))
        for (one in old.changedOver(new, at).toList()) buildings.replaceAll { if (it.id == one.id) one else it }
    }
    override fun loadLives() = colonists.associate { it.id to (lives[it.id] ?: Life()) }
    override fun add(colonist: Colonist, life: Life, skills: Skills?, waitedAt: UUID?) {
        late()
        colonists += colonist
        skills?.let { this.skills[colonist.id] = it }
        waitedAt?.let { buildingSettings.change(it, Settings.TRAVELER, null) }
        lives[colonist.id] = life
    }

    /** Everybody whose removal was asked for, also of those who were never here. */
    val removed: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

    override fun remove(colonist: Colonist) {
        late()
        if (colonists.removeAll { it.id == colonist.id }) deadNames.merge(colonist.colony, setOf(colonist.name)) { old, new -> old + new }
        lives -= colonist.id
        skills -= colonist.id
        removed += colonist.id
    }
    override fun update(lives: Map<UUID, Life>) = late().run { this@MemoryStorage.lives.putAll(lives) }
    val skills = ConcurrentHashMap<UUID, Skills>()
    val hadWork = ConcurrentHashMap<UUID, String>()

    /**
     * Nobody suits anything better than the others, so that the first who came gets the first post. False: they get skills by chance, as on a server.
     * Their tools have not been looked at yet, so they may use all of them. A test about that gives them [skills].
     */
    protected open val allAlike = true

    override fun loadSkills() =
        (if (allAlike) colonists.filterNot { hadWork.containsKey(it.id) }.associate { it.id to NOBODY_BETTER.copy(hadWork = "something") } else emptyMap()) + skills
    override fun loadHadWork() = hadWork.filterKeys { !skills.containsKey(it) }
    override fun update(lives: Map<UUID, Life>, skills: Map<UUID, Skills>) {
        if (lives.isNotEmpty()) update(lives)
        this.skills += skills
    }
    override fun add(building: Building) {
        late()
        buildings += building
    }
    override fun update(building: Building) = late().run { buildings.replaceAll { if (it.id == building.id) building else it } }
    override fun remove(building: Building) {
        late()
        buildings.removeAll { it.id == building.id }
        taught -= building.id
        noSlaughter -= building.id
        orders -= building.id
        buildingSettings -= building.id
        holds -= building.id
    }
    val minimumStock = ConcurrentHashMap<UUID, Map<String, Int>>()
    val orders = ConcurrentHashMap<UUID, List<PostOrder>>()
    val buildingSettings = ConcurrentHashMap<UUID, Map<String, Int>>()
    val holds = ConcurrentHashMap<UUID, BlockPosition>()
    val playerSettings = ConcurrentHashMap<UUID, Map<String, Int>>()

    private fun isStored(building: UUID) = buildings.any { it.id == building }

    private fun ConcurrentHashMap<UUID, Map<String, Int>>.change(owner: UUID, name: String, value: Int?) {
        val before = this[owner].orEmpty()
        this[owner] = if (value == null) before - name else before + (name to value)
    }

    override fun loadMinimumStock() = minimumStock.toMap()
    override fun keepInStore(colony: UUID, item: String, number: Int) = late().run { minimumStock.change(colony, item, number.takeIf { it > 0 }) }
    override fun loadOrders() = orders.toMap()
    override fun add(building: UUID, order: PostOrder) {
        late()
        if (isStored(building)) orders[building] = orders[building].orEmpty() + order
    }
    override fun leave(order: UUID, left: Int) {
        late()
        orders.replaceAll { _, all -> all.mapNotNull { if (it.id != order) it else if (left == 0) null else it.copy(left = left) } }
    }
    override fun loadBuildingSettings() = buildingSettings.toMap()
    override fun setInBuilding(building: UUID, name: String, value: Int?) {
        late()
        if (isStored(building)) buildingSettings.change(building, name, value)
    }
    override fun loadHolds() = holds.toMap()
    override fun hold(building: UUID, at: BlockPosition?) {
        late()
        if (at == null) holds -= building else if (isStored(building)) holds[building] = at
    }
    override fun loadPlayerSettings() = playerSettings.toMap()
    override fun setForPlayer(player: UUID, name: String, value: Int?) = late().run { playerSettings.change(player, name, value) }
    val members = HashMap<UUID, MutableMap<UUID, Member>>()
    val rights = HashMap<UUID, MutableMap<RightOfRank, Boolean>>()

    override fun loadMembers() = members.mapValues { it.value.toMap() }
    override fun setMember(colony: UUID, player: UUID, member: Member?) = late().run {
        members.getOrPut(colony, ::HashMap).let { if (member == null) it -= player else it[player] = member }
    }
    override fun loadRights() = rights.mapValues { it.value.toMap() }
    override fun setRight(colony: UUID, of: RightOfRank, allowed: Boolean?) = late().run {
        rights.getOrPut(colony, ::HashMap).let { if (allowed == null) it -= of else it[of] = allowed }
    }
    val noSlaughter: MutableSet<UUID> = ConcurrentHashMap.newKeySet()

    override fun loadNoSlaughter() = noSlaughter.toSet()
    override fun letSlaughter(building: UUID, on: Boolean) {
        if (on) noSlaughter -= building else if (buildings.any { it.id == building }) noSlaughter += building
    }
    val taught = ConcurrentHashMap<UUID, Set<String>>()

    override fun loadTaught() = taught.toMap()
    override fun teach(building: UUID, recipe: String, knows: Boolean) {
        late()
        val before = taught[building].orEmpty()
        if (buildings.any { it.id == building }) taught[building] = if (knows) before + recipe else before - recipe
    }
    override fun close() = Unit

    private fun late() = Thread.sleep(LATE)

    private companion object {
        /** Each storing takes so long. For tests that depend on it by chance: set SLOW_STORAGE_MS=300 and run `gradlew test --rerun`. */
        val LATE = System.getenv("SLOW_STORAGE_MS")?.toLong() ?: 0
    }
}

class ColoniesTest {
    private val first = colony("Alpha", x = 0, z = 0) // centre chunk 0, claims chunks -5 to 5

    private fun refusalFor(new: Colony) = Colonies(listOf(first)).refusalFor(new)

    @Test
    fun `names of 3 to 32 allowed characters are accepted`() {
        for (name in listOf("abc", "A-1 _z", "x".repeat(32))) assertEquals(name, ColonyName.parse(name))
    }

    @Test
    fun `other names are refused`() {
        for (name in listOf("", "ab", "x".repeat(33), "a.b.c", "abc\n", "a\tbc", "caf\u00e9", "   ", " ab ")) {
            assertNull(ColonyName.parse(name), "\"$name\"")
        }
    }

    @Test
    fun `outer and repeated spaces do not make another name`() {
        assertEquals("New Town", ColonyName.parse("  New   Town "))
    }

    @Test
    fun `a claim reaches 5 chunks from the centre chunk in both directions`() {
        val colonies = Colonies(listOf(first))
        for ((x, z) in listOf(-80 to -80, 95 to 95, -80 to 95, 0 to 0)) {
            assertEquals(first, colonies.at("minecraft:overworld", x, z), "$x, $z")
        }
        for ((x, z) in listOf(-81 to 0, 96 to 0, 0 to -81, 0 to 96)) {
            assertNull(colonies.at("minecraft:overworld", x, z), "$x, $z")
        }
        assertNull(colonies.at("minecraft:the_nether", 0, 0))
    }

    @Test
    fun `an owner has one colony only`() {
        assertEquals(Refusal.OwnerHasColony(first), refusalFor(colony("Beta", owner = first.owner, x = 5000)))
    }

    @Test
    fun `a name in other capitals is taken`() {
        assertEquals(Refusal.NameTaken(first), refusalFor(colony("aLPHA", x = 5000)))
    }

    @Test
    fun `a new colony is named after its player, with a number when that is taken`() {
        fun name(player: String, vararg taken: String) = ColonyName.ofPlayer(player) { it in taken }
        assertEquals("Colony of Steve", name("Steve"))
        assertEquals("Colony of Steve 2", name("Steve", "Colony of Steve"))
        assertEquals("Colony of Steve 3", name("Steve", "Colony of Steve", "Colony of Steve 2"))
        assertEquals("Colony of Steve", name(".St\u00e9eve"))
        assertEquals("Colony", name("\u00e9."))
        assertEquals("Colony 2", name("", "Colony"))
        for (made in listOf(name("x".repeat(40)), name("x".repeat(16), "Colony of ${"x".repeat(16)}"))) assertEquals(made, ColonyName.parse(made))
    }

    @Test
    fun `claims may touch but not overlap`() {
        for (sign in listOf(1, -1)) {
            assertFalse(first.claim.overlaps(colony("Beta", x = sign * 11 * 16).claim))
            assertFalse(first.claim.overlaps(colony("Beta", z = sign * 11 * 16).claim))
            // One chunk nearer, at a corner.
            assertTrue(first.claim.overlaps(colony("Beta", x = sign * 10 * 16, z = sign * 10 * 16).claim))
        }
    }

    @Test
    fun `the same place in another world is free`() {
        assertNull(refusalFor(colony("Beta", world = "minecraft:the_nether")))
    }
}
