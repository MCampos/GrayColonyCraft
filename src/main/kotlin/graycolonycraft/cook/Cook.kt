package graycolonycraft.cook

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Store
import graycolonycraft.building.blockAt
import graycolonycraft.building.inOneList
import graycolonycraft.building.manyOf
import graycolonycraft.building.placeWith
import graycolonycraft.colony.BlockPosition
import graycolonycraft.farm.Crop
import graycolonycraft.feature.Labourer
import graycolonycraft.feature.Purpose
import graycolonycraft.feature.Shared
import graycolonycraft.feature.Waits
import graycolonycraft.feature.Workshop
import graycolonycraft.food.DAY
import graycolonycraft.food.FOODS
import graycolonycraft.food.Kind
import graycolonycraft.food.PER_POINT
import graycolonycraft.food.contentsOf
import graycolonycraft.food.foodIn
import graycolonycraft.food.item
import graycolonycraft.fuel.FIRE
import graycolonycraft.fuel.Fuel
import graycolonycraft.fuel.FuelPage
import graycolonycraft.fuel.Fuels
import graycolonycraft.fuel.inWords
import graycolonycraft.skill.Act
import graycolonycraft.warehouse.WAREHOUSE
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Furnace
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import kotlin.math.ceil

/**
 * The cook of one Cookhouse. How many meals there are it counts over all Cookhouses of the colony, with what the [others] cook just now.
 * It fetches out of its hut, else out of the store of the colony, puts it into the furnaces and smokers that stand in its hut, and what the game
 * has cooked there into its hut. What comes next follows from what is there and in its hands: after a stop it brings home what it had in them and
 * begins anew. An oven remembers what the cook has put in; one with other things in it is left alone. Server thread only.
 */
internal class Cook(at: Workshop, private val shared: Shared, private val fuels: Fuels, private val others: () -> Collection<Cook> = { emptyList() }) : Labourer(at) {
    /** Something that it fetches [takes] for, and [ends] at the [place] with them in its hands. */
    private class Errand(
        val doing: String,
        val takes: Map<Material, Int>,
        val place: BlockPosition,
        /** What is made, and which of [takes] is burnt. */
        val product: Material? = null,
        val fuel: Material? = null,
        /** What lies in the oven already. */
        val raw: Material? = null,
        /** How many of [product] come of it that are in no oven yet. */
        val makes: Int = 0,
        /** The colonists have enough, and this is for the minimum stock. */
        val isForStore: Boolean = false,
        val ends: (Rules) -> Unit,
    ) {
        /** Of two cooks who plan the same the one who began first goes on. */
        val turn = ++turns
    }

    /** Of a meal that the minimum stock lacks: so many that lie [here] may go there, and so many are [lacking] in all Cookhouses. */
    private class Share(val here: Int, val lacking: Int)

    private var errand: Errand? = null

    /** The tick in which it has worked last. */
    private var workedAt: Int? = null

    /** The meals that it is about to make, or brings home. Nothing of an [errand] that has begun after [turn], nor while it does not work. */
    private fun coming(turn: Int): Map<Material, Int> {
        if (workedAt.let { it == null || at.plugin.server.currentTick - it > AT_WORK }) return emptyMap()
        val now = errand ?: return hands.contents.filterKeys { it in Dish.products }
        return if (now.product != null && now.makes > 0 && now.turn < turn) mapOf(now.product to now.makes) else emptyMap()
    }

    /** Of what the minimum stock lacks: so many stay in this hut for the colonists, as it was at the last look. Of all else everything does. */
    private var stays: Map<Material, Int> = emptyMap()

    /** How many of [type], a meal, stay here. */
    fun keeps(type: Material): Int = stays[type]?.takeIf { type in shared.minimum.of(at.colony) } ?: Int.MAX_VALUE

    override var doing = "the cook checks the kitchen"
        private set

    /** It has something for the oven and nothing to burn. */
    var lacksFuel = false
        private set

