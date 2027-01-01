package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Styles

/** The length of each side, and so many layers below the roof, which is as high as half of it. */
private const val SIDE = 16
private const val TOP = 17

/** The chests of one floor stand at these x, those that look to the right and those that look to the left, with two blocks between them to walk in. */
private val LOOK_RIGHT = listOf(2, 6, 10)
private val LOOK_LEFT = listOf(5, 9, 13)

/** The nearer half of each double chest. The other one is right behind it. */
private val NEAR = listOf(6, 8, 10, 12)

/** The posts of the front and the back, and those of the sides. Torches hang on them, so they are the same at each level. */
private val POSTS = listOf(1, 4, 11, 14)
private val SIDE_POSTS = listOf(3, 7, 10, 14)

/**
 * The Warehouse that is built from now on, in each look: 16 by 16 blocks with its yard, and double chests, 24 more with each level up to 120. First an
 * open shed, then with walls and a second row of chests on the first, then with an upper floor under a real roof, at last with a third floor under it.
 * [WAREHOUSE_LEVELS] and the styled ones like it are those that stood in worlds before. Nobody can order these any more, but they stay as they are, and
 * go up to their last level.
 */
val LARGE_WAREHOUSE_LEVELS: List<Blueprint> = Styles.all.flatMap { look ->
    levels("warehouse", "Warehouse", core = 'B', *Array(5) { LargeWarehouse(look.id, it + 1).layers() }, style = Styles.largeOf(look.id))
}

/**
 * Draws one [level] in one [look]. The house takes 1 to 14 from left to right and 3 to 14 from front to back. The yard is before it, and the roof
 * reaches a block further.
 */
private class LargeWarehouse(private val look: String, private val level: Int) {
    private val cells = Array(TOP) { Array(SIDE) { CharArray(SIDE) { '.' } } }

    private fun put(key: Char, x: IntRange, y: IntRange, z: IntRange) {
        for (up in y) for (back in z) for (right in x) cells[up][back][right] = key
    }

    private fun put(key: Char, x: Int, y: Int, z: Int) = put(key, x..x, y..y, z..z)

    /** From the floor up, without the empty ones on top. */
    fun layers(): List<String> {
        ground()
        if (level == 1) posts(1..3) else groundFloor()
        if (level <= 2) put('S', 1..14, 4..4, 3..14) else upperFloors()
        light()
        chests(1, if (level == 1) 1 else 2)
        if (level >= 3) chests(5, if (level == 3) 1 else 2)
        if (level == 5) chests(9, 1)
        return cells.map { rows -> rows.joinToString(" ") { it.concatToString() } }.dropLastWhile { layer -> layer.all { it == '.' || it == ' ' } }
    }

    private fun ground() {
        put('f', 0..15, 0..0, 0..0)
        put('B', 2, 0, 0)
        put('.', 7..8, 0..0, 0..0)
        for (x in listOf(0, 15)) put('f', x..x, 0..0, 1..3)
        put('s', 7..8, 0..0, 2..2)
        put(if (level >= 4) '#' else 'c', 1..14, 0..0, 3..14)
        // Under the doors, which would fall off when it is replaced.
        put('c', 7..8, 0..0, 3..3)
        put('p', 2..13, 0..0, 4..5)
        put('c', 2..13, 0..0, 6..13)
        for (x in listOf(3, 7, 11)) put('p', x..x + 1, 0..0, 6..13)
        if (level >= 4) for (x in listOf(1..5, 10..14)) put('e', x, 0..0, 2..2)
    }

    private fun posts(y: IntRange) {
        for (x in POSTS) for (z in listOf(3, 14)) put('l', x..x, y, z..z)
        for (z in SIDE_POSTS) for (x in listOf(1, 14)) put('l', x..x, y, z..z)
    }

    /** All four of them, between the [posts]. */
    private fun walls(y: IntRange, front: Char, side: Char = front) {
        for (z in listOf(3, 14)) put(front, 1..14, y, z..z)
        for (x in listOf(1, 14)) put(side, x..x, y, 4..13)
        posts(y)
    }

    private fun walls(y: IntRange) = if (look == NORDIC) walls(y, '-', '/') else walls(y, 'w')

    private val pane = if (look == Blueprint.STYLE) 'g' else '|'

