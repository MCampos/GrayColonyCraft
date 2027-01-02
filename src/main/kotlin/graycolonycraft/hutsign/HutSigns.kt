package graycolonycraft.hutsign

import com.destroystokyo.paper.event.block.BlockDestroyEvent
import graycolonycraft.board.Entry
import graycolonycraft.board.LINES
import graycolonycraft.board.Mood
import graycolonycraft.board.doingOf
import graycolonycraft.board.fits
import graycolonycraft.board.long
import graycolonycraft.board.sentence
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Cell
import graycolonycraft.building.Part
import graycolonycraft.building.blockAt
import graycolonycraft.building.hasLoaded
import graycolonycraft.building.isOf
import graycolonycraft.building.isOwnersBox
import graycolonycraft.building.manyOf
import graycolonycraft.building.shortened
import graycolonycraft.building.withoutNumbers
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.restsWithout
import graycolonycraft.feature.Call
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.feature.MenuEntry
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.feature.WorkNow
import graycolonycraft.feature.whyPaused
import graycolonycraft.placing.inLines
import graycolonycraft.placing.picture
import graycolonycraft.protection.Strangers
import graycolonycraft.protection.keepsOut
import graycolonycraft.skill.neededNowBy
import graycolonycraft.warehouse.KnowsRoom
import graycolonycraft.warehouse.WAREHOUSE
import io.papermc.paper.event.player.PlayerOpenSignEvent
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.DyeColor
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.Sign
import org.bukkit.block.sign.Side.FRONT
import org.bukkit.entity.Hanging
import org.bukkit.entity.Player
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockBurnEvent
import org.bukkit.event.block.BlockExplodeEvent
import org.bukkit.event.block.BlockFromToEvent
import org.bukkit.event.block.BlockPistonExtendEvent
import org.bukkit.event.block.BlockPistonRetractEvent
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.entity.EntityChangeBlockEvent
import org.bukkit.event.entity.EntityExplodeEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.util.BoundingBox
import java.util.UUID
import java.util.logging.Level

/** A sign beside the door of each building in which somebody works, and of each Warehouse. It says how it goes there, and a click on it opens the page of the building. */
internal object HutSignFeature : Feature {
    override fun start(shared: Shared): Running = HutSigns(shared)
}

/** Whether [building] gets a sign. Of one that moves only the place that is in use has it. */
internal fun hasSign(building: Building): Boolean = building.replaces == null && (building.type in Features.workplaces || building.type == WAREHOUSE || building.isOwnersBox)

/** Who has a page of its own for a building in which nobody works, and words for its sign. */
internal interface HasOwnPage {
    /** Two lines for the sign. Null: [building] is none of these. */
    fun signOf(building: Building): List<Entry>?

    fun open(player: Player, colony: Colony, building: Building)
}

/** Who writes something into the news of a building. */
internal interface KeepsNews {
    /** Nothing happens while [building] is not loaded, or when it is one without a sign. */
    fun note(building: Building, words: String)
}

/** What waits for the owner in [building]: the matters of the building itself first, then what its [workers] need. */
internal fun Shared.mattersOf(building: Building, workers: List<Colonist>): List<Call> =
    running.flatMap { it.callsOf(building) } + workers.mapNotNull { workNow(it)?.needs }

internal fun Shared.workNow(who: Colonist): WorkNow? = running.firstNotNullOfOrNull { it.workOf(who) }

/**
 * Looks at each building every [LOOK_TICKS], at some of them in each step: it hangs up the sign where it is missing, writes it when it says something
 * else now, and notes what has happened there. While a building goes up or is mended its sign is gone. It loads no chunk. Server thread only.
 */
internal class HutSigns(private val shared: Shared) : Running, Listener, KeepsNews {
    private val plugin = shared.plugin
    private val colonies = shared.colonies
    private val page = HutPage(shared)

    /** What only the looks since the start know of a building. */
    private class Track(var building: Building) {
        /** Where its sign hangs, as far as this is known. */
        var sign: BlockPosition? = null
        var hasNoPlace = false

        /** For how many looks a matter has been there without a word in the news, and for how many one has been gone. */
        val here = HashMap<String, Int>()
        val gone = HashMap<String, Int>()

        /** The tick from which on a place is looked for again. */
        var searchAt = 0
    }

