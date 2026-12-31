package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell
import graycolonycraft.building.Side

/** The name of the building. The database holds it: never change it. */
internal const val STATUS_BOARD = "status_board"

/**
 * A roofed wall with signs, for the middle of a village. In front of it are those about the colony, a row more with levels 3 and 4; behind it, from
 * level 2 on, one for each worker, a row more with each level. A sign and the wall that it hangs on are the same at every level, so that no upgrade
 * takes one down.
 */
private fun boards(style: String, ridge: String) = levels(
    STATUS_BOARD, "Status Board", core = 'E',
    listOf(
        "...E... lcccccl .......",
        "..WWW.. lwwwwwl .......",
        ".nWWWn. lwwwwwl .......",
        "^^^^^^^ lwwwwwl vvvvvvv",
        "....... $ridge .......",
    ),
    listOf(
        "...E... lcccccl .......",
        "..WWW.. lwwwwwl .VVVVV.",
        ".nWWWn. lwwwwwl nVVVVVn",
        "^^^^^^^ lwwwwwl vvvvvvv",
        "....... $ridge .......",
    ),
    listOf(
        "e..E..e lcccccl .......",
        "..WWW.. lwwwwwl .VVVVV.",
        "..WWW.. lwwwwwl .VVVVV.",
        ".nWWWn. lwwwwwl nVVVVVn",
        "^^^^^^^ lwwwwwl vvvvvvv",
        "....... $ridge .......",
    ),
    listOf(
        "e..E..e l#####l e.....e",
        "..WWW.. lwwwwwl .VVVVV.",
        "..WWW.. lwwwwwl .VVVVV.",
        "..WWW.. lwwwwwl .VVVVV.",
        ".nWWWn. lwwwwwl nVVVVVn",
        "^^^^^^^ lwwwwwl vvvvvvv",
        "....... $ridge .......",
    ),
    listOf(
        "e..E..e l#####l e.....e",
        "..WWW.. lwwwwwl .VVVVV.",
        "..WWW.. lwwwwwl .VVVVV.",
        "..WWW.. lwwwwwl .VVVVV.",
        "..WWW.. lwwwwwl .VVVVV.",
        "n.RRR.n lwwwwwl nVVVVVn",
        "^^^^^^^ lwwwwwl vvvvvvv",
        "....... $ridge .......",
    ),
    style = style,
)

val STATUS_BOARD_LEVELS: List<Blueprint> =
    boards(Blueprint.STYLE, "SSSSSSS") + boards(MEDIEVAL, "SPPPPPS") + boards(NORDIC, "S-----S")

/** The two rows of the first level come first, the upper one before the lower one, then what each higher level adds above them. */
private fun rowOf(cell: Cell) = if (cell.y <= 2) 2 - cell.y else cell.y - 1

/** The signs in the front, in the order in which they are filled: each row from left to right. No level gives one another place in it. */
internal fun frontSignsOf(design: Blueprint): List<Cell> = signsOf(design, Side.TOWARDS).sortedWith(compareBy(::rowOf, Cell::x))

/** The signs in the back, as somebody reads them who stands there. */
internal fun backSignsOf(design: Blueprint): List<Cell> = signsOf(design, Side.AWAY).sortedWith(compareBy(::rowOf, { -it.x }))

private fun signsOf(design: Blueprint, facing: Side) =
    design.parts.filterValues { it.block.endsWith("_wall_sign") && it.facing == facing }.keys
