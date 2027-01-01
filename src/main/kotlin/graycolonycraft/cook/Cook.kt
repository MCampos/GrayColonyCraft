package graycolonycraft.cook

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Store
import graycolonycraft.building.blockAt
import graycolonycraft.building.inOneList
import graycolonycraft.building.manyOf
import graycolonycraft.building.placeFor
import graycolonycraft.building.placeWith
import graycolonycraft.colony.BlockPosition
import graycolonycraft.farm.Crop
import graycolonycraft.feature.Labourer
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
import graycolonycraft.skill.Act
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.block.Furnace
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import kotlin.math.ceil

/** What burns before any wood does. */
internal val FIRE = listOf(Material.COAL, Material.CHARCOAL)

/**
 * The cook of one Cookhouse. How many meals there are it counts over all Cookhouses of the colony, with what the [others] cook just now.
 * It fetches out of its hut, else out of the store of the colony, puts it into the furnaces and smokers that stand in its hut, and what the game
 * has cooked there into its hut. What comes next follows from what is there and in its hands: after a stop it brings home what it had in them and
 * begins anew. An oven remembers what the cook has put in; one with other things in it is left alone. Server thread only.
 */
internal class Cook(at: Workshop, private val shared: Shared, private val others: () -> Collection<Cook> = { emptyList() }) : Labourer(at) {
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
        val ends: (Rules) -> Unit,
    ) {
        /** Of two cooks who plan the same the one who began first goes on. */
        val turn = ++turns
    }

    private var errand: Errand? = null

    /** The tick in which it has worked last. */
    private var workedAt: Int? = null

    /** The meals that it is about to make, or brings home. Nothing of an [errand] that has begun after [turn], nor while it does not work. */
    private fun coming(turn: Int): Map<Material, Int> {
        if (workedAt.let { it == null || at.plugin.server.currentTick - it > AT_WORK }) return emptyMap()
        val now = errand ?: return hands.contents.filterKeys { it in Dish.products }
        return if (now.product != null && now.makes > 0 && now.turn < turn) mapOf(now.product to now.makes) else emptyMap()
    }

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
        errand?.let { return run(world, design, it) { Rules(world, design, own, it.turn) } }
        if (!hands.isEmpty) return putAway(world, own)
        errand = next(world, design, own, Rules(world, design, own))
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

        /** While a farm waits for seed, potatoes, carrots and beetroot seed are for sowing. */
        private val seeds = Crop.entries.map { it.seed }.toSet()
            .takeIf { shared.running.any { feature -> feature.requests(at.colony).any { it.item == Material.WHEAT_SEEDS.item } } }.orEmpty()

        fun mayUse(type: Material) = type.item !in kept && type !in seeds

        fun mayMake(product: Material, from: Collection<Material>) = product.item !in kept && from.all(::mayUse)

        /** Whether more of [product] is to be made. What lies in an oven already is cooked in any case. */
        fun wants(product: Material) = !areEnough && own.any { it.hasRoom(product) } &&
            (product.maxStackSize > 1 || own.sumOf { it.count(product.item) } < SOUPS)

        /** How much of the fuel [type] nobody else needs, when there are so many in [all]. */
        fun spareOf(type: Material, all: Int): Int = if (type in FIRE) all else all - WOOD - neededToBuild(type)

        fun isStillRight(errand: Errand, all: Store): Boolean = isStillWanted(errand) &&
            errand.fuel.let { it == null || spareOf(it, all.count(it.item) + hands.count(it)) >= errand.takes.getValue(it) }

        /** Without the fuel: a courier who brings it may have it in his hands. */
        fun isStillWanted(errand: Errand): Boolean {
            val product = errand.product ?: return true
            val from = errand.takes.keys - setOfNotNull(errand.fuel) + setOfNotNull(errand.raw)
            return mayMake(product, from) && (errand.raw != null || wants(product))
        }
    }

    private fun run(world: World, design: Blueprint, errand: Errand, rules: () -> Rules) {
        doing = "the cook ${errand.doing}"
        val all = store(world)
        val (item, lacking) = errand.takes.mapValues { (type, count) -> count - hands.count(type) }.entries.find { it.value > 0 } ?: run {
            if (!isAt(world, errand.place) { from -> world.placeFor(errand.place, at.building.site, design, from) }) return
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
        ovens.find { it.done != null && (it.raw == null || it.done.amount == it.done.maxStackSize) }?.let { return takeOut(world, it.place) }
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
                ovenAt(world, oven.place)?.takeIf { it.raw?.type == raw.type }?.let { addFuel(it, fuel) }
            }
        }
        if (rules.areEnough) throw Waits("there are enough meals for $DAYS days", ticks = AGAIN)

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
        if (lacksFuel && FIRE.any { at.stores.carrier.brings(at.building, it.item, 1) }) throw awaits("coal")
        if (lacksFuel) throw Waits("there is nothing to burn", told = true, ticks = AGAIN, advice = ". Coal, charcoal, or more than $WOOD planks or logs of one kind will do", brief = "nothing to burn", todo = "Put coal into $house")
        // The others may bring some.
        throw Waits(
            "there is nothing to cook", told = true, ticks = AGAIN, advice = ". The cook can use raw meat, raw fish, potatoes, kelp, wheat and more",
            brief = "nothing to cook", todo = "Bring raw meat, fish or wheat", stops = false,
        )
    }

    // ---- The table

    private fun make(design: Blueprint, dish: Dish, times: Int, things: Map<Material, Int>): Errand {
        val table = design.parts.entries.first { it.value.block == "crafting_table" }.key
        return Errand("makes ${manyOf(dish.product.item)}", things, at.building.site.at(table), dish.product, makes = dish.makes * times) {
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
            val food = oven.done ?: oven.raw?.takeIf { !oven.burns && !rules.mayMake(Dish.ofRaw.getValue(it.type).product, listOf(it.type)) } ?: return@let
            if (oven.done != null) oven.inventory.result = null else oven.inventory.smelting = null
            hands.add(food.type, food.amount)
            if (oven.done != null) learns(Act.MEAL_COOKED, food.amount)
        }
    }

    /** Null: there is no fuel. */
    private fun cook(world: World, oven: Oven, dish: Dish, things: Map<Material, Int>, there: Map<Material, Int>, rules: Rules): Errand? {
        val (raw, count) = things.entries.single()
        val fuel = if (oven.fuel == null) fuelFor(count, there, rules) ?: return null else null
        return Errand("cooks ${manyOf(dish.product.item)}", things + listOfNotNull(fuel), oven.place, dish.product, fuel?.first, makes = count) {
            val now = ovenAt(world, oven.place)
            if (now?.isFree == true && hands.take(raw, count)) {
                now.holds = raw.item
                now.inventory.smelting = ItemStack.of(raw, count)
                fuel?.let { addFuel(now, it) }
            }
        }
    }

    private fun addFuel(oven: Oven, fuel: Pair<Material, Int>) {
        val (type, count) = fuel
        if (oven.fuel == null && hands.take(type, count)) oven.inventory.fuel = ItemStack.of(type, count)
    }

    /** What burns for [count] pieces, or for fewer when there is not enough of it. */
    private fun fuelFor(count: Int, there: Map<Material, Int>, rules: Rules): Pair<Material, Int>? {
        FIRE.find { (there[it] ?: 0) > 0 }?.let { return it to minOf(there.getValue(it), ceil(count / A_COAL.toDouble()).toInt()) }
        for (woods in listOf(Tag.ITEMS_PLANKS, Tag.ITEMS_LOGS_THAT_BURN)) {
            for ((type, all) in there) {
                if (!woods.isTagged(type) || !type.isFuel) continue
                val spare = rules.spareOf(type, all)
                if (spare > 0) return type to minOf(spare, ceil(count / A_WOOD).toInt())
            }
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

        /** So many pieces one of them cooks, in a furnace and in a smoker: that one is twice as fast in both. */
        const val A_COAL = 8
        const val A_WOOD = 1.5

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