    private val tracks = LinkedHashMap<UUID, Track>()

    /** The colonies whose land was let go, until somebody is near again. Nobody knows how long the server takes to unload it. */
    private val letGo = HashSet<UUID>()
    private var step = 0
    private var failed = false

    /** How many signs were written since the start. */
    internal var written = 0
        private set

    init {
        plugin.server.pluginManager.registerEvents(this, plugin)
        plugin.server.scheduler.runTaskTimer(plugin, Runnable(::step), 3, STEP_TICKS)
    }

    private fun worldOf(building: Building): World? = plugin.server.worlds.find { it.key.toString() == building.corner.world }

    private fun BlockPosition.isLoaded(world: World) = world.isChunkLoaded(x shr 4, z shr 4)

    private fun colonyOf(building: Building): Colony? = colonies.all().find { it.id == building.colony }

    // ---- Some buildings at a time

    private fun step() {
        val all = colonies.all().flatMap { colony -> colonies.buildingsOf(colony).filter(::hasSign).map { colony to it } }
        val ids = all.mapTo(HashSet()) { (_, building) -> building.id }
        // What is gone takes its sign along.
        tracks.values.filter { it.building.id !in ids }.forEach { track -> guarded(track.building) { if (forget(track)) tracks -= track.building.id } }
        for ((_, building) in all) {
            val track = tracks.getOrPut(building.id) { Track(building) }
            track.building = building
            // At once, before the builder comes to it.
            if (building.state != BuildingState.FINISHED && track.sign != null) guarded(building) { takeAway(track) }
        }
        all.forEachIndexed { i, (colony, building) -> if (i % STEPS == step % STEPS) look(colony, building) }
        step++
    }

    private fun look(colony: Colony, building: Building, stops: Boolean = false) = guarded(building) {
        val world = worldOf(building) ?: return@guarded
        val chunk = Notebook.chunkOf(world, building.corner) ?: return@guarded
        val track = tracks.getOrPut(building.id) { Track(building) }
        val before = Notebook.of(chunk, building.id)
        if (track.sign == null) track.sign = before.sign
        val works = !stops && !isLetGo(colony, building, world) && plugin.server.whyPaused(colonies, colony, building) == null
        val workers = colonies.workersOf(building)
        val matters = if (works && building.state == BuildingState.FINISHED) shared.mattersOf(building, workers) else null
        val noted = note(before, track, workers, matters)
        if (building.state == BuildingState.FINISHED) hang(track, world) else takeAway(track)
        val after = noted.copy(sign = track.sign)
        if (after != before) after.writeTo(chunk, building.id)
        // It may hang in the chunk beside that of the building.
        val sign = track.sign?.takeIf { it.isLoaded(world) } ?: return@guarded
        val lines = if (building.type == WAREHOUSE) roomText(building, matters.orEmpty()) else if (building.isOwnersBox) boxText(building) else textOf(colony, building, workers, matters)
        if (lines != null) write(world.blockAt(sign), lines)
    }

    private fun guarded(building: Building, work: () -> Unit) {
        try {
            work()
        } catch (e: Exception) {
            if (!failed) plugin.logger.log(Level.SEVERE, "The sign of the building ${building.id} cannot be kept. Further errors are not logged", e)
            failed = true
        }
    }

    /** Another player may keep the land loaded, and then they work on. */
    private fun isLetGo(colony: Colony, building: Building, world: World): Boolean {
        if (colony.id !in letGo) return false
        val near = world.getPlayersSeeingChunk(building.corner.x shr 4, building.corner.z shr 4)
        if (near.any { colonies.friends.runs(it.uniqueId, colony) }) letGo -= colony.id
        return near.isEmpty()
    }

    // ---- What has happened

