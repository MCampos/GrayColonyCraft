package graycolonycraft.colony

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Job
import graycolonycraft.building.Site
import graycolonycraft.building.Styles
import graycolonycraft.building.changedOver
import graycolonycraft.building.posts
import graycolonycraft.feature.Features
import graycolonycraft.guard.GuardFeature
import graycolonycraft.mine.workingLevel
import graycolonycraft.road.RoadList
import graycolonycraft.skill.Learning
import graycolonycraft.skill.Skills
import graycolonycraft.skill.skillsFor
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Level
import java.util.logging.Logger

sealed interface CreateResult {
    data class Created(val colony: Colony) : CreateResult
    data class Refused(val refusal: Refusal) : CreateResult

    /** The storage failed in a way that can pass; the reason is in the log. */
    data object Failed : CreateResult

    /** The stored data cannot be used; the reason is in the log. No colony can be founded until the next start. */
    data object SwitchedOff : CreateResult
}

sealed interface RenameResult {
    data class Renamed(val colony: Colony) : RenameResult
    data class Refused(val refusal: Refusal) : RenameResult

    /** As in [CreateResult]. */
    data object Failed : RenameResult
    data object SwitchedOff : RenameResult
}

/** Why the only builder of a colony gets no other work. */
internal const val LAST_BUILDER_STAYS = "The builder stays: there is only one, and nothing gets built without them."

/** What came of a write. [FAILED] can pass; after [SWITCHED_OFF] nothing is stored until the next start. */
enum class StoreResult { STORED, FAILED, SWITCHED_OFF }

/**
 * The colonies of the running server, their buildings and colonists. Call everything here on the server thread. Reading answers from memory;
 * writing goes to [storage] on a thread of its own and comes back through [serverThread].
 *
 * The constructor loads everything and throws when that fails. A colony without colonists gets its first ones there, from the time
 * before there were any.
 */