    override fun work(world: World, owner: Player) {
        val design = at.building.design ?: throw Waits("this version of the plugin does not know the building", ticks = Waits.SLOW)
        val own = at.stores.containersOf(world, at.building)
        if (own.isEmpty()) throw Waits("the barrel of $house is gone. Put a new one there", told = true)
        workedAt = at.plugin.server.currentTick
        errand?.let { return run(world, it) { Rules(world, design, own, it.turn) } }
        if (!hands.isEmpty) return putAway(world, own)
        val rules = Rules(world, design, own)
        stays = rules.forStore.filterValues { it.here > 0 }.mapValues { (type, share) -> own.sumOf { it.count(type.item) } - share.here }
        errand = next(world, design, own, rules)
    }

    /**
     * What must be so when the cook plans something, and still when it does it: it has walked meanwhile. Both ask here and nowhere else. Whose an
     * oven is, and whether it is empty, [ovenAt] says each time. Of what other cooks are at only that counts which has begun before this [turn].
     */
    private inner class Rules(world: World, design: Blueprint, private val own: List<Store>, turn: Int = Int.MAX_VALUE) {
        val kept = at.colonies.keptFoodOf(at.colony)
        val ovens = ovensIn(world, design)
        val cooking = inOvens(ovens)

        /** In the other Cookhouses that can be used now: what lies there, what is in their ovens, and what their cooks are about to make. */
        val elsewhere: Map<Material, Int> = at.colonies.buildingsOf(at.colony).filter { it.type == COOKHOUSE && it.id != at.building.id }.flatMap { kitchen ->
            val chests = at.stores.containersOf(world, kitchen)
            val cook = others().find { it !== this@Cook && it.at.building.id == kitchen.id }
            val there = if (chests.isEmpty()) emptyList() else listOf(contentsOf(chests).filterKeys { it in FOODS }, inOvens(kitchen.design?.let { ovensIn(world, kitchen, it) }.orEmpty()))
            there + cook?.coming(turn).orEmpty()
        }.flatMap { it.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }
        val meals = listOf(contentsOf(own), elsewhere).sumOf { all -> foodIn(all.filterKeys { it in Dish.products }, kept) } + foodIn(cooking, kept)
        val aDay = DAY * at.colonies.colonistsOf(at.colony).size
        val areEnough = meals >= DAYS * aDay

        private fun inOvens(ovens: List<Oven>) = ovens
            .flatMap { oven -> listOfNotNull(oven.raw?.let { Dish.ofRaw.getValue(it.type).product to it.amount }, oven.done?.let { it.type to it.amount }) }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }

        /**
         * What the minimum stock lacks of the meals. The colonists come first: only what is over when they have enough for [DAYS] days goes to the Warehouse. Of
         * several Cookhouses the oldest gives first.
         */
        val forStore: Map<Material, Share> by lazy(LazyThreadSafetyMode.NONE) {
            if (shared.minimum.of(at.colony).keys.none { it in Dish.products }) return@lazy emptyMap()
            val isOnItsWay = shared.goods.onTheWay(at.colony).filter { it.to.type == WAREHOUSE }
            val older = at.colonies.buildingsOf(at.colony).filter { it.type == COOKHOUSE }.takeWhile { it.id != at.building.id }.map { contentsOf(at.stores.containersOf(world, it)) }
            var over = meals - DAYS * aDay
            shared.minimum.requests(world, at.colony).mapNotNull { request ->
                val type = Dish.products.find { it.item == request.item } ?: return@mapNotNull null
                val wanted = request.count - isOnItsWay.sumOf { it.things[type] ?: 0 }
                if (wanted <= 0) return@mapNotNull null
                val here = own.sumOf { it.count(type.item) }
                // What the owner keeps for himself is no meal: all of it may go.
                val worth = if (type.item in kept) 0.0 else FOODS.getValue(type).points * PER_POINT
                val all = here + (elsewhere[type] ?: 0) + (cooking[type] ?: 0)
                val share = minOf(wanted, all, if (worth == 0.0) all else maxOf(0, (over / worth).toInt()))
                over -= share * worth
                type to Share((share - older.sumOf { it[type] ?: 0 }).coerceIn(0, here), wanted - share)
            }.toMap()
        }