    /** The first time a building is seen everything is as it always was. Without [matters] nobody knows of them now. */
    private fun note(before: Notebook, track: Track, workers: List<Colonist>, matters: List<Call>?): Notebook {
        val building = track.building
        val last = before.state
        val level = if (building.state == BuildingState.UNDER_CONSTRUCTION) building.level - 1 else building.level
        val now = State(level, workers.associate { it.id to seen(it) }, colonies.taughtIn(building), last?.matters.orEmpty())
        val news = mutableListOf<String>()
        if (last != null) {
            if (now.level > last.level) news += if (last.level == 0) "The building was finished" else "Upgraded to level ${now.level}"
            val alive = colonies.colonistsOf(colonyOf(building)!!).mapTo(HashSet()) { it.id }
            for ((id, who) in last.workers - now.workers.keys) news += if (id in alive) "${who.name} stopped working here" else "${who.name} died"
            for ((id, who) in now.workers) {
                val then = last.workers[id]
                if (then == null) news += "${who.name} started working here"
                else if (then.skill == who.skill && who.level > then.level) news += "${who.name}${Notebook.REACHED}${who.skill} level ${who.level}"
            }
            (now.recipes - last.recipes).mapTo(news) { "Recipe taught: ${nameOf(it)}" }
            (last.recipes - now.recipes).mapTo(news) { "Recipe forgotten: ${nameOf(it)}" }
        }
        val open = if (matters == null) now.matters else compare(track, now.matters, matters, news)
        val time = System.currentTimeMillis()
        return news.fold(before.copy(state = now.copy(matters = open))) { all, words -> all.with(words, time) }
    }

    override fun note(building: Building, words: String) {
        if (!hasSign(building)) return
        val chunk = worldOf(building)?.let { Notebook.chunkOf(it, building.corner) } ?: return
        Notebook.of(chunk, building.id).with(words, System.currentTimeMillis()).writeTo(chunk, building.id)
    }

    private fun seen(who: Colonist): Seen {
        val skill = shared.neededNowBy(who)?.main ?: return Seen(who.name, "", 0)
        return Seen(who.name, skill.title, colonies.skills.levelOf(who, skill))
    }

    private fun nameOf(recipe: String) = recipe.substringAfter(':').replace('_', ' ')

    /** A matter counts when it is there for two looks, and it is over when it is gone for three: what comes and goes in a moment is no news. */
    private fun compare(track: Track, last: Map<String, String>, matters: List<Call>, news: MutableList<String>): Map<String, String> {
        // The numbers in it change while it is the same matter.
        val now = matters.associateBy { call -> withoutNumbers(call.brief).filterNot(Char::isDigit) }
        track.here.keys.retainAll(now.keys - last.keys)
        track.gone.keys.retainAll(last.keys - now.keys)
        val open = LinkedHashMap(last)
        for (key in last.keys - now.keys) {
            if (track.gone.merge(key, 1, Int::plus)!! < GONE_LOOKS) continue
            news += open.remove(key)!!
        }
        for ((key, call) in now) {
            if (key in last || track.here.merge(key, 1, Int::plus)!! < HERE_LOOKS) continue
            news += call.words.removeSuffix(".")
            open[key] = call.over ?: (Notebook.OVER + call.brief.substringAfter(": "))
        }
        return open
    }

    // ---- The sign itself

    private fun hang(track: Track, world: World) {
        val building = track.building
        val own = track.sign?.let { if (it.isLoaded(world)) world.blockAt(it) else return }
        if (own != null && own.hutOfSign() == building.id) {
            track.hasNoPlace = false
            return
        }
        track.sign = null
        val design = building.blueprint ?: return
        if (!world.hasLoaded(building.site, design)) return
        val now = plugin.server.currentTick
        if (own == null && now < track.searchAt) return
        val places = design.signPlaces()
        // One that the notes do not know of any more, after a crash.
        val (ours, others) = places.partition { world.blockAt(building.site.at(it.cell)).hutOfSign() == building.id }
        ours.drop(1).forEach { remove(world.blockAt(building.site.at(it.cell)), building.id) }
        val place = ours.firstOrNull() ?: others.find { isGood(world, building, it) }
        track.hasNoPlace = place == null
        track.searchAt = now + SEARCH_TICKS
        if (place == null) return
        val at = building.site.at(place.cell)
        track.sign = at
        if (ours.isNotEmpty()) return
        val block = world.blockAt(at)
        block.setBlockData(plugin.server.createBlockData(building.site.blockString(Part(design.signBlock(), facing = place.faces))), false)
        val sign = block.getState(false) as Sign
        sign.mark(building)
        sign.update(true, false)
    }