class ColonyService(
    private val storage: ColonyStorage,
    private val serverThread: Executor,
    private val logger: Logger,
) {
    private val colonies = Colonies(storage.loadAll())
    private val buildings = storage.loadBuildings().toMutableList()
    private val colonists = storage.loadColonists().toMutableList()

    /** These two by the id of the colony. */
    private val deadNames = storage.loadDeadNames().toMutableMap()
    private val keptFood = storage.loadKeptFood().toMutableMap()

    /** By the id of the building: what the storage has. */
    private val taught = storage.loadTaught().toMutableMap()
    private val noSlaughter = storage.loadNoSlaughter().toMutableSet()

    /** How many of an item a colony is to have in store, by the id of the colony. */
    private val minimumStock = Settled(storage.loadMinimumStock())

    /** These two by the id of the building. */
    private val buildingSettings = Settled(storage.loadBuildingSettings())
    private val holds = Settled(storage.loadHolds().mapValues { mapOf(HOLD to it.value) })

    private val playerSettings = Settled(storage.loadPlayerSettings())

    /** Who may do what in which colony. */
    val friends = Friends(storage, ::write)

    /** The roads of all colonies. */
    val roads = RoadList(storage, logger, ::write)

    /** By the id of the building, the oldest first. */
    private val orders = storage.loadOrders().mapValuesTo(HashMap()) { (_, all) -> all.map { Open(it.id, it.item, it.left) }.toMutableList() }

    /** An order as it is now. [cancels] are on their way to the storage, and while there is one nobody brings any more. */
    private class Open(val id: UUID, val item: String, var left: Int, var cancels: Int = 0) {
        /** What the storage has instead of [left]: never less, see [brought]. */
        var stored = left

        /** In ticks: when [left] has changed, or storing it was tried. */
        var changedAt = 0
    }

    /** What the owner has switched and is on its way to the storage, the oldest first: the id of the building, and whether it is on. */
    private val switches = mutableListOf<Pair<UUID, Boolean>>()

    /** On the way to the storage, in the order of the calls. Each counts from its call on; one that fails is left out, whatever came after it. */
    private val lessons = mutableListOf<Lesson>()

    /** Not a data class: the same may be on its way twice. */
    private class Lesson(val building: UUID, val recipe: String, val knows: Boolean) {
        fun after(known: Set<String>) = if (knows) known + recipe else known - recipe
    }

    init {
        val new = colonies.all().filter { colonistsOf(it).isEmpty() }.flatMap(Colonist::firstOf)
        if (new.isNotEmpty()) {
            try {
                storage.add(new)
            } catch (e: PassingStorageException) {
                logger.log(Level.SEVERE, "New colonists could not be stored. They stay until the server stops, then others come", e)
            }
            colonists += new
        }
    }

    // A daemon, so a stuck disk cannot keep the server process alive.
    private val storageThread = Executors.newSingleThreadExecutor { work ->
        Thread(work, "GrayColonyCraft storage").apply { isDaemon = true }
    }

    /**
     * The one word on whether anything may still be written to the storage, for both threads. It turns false once and stays so:
     * on the storage thread when the storage proves unusable, or in [close] when it stops waiting. Reading goes on from
     * memory. When the storage is unusable at the start already, there is no service at all.
     */
    @Volatile
    private var takesWrites = true

    /** By the id of the colonist. Who is not in here lives as [Life] says at first. */
    private val lives = storage.loadLives().toMutableMap()

    /** What the storage thread has still to store of [lives]. */
    private val unsaved = ConcurrentHashMap<UUID, Life>()

    /** What each colonist can, and how it learns more. */
    val skills = Learning(this, storage.loadSkills()) { who, skills -> synchronized(unsaved) { unsavedSkills[who] = skills } }

    /** As [unsaved]. It waits for the next change of a life, or for [saveSkills]. */
    private val unsavedSkills = ConcurrentHashMap<UUID, Skills>()

    /** How often skills went to the storage. */
    @Volatile
    internal var skillsSaved = 0
        private set

    internal val hasUnsavedSkills: Boolean get() = unsavedSkills.isNotEmpty()

    /** Who is on the way to the storage. */
    private val settling = mutableListOf<Colonist>()

    /** False only while the constructor runs, which stores for itself. */
    private var begun = false

    init {
        // Before the jobs are given anew: it goes by what somebody has done until now.
        beginSkills(storage.loadSkills().keys, storage.loadHadWork())
        colonies.all().forEach(::giveJobs)
        if (unsaved.isNotEmpty() || unsavedSkills.isNotEmpty()) {
            try {
                storage.update(unsaved.toMap(), unsavedSkills.toMap())
                unsaved.clear()
                unsavedSkills.clear()
            } catch (e: PassingStorageException) {
                logger.log(Level.SEVERE, "The jobs and the skills of the colonists could not be stored. The next change tries it again", e)
            }
        }
        begun = true
    }

    /**
     * Hears of a colony whose Town Hall or one of whose towers has just been finished, when the land has the size that it gets by that. First the colony as it was
     * before, and then whether it was the Town Hall.
     */
    internal var landSettled: (Colony, Boolean) -> Unit = { _, _ -> }

    init {
        // Also colonies from before land could grow or towers won any, and those whose land could not be stored the last time. The oldest first.
        for (colony in colonies.all()) {
            if (!mayGrow(colony)) continue
            try {
                hasGrown(storage.grow(colony.id, hallLevelOf(colony), towersOf(colony)))
            } catch (e: PassingStorageException) {
                logger.log(Level.SEVERE, "How large the land of the colony ${colony.id} is could not be stored. The next start tries it again", e)
            }
        }
    }

    /** The highest level at which a Town Hall of [colony] was finished, also while it goes up to the next one or is mended. 0: there is none. */
    fun hallLevelOf(colony: Colony): Int =
        buildings.filter { it.colony == colony.id && it.type == Blueprints.TOWN_HALL.name && it.isInUse }.maxOfOrNull { it.workingLevel } ?: 0

    /** Whose land keeps that of [colony] from being as large as its Town Hall allows, or null. */
    fun inTheWayOf(colony: Colony): Colony? = now(colony).let { if (it.level < hallLevelOf(it)) colonies.inTheWay(it, it.level + 1) else null }

    /** What the finished towers of [colony] add to its land, each at the level that it has reached. */
    private fun towersOf(colony: Colony): List<TowerLand> = buildings
        .filter { it.colony == colony.id && it.type == GuardFeature.TYPE && it.isInUse && it.corner.world == colony.centre.world }
        .mapNotNull { tower -> tower.design?.let { landOf(tower.site, it, tower.workingLevel) } }

    private fun landOf(site: Site, design: Blueprint, level: Int): TowerLand {
        val (one, two) = site.at(Cell(0, 0, 0)) to site.at(Cell(design.width - 1, 0, design.depth - 1))
        return TowerLand.around(minOf(one.x, two.x)..maxOf(one.x, two.x), minOf(one.z, two.z)..maxOf(one.z, two.z), level)
    }

    /** How many chunks [colony] would win by a tower of this [design] at [site], with its neighbours and its square as they are now. */
    internal fun landByTower(colony: Colony, site: Site, design: Blueprint): Int {
        val now = now(colony)
        val hall = hallLevelOf(now)
        fun with(towers: List<TowerLand>) = colonies.grown(now, hall, towers).won.chunks.size
        return towersOf(now).let { with(it + landOf(site, design, design.level)) - with(it) }
    }

    private fun mayGrow(colony: Colony) = colonies.grown(colony, hallLevelOf(colony), towersOf(colony)) != colony

    private fun hasGrown(larger: Colony) {
        val now = now(larger)
        colonies.replace(now.copy(level = maxOf(now.level, larger.level), won = now.won + larger.won.chunks))
        val claim = now(larger).claim
        if (claim != now.claim) logger.info("The land of the colony ${now.id} has grown to ${claim.blocks} x ${claim.blocks} blocks and ${claim.outer.size} chunks around that")
    }

    /** The land gets the size that the Town Hall and the towers allow now. It counts when it is stored: until then a neighbour may be the first. */
    private fun grow(colony: Colony, byHall: Boolean) {
        val (hall, towers) = hallLevelOf(colony) to towersOf(colony)
        var larger = colony
        write("How large the land of the colony ${colony.id} is", { larger = storage.grow(colony.id, hall, towers) }) { result ->
            // When it is not stored the next start tries it again.
            if (result != StoreResult.STORED) return@write
            val before = now(colony)
            hasGrown(larger)
            landSettled(before, byHall)
        }
    }

    private fun growByTower(building: Building) {
        if (building.type == GuardFeature.TYPE) colonyOf(building)?.takeIf(::mayGrow)?.let { grow(it, byHall = false) }
    }

    /** Everybody but those who [have] some gets skills. [hadWork] is what the storage says of that, by the id of the colonist. */
    private fun beginSkills(have: Set<UUID>, hadWork: Map<UUID, String>) = colonists.filter { it.id !in have }.forEach { who ->
        val life = lifeOf(who)
        val hut = buildings.find { it.id == life.workplace && it.colony == who.colony }?.type
        skills.set(who, hadWork[who.id]?.let { Skills.ofOldHand(life.job, hut, it) } ?: Skills.ofSomebody())
    }

    fun lifeOf(who: Colonist): Life = lives[who.id] ?: Life()

    /** What comes out of [change] counts at once and is stored a moment later. Jobs and workplaces are given here only, see [giveJobs]. */
    fun change(who: Colonist, change: (Life) -> Life) {
        // It may have gone meanwhile.
        if (colonists.none { it.id == who.id }) return
        val before = lifeOf(who)
        set(who, change(before))
        if (lifeOf(who).run { job to childSince } != before.run { job to childSince }) all().find { it.id == who.colony }?.let(::giveJobs)
    }

    private fun set(who: Colonist, life: Life) = set(mapOf(who.id to life))

    /** All of [new] is stored in one go, or none of it. */
    private fun set(new: Map<UUID, Life>) {
        val changed = new.filter { (who, life) -> life != (lives[who] ?: Life()) }
        if (changed.isEmpty()) return
        lives += changed
        synchronized(unsaved) { unsaved += changed }
        if (begun) saveSoon()
    }

    /** What has been learnt goes to the storage now, and does not wait for the next change of a life. */
    internal fun saveSkills() {
        if (hasUnsavedSkills) saveSoon()
    }

    private fun saveSoon() {
        if (!storageThread.isShutdown) storageThread.execute(::saveNow)
    }

    /** On the storage thread. Many changes in a row are stored in one go, by the first of them. */
    private fun saveNow() {
        val (now, learnt) = synchronized(unsaved) { unsaved.toMap() to unsavedSkills.toMap() }
        if (now.isEmpty() && learnt.isEmpty() || !takesWrites) return
        now.forEach { (who, life) -> unsaved.remove(who, life) }
        learnt.forEach { (who, skills) -> unsavedSkills.remove(who, skills) }
        val result = store("How ${(now.keys + learnt.keys).size} colonists live and what they can", { storage.update(now, learnt) })
        if (learnt.isNotEmpty()) skillsSaved++
        // The next change tries again.
        if (result == StoreResult.FAILED) {
            now.forEach { (who, life) -> unsaved.putIfAbsent(who, life) }
            learnt.forEach { (who, skills) -> unsavedSkills.putIfAbsent(who, skills) }
        }
    }

    /**
     * Sees to it that everybody has the right job. Somebody builds from the start on. A free post, also that one, goes to whoever suits it best of the
     * grown colonists without a job, and of several alike to the first who came. A second worker is given only when every workplace has its first. Who
     * has a post keeps it. Who has lost its workplace is free, and who has lost its home has none.
     */
    private fun giveJobs(colony: Colony) {
        val people = colonistsOf(colony)
        val buildings = buildingsOf(colony)
        for (who in people) {
            val life = lifeOf(who)
            val home = life.home?.takeIf { home -> buildings.any { it.id == home } }
            val workplace = life.workplace?.takeIf { place -> buildings.any { it.id == place } }
            val free = life.childSince != null || (life.job != Job.BUILDER.id && workplace == null)
            set(who, life.copy(job = life.job.takeUnless { free }, workplace = workplace.takeUnless { free }, home = home))
        }
        for (building in buildings.filter { it.type in Features.workplaces }) {
            workersOf(building).drop(building.posts).forEach { set(it, lifeOf(it).copy(job = null, workplace = null)) }
        }
        // Each Builder's Hut has its own builder. Only the last one builds without a hut.
        val builders = people.filter { lifeOf(it).job == Job.BUILDER.id }
        val withoutHut = builders.filter { lifeOf(it).workplace == null }
        val freeHuts = buildings.count { Features.workplaces[it.type]?.job == Job.BUILDER && it.isInUse && workersOf(it).isEmpty() }
        val staying = maxOf(freeHuts, if (withoutHut.size == builders.size) 1 else 0)
        withoutHut.drop(staying).forEach { set(it, lifeOf(it).copy(job = null)) }
        fun give(job: Job, place: Building?) {
            val who = people.find { lifeOf(it).job == job.id && lifeOf(it).workplace == null }
                ?: skills.bestOf(people.filter { lifeOf(it).run { this.job == null && childSince == null } }, skillsFor(job.id, place?.type)) ?: return
            set(who, lifeOf(who).copy(job = job.id, workplace = place?.id))
        }
        if (people.none { lifeOf(it).job == Job.BUILDER.id }) give(Job.BUILDER, null)
        for (count in 1..(buildings.maxOfOrNull { it.posts } ?: 0)) for (building in buildings) {
            val job = Features.workplaces[building.type]?.job ?: continue
            if (!building.isInUse || count > building.posts || workersOf(building).size >= count) continue
            give(job, building)
        }
    }

    /** Whether [who] is the only one in its colony who builds. That one stays at it. */
    fun isLastBuilder(who: Colonist): Boolean =
        lifeOf(who).job == Job.BUILDER.id && colonists.none { it.colony == who.colony && it.id != who.id && lifeOf(it).job == Job.BUILDER.id }

    /** Who works in [building], also while it is upgraded. Of several the first. */
    fun workerOf(building: Building): Colonist? = colonists.find { worksIn(it, building) }

    fun workersOf(building: Building): List<Colonist> = colonists.filter { worksIn(it, building) }

    private fun worksIn(who: Colonist, building: Building) = who.colony == building.colony && lifeOf(who).workplace == building.id

    /**
     * The owner wants [who] to work in [place]: at the post of [insteadOf], who gets the place of [who] for it, or at a free post when that is null. It
     * counts at once, is stored in one go for both, and stays until the owner chooses anew or the building goes. [leaving] runs for each who moves, while
     * it still has its old place. Null: done. Else nothing has changed, and this is why, for the owner.
     */
    fun send(who: Colonist, place: Building, insteadOf: Colonist?, leaving: (Colonist) -> Unit = {}): String? {
        val colony = all().find { it.id == who.colony }
        val now = buildings.find { it.id == place.id && it.colony == who.colony && it.isInUse }
        val job = now?.let { Features.workplaces[it.type]?.job }
        if (colony == null || colonists.none { it.id == who.id }) return "${who.name} is no longer in the colony."
        if (now == null || job == null) return "Nobody can work there now: the building is not in use."
        if (job != Job.BUILDER && isLastBuilder(who)) return LAST_BUILDER_STAYS
        if (lifeOf(who).childSince != null) return "${who.name} is still a child and cannot work yet."
        val there = workersOf(now)
        if (there.any { it.id == who.id }) return "${who.name} already works there."
        val other = insteadOf?.let { shown -> there.find { it.id == shown.id } ?: return "${shown.name} no longer works there. Please choose again." }
        // Also when somebody else would build for him: who builds alone is not chosen.
        if (other != null && lifeOf(who).job != Job.BUILDER.id && isLastBuilder(other)) return LAST_BUILDER_STAYS
        if (other == null && there.size >= now.posts) return "Somebody else has taken that job in the meantime. Please choose again."
        listOfNotNull(who, other).forEach(leaving)
        val before = lifeOf(who)
        set(
            mapOf(who.id to before.copy(job = job.id, workplace = now.id)) +
                listOfNotNull(other).associate { it.id to lifeOf(it).copy(job = before.job, workplace = before.workplace) },
        )
        giveJobs(colony)
        return null
    }

    /**
     * One more colonist for [colony], with a name that nobody there has; that of a dead one only when no other is free. [answer] runs on the
     * server thread: null when all names are taken or it could not be stored; then nobody has come. In the second case [failed] runs before it,
     * with [StoreResult.FAILED] when the colonist is not stored for sure. After [StoreResult.SWITCHED_OFF] nobody knows: it may be there after
     * the next start. The new one can what [skills] says, and lives in the building with the id [home]; null: it is given one later.
     * With [waitedAt] it was the traveler at this Town Hall, who is gone from there when the colonist is stored, and only then.
     */
    fun settle(
        colony: Colony,
        child: Boolean,
        failed: (StoreResult) -> Unit = {},
        skills: Skills = Skills.ofSomebody(),
        home: UUID? = null,
        waitedAt: Building? = null,
        answer: (Colonist?) -> Unit,
    ) {
        val now = Instant.now().truncatedTo(ChronoUnit.MILLIS)
        val taken = (colonistsOf(colony) + settling.filter { it.colony == colony.id }).map { it.name }
        val free = Colonist.NAMES - taken.toSet()
        val name = (free - deadNames[colony.id].orEmpty()).ifEmpty { free }.randomOrNull() ?: return answer(null)
        val new = Colonist(UUID.randomUUID(), colony.id, name, now)
        val life = Life(home = home, childSince = now.takeIf { child })
        settling += new
        val left = waitedAt?.let { buildingSettings.begin(it.id, Settings.TRAVELER, null) }
        // It is not, when an earlier write has switched the storage off.
        var tried = false
        val work = {
            tried = true
            storage.add(new, life, skills, waitedAt?.id)
        }
        write("The new colonist $name of the colony ${colony.id}", work) { result ->
            settling -= new
            left?.let { buildingSettings.end(it, result == StoreResult.STORED) }
            if (result == StoreResult.STORED) {
                colonists += new
                lives[new.id] = life
                this.skills.begin(new, skills)
                giveJobs(colony)
            } else {
                failed(if (tried) result else StoreResult.FAILED)
            }
            answer(new.takeIf { result == StoreResult.STORED })
        }
    }

    /**
     * [who] is gone for good. In one stored change its job, its home and its place in the colony are free, and the building gives the work to the
     * next free one. [answer] runs on the server thread; it is gone only after [StoreResult.STORED]. Just before it goes, when that is stored and
     * it still has its job, [leaving] runs, once for each colonist however often this is called.
     */
    fun lose(who: Colonist, leaving: () -> Unit = {}, answer: (StoreResult) -> Unit) =
        write("The death of ${who.name} of the colony ${who.colony}", { storage.remove(who) }) { result ->
            if (result == StoreResult.STORED && colonists.any { it.id == who.id }) {
                try {
                    leaving()
                } catch (e: Exception) {
                    // It is out of the storage: nobody may be left of it in the world, whatever has failed.
                    logger.log(Level.SEVERE, "What ${who.name} of the colony ${who.colony} leaves behind failed", e)
                }
                colonists.removeAll { it.id == who.id }
                deadNames[who.colony] = deadNames[who.colony].orEmpty() + who.name
                lives -= who.id
                unsaved -= who.id
                skills.forget(who)
                unsavedSkills -= who.id
                all().find { it.id == who.colony }?.let(::giveJobs)
            }
            answer(result)
        }

    fun all(): List<Colony> = colonies.all()

    fun ownedBy(owner: UUID): Colony? = colonies.ownedBy(owner)

    /** The colony with this [id] as it is now, when the [player] may do this there. Else null. */
    fun where(player: UUID, right: Right, id: UUID): Colony? = colonies.find(id)?.takeIf { friends.may(player, right, it) }

    /** The colony that a [player] means who is [at] this block: the one whose land it is, when he may do this there, else his own. */
    fun meantBy(player: UUID, right: Right, at: BlockPosition): Colony? = at(at.world, at.x, at.z)?.takeIf { friends.may(player, right, it) } ?: ownedBy(player)

    /** The colony whose claim holds the block, at any height. */
    fun at(world: String, x: Int, z: Int): Colony? = colonies.at(world, x, z)

    /** The colony that the [owner], called [player], would found at [centre], with a name that is free now. It is not founded yet: that is [create]. */
    fun plan(owner: UUID, player: String, centre: BlockPosition) = Colony(
        id = UUID.randomUUID(),
        owner = owner,
        name = ColonyName.ofPlayer(player) { name -> all().any { it.name.equals(name, ignoreCase = true) } },
        centre = centre,
        level = 1,
        createdAt = Instant.now().truncatedTo(ChronoUnit.MILLIS),
    )

    /** What forbids the colony of a [plan], as far as it is known here, or null. */
    fun refusalFor(colony: Colony): Refusal? = colonies.refusalFor(colony)

    /** Founds the colony of a [plan]. [answer] runs on the server thread, at once or later. */
    fun create(colony: Colony, answer: (CreateResult) -> Unit) {
        if (!canWrite()) return answer(CreateResult.SwitchedOff)
        // Spares the disk. The storage decides, because another creation may still be on its way there.
        colonies.refusalFor(colony)?.let { return answer(CreateResult.Refused(it)) }
        val first = Colonist.firstOf(colony)
        var refusal: Refusal? = null
        write("The colony \"${colony.name}\" of ${colony.owner}", { refusal = storage.create(colony, first) }) { result ->
            answer(
                when (result) {
                    StoreResult.FAILED -> CreateResult.Failed
                    StoreResult.SWITCHED_OFF -> CreateResult.SwitchedOff
                    StoreResult.STORED -> refusal?.let { CreateResult.Refused(it) }
                        ?: CreateResult.Created(colony).also {
                            colonies.add(colony)
                            colonists += first
                            first.forEach { skills.set(it, Skills.ofSomebody()) }
                            saveSkills()
                            giveJobs(colony)
                        }
                },
            )
        }
    }

    /** Gives [colony] another [name], which comes from [ColonyName.parse]. [answer] as in [create]. */
    fun rename(colony: Colony, name: String, answer: (RenameResult) -> Unit) {
        val renamed = colony.copy(name = name)
        colonies.nameRefusalFor(renamed)?.let { return answer(RenameResult.Refused(it)) }
        var refusal: Refusal? = null
        write("The new name \"$name\" of the colony ${colony.id}", { refusal = storage.rename(renamed) }) { result ->
            answer(
                when (result) {
                    StoreResult.FAILED -> RenameResult.Failed
                    StoreResult.SWITCHED_OFF -> RenameResult.SwitchedOff
                    StoreResult.STORED -> refusal?.let { RenameResult.Refused(it) }
                        ?: RenameResult.Renamed(now(colony).copy(name = name)).also { colonies.replace(it.colony) }
                },
            )
        }
    }

    /** As it is now: [colony] may be from before a change. */
    fun now(colony: Colony): Colony = colonies.find(colony.id) ?: colony

    /** The id of the style in which [colony] builds when its owner chooses no other one. */
    fun styleOf(colony: Colony): String = now(colony).style

    /** Gives [colony] another [style], the id of one of the [Styles]. No building changes. It counts when it is stored. [answer] as in [create]. */
    fun restyle(colony: Colony, style: String, answer: (StoreResult) -> Unit) {
        require(Styles.all.any { it.id == style }) { "there is no style $style" }
        write("The style $style of the colony ${colony.id}", { storage.restyle(colony.id, style) }) { result ->
            if (result == StoreResult.STORED) colonies.replace(now(colony).copy(style = style))
            answer(result)
        }
    }

    /** What nobody in [colony] is to eat, because its owner wants it so: names of items. */
    fun keptFoodOf(colony: Colony): Set<String> = keptFood[colony.id].orEmpty()

    /** From when it is stored nobody in [colony] eats [item], or with [keep] false they may again. [answer] as in [create]. */
    fun keepFood(colony: Colony, item: String, keep: Boolean, answer: (StoreResult) -> Unit) =
        write("Whether the colony ${colony.id} eats $item", { storage.keepFood(colony.id, item, keep) }) { result ->
            if (result == StoreResult.STORED) keptFood[colony.id] = keptFoodOf(colony).let { if (keep) it + item else it - item }
            answer(result)
        }

    /** The recipes that the owner has taught whoever works in [building], by their keys as in "minecraft:oak_stairs", the oldest first. It keeps them at every level. */
    fun taughtIn(building: Building): Set<String> =
        lessons.filter { it.building == building.id }.fold(taught[building.id].orEmpty()) { known, lesson -> lesson.after(known) }

    /** From now on they know [recipe] there. It counts at once, and no more when storing it fails. How many they can learn the caller asks before. [answer] as in [create]. */
    fun teach(building: Building, recipe: String, answer: (StoreResult) -> Unit) = learn(building, recipe, true, answer)

    /** They know it no more. Everything else as in [teach]. */
    fun unlearn(building: Building, recipe: String, answer: (StoreResult) -> Unit) = learn(building, recipe, false, answer)

    private fun learn(building: Building, recipe: String, knows: Boolean, answer: (StoreResult) -> Unit) {
        val lesson = Lesson(building.id, recipe, knows)
        lessons += lesson
        val what = "That the ${building.type} ${building.id} ${if (knows) "learns" else "forgets"} $recipe"
        write(what, { storage.teach(building.id, recipe, knows) }) { result ->
            lessons -= lesson
            // It may be gone by now.
            if (result == StoreResult.STORED && buildings.any { it.id == building.id }) taught[building.id] = lesson.after(taught[building.id].orEmpty())
            answer(result)
        }
    }

    /** What the owner has said last of [building], for his eyes. Whether something may be killed [maySlaughterIn] says. */
    fun slaughtersIn(building: Building): Boolean = switches.lastOrNull { it.first == building.id }?.second ?: (building.id !in noSlaughter)

    /** Off counts from the click on, on only when it is stored: while anything of it is on its way nothing is killed. */
    fun maySlaughterIn(building: Building): Boolean = building.id !in noSlaughter && switches.none { it.first == building.id }

    /** Switches it [on] or off in [building], at every level. No more when storing it fails. [answer] as in [create]. */
    fun letSlaughter(building: Building, on: Boolean, answer: (StoreResult) -> Unit) {
        val switch = building.id to on
        switches += switch
        write("That the ${building.type} ${building.id} slaughters: $on", { storage.letSlaughter(building.id, on) }) { result ->
            // The oldest one like it: they come back in their order.
            switches -= switch
            if (result == StoreResult.STORED) {
                if (on) noSlaughter -= building.id else if (buildings.any { it.id == building.id }) noSlaughter += building.id
            }
            answer(result)
        }
    }

    /**
     * How many of each item [colony] is to have in store, in the order in which the owner has put them on the list. The items are names as in
     * "minecraft:oak_log", and this version may not know one of them.
     */
    fun minimumStockOf(colony: Colony): Map<String, Int> = minimumStock.of(colony.id)

    /**
     * [colony] is to have [number] of [item] in store, and with 0 the item goes from the list. It counts at once, and no more when storing it fails. The caller
     * asks before whether there is room on the list, see [MOST_KINDS]. [answer] as in [create].
     */
    fun keepInStore(colony: Colony, item: String, number: Int, answer: (StoreResult) -> Unit) {
        require(number >= 0) { "$number of $item" }
        val change = minimumStock.begin(colony.id, item, number.takeIf { it > 0 })
        write("That the colony ${colony.id} keeps $number of $item", { storage.keepInStore(colony.id, item, number) }) { result ->
            minimumStock.end(change, result == StoreResult.STORED)
            answer(result)
        }
    }

    /** What the owner has set in [building] under this [name], one of the [Settings]. Null: nothing, so it is as the caller has it at first. It stays at every level. */
    fun settingIn(building: Building, name: String): Int? = settingsIn(building)[name]

    /** All that the owner has set in [building], by the names. */
    fun settingsIn(building: Building): Map<String, Int> = buildingSettings.of(building.id)

    /** Null as [value]: as at first again. It counts at once, and no more when storing it fails. [answer] as in [create]. */
    fun setIn(building: Building, name: String, value: Int?, answer: (StoreResult) -> Unit) {
        val change = buildingSettings.begin(building.id, name, value)
        write("The setting $name of the ${building.type} ${building.id}", { storage.setInBuilding(building.id, name, value) }) { result ->
            buildingSettings.end(change, result == StoreResult.STORED && isThere(building))
            answer(result)
        }
    }

    /** What the player with this id has set under this [name], one of the [Settings]. Null as in [settingIn]. */
    fun settingOf(player: UUID, name: String): Int? = playerSettings.of(player)[name]

    /** As [setIn], for the [player] with this id. */
    fun setFor(player: UUID, name: String, value: Int?, answer: (StoreResult) -> Unit) {
        val change = playerSettings.begin(player, name, value)
        write("The setting $name of the player $player", { storage.setForPlayer(player, name, value) }) { result ->
            playerSettings.end(change, result == StoreResult.STORED)
            answer(result)
        }
    }

    /** The block at which the guards of [tower] are to stand. Null: they patrol. It stays the same block when the tower moves. */
    fun holdOf(tower: Building): BlockPosition? = holds.of(tower.id)[HOLD]

    /** The guards of [tower] stand [at] this block, or patrol again with null. It counts at once, and no more when storing it fails. [answer] as in [create]. */
    fun hold(tower: Building, at: BlockPosition?, answer: (StoreResult) -> Unit) {
        val change = holds.begin(tower.id, HOLD, at)
        write("Where the guards of the ${tower.type} ${tower.id} stand", { storage.hold(tower.id, at) }) { result ->
            holds.end(change, result == StoreResult.STORED && isThere(tower))
            answer(result)
        }
    }

    private fun isThere(building: Building) = buildings.any { it.id == building.id }

    /** What is still to be brought to [building], the oldest first. */
    fun ordersIn(building: Building): List<PostOrder> =
        orders[building.id].orEmpty().filter { it.left > 0 && it.cancels == 0 }.map { PostOrder(it.id, it.item, it.left) }

    /** Orders [number] of [item] for [building], behind all others. It counts at once, and no more when storing it fails. [answer] as in [create]. */
    fun order(building: Building, item: String, number: Int, answer: (StoreResult) -> Unit) {
        require(number > 0) { "$number of $item" }
        val new = PostOrder(UUID.randomUUID(), item, number)
        orders.getOrPut(building.id, ::mutableListOf) += Open(new.id, item, number)
        write("The order of $number of $item for the ${building.type} ${building.id}", { storage.add(building.id, new) }) { result ->
            if (result != StoreResult.STORED || !isThere(building)) close(building, new)
            answer(result)
        }
    }

    /** Nobody brings any more of [order]. It counts at once, and no more when storing it fails. [answer] as in [create], also when the order is gone already. */
    fun cancel(building: Building, order: PostOrder, answer: (StoreResult) -> Unit) {
        val open = openOf(building, order)
        open?.run { cancels++ }
        write("The end of the order ${order.id} of the ${building.type} ${building.id}", { storage.leave(order.id, 0) }) { result ->
            open?.run { cancels-- }
            if (result == StoreResult.STORED) close(building, order)
            answer(result)
        }
    }

    /**
     * [number] pieces of [order] lie in [building] since the tick [now] and are no longer to come. That counts at once and stays so until the server stops, also
     * when it cannot be stored: nobody brings the same twice. Nothing when the order is gone already.
     *
     * It is stored only by [storeBrought], when the pieces are on the disk too: after a crash they may not be there, and then they are still to come. Until
     * then the caller keeps what is [leftIn] the building in the same place as the pieces.
     */
    fun brought(building: Building, order: PostOrder, number: Int, now: Int) {
        require(number > 0) { "$number of ${order.item}" }
        val open = openOf(building, order)?.takeIf { it.left > 0 } ?: return
        open.left = maxOf(0, open.left - number)
        open.changedAt = now
    }

    /** What is still to come of each order for [building], by its id. Also of those of which all has come, until that is stored. */
    internal fun leftIn(building: Building): Map<UUID, Int> = orders[building.id].orEmpty().associate { it.id to it.left }

    /**
     * Stores what was [brought] to the buildings that are [there] and has not changed for [ticks]: by now it is on the disk. With its last piece an order is gone.
     * What cannot be stored is tried again as long after that. The answer is how many writes that takes; each calls [done] on the storage thread when it is stored.
     */
    internal fun storeBrought(now: Int, ticks: Int, done: () -> Unit = {}, there: (Building) -> Boolean): Int {
        var writes = 0
        for (building in buildings.filter { it.id in orders && there(it) }) {
            val some = orders.getValue(building.id).filter { it.left != it.stored && now - it.changedAt >= ticks }.onEach { it.changedAt = now }.associateWith { it.left }
            if (some.isEmpty()) continue
            writes++
            write("What was brought to the ${building.type} ${building.id}", { some.forEach { (open, left) -> storage.leave(open.id, left) }; done() }) { result ->
                if (result != StoreResult.STORED) return@write
                some.forEach { (open, left) -> open.stored = left }
                orders[building.id]?.removeAll { it.left == 0 && it.stored == 0 }
            }
        }
        return writes
    }

    /** As [storeBrought], all of it, and waits until it is stored, for [limit] at most. False: it is not, or nobody knows. */
    internal fun hasStoredBrought(now: Int, limit: Duration = Duration.ofSeconds(10), there: (Building) -> Boolean): Boolean {
        val stored = AtomicInteger()
        val writes = storeBrought(now, 0, { stored.incrementAndGet() }, there)
        if (writes == 0) return true
        if (storageThread.isShutdown) return false
        val end = CountDownLatch(1)
        storageThread.execute(end::countDown)
        return end.await(limit.toMillis(), TimeUnit.MILLISECONDS) && stored.get() == writes
    }

    /**
     * After a crash: [building] is as it was when this was [left] of its orders, by their ids. One that is not in there had got nothing since it was stored the
     * last time. Of what had come, [gone] was taken out again, by the items.
     */
    internal fun isAsItWas(building: Building, left: Map<UUID, Int>, gone: Map<String, Int>, now: Int) {
        val rest = HashMap(gone)
        // The newest first: it was filled last.
        for (open in orders[building.id].orEmpty().reversed()) {
            val before = minOf(left[open.id] ?: open.stored, open.stored)
            val again = minOf(rest[open.item] ?: 0, open.stored - before)
            rest.merge(open.item, -again, Int::plus)
            open.left = before + again
            open.changedAt = now
        }
    }

    private fun openOf(building: Building, order: PostOrder) = orders[building.id]?.find { it.id == order.id }

    private fun close(building: Building, order: PostOrder) {
        orders[building.id]?.removeAll { it.id == order.id }
    }

    /** The oldest first. */
    fun buildingsOf(colony: Colony): List<Building> = buildings.filter { it.colony == colony.id }

    /**
     * Which one of its kind [building] is in its colony, by when each was founded, so that nothing but the end of an older one changes it. Null: it is the
     * only one. One that is not stored yet, or no more, counts too.
     */
    fun numberOf(building: Building): Int? {
        val same = buildings.filter { it.colony == building.colony && it.type == building.type && it.replaces == null }
        if (same.all { it.id == building.id }) return null
        val at = same.indexOfFirst { it.id == building.id }.let { if (it < 0) same.size else it }
        return 1 + same.withIndex().count { (i, other) -> i != at && (other.createdAt < building.createdAt || other.createdAt == building.createdAt && i < at) }
    }

    /** The oldest first. There may be none any more. */
    fun colonistsOf(colony: Colony): List<Colonist> = colonists.filter { it.colony == colony.id }

    /** It counts at once, and no more when storing it fails. [answer] as in [create]. */
    fun add(building: Building, answer: (StoreResult) -> Unit) {
        buildings += building
        write("The new ${building.type} ${building.id}", { storage.add(building) }) { result ->
            if (result != StoreResult.STORED) forget(building)
            answer(result)
        }
        colonyOf(building)?.let(::giveJobs)
    }

    private fun colonyOf(building: Building) = all().find { it.id == building.colony }

    private fun forget(building: Building) {
        buildings.removeAll { it.id == building.id }
        taught -= building.id
        noSlaughter -= building.id
        buildingSettings.forget(building.id)
        holds.forget(building.id)
        orders -= building.id
        colonyOf(building)?.let(::giveJobs)
    }

    /** The ids of buildings that are just changing their places in the storage. */
    private val changing = mutableSetOf<UUID>()

    /** The other half of a move of [building], see [Building.replaces]. Null: it does not move, and nothing is left at a place where it was. */
    fun otherPlaceOf(building: Building): Building? = buildings.find { it.replaces == building.id }

    /**
     * [new] is ready, and takes the place of the building that it replaces, as [changedOver] says. That counts when it is stored, and until then nobody can
     * [replace] or [remove] one of the two. [at] is when taking down the old one counts as ordered. [answer] as in [create]: after [StoreResult.SWITCHED_OFF] nobody
     * knows which place is stored, and nothing may be carried from one to the other.
     */
    fun changeOver(new: Building, at: Instant, answer: (StoreResult) -> Unit) {
        val old = buildings.find { it.id == new.replaces }
        if (old == null || buildings.none { it == new } || new.state != BuildingState.FINISHED || old.state != BuildingState.FINISHED || old.id in changing) {
            return answer(StoreResult.FAILED)
        }
        val ids = setOf(old.id, new.id)
        changing += ids
        write("That the ${old.type} ${old.id} has moved", { storage.changeOver(old, new, at) }) { result ->
            changing -= ids
            if (result == StoreResult.STORED) {
                val (moved, left) = old.changedOver(new, at)
                buildings.replaceAll { if (it.id == moved.id) moved else if (it.id == left.id) left else it }
                colonyOf(moved)?.let(::giveJobs)
                growByTower(moved)
            } else if (result == StoreResult.FAILED) {
                // It may be finished only in memory, because storing that has failed. Everything that was written before has been answered by now.
                buildings.filter { it.id in ids && it.state == BuildingState.FINISHED }.forEach(::storeFinished)
            }
            answer(result)
        }
    }

    /** [building] is there already and gets another state or level. That counts when it is stored, and only then. [answer] as in [create]. */
    fun replace(building: Building, answer: (StoreResult) -> Unit) {
        if (building.id in changing) return answer(StoreResult.FAILED)
        write("The ${building.type} ${building.id} at level ${building.level}", { storage.update(building) }) { result ->
            if (result == StoreResult.STORED) {
                buildings.replaceAll { if (it.id == building.id) building else it }
                colonyOf(building)?.let(::giveJobs)
            }
            answer(result)
        }
    }

    /**
     * It is finished at once, but only in memory: until [storeFinished], which waits minutes for the blocks to be on the disk, the next start still has it
     * unfinished. Its land does not wait for that, for a Town Hall as for a tower: all of its blocks stood, and after a crash the work goes on.
     */
    fun finish(building: Building) {
        buildings.replaceAll { if (it.id == building.id) building.copy(state = BuildingState.FINISHED) else it }
        val colony = colonyOf(building) ?: return
        giveJobs(colony)
        if (building.type == Blueprints.TOWN_HALL.name && hallLevelOf(colony) > colony.level) grow(colony, byHall = true) else growByTower(building)
    }

    /** For a building that was given to [finish]. If it cannot be stored, the log says so. */
    fun storeFinished(building: Building) {
        val finished = building.copy(state = BuildingState.FINISHED)
        write("That the ${building.type} ${building.id} is finished", { storage.update(finished) }) {}
    }

    /** It counts until its removal is stored. [answer] as in [create]. */
    fun remove(building: Building, answer: (StoreResult) -> Unit) {
        if (building.id in changing) return answer(StoreResult.FAILED)
        write("The removal of the ${building.type} ${building.id}", { storage.remove(building) }) { result ->
            if (result == StoreResult.STORED) forget(building)
            // When storing it has failed a moment ago in a way that can pass, there is nothing to remove. After any other
            // failure nobody knows: the record may be there although storing it has thrown.
            val neverStored = result == StoreResult.FAILED && buildings.none { it.id == building.id }
            answer(if (neverStored) StoreResult.STORED else result)
        }
    }

    /** False from the first failure that is not known to pass, until the next start. */
    fun canWrite() = takesWrites && !storageThread.isShutdown

    /**
     * Does [work] on the storage thread, after everything handed in before, then [answer] on the server thread. The answers come
     * in the order of the calls, also when nothing may be written any more: an earlier one may still be on its way.
     */
    private fun write(what: String, work: () -> Unit, answer: (StoreResult) -> Unit) {
        if (storageThread.isShutdown) return answer(StoreResult.SWITCHED_OFF)
        storageThread.execute {
            // Asked only here: earlier work in the queue may have found the storage unusable.
            val result = if (takesWrites) store(what, work) else StoreResult.SWITCHED_OFF
            serverThread.execute { answer(result) }
        }
    }

    private fun store(what: String, work: () -> Unit): StoreResult = try {
        work()
        StoreResult.STORED
    } catch (e: PassingStorageException) {
        logger.log(Level.SEVERE, "$what could not be stored", e)
        StoreResult.FAILED
    } catch (e: Throwable) {
        // Whatever is not known to pass, errors of the JVM and the driver too.
        takesWrites = false
        logger.log(Level.SEVERE, "$what could not be stored. Storing is switched off, the database cannot be used: ${e.message}", e)
        StoreResult.SWITCHED_OFF
    }

    /**
     * Finishes the work already handed in, then closes the storage. A second call does nothing.
     *
     * Blocks for [limit] at most. After that only the write under way may still be stored, as if it had been in time;
     * the storage thread then closes the storage, if the server process lives that long.
     */
    fun close(limit: Duration = Duration.ofSeconds(10)) {
        if (storageThread.isShutdown) return
        storageThread.execute(::saveNow)
        storageThread.execute {
            try {
                storage.close()
            } catch (e: Exception) {
                logger.log(Level.WARNING, "The colony storage did not close cleanly", e)
            }
        }
        storageThread.shutdown()
        if (!storageThread.awaitTermination(limit.toMillis(), TimeUnit.MILLISECONDS)) {
            takesWrites = false
            logger.severe("The colony storage did not finish in time; what was still waiting is not stored")
        }
    }

    companion object {
        /** So many kinds of items a colony can have on its list, see [minimumStockOf]. */
        const val MOST_KINDS = 27

        /** The one name in [holds]. */
        private const val HOLD = "hold"
    }
}
