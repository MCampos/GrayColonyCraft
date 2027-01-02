package graycolonycraft.craft

import graycolonycraft.building.Store
import graycolonycraft.building.blockAt
import graycolonycraft.building.hasSeveral
import graycolonycraft.building.Rooms
import graycolonycraft.colony.BlockPosition
import graycolonycraft.feature.LOOK_TICKS
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.food.item
import graycolonycraft.mine.workingLevel
import graycolonycraft.warehouse.WAREHOUSE
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player

/**
 * Who makes things at a table. It fetches the material for one [Task] of its [desk], makes it step by step, and puts it into its hut; from there a courier or
 * whoever needs it takes it. In a step the material goes out of its hands and the product comes into them in one go. After a stop it brings home what it
 * had in them and begins anew. Server thread only.
 *
 * Who makes things in another way, as with ovens, overrides [goOn] and [mayBegin], and has these duties:
 * - What will still come out of its ovens is handed to [Desk.timesLeft].
 * - [graycolonycraft.feature.Wanted.goesOn] is called at each look while an oven burns, however long that takes.
 * - The word can end all the same, as in the night or while the chunk is away. Then [goOn] is not asked any more: [mayBegin] takes out what is left in its
 *   ovens, and is false until they are empty.
 */
internal open class Crafter(at: Workshop, private val shared: Shared, private val desk: Desk) : Labourer(at) {
    private val craft = desk.trade
    final override var doing = "the ${at.title} checks what is needed"
        protected set
    private var lookedAt: Int? = null

    /** The container that it goes to for material. */
    private var source: Store? = null

    /** For how many ticks it has worked at this step, at the usual speed. */
    private var worked = 0.0

    /** The owner has read that something has to be taught, and since then that has not changed. */
    private var hasTold = false

    /** Why it did nothing at the last look. */
    protected var idle: Waits? = null

    final override fun work(world: World, owner: Player) {
        val store = store(world)
        val now = at.plugin.server.currentTick
        val task = desk.task
        if (lookedAt.let { it == null || now - it >= if (task == null) LOOK else LOOK_AT_WORK }) {
            // At work it goes on meanwhile. Else it does nothing, or it would lose its place in the line.
            if (desk.look(world)) lookedAt = now else if (task == null && hands.isEmpty) return staysInLine()
        }
        if (task != null && !task.isOver && !desk.isStillRight(task)) task.isOver = true
        when {
            task != null && !task.isOver -> goOn(world, task)
            !hands.isEmpty || task != null -> putAway(world, store, task)
            !mayBegin(world) -> Unit
            desk.hasNext -> {
                idle = null
                desk.begin()
            }
            else -> if (!usesUp(world)) waitForMore(owner)
        }
    }

    /** What it has promised to make still comes. */
    override fun stands(ticks: Int) {
        desk.task?.let { shared.wanted.goesOn(it.promise) }
    }

    /** Asked at each look with empty hands and no task. False: it has something else to do first, and has just gone on with that. */
    protected open fun mayBegin(world: World): Boolean = true

    /** Asked with empty hands when nobody wants anything that it could make now. True: it has found something to do all the same, or is about to. */
    protected open fun usesUp(world: World): Boolean = false

    /** The next bit of work for [task], which is not over. */
    protected open fun goOn(world: World, task: Task) {
        val product = task.recipe.product
        val lacking = task.takes.entries.find { (type, count) -> hands.count(type) < count * task.times }
        if (lacking != null) return get(world, task, lacking.key, lacking.value)
        val table = tableIn(world, product) ?: throw Waits(
            "the ${craft.table.replace('_', ' ')} of $house is gone", told = true, advice = ". Put a new one there", brief = "the table is gone", todo = "Put a ${craft.table.replace('_', ' ')} there",
        )
        doing = "the ${at.title} makes ${product.many}"
        if (!isAt(world, table, at.building)) return
        if (worked < craft.ticksFor(at.building.workingLevel)) {
            if (worked.toInt() % SWING < LOOK_TICKS) swingAt(world, table)
            craft.sound?.let { if (worked.toInt() % SOUND < LOOK_TICKS) world.playSound(Location(world, table.x + 0.5, table.y + 0.5, table.z + 0.5), it, 0.4f, 0.8f) }
            worked += LOOK_TICKS * (at.personOf()?.speed ?: 1.0)
            shared.wanted.goesOn(task.promise)
            return
        }
        // For the steps it is enough to say that it goes on. What is wanted is reckoned only now, before the material is gone.
        val times = minOf(desk.timesLeft(task, inTheMaking = 0) ?: return staysInLine(), craft.atOnce(task.recipe, at.building.workingLevel))
        worked = 0.0
        if (times == 0 || task.takes.any { (type, count) -> hands.count(type) < count * times }) {
            task.isOver = true
            return
        }
        task.takes.forEach { (type, count) -> check(hands.take(type, count * times)) }
        // What it is made of has counted when it came in.
        hands.addKnown(product, task.recipe.makes * times)
        learns(craft.act)
        task.times -= times
        if (task.times == 0) task.isOver = true
    }