    /** Only where nothing is: grass and snow stay too. */
    private fun isGood(world: World, building: Building, place: SignPlace): Boolean {
        val at = building.site.at(place.cell)
        val block = world.blockAt(at)
        if (!block.isEmpty || !world.blockAt(building.site.at(place.wall)).isOf(building.blueprint!!.parts[place.wall])) return false
        if (world.blockAt(building.site.at(place.before)).type.isOccluding) return false
        val colony = colonies.at(at.world, at.x, at.z)?.takeIf { it.id == building.colony } ?: return false
        if (colonies.buildingsOf(colony).any { it.id != building.id && it.contains(at) }) return false
        return world.getNearbyEntities(BoundingBox.of(block)) { it is Hanging }.isEmpty()
    }

    private fun Building.contains(place: BlockPosition): Boolean {
        val design = design ?: return false
        if (place.world != corner.world) return false
        val end = site.at(Cell(design.width - 1, design.height - 1, design.depth - 1))
        return place.x in minOf(corner.x, end.x)..maxOf(corner.x, end.x) && place.y in corner.y..end.y && place.z in minOf(corner.z, end.z)..maxOf(corner.z, end.z)
    }

    /** False: its place is not loaded, so nobody knows whether it hangs there. */
    private fun takeAway(track: Track): Boolean {
        val world = worldOf(track.building) ?: return false
        track.sign?.let {
            if (!it.isLoaded(world)) return false
            remove(world.blockAt(it), track.building.id)
        }
        track.sign = null
        track.hasNoPlace = false
        track.searchAt = 0
        return true
    }

    /** Its sign goes, and what has happened there is in the chunk of the new place from now on. */
    override fun hasMoved(before: Building, now: Building) {
        if (!hasSign(now)) return
        val world = worldOf(now) ?: return
        val signs = before.blueprint?.signPlaces().orEmpty().map { before.site.at(it.cell) }.filter { it.isLoaded(world) }
        signs.forEach { remove(world.blockAt(it), now.id) }
        tracks[now.id]?.let { track ->
            track.building = now
            if (track.sign in signs) track.sign = null
            track.searchAt = 0
        }
        val (from, to) = Notebook.chunkOf(world, before.corner) to Notebook.chunkOf(world, now.corner)
        if (from == null || to == null) return
        val old = Notebook.of(from, now.id)
        if (from.x == to.x && from.z == to.z) {
            if (old.sign in signs) old.copy(sign = null).writeTo(to, now.id)
            return
        }
        if (old == Notebook()) return
        old.copy(sign = Notebook.of(to, now.id).sign).with("Moved to a new place", System.currentTimeMillis()).writeTo(to, now.id)
        Notebook.remove(from, now.id)
    }

    private fun remove(block: Block, building: UUID) {
        if (block.hutOfSign() == building) block.setType(Material.AIR, false)
    }

    private fun forget(track: Track): Boolean {
        val world = worldOf(track.building) ?: return false
        val chunk = Notebook.chunkOf(world, track.building.corner) ?: return false
        if (track.sign == null) track.sign = Notebook.of(chunk, track.building.id).sign
        if (!takeAway(track)) return false
        Notebook.remove(chunk, track.building.id)
        return true
    }

    /** Only when it says something else: each writing is sent to everybody who sees the sign. */
    private fun write(block: Block, lines: List<Component>) {
        val sign = block.getState(false) as? Sign ?: return
        val side = sign.getSide(FRONT)
        if (sign.isWaxed && side.isGlowingText && lines.indices.all { side.line(it) == lines[it] }) return
        lines.forEachIndexed { i, line -> side.line(i, line) }
        // As on the Status Board: with this the letters have a dark edge and can be read on any wood and at night.
        side.color = DyeColor.GRAY
        side.isGlowingText = true
        sign.isWaxed = true
        sign.update(true, false)
        written++
    }

    // ---- What it says

    /** Without [matters] nobody works there now. */
    private fun textOf(colony: Colony, building: Building, workers: List<Colonist>, matters: List<Call>?): List<Component> {
        val who = when (workers.size) {
            0 -> Entry("Nobody works here", "Nobody is here")
            1 -> Entry(workers.first().name, "1 worker")
            else -> Entry(workers.joinToString { it.name }, "${workers.size} workers")
        }
        val (mood, what) = if (matters == null) Mood.PAUSED to Entry("Paused") else stateOf(colony, building, workers, matters)
        return linesOf(building, mood, who, what)
    }