        private val tally by lazy(LazyThreadSafetyMode.NONE) { shared.goods.Tally(world, at.colony) }

        /** How much of [type] may become something for the minimum stock. */
        fun mayUseForStore(type: Material): Int = tally.free(at.building, type, Purpose.STORE)

        /** While a farm waits for seed, potatoes, carrots and beetroot seed are for sowing. */
        private val seeds = Crop.entries.map { it.seed }.toSet()
            .takeIf { shared.running.any { feature -> feature.requests(at.colony).any { it.item == Material.WHEAT_SEEDS.item } } }.orEmpty()

        fun mayUse(type: Material) = type.item !in kept && type !in seeds

        fun mayMake(product: Material, from: Collection<Material>) = product.item !in kept && from.all(::mayUse)

        /** Whether more of [product] is to be made. What lies in an oven already is cooked in any case. */
        fun wants(product: Material) = !areEnough && isRoomFor(product)

        fun isRoomFor(product: Material) = own.any { it.hasRoom(product) } &&
            (product.maxStackSize > 1 || own.sumOf { it.count(product.item) } < SOUPS)

        /** What may burn here, the first before the others. */
        val burns: List<Fuel> = fuels.of(at.building)

        /** How much of [fuel] nobody else needs, when there are so many in [all] and [held] of them in its hands. */
        fun spareOf(fuel: Fuel, all: Int, held: Int = 0): Int {
            if (fuel.type in FIRE) return all
            val most = if (fuel.isWood) all - WOOD - neededToBuild(fuel.type) else all
            return if (most <= 0) 0 else minOf(most, Fuels.spare(tally, at.building, fuel.type) + held)
        }

        fun isStillRight(errand: Errand, all: Store): Boolean = isStillWanted(errand) &&
            (!errand.isForStore || errand.takes.all { (type, count) -> count <= hands.count(type) || mayUseForStore(type) >= count - hands.count(type) }) &&
            errand.fuel.let { type ->
                type == null || burns.find { it.type == type }.let { it != null && spareOf(it, all.count(type.item) + hands.count(type), hands.count(type)) >= errand.takes.getValue(type) }
            }