    private fun groundFloor() {
        walls(1..3)
        if (look == MEDIEVAL || look == Blueprint.STYLE && level >= 4) walls(1..1, if (level >= 4) '#' else 'c')
        put('D', 7, 1, 3)
        put('.', 7..8, 2..2, 3..3)
        put('!', 8, 1, 3)
        // Those at the sides are above the chests.
        for (x in listOf(2..3, 12..13)) put(pane, x, 2..2, 3..3)
        for (x in listOf(1, 14)) for (z in listOf(5..5, 8..9, 12..12)) put(pane, x..x, 3..3, z)
        put('x', 13, 1, 4)
        put('A', 12, 1, 4)
    }

    private fun upperFloors() {
        floor(4)
        walls(5..9)
        for (x in listOf(2..3, 6..6, 9..9, 12..13)) put(pane, x, 6..7, 3..3)
        for (x in listOf(1, 14)) for (z in listOf(5..5, 8..9, 12..12)) put(pane, x..x, 7..7, z)
        // Up to the left, along the front.
        for (i in 0..3) put('>', 5 - i, 1 + i, 4)
        put('.', 3..5, 4..4, 4..4)
        if (level >= 4) put('r', 7..8, 5..5, 6..12)
        if (level == 5) {
            put('p', 2..13, 8..8, 4..13)
            for (i in 0..3) put('<', 10 + i, 5 + i, 4)
            put('.', 10..12, 8..8, 4..4)
            put('r', 7..8, 9..9, 6..12)
        }
        if (look == NORDIC) roofAlongTheFront() else roofFromTheFront()
    }

    private fun floor(y: Int) {
        put('P', 1..14, y..y, 3..14)
        put('p', 2..13, y..y, 4..13)
    }

    /** Its ridge goes from the front to the back. */
    private fun roofFromTheFront() {
        for (i in 0..7) {
            put('<', i..i, 9 + i..9 + i, 2..15)
            put('>', 15 - i..15 - i, 9 + i..9 + i, 2..15)
            if (i in 1..6) for (z in listOf(3, 14)) {
                put('w', i + 1..14 - i, 9 + i..9 + i, z..z)
                for (x in listOf(4, 11)) if (x in i + 1..14 - i) put('l', x, 9 + i, z)
            }
        }
        for (z in listOf(3, 14)) put(pane, 7..8, 11..12, z..z)
        if (look == MEDIEVAL) for (z in listOf(3, 14)) for (x in listOf(6, 9)) put('l', x..x, 10..13, z..z)
        // A beam to lift things with.
        if (level == 5) {
            put('/', 7..8, 14..14, 2..2)
            put('n', 7..8, 13..13, 2..2)
        }
    }

    /** Its ridge goes from the left to the right. */
    private fun roofAlongTheFront() {
        for (i in 0..6) {
            put('s', 0..15, 9 + i..9 + i, 2 + i..2 + i)
            put('q', 0..15, 9 + i..9 + i, 15 - i..15 - i)
            if (i >= 1) for (x in listOf(1, 14)) put('/', x..x, 9 + i..9 + i, 3 + i..14 - i)
        }
        for (x in listOf(1, 14)) put(pane, x..x, 11..12, 8..9)
        if (level == 5) for (x in listOf(4, 11)) put('n', x, 8, 2)
    }

    private fun light() {
        for (x in listOf(4, 11)) {
            put('t', x, 2, 2)
            put('t', x, 2, 13)
            put('T', x, 2, 15)
        }
        put('T', 11, 2, 4)
        if (level < 3) return
        for (x in listOf(6, 9)) put('N', x, 1, 0)
        for (x in listOf(4, 11)) put('t', x, 6, 13)
        put('T', 7, 6, 4)
        put('n', 7, 3, 9)
        if (level == 5) put('n', 7, 7, 9)
        // Under the roof.
        for (x in listOf(4, 11)) for (z in listOf(5, 12)) put('n', x, if (look == NORDIC) 11 else 12, z)
    }

    /** So many [rows] of them, one on the other, from [floor] up. Nothing that is whole comes above one, or it could not be opened. */
    private fun chests(floor: Int, rows: Int) {
        for (y in floor until floor + rows) for (z in NEAR) {
            for (x in LOOK_RIGHT) put('4', x, y, z).also { put('5', x, y, z + 1) }
            for (x in LOOK_LEFT) put('6', x, y, z).also { put('7', x, y, z + 1) }
        }
    }
}
