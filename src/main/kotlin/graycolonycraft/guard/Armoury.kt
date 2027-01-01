package graycolonycraft.guard

import graycolonycraft.building.Building
import graycolonycraft.building.Stock
import graycolonycraft.building.Store
import graycolonycraft.building.Tool
import graycolonycraft.building.blockAt
import graycolonycraft.building.isUsable
import graycolonycraft.building.worn
import graycolonycraft.building.worth
import graycolonycraft.colony.Colonist
import graycolonycraft.feature.Shared
import graycolonycraft.skill.ARMOUR
import graycolonycraft.skill.ToolLimit
import graycolonycraft.skill.armourLimitOf
import graycolonycraft.skill.tierOf
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.Chest
import org.bukkit.block.Container
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import java.util.UUID
import java.util.logging.Level

/**
 * The armour of the guards. It stays in the chests of their tower while they wear copies of it, and is worn down there: so a death, a stop or a new post
 * can neither lose nor double a piece, and one that is taken out of the chest is gone. Who may use the fewest pieces chooses first, and each takes the best
 * that it may use, see [armourLimitOf]. Server thread only.
 */
internal class Armoury(private val shared: Shared) {
    private class Piece(val chest: Inventory, val slot: Int, val item: ItemStack)

    /** What [who] wears, by the kind, and up to where it may use more. */
    private class Dressed(val who: Colonist, val limit: ToolLimit, val pieces: Map<Tool, Piece>) {
        val tier = tierOf(limit.level)
        fun worthOf(kind: Tool): Double = pieces[kind]?.item?.worth ?: 0.0
    }

    /** A tower at one moment: its [containers], who wears what, and the pieces that [lie] there besides. Not [isKnown]: nobody has looked there before. */
    private class Look(val containers: List<Stock>, val isKnown: Boolean, val dressed: List<Dressed>, val lie: List<Piece>, val isForSomebody: (Piece) -> Boolean)

    private fun look(world: World, tower: Building): Look {
        val containers = shared.stores.containersOf(world, tower)
        val all = containers.mapNotNull { stock ->
            when (val state = world.blockAt(stock.chest).getState(false)) {
                is Chest -> state.blockInventory
                is Container -> state.inventory
                else -> null
            }
        }.flatMap { chest -> chest.contents.withIndex().mapNotNull { (slot, item) -> item?.takeIf { it.amount == 1 && isArmour(it) }?.let { Piece(chest, slot, it) } } }
        val before = Before.of(world, tower)
        val limits = shared.colonies.workersOf(tower).map { it to if (before == null) ToolLimit.NONE else shared.armourLimitOf(it) }
        fun mayWear(who: Colonist, limit: ToolLimit, piece: Piece) = limit.allows(piece.item.type) || before?.get(who.id)?.contains(piece.item.type.key.key) == true
        val left = all.toMutableList()
        // The order of two with the same level stays.
        val dressed = limits.sortedBy { (_, limit) -> limit.level }.map { (who, limit) ->
            val pieces = ARMOUR.mapNotNull { kind ->
                left.filter { kind.all.isTagged(it.item.type) && it.item.isUsable && mayWear(who, limit, it) }.maxByOrNull { it.item.worth }?.let { kind to it }
            }.toMap()
            left.removeAll(pieces.values.toSet())
            Dressed(who, limit, pieces)
        }
        return Look(containers, before != null, dressed, left) { piece -> limits.any { (who, limit) -> mayWear(who, limit, piece) } }
    }

    private fun isArmour(item: ItemStack) = ARMOUR.any { it.all.isTagged(item.type) }

    private fun lookFor(world: World, tower: Building, who: Colonist): Dressed? = look(world, tower).dressed.find { it.who.id == who.id }

    /** What [who] wears: copies. */
    fun of(world: World, tower: Building, who: Colonist): Map<EquipmentSlot, ItemStack> =
        lookFor(world, tower, who)?.pieces.orEmpty().entries.associate { (kind, piece) -> SLOTS.getValue(kind) to piece.item.clone() }