    private fun linesOf(building: Building, mood: Mood, vararg entries: Entry): List<Component> {
        // What has no other level need not say so.
        val title = shared.builds.title(building).let { if (building.isOwnersBox) listOf(it, shortened(it)) else titleForms(it, building.level) }.first(::fits)
        val lines = entries.map { text(it.within(1).first(), NamedTextColor.WHITE) as Component }
        return (listOf(text(title, mood.colour) as Component) + lines + text(CLICK, NamedTextColor.GRAY)).also { check(it.size == LINES + 1) }
    }

    private fun ownPage(): HasOwnPage? = shared.running.firstNotNullOfOrNull { it as? HasOwnPage }

    /** It never calls for its owner. */
    private fun boxText(building: Building): List<Component>? = ownPage()?.signOf(building)?.let { linesOf(building, Mood.WELL, *it.toTypedArray()) }

    /** How full a Warehouse is, whether its owner is there or not. Null: not all of it is loaded, and the sign goes on saying what it said. */
    private fun roomText(building: Building, matters: List<Call>): List<Component>? {
        val room = shared.running.firstNotNullOfOrNull { it as? KnowsRoom }?.roomIn(building) ?: return null
        if (room.all == 0) return linesOf(building, Mood.NEEDS_OWNER, Entry("No chests left", "No chests"), Entry("Needs you"))
        val matter = matters.find { it.stops } ?: matters.firstOrNull()
        val (mood, what) = when {
            room.free == 0 -> Mood.NEEDS_OWNER to Entry("Full")
            room.isNearlyFull -> Mood.COULD_DO to Entry("Only ${room.free} free", "Almost full")
            matter != null -> (if (matter.stops) Mood.NEEDS_OWNER else Mood.COULD_DO) to Entry(sentence(matter.brief.substringAfter(": ")), "Needs you")
            else -> Mood.WELL to Entry("${room.free} free")
        }
        return linesOf(building, mood, Entry("${room.used} of ${room.all} used", "${room.used} of ${room.all}"), what)
    }

    private fun stateOf(colony: Colony, building: Building, workers: List<Colonist>, matters: List<Call>): Pair<Mood, Entry> {
        fun of(call: Call) = Entry(sentence(call.brief.substringAfter(": ")), "Needs you")
        matters.find { it.stops }?.let { return Mood.NEEDS_OWNER to of(it) }
        if (workers.isEmpty()) return Mood.NEEDS_OWNER to Entry("Needs a worker", "Needs you")
        matters.firstOrNull()?.let { return Mood.COULD_DO to of(it) }
        val lacking = shared.wanted.lackingIn(colony, building, age = LOOK_TICKS.toInt()).find { it.nobody > 0 }
        if (lacking != null) return Mood.COULD_DO to Entry("No ${manyOf(lacking.request.item)}", "Needs something")
        val who = workers.first()
        val work = shared.workNow(who)
        val job = Features.workplaces.getValue(building.type).job
        val doing = sentence(shared.doingOf(who, job, work, building))
        val said = long(doing, work?.brief?.let(::sentence)).within(1).first()
        return Mood.WELL to if (said != Entry.MORE) Entry(said) else Entry(if (doing.startsWith("Wait")) "Waiting" else "At work")
    }

    // ---- Nobody works any more in a moment

    private fun pause(which: (Colony) -> Boolean) =
        colonies.all().filter(which).forEach { colony -> colonies.buildingsOf(colony).filter(::hasSign).forEach { look(colony, it, stops = true) } }

    override fun letGo(colony: Colony) {
        pause { it.id == colony.id }
        letGo += colony.id
    }

    override fun close() = pause { true }

    @EventHandler(priority = EventPriority.MONITOR)
    fun on(event: PlayerQuitEvent) {
        strangers.forget(event.player)
        pause { colonies.restsWithout(event.player, it) }
    }

    // ---- For the owner

    private fun withoutPlace(colony: Colony) = colonies.buildingsOf(colony).filter { tracks[it.id]?.hasNoPlace == true && !it.isOwnersBox }.map(shared.builds::title)

    private fun noPlace(colony: Colony): String? = withoutPlace(colony).ifEmpty { return null }
        .let { "No room for a sign outside: ${it.joinToString()}. Clear some space beside the door, and the sign will appear by itself." }