    /** Its word must not end meanwhile, and the owner still reads why it does nothing. */
    protected fun staysInLine() {
        desk.task?.let { shared.wanted.goesOn(it.promise) }
        idle?.let { throw Waits(it.reason, brief = it.brief, ticks = LOOK_TICKS) }
    }

    private fun waits(reason: String, brief: String? = null): Nothing = throw Waits(reason, brief = brief).also { idle = it }

    /** Fetches [each] of [type] for every time. When less of it is free now, it makes fewer. So many [others] of it in its hands are for something else. */
    protected fun get(world: World, task: Task, type: Material, each: Int, others: Int = 0) {
        doing = "the ${at.title} fetches ${type.many}"
        source?.let { if (!isAt(world, it)) return }
        // What is free there is worked out over all orders: once when it sets off, and once when it takes.
        if (!desk.isItsTurn()) return staysInLine()
        val chests = shared.goods.toUseUp(world, at.building, task.purpose, task.above)?.from ?: return
        val has = hands.count(type) - others
        val left = each * task.times - has
        val place = chests.find { it.count(type.item) > 0 }
        // For the minimum stock a courier brings no more than may be used up for it, or he would take this below its own number.
        val toBring = if (task.purpose == Purpose.NEED) left else minOf(
            left, chests.sumOf { it.count(type.item) } + shared.goods.onTheWay(at.colony).filter { it.to.id == at.building.id }.sumOf { it.things[type] ?: 0 },
        )
        if (place?.building?.id != at.building.id && toBring > 0 && at.stores.carrier.brings(at.building, type.item, toBring)) {
            source = null
            throw awaits(type.many)
        }
        val there = chests.sumOf { it.count(type.item) }
        if (there < left) {
            task.times = (has + there) / each
            if (task.times == 0) task.isOver = true
            return
        }
        val isThere = source?.chest == place!!.chest
        source = if (isThere) null else place
        if (!isThere) return
        swingAt(world, place.chest)
        hands.takeOutOf(place, type.item, minOf(left, place.count(type.item)))
        shared.wanted.goesOn(task.promise)
    }

    private fun putAway(world: World, store: Store, task: Task?) {
        doing = "the ${at.title} puts things into the chest"
        source = null
        if (desk.putAway { deliver(world, store) } && task != null) lookedAt = null
    }

    private fun waitForMore(owner: Player) {
        doing = "the ${at.title} checks what is needed"
        val hut = desk.hut
        val title = shared.builds.title(hut)
        val untaught = Demand.of(shared).untaught(at.colony, craft, hut).map { it.product }
        val knowsNothing = shared.colonies.knownIn(hut, craft).isEmpty()
        if (untaught.isEmpty() && !knowsNothing) {
            hasTold = false
            if (desk.lacking.isEmpty()) {
                val enough = desk.readyInWarehouse()
                if (enough.isEmpty()) waits("nobody needs anything that can be made here", brief = "nothing to make")
                val house = if (shared.colonies.hasSeveral(at.colony, WAREHOUSE)) "the Warehouses have" else "the Warehouse has"
                waits("there is nothing to make: $house enough ${enough.inWords()}", brief = "store has enough")
            }
            waits("the work needs ${desk.lacking.toList().inWords()}, and nobody can spare any", brief = "no ${desk.lacking.first().many}")
        }
        if (!hasTold) {
            val what = if (untaught.isEmpty()) "." else ". The colony needs: ${untaught.inWords()}."
            val why = if (knowsNothing) "The ${at.title} in the $title does not know any recipes yet$what" else "Nobody has taught the $title what the colony needs: ${untaught.inWords()}."
            owner.sendMessage(text("$why You can teach recipes at the sign beside the door or at the Town Hall, under \"$title: recipes\" or under \"Requests\".", NamedTextColor.YELLOW))
            hasTold = true
        }
        waits(if (untaught.isEmpty()) "no recipes have been taught yet" else "these recipes have not been taught yet: ${untaught.inWords()}", brief = "needs recipes")
    }

    /** Where [product] is made: at the block that fits it, if that stands there and somebody can work at it, else at the one of the trade. */
    private fun tableIn(world: World, product: Material): BlockPosition? {
        val design = at.building.design!!
        fun standing(block: String) = design.parts.entries.filter { it.value.block == block }
            .filter { (cell, part) -> world.blockAt(at.building.site.at(cell)).type.item.let { it == block || it in part.alsoFine } }.map { it.key }
        val fitting = craft.stationsFor(product).firstNotNullOfOrNull { block -> standing(block).find { Rooms.of(design).placesAt(it).isNotEmpty() } }
        return (fitting ?: standing(craft.table).firstOrNull())?.let(at.building.site::at)
    }

    companion object {
        /** In ticks. */
        private const val LOOK = 40
        private const val LOOK_AT_WORK = 100
        private const val SWING = 8
        private const val SOUND = 40

        /** Four seconds for a step at level 1, and a tenth of them less with each level. */
        fun ticksAt(level: Int): Int = 80 - 8 * (level.coerceIn(1, 5) - 1)
    }
}