    /** [who] was hit: each piece loses so many [uses]. A plain one breaks in the end; one that is enchanted or named is taken off before. */
    fun wear(world: World, tower: Building, who: Colonist, uses: Int, at: Location) {
        for (piece in lookFor(world, tower, who)?.pieces.orEmpty().values) {
            var now: ItemStack? = piece.item
            repeat(uses) { now = now?.let { if (it.isUsable) it.worn() else it } }
            piece.chest.setItem(piece.slot, now)
            if (now?.isUsable == true) continue
            Before.forget(world, tower, who, piece.item.type.key.key)
            if (now == null) world.playSound(at, Sound.ENTITY_ITEM_BREAK, 1f, 1f)
        }
    }

    /**
     * Notes what each guard of [tower] wears now: of that kind it may go on wearing when its skill falls. Call it once a second. At the first time that
     * is whatever lies there, because there was no limit before.
     */
    fun remember(world: World, tower: Building) {
        val look = look(world, tower)
        if (look.containers.isEmpty()) return
        Before.set(world, tower, look.dressed.associate { one -> one.who.id to one.pieces.values.map { it.item.type.key.key }.toSet() })
    }

    /**
     * What is not to leave the chests of [tower], piece by piece: what somebody wears, and what is too good for all who work there. All of it while nobody
     * does. The rest is spare: every guard has as good a piece already.
     */
    fun staying(world: World, tower: Building): List<ItemStack> {
        val look = look(world, tower)
        val worn = look.dressed.flatMap { it.pieces.values }
        val stays = if (!look.isKnown || look.dressed.isEmpty()) look.lie else look.lie.filter { it.item.isUsable && !look.isForSomebody(it) }
        return (worn + stays).map { it.item.clone() }
    }

    // ---- What they lack

    /** Those who may use all up to [level] wear pieces of this [kind] of at least this [worth], 0 when one of them has none. Those who have none are the [bare]. */
    class Wish(val kind: Tool, val level: Int, val worth: Double, val bare: List<Colonist>)

    /** Who may use the same wishes together. */
    fun wishes(world: World, tower: Building): List<Wish> {
        val look = look(world, tower)
        if (look.containers.isEmpty()) return emptyList()
        return look.dressed.groupBy { it.tier }.toSortedMap().flatMap { (tier, all) ->
            ARMOUR.map { kind -> Wish(kind, tier, all.minOf { it.worthOf(kind) }, all.filter { kind !in it.pieces }.map { it.who }) }
        }
    }

    /** By the id of the tower: what a courier is to bring there, by the kind and the level. */
    private val brought = HashMap<UUID, Set<Pair<Tool, Int>>>()

    /** Leaves it to the couriers to bring what is better than what is worn in [tower]. They forget it when it is not asked for every few seconds. */
    fun asksCouriers(world: World, tower: Building) {
        brought[tower.id] = wishes(world, tower).filter { shared.stores.carrier.bringsTool(tower, it.kind, it.worth, it.level) }.map { it.kind to it.level }.toSet()
    }

    /** A better piece of this [kind], of so much [worth], lies at [place]. */
    class Goal(val kind: Tool, val place: Store, val worth: Double) {
        fun isSame(other: Goal) = kind == other.kind && worth == other.worth && place.chest == other.place.chest
    }

    /**
     * Where [who] finds a better piece in its [store], other than in the tower itself, when no courier brings it. Null: nowhere, there is no room for it,
     * or the couriers were not asked yet.
     */
    fun goalOf(world: World, tower: Building, who: Colonist, store: Store): Goal? {
        val comes = brought[tower.id] ?: return null
        val look = look(world, tower)
        val me = look.dressed.find { it.who.id == who.id } ?: return null
        val isRoom = look.containers.any { it.hasRoom() }
        val others = store.from.filter { it.building.id != tower.id }
        return ARMOUR.filter { kind -> (isRoom || kind in me.pieces) && (kind to me.tier) !in comes }.firstNotNullOfOrNull { kind ->
            others.mapNotNull { place -> place.bestTool(kind, me.limit.level)?.let { place to it.worth } }.filter { it.second > me.worthOf(kind) }
                .maxByOrNull { it.second }?.let { (place, worth) -> Goal(kind, place, worth) }
                // The last answer may be older than the piece there, or than this guard at his post.
                ?.takeUnless { look.dressed.filter { it.tier == me.tier }.minOf { it.worthOf(kind) }.let { worth -> shared.stores.carrier.bringsTool(tower, kind, worth, me.tier) } }
        }
    }