    override fun info(colony: Colony): List<String> = listOfNotNull(noPlace(colony))

    override fun menu(colony: Colony): List<MenuEntry> = listOfNotNull(noPlace(colony)?.let { MenuEntry(picture(Material.OAK_SIGN, "Signs at the buildings", it.inLines())) })

    // ---- The hand of a player

    /** Before the listeners that guard the land: everybody may read the page. */
    @EventHandler(priority = EventPriority.NORMAL)
    fun on(event: PlayerInteractEvent) {
        val block = event.clickedBlock ?: return
        if (event.action != Action.RIGHT_CLICK_BLOCK || !Tag.WALL_SIGNS.isTagged(block.type)) return
        val player = event.player
        // Who sneaks with something in the hand uses that beside it, as everywhere.
        val hands = player.inventory
        if (player.isSneaking && !(hands.itemInMainHand.isEmpty && hands.itemInOffHand.isEmpty)) return
        if (event.useInteractedBlock() == Event.Result.DENY) return
        val building = at(block) ?: return
        val colony = colonyOf(building)!!
        // The guard of the land refuses it.
        if (colonies.keepsOut(player, colony)) return
        event.isCancelled = true
        if (event.hand != EquipmentSlot.HAND) return
        if (building.isOwnersBox) ownPage()?.open(player, colony, building) else page.open(player, colony, building)
    }

    /** A stranger cannot even begin to break it: the guard of the land refuses his first blow. So he reads why at that one, and not again at each. */
    @EventHandler(priority = EventPriority.NORMAL)
    fun onBlow(event: PlayerInteractEvent) {
        val block = event.clickedBlock ?: return
        if (event.action != Action.LEFT_CLICK_BLOCK || !block.isHutSign()) return
        val building = at(block) ?: return
        if (strangers.mayRead(event.player, colonyOf(building)!!)) refuse(event.player, building)
    }

    private val strangers = Strangers(plugin, colonies)

    private fun refuse(player: Player, building: Building) =
        player.sendMessage(text("This sign belongs to the ${shared.builds.title(building)} and cannot be broken.", NamedTextColor.RED))

    // ---- Nobody changes them

    /** The building whose sign [block] is. One that has lost its building is nobody's any more. */
    private fun at(block: Block): Building? {
        val id = block.hutOfSign() ?: return null
        return colonies.all().firstNotNullOfOrNull { colony -> colonies.buildingsOf(colony).find { it.id == id } }
    }

    private fun keep(event: Cancellable, vararg blocks: Block) {
        if (blocks.any { at(it) != null }) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockBreakEvent) {
        if (!event.block.isHutSign()) return
        event.isDropItems = false
        val building = at(event.block) ?: return
        event.isCancelled = true
        refuse(event.player, building)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: SignChangeEvent) = keep(event, event.block)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: PlayerOpenSignEvent) = keep(event, event.sign.block)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockBurnEvent) = keep(event, event.block)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockFromToEvent) = keep(event, event.toBlock)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityChangeBlockEvent) = keep(event, event.block)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockPistonExtendEvent) = keep(event, *(event.blocks + event.blocks.map { it.getRelative(event.direction) }).toTypedArray())

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockPistonRetractEvent) = keep(event, *event.blocks.toTypedArray())

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockExplodeEvent) {
        event.blockList().removeIf { at(it) != null }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: EntityExplodeEvent) {
        event.blockList().removeIf { at(it) != null }
    }

    /** The wall behind it is gone. It falls off, costs nothing and so leaves nothing; another place is looked for. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun on(event: BlockDestroyEvent) {
        if (event.block.isHutSign()) event.setWillDrop(false)
    }

    internal companion object {
        /** 5 seconds. */
        const val LOOK_TICKS = 100L
        const val STEPS = 20
        const val STEP_TICKS = LOOK_TICKS / STEPS

        /** A minute. */
        const val SEARCH_TICKS = 1200
        const val HERE_LOOKS = 2
        const val GONE_LOOKS = 3
        const val CLICK = "Right-click me"

        /** The first one that fits is on the sign. The number of the building stays as long as its title does: "Blacksmith #2". */
        fun titleForms(title: String, level: Int): List<String> = shortened(title).let { listOf("$title $level", "$it $level", title, it, "Level $level") }
    }
}
