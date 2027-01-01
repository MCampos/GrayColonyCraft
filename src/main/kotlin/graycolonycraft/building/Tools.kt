package graycolonycraft.building

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.block.Block
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import kotlin.math.ceil
import kotlin.random.Random

// What tools can do and how they wear, as in the hand of a player.

/** By hand a worker is so much slower than a player. */
private const val BY_HAND = 2

/** How fast each kind of material is. Gold is fast, but too soft for most ores and soon worn out, so it is chosen like wood. */
private val speeds = mapOf("netherite" to 9.0, "diamond" to 8.0, "iron" to 6.0, "copper" to 5.0, "stone" to 4.0)

private val ItemStack.efficiency: Int get() = getEnchantmentLevel(Enchantment.EFFICIENCY)

/** What armour is made of, the best last. What is not in here, such as leather, counts for less. */
private val armours = listOf("golden", "copper", "chainmail", "iron", "diamond", "netherite")
private val pieces = listOf("_helmet", "_chestplate", "_leggings", "_boots")

/** The higher the better, among tools or armour of one kind, and always more than 0. Lure and Luck of the Sea are on fishing rods only. */
internal val ItemStack.worth: Double
    get() = if (pieces.any(type.key.key::endsWith)) armours.indexOf(type.key.key.substringBefore('_')) + 2 + getEnchantmentLevel(Enchantment.PROTECTION) * 0.4
    else (speeds[type.key.key.substringBefore('_')] ?: 2.0) + getEnchantmentLevel(Enchantment.LURE) + getEnchantmentLevel(Enchantment.LUCK_OF_THE_SEA) +
        if (efficiency > 0) efficiency * efficiency + 1 else 0

/** How often it can still be used. */
private val ItemStack.left: Int
    get() {
        val meta = itemMeta as? Damageable ?: return Int.MAX_VALUE
        if (meta.isUnbreakable) return Int.MAX_VALUE
        return (if (meta.hasMaxDamage()) meta.maxDamage else type.maxDurability.toInt()) - meta.damage
    }

/** Whether it is more than a tool fresh from the workbench that has been used: enchanted, named or marked. */
internal val ItemStack.isPrecious: Boolean
    get() = !ItemStack.of(type).isSimilar(clone().apply { editMeta(Damageable::class.java) { it.resetDamage() } })

/** A precious one is not used up: its last use is left to its owner. */
internal val ItemStack.isUsable: Boolean get() = left > if (isPrecious) 1 else 0

/** Why nobody works with this one, which is precious and nearly broken, for its owner. Without a full stop at its end. */
internal val ItemStack.whyKept: String
    get() {
        val name = itemMeta?.takeIf { it.hasCustomName() }?.customName()?.let { PlainTextComponentSerializer.plainText().serialize(it) }?.ifBlank { null }
        return "${name?.let { "\"$it\"" } ?: "The ${type.key.key.replace('_', ' ')}"} is nearly broken, so nobody uses it up"
    }

/**
 * It as it is after one use, or null when it has broken. Unbreaking saves it now and then, and so does a skilled hand, in which it lasts [lasting] times
 * as long on average, see [graycolonycraft.skill.toolsLastFor]. Both count together.
 */
internal fun ItemStack.worn(random: Random = Random, lasting: Double = 1.0): ItemStack? {
    if (left == Int.MAX_VALUE || random.nextInt(getEnchantmentLevel(Enchantment.UNBREAKING) + 1) > 0) return this
    if (lasting > 1 && random.nextDouble() >= 1 / lasting) return this
    if (left <= 1) return null
    return clone().apply { editMeta(Damageable::class.java) { it.damage += 1 } }
}

/**
 * How many ticks a player needs for a block of this [hardness] with a tool of this [speed]; [fits] says whether it drops something then.
 * It is the game's own sum. Null: it cannot be broken.
 */
internal fun ticksToBreak(hardness: Float, speed: Float, fits: Boolean): Int? = when {
    hardness < 0 -> null
    hardness == 0f -> 1
    else -> ceil(hardness * (if (fits) 30 else 100) / speed).toInt()
}

/** How many ticks a worker needs for [block] with [tool], or without one. Efficiency is in it. */
internal fun ticksFor(block: Block, tool: ItemStack?): Int {
    val data = block.blockData
    val speed = if (tool == null) 1f else asked(tool.worth.toFloat()) { data.getDestroySpeed(tool, true) }
    val fits = asked(true) { !data.requiresCorrectToolForDrops() || tool != null && data.isPreferredTool(tool) }
    val ticks = ticksToBreak(block.type.hardness, speed, fits) ?: return UNBREAKABLE
    return if (tool == null) ticks * BY_HAND else ticks
}

/** Nobody is sent to such a block. */
private const val UNBREAKABLE = 20 * 60

/** What the server says, or [otherwise] on one that cannot say it, as in the tests. */
private fun <T> asked(otherwise: T, ask: () -> T): T = try {
    ask()
} catch (_: RuntimeException) {
    otherwise
}