    /**
     * [who] stands at the place of its [goal] and puts that piece on: it goes from that chest into one of the [tower] in one go, and where that is full the two
     * pieces change places. The world is saved in the same tick, or after a crash a piece could be in both chests or in none.
     */
    fun putsOn(world: World, tower: Building, who: Colonist, goal: Goal, at: Location) {
        val look = look(world, tower)
        val me = look.dressed.find { it.who.id == who.id } ?: return
        val old = me.pieces[goal.kind]
        val room = look.containers.find { it.hasRoom() }
        val better = goal.place.bestTool(goal.kind, me.limit.level) ?: return
        if (better.worth <= me.worthOf(goal.kind) || room == null && old == null) return
        val new = goal.place.takeTool(goal.kind, me.limit.level) ?: return
        if (room?.putTool(new) != true) {
            if (old == null) {
                if (!goal.place.putTool(new)) world.dropItem(at, new)
                return
            }
            old.chest.setItem(old.slot, new)
            // There is a place free since the new one came out.
            if (!goal.place.putTool(old.item)) world.dropItem(at, old.item)
        }
        try {
            world.save()
        } catch (e: Exception) {
            shared.plugin.logger.log(Level.SEVERE, "The world is not saved after a guard has changed its armour. After a crash a piece may be gone or there twice", e)
        }
    }

    // ---- For the owner

    /** What somebody wears, by the kind, and why not a better piece that is there. */
    class Report(val limit: ToolLimit, val worn: Map<Tool, ItemStack>, val tooGood: Map<Tool, String>)

    /** By the id of each guard of [tower]. */
    fun reports(world: World, tower: Building): Map<UUID, Report> {
        val look = look(world, tower)
        val others = shared.goods.onlyAsked { shared.stores.of(world, tower)?.from.orEmpty() }.filter { it.building.id != tower.id }
        return look.dressed.associate { one ->
            val tooGood = ARMOUR.mapNotNull { kind ->
                val here = look.lie.map { it.item }.filter { kind.all.isTagged(it.type) && it.isUsable }
                val best = (here + others.mapNotNull { it.bestTool(kind) }).filter { !one.limit.allows(it.type) }.maxByOrNull { it.worth }
                val has = maxOf(one.worthOf(kind), others.mapNotNull { it.bestTool(kind, one.limit.level)?.worth }.maxOrNull() ?: 0.0)
                best?.takeIf { it.worth > has }?.let { kind to one.limit.whyNot(it.type) }
            }.toMap()
            one.who.id to Report(one.limit, one.pieces.mapValues { it.value.item.clone() }, tooGood)
        }
    }

    /** What each guard wore at the last look, in the data of the world: the names of the pieces by the id of the guard. Who is no guard there any more is not in it. */
    private object Before {
        /** Worlds hold it: never change it. */
        private fun keyOf(tower: Building) = NamespacedKey("graycolonycraft", "armour_${tower.id}")

        /** Null: nobody has looked there yet. */
        fun of(world: World, tower: Building): Map<UUID, Set<String>>? = world.persistentDataContainer.get(keyOf(tower), PersistentDataType.STRING)?.let { all ->
            all.split(';').filter { '=' in it }.associate { UUID.fromString(it.substringBefore('=')) to it.substringAfter('=').split(',').filter(String::isNotEmpty).toSet() }
        }

        fun set(world: World, tower: Building, worn: Map<UUID, Set<String>>) {
            if (of(world, tower) == worn) return
            world.persistentDataContainer.set(keyOf(tower), PersistentDataType.STRING, worn.entries.joinToString(";") { (who, types) -> "$who=${types.joinToString(",")}" })
        }

        fun forget(world: World, tower: Building, who: Colonist, type: String) {
            val all = of(world, tower) ?: return
            set(world, tower, all + (who.id to all[who.id].orEmpty() - type))
        }
    }

    private companion object {
        val SLOTS = mapOf(Tool.HELMET to EquipmentSlot.HEAD, Tool.CHESTPLATE to EquipmentSlot.CHEST, Tool.LEGGINGS to EquipmentSlot.LEGS, Tool.BOOTS to EquipmentSlot.FEET)
    }
}