        /** Without the fuel: a courier who brings it may have it in his hands. */
        fun isStillWanted(errand: Errand): Boolean {
            val product = errand.product ?: return true
            val from = errand.takes.keys - setOfNotNull(errand.fuel) + setOfNotNull(errand.raw)
            return mayMake(product, from) && (errand.raw != null || if (errand.isForStore) isRoomFor(product) && forStore[product].let { it != null && it.lacking > 0 } else wants(product))
        }
    }

    private fun run(world: World, errand: Errand, rules: () -> Rules) {
        doing = "the cook ${errand.doing}"
        val all = store(world)
        val (item, lacking) = errand.takes.mapValues { (type, count) -> count - hands.count(type) }.entries.find { it.value > 0 } ?: run {
            if (!isAt(world, errand.place, at.building)) return
            this.errand = null
            // What it has in its hands goes home.
            val now = rules()
            if (!now.isStillRight(errand, all)) return
            swingAt(world, errand.place)
            errand.ends(now)
            return pause(STEP)
        }
        // A courier brings it here, all of it together. It does not go to the Warehouse meanwhile.
        val brought = errand.takes.filter { (type, count) -> hands.count(type) < count && isBrought(all, type.item, count - hands.count(type)) }
        if (brought.isNotEmpty()) {
            if (rules().isStillWanted(errand)) throw awaits(brought.keys.map { manyOf(it.item) }.inOneList())
            this.errand = null
            return
        }
        val place = all.placeWith(item.item)
        if (place == null || all.count(item.item) < lacking) {
            // Somebody was faster.
            this.errand = null
            return
        }
        if (!isAt(world, place)) return
        if (rules().isStillRight(errand, all)) fetch(world, all, item.item, errand.takes.getValue(item)) else this.errand = null
    }

    private fun putAway(world: World, own: List<Store>) {
        doing = "the cook puts things away"
        val types = hands.contents.keys.toList()
        val all = store(world)
        val store = all.into.find { types.any(it::hasRoom) } ?: throw full(all, "the barrel of $house is full", brief = "the barrel is full")
        if (!isAt(world, store)) return
        swingAt(world, store.chest)
        types.forEach { hands.putInto(store, it) }
        wentWell()
        pause(STEP)
    }

    // ---- What comes next

    private fun next(world: World, design: Blueprint, own: List<Store>, rules: Rules): Errand {
        val ovens = rules.ovens
        ovens.find { it.done != null && (it.raw == null || it.done.amount == it.done.maxStackSize) || it.bucket != null && it.raw == null }?.let { return takeOut(world, it.place) }
        val there = contentsOf(store(world).from)
        val kept = rules.kept
        val cooking = rules.cooking
        val meals = rules.meals
        val aDay = rules.aDay
        lacksFuel = false
        // Its fire went out.
        for (oven in ovens.filter { it.raw != null && it.fuel == null && !it.burns }) {
            val raw = oven.raw!!
            val product = Dish.ofRaw.getValue(raw.type).product
            if (!rules.mayMake(product, listOf(raw.type))) return takeOut(world, oven.place)
            val fuel = fuelFor(raw.amount, there, rules) ?: continue
            return Errand("lights a fire", mapOf(fuel), oven.place, product, fuel.first, raw.type) {
                ovenAt(world, oven.place)?.takeIf { it.raw?.type == raw.type }?.takeIf { it.fuel == null }?.putFuel(hands, fuel.first, fuel.second)
            }
        }
        if (rules.areEnough) {
            if (ovens.none { it.isIts && it.raw != null && it.burns }) forStore(world, design, ovens.find { it.isFree }, rules)?.let { return it }
            throw Waits("there are enough meals for $DAYS days", ticks = AGAIN)
        }

        fun foodOf(kind: Kind) = listOf(there, cooking, rules.elsewhere).sumOf { all -> foodIn(all.filterKeys { kind in FOODS[it]?.kinds.orEmpty() }, kept) }
        val least = Kind.entries.associateWith(::foodOf)
        val free = ovens.find { it.isFree }
        for (dish in Dish.entries.sortedBy { dish -> FOODS.getValue(dish.product).kinds.minOf(least::getValue) }) {
            if (!rules.wants(dish.product) || (dish.inOven && free == null)) continue
            // The one of which most is there, so that the others stay for the day after.
            val takes = dish.needs.map { need ->
                need to need.options.filter(rules::mayUse).maxByOrNull { there[it] ?: 0 }
            }
            val sets = takes.minOf { (need, type) -> (there[type] ?: 0) / need.many }
            val lacking = ceil((DAYS * aDay - meals) / (FOODS.getValue(dish.product).points * dish.makes * PER_POINT)).toInt()
            val times = minOf(sets, if (dish.inOven) maxOf(lacking, A_COAL) else lacking, if (dish.product.maxStackSize == 1) FEW else MANY)
            // A fire for a single fish is only worth it for who is hungry.
            if (times == 0 || (dish.inOven && times < A_COAL && meals >= aDay)) continue
            val things = takes.associate { (need, type) -> type!! to need.many * times }
            if (!rules.mayMake(dish.product, things.keys)) continue
            return if (dish.inOven) cook(world, free!!, dish, things, there, rules) ?: continue else make(design, dish, times, things)
        }
        if (ovens.any { it.isIts && it.raw != null && it.burns }) throw Waits("the ovens are cooking", ticks = AGAIN)
        val stand = design.parts.keys.count { world.blockAt(at.building.site.at(it)).getState(false) is Furnace }
        if (ovens.isEmpty() && stand > 0 && there.keys.any { it in Dish.ofRaw }) {
            throw Waits("somebody else is using the ovens", told = true, ticks = AGAIN, advice = ". Cooking starts again as soon as one is empty", brief = "ovens in use", todo = "Empty an oven")
        }
        if (lacksFuel && rules.burns.isEmpty()) throw Waits(
            "nothing may burn in $house", told = true, ticks = AGAIN, advice = ". Choose what may burn at its sign, under \"${FuelPage.TITLE}\"", brief = "no fuel is chosen", todo = "Choose a fuel at its sign",
        )
        if (lacksFuel) rules.burns.find { it.type in FIRE && at.stores.carrier.brings(at.building, it.type.item, 1) }?.let { throw awaits(manyOf(it.type.item)) }
        if (lacksFuel) throw Waits(
            "there is nothing to burn", told = true, ticks = AGAIN, advice = ". ${rules.burns.inWords(wood = "more than $WOOD planks or logs of one kind").replaceFirstChar(Char::uppercase)} will do",
            brief = "nothing to burn", todo = "Put ${manyOf(rules.burns.first().type.item)} into $house",
        )
        // The others may bring some.
        throw Waits(
            "there is nothing to cook", told = true, ticks = AGAIN, advice = ". The cook can use raw meat, raw fish, potatoes, kelp, wheat and more",
            brief = "nothing to cook", todo = "Bring raw meat, fish or wheat", stops = false,
        )
    }

    /** The first meal that the minimum stock lacks and that can be made without taking something else below its number. */
    private fun forStore(world: World, design: Blueprint, free: Oven?, rules: Rules): Errand? {
        for ((product, share) in rules.forStore) {
            val dish = Dish.entries.first { it.product == product }
            if (share.lacking <= 0 || !rules.isRoomFor(product) || dish.inOven && free == null) continue
            val takes = dish.needs.map { need -> need to (need.options.filter(rules::mayUse).maxByOrNull(rules::mayUseForStore) ?: return@map null) }
            if (null in takes) continue
            val sets = takes.filterNotNull().minOf { (need, type) -> rules.mayUseForStore(type) / need.many }
            val times = minOf(sets, ceil(share.lacking / dish.makes.toDouble()).toInt(), if (product.maxStackSize == 1) FEW else MANY)
            val things = takes.filterNotNull().associate { (need, type) -> type to need.many * times }
            if (times <= 0 || !rules.mayMake(product, things.keys)) continue
            if (!dish.inOven) return make(design, dish, times, things, isForStore = true)
            // Only coal: without any to spare it does not ask for some, as it does for the colonists.
            val fires = rules.burns.map { it.type }.filter { it in FIRE }.associateWith(rules::mayUseForStore).filterValues { it > 0 }
            if (fuelIn(free!!, rules) == null && fires.isEmpty()) continue
            cook(world, free, dish, things, fires, rules, isForStore = true)?.let { return it }
        }
        return null
    }

    // ---- The table

    private fun make(design: Blueprint, dish: Dish, times: Int, things: Map<Material, Int>, isForStore: Boolean = false): Errand {
        val table = design.parts.entries.first { it.value.block == "crafting_table" }.key
        return Errand("makes ${manyOf(dish.product.item)}", things, at.building.site.at(table), dish.product, makes = dish.makes * times, isForStore = isForStore) {
            things.forEach { (type, count) -> check(hands.take(type, count)) }
            hands.add(dish.product, dish.makes * times)
            learns(Act.MEAL_COOKED, times)
        }
    }

    // ---- The ovens

    /** The smokers first: they are twice as fast. */
    private fun ovensIn(world: World, design: Blueprint): List<Oven> = ovensIn(world, at.building, design)

    private fun ovensIn(world: World, kitchen: Building, design: Blueprint): List<Oven> =
        design.parts.entries.filter { it.value.block == "furnace" || it.value.block == "smoker" }.sortedByDescending { it.value.block }
            .mapNotNull { ovenAt(world, kitchen.site.at(it.key)) }

    private fun ovenAt(world: World, place: BlockPosition): Oven? = COOKS.ovenAt(world, place)

    /** What is done, or what is raw when no fire burns and it is not to be cooked any more. */
    private fun takeOut(world: World, place: BlockPosition) = Errand("takes the food out of the oven", emptyMap(), place) { rules ->
        ovenAt(world, place)?.let { oven ->
            if (oven.raw == null) oven.takeBucket(hands)
            val food = oven.done ?: oven.raw?.takeIf { !oven.burns && !rules.mayMake(Dish.ofRaw.getValue(it.type).product, listOf(it.type)) } ?: return@let
            if (oven.done != null) oven.inventory.result = null else oven.inventory.smelting = null
            hands.add(food.type, food.amount)
            if (oven.done != null) learns(Act.MEAL_COOKED, food.amount)
        }
    }

    /** Null: there is no fuel. */
    private fun cook(
        world: World,
        oven: Oven,
        dish: Dish,
        things: Map<Material, Int>,
        there: Map<Material, Int>,
        rules: Rules,
        isForStore: Boolean = false,
    ): Errand? {
        val (raw, all) = things.entries.single()
        // What lies in the oven is used first, if it may burn and is enough for one thing at least. Else it makes room.
        val left = fuelIn(oven, rules)
        val fuel = if (left == null) fuelFor(all, there, rules) ?: return null else null
        // No more goes in than there is a fire for.
        val count = minOf(all, left ?: rules.burns.first { it.type == fuel!!.first }.makes(fuel!!.second))
        return Errand("cooks ${manyOf(dish.product.item)}", listOfNotNull(raw to count, fuel).toMap(), oven.place, dish.product, fuel?.first, makes = count, isForStore = isForStore) {
            val now = ovenAt(world, oven.place)
            if (now?.isFree == true && hands.take(raw, count)) {
                now.holds = raw.item
                now.inventory.smelting = ItemStack.of(raw, count)
                fuel?.let { (type, pieces) -> now.putFuel(hands, type, pieces) }
            }
        }
    }

    /** How many things the fuel that is left in a free [oven] cooks. Null: there is none that may burn. */
    private fun fuelIn(oven: Oven, rules: Rules): Int? = oven.fuel?.let { there -> rules.burns.find { it.type == there.type }?.makes(there.amount) }?.takeIf { it > 0 }

    /** What burns for [count] pieces, or for fewer when there is not enough of it. */
    private fun fuelFor(count: Int, there: Map<Material, Int>, rules: Rules): Pair<Material, Int>? {
        for (fuel in rules.burns) {
            val all = there[fuel.type] ?: continue
            val pieces = minOf(rules.spareOf(fuel, all), fuel.piecesFor(count), fuel.type.maxStackSize)
            // A single stick burns for nothing.
            if (pieces > 0 && fuel.makes(pieces) > 0) return fuel.type to fuel.piecesFor(minOf(count, fuel.makes(pieces)))
        }
        lacksFuel = true
        return null
    }

    /** For all buildings that are not finished, also what stands of them already: rather too much than something of the builder's. */
    private fun neededToBuild(type: Material): Int = at.colonies.buildingsOf(at.colony).filter(shared.builds::isUnfinished)
        .sumOf { building -> building.blueprint?.steps.orEmpty().count { it.item == type.item } }

    private companion object {
        /** For so many days it cooks ahead, for everybody. */
        const val DAYS = 3

        /** A fire is for so many pieces, when there is enough: that is what a coal cooks. */
        const val A_COAL = 8

        /** So many of each kind of wood stay for others. */
        const val WOOD = 64

        /** So much at a time, and so much of what does not stack. */
        const val MANY = 16
        const val FEW = 4

        /** So many slots of its barrels at most are for one soup. */
        const val SOUPS = 6

        // In ticks.
        const val STEP = 20
        const val AGAIN = 100
        const val AT_WORK = 200

        /** Counts the errands of all cooks. */
        var turns = 0
    }
}
