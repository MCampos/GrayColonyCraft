package graycolonycraft.building

// How a player reads of items and blocks. An item here is its name in the game without the namespace, as in "oak_planks".

/** What is not counted: "4 cobblestone" and "the work needs sand". By the last word of the name. */
private val uncounted = (
    "air andesite armor bamboo basalt bedrock beef blackstone bread breath calcite charcoal chicken cinnabar clay coal cobblestone cocoa cod concrete copper cream " +
        "debris deepslate diorite dirt dripstone dust farmland fire fish flesh flint frogspawn glass glowstone gold granite grass gravel gunpowder hyphae ice iron " +
        "kelp lava lazuli leather lichen light litter meal moss mud mutton mycelium netherrack nylium obsidian paper podzol powder prismarine pufferfish quartz " +
        "rabbit redstone salmon sand sandstone scaffolding sculk seagrass snow soil steel stone string sugar sulfur terracotta tnt tuff void water wheat wire wood wool"
    ).split(' ').toSet()

/** Two that belong together. */
private val pairs = setOf("shears", "leggings", "boots")

/** The game has an item for one of these too, as in "brick", so the block needs another name. */
private val blocksOf = setOf("bricks", "nether_bricks", "resin_bricks")

private val irregular = mapOf("fungus" to "fungi", "shelf" to "shelves", "bookshelf" to "bookshelves")

private fun plural(word: String): String = when {
    word in uncounted || isPlural(word) -> word
    word in irregular -> irregular.getValue(word)
    word.endsWith("y") && word.dropLast(1).last() !in "aeiou" -> word.dropLast(1) + "ies"
    listOf("s", "x", "ch", "sh", "potato").any(word::endsWith) -> "${word}es"
    else -> "${word}s"
}

/** As in "planks": the game names some things so, also a single one. */
private fun isPlural(word: String) = word.endsWith("s") && listOf("ss", "us", "is").none(word::endsWith)

private fun singular(word: String): String = when {
    !isPlural(word) -> word
    word.endsWith("berries") -> word.dropLast(3) + "y"
    word == "potatoes" -> "potato"
    else -> word.dropLast(1)
}

/** [change] for the word that is counted: the last one, but "totem" in "totem of undying". */
private fun changed(item: String, change: (String) -> String): String {
    if (item.startsWith("music_disc_")) return item.replace('_', ' ')
    val end = listOf("_of_", "_on_").map(item::indexOf).filter { it > 0 }.minOrNull() ?: item.length
    val words = item.take(end).split('_')
    return (words.dropLast(1) + change(words.last())).joinToString(" ") + item.drop(end).replace('_', ' ')
}

private fun lastWord(item: String) = item.substringAfterLast('_')

/** One of them, as in "oak log", "oak plank", "pair of shears" and "block of bricks". */
internal fun singleOf(item: String): String = when {
    item in blocksOf -> "block of ${item.replace('_', ' ')}"
    lastWord(item) in pairs -> "pair of ${item.replace('_', ' ')}"
    lastWord(item) == "leaves" -> "block of ${item.replace('_', ' ')}"
    else -> changed(item, ::singular)
}

/** However many: "oak logs", "cobblestone", "shears" and "blocks of bricks". */
internal fun manyOf(item: String): String = if (item in blocksOf) "blocks of ${item.replace('_', ' ')}" else changed(item, ::plural)

/** What stands behind the number [count], as in "oak logs" after 4. */
internal fun namesFor(count: Int, item: String): String = when {
    count == 1 -> singleOf(item)
    lastWord(item) in pairs -> "pairs of ${item.replace('_', ' ')}"
    else -> manyOf(item)
}

/** As in "4 chests", "1 oak log" and "12 cobblestone". */
internal fun counted(count: Int, item: String): String = "$count ${namesFor(count, item)}"

/** As in "4 chests and 1 oak log". */
internal fun counted(items: Map<String, Int>): String = items.map { (item, count) -> counted(count, item) }.inOneList()

/** Whether [manyOf] them "are" there, and not "is". */
internal fun areSeveral(item: String): Boolean = lastWord(item) !in uncounted

/** As in "a chest" and "an oak log". */
internal fun withArticle(name: String): String = (if (name.first() in "aeiou") "an " else "a ") + name

/** As in "1 item" and "3 items". */
internal fun some(count: Int, one: String, more: String = "${one}s"): String = "$count ${if (count == 1) one else more}"

/** As in "bricks, clay balls and sand". */
internal fun List<String>.inOneList(last: String = "and"): String = if (size < 2) joinToString() else dropLast(1).joinToString() + " $last " + last()
