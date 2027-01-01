package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Cell

/** The lectern in the hall, which is read from the left end of it. */
val SCHOOL_LECTERN: Cell = Cell(2, 1, 3)

/** Where the teacher stands: behind the [SCHOOL_LECTERN], with a view of the whole hall. */
val SCHOOL_TEACHER: Cell = Cell(1, 1, 3)

/** A chair, and the free cell beside it where the pupil of this chair stands. */
class SchoolSeat(val chair: Cell, val place: Cell)

/**
 * The seats, in the order in which the levels bring them, two with each: six in the hall, then four in the upper room. Each chair has a desk before it
 * and looks to the side of the teacher.
 */
val SCHOOL_SEATS: List<SchoolSeat> =
    // In the hall they are along the walls, with the way between them.
    listOf(5, 7, 9).flatMap { x -> listOf(SchoolSeat(Cell(x, 1, 2), Cell(x, 1, 3)), SchoolSeat(Cell(x, 1, 5), Cell(x, 1, 4))) } +
        // In the upper room they are in the middle, with a way on both sides.
        listOf(5, 3).flatMap { x -> listOf(SchoolSeat(Cell(x, 4, 3), Cell(x, 4, 2)), SchoolSeat(Cell(x, 4, 4), Cell(x, 4, 5))) }

/** Those that a School of this [level] has. */
fun schoolSeats(level: Int): List<SchoolSeat> = SCHOOL_SEATS.take(2 * level)

/** A hall that gets longer up to level 3, with the teacher at its left end. At level 4 it gets an upper room, at level 5 a turret with a flag. */
val SCHOOL_LEVELS: List<Blueprint> = listOf(
    levels(
        "school", "School", core = 'C',
        listOf(
            "..Cs....... ccccccc.... cpppppc.... cpppppc.... cpppppc.... cpppppc.... ccccccc....",
            "........... lwlDlwl.... w...z<w.... w.8...w.... w.....w.... w...z<w.... lwlwlwl....",
            "........... l|l.l|l.... w...T.w.... w.....|.... w.....|.... w.t...w.... lwl|l|l....",
            "........... ^^^^^^^.... w.....w.... w.....w.... w.....w.... w.....w.... vvvvvvv....",
            "........... ........... ^^^^^^^.... w.....w.... w.....w.... vvvvvvv.... ...........",
            "........... ........... ........... ^^^^^^^.... vvvvvvv.... ........... ...........",
        ),
        listOf(
            "..Cs.e..... ccccccccc.. cpppppppc.. cpppppppc.. cpppppppc.. cpppppppc.. ccccccccc..",
            "........... lwlDlwlwl.. wA..z<z<w.. w.8.....w.. w.......w.. w...z<z<w.. lwlwlwlwl..",
            "..n.n...... l|l.l|l|l.. w...T.T.w.. w.......|.. w.......|.. w.t.....w.. lwl|l|l|l..",
            "..PPP...... ^^^^^^^^^.. w.......w.. w.......w.. w.......w.. w.......w.. vvvvvvvvv..",
            "........... ........... ^^^^^^^^^.. w.......w.. w.......w.. vvvvvvvvv.. ...........",
            "........... ........... ........... ^^^^^^^^^.. vvvvvvvvv.. ........... ...........",
        ),
        listOf(
            "..Cs.e.e.e. ccccccccccc cpppppppppc cpppppppppc cpppppppppc cpppppppppc ccccccccccc",
            "........... lwlDlwlwlwl wAu.z<z<z<w w.8.rrrrrrw w...rrrrrrw w.uXz<z<z<w lwlwlwlwlwl",
            "..n.n...... l|l.l|l|l|l w...T.T.T.w w.........| w.........| w.t.....t.w lwl|l|l|l|l",
            "..PPP...... ^^^^^^^^^^^ w.........w w.........w w.........w w.........w vvvvvvvvvvv",
            "........... ........... ^^^^^^^^^^^ w......n..w w.........w vvvvvvvvvvv ...........",
            "........... ........... ........... ^^^^^^^^^^^ vvvvvvvvvvv ........... ...........",
        ),
        listOf(
            "..Cs.eeeee. ###c####### #ppppppppp# #pppppppppk #pppppppppk #ppppppppp# ###########",
            "........... l#lDl#l#l#l #Au.z<z<z<# #.8.rrrrrrk #...rrrrrrk #huXz<z<z<# l#l#l#l#l#l",
            "..n.n...... l|l.l|l|l|l w...T.T.T.w w.........k w.........k wht.....t.w lwl|l|l|l|l",
            "..PPP...... PPPPPPP^^^^ PpppppP...w PpppppP...k PpppppP...k PhppppP...w PPPPPPPvvvv",
            "........... lwlwlwl.... w.....w^^^^ w...z<un..k w...z<u...k w.....wvvvv lwlwlwl....",
            "........... l|l|l|l.... w.....w.... |.....w^^^k |.....wvvvk w.....w.... lwl|l|l....",
            "........... ^^^^^^^.... w.....w.... w.....w...k w.....w...k w.....w.... vvvvvvv....",
            "........... ........... ^^^^^^^.... w..n..w...k w.....w...k vvvvvvv.... ...........",
            "........... ........... ........... ^^^^^^^.... vvvvvvv.... ........... ...........",
        ),
        listOf(
            "..Cseeeeeee ###c####### #ppppppppp# #pppppppppk #pppppppppk #ppppppppp# ###########",
            "........... l#lDl#l#l#l #Xu.z<z<z<# #.8.rrrrrrk #...rrrrrrk #huXz<z<z<# l#l#l#l#l#l",
            "..n.n...... l|l.l|l|l|l w.u.T.T.T.w w.........k w.........k wht.....t.w lwl|l|l|l|l",
            "SSPPPSS.... PPPPPPP^^^^ PpppppP...w PpppppP...k PpppppP...k PhppppP...w PPPPPPPvvvv",
            "ee.N.ee.... lwlwlwl.... w.rrrrw^^^^ w.z<z<un..k w.z<z<u...k w.rrrrwvvvv lwlwlwl....",
            "........... l|l|l|l.... w.....w.... |.....w^^^k |.....wvvvk w.....w.... lwl|l|l....",
            "........... ^^^^^^^.... w.....w.... w.....w...k w.....w...k w.....w.... vvvvvvv....",
            "........... ........... ^^^^^^^.... w..n..w...k w.....w...k vvvvvvv.... ...........",
            "........... ........... ........... ^^^^^^^.... vvvvvvv.... ........... ...........",
            "........... ........... ........... ..PPP...... ..PPP...... ........... ...........",
            "........... ........... ........... ..l|l...... ..l|l...... ........... ...........",
            "........... ........... ........... ..<P>...... ..<P>...... ........... ...........",
            "........... ........... ........... ...fRR..... ........... ........... ...........",
            "........... ........... ........... ...fRR..... ........... ........... ...........",
        ),
        style = Blueprint.STYLE,
    ),
    levels(
        "school", "School", core = 'C',
        listOf(
            "..Cs....... ccccccc.... cpppppc.... cpppppc.... cpppppc.... cpppppc.... ccccccc....",
            "........... lclDlcl.... c...z<c.... c.8...c.... c.....c.... c...z<c.... lclclcl....",
            "........... l|l.l|l.... w...T.w.... w.....|.... w.....|.... w.t...w.... lwl|l|l....",
            "........... ^^^^^^^.... w.....w.... w.....w.... w.....w.... w.....w.... vvvvvvv....",
            "........... ........... ^^^^^^^.... w.....w.... w.....w.... vvvvvvv.... ...........",
            "........... ........... ........... ^^^^^^^.... vvvvvvv.... ........... ...........",
        ),
        listOf(
            "..Cs.e..... ccccccccc.. cpppppppc.. cpppppppc.. cpppppppc.. cpppppppc.. ccccccccc..",
            "........... lclDlclcl.. cA..z<z<c.. c.8.....c.. c.......c.. c...z<z<c.. lclclclcl..",
            "..n.n...... l|l.l|l|l.. w...T.T.w.. w.......|.. w.......|.. w.t.....w.. lwl|l|l|l..",
            "..---...... ^^^^^^^^^.. w.......w.. w.......w.. w.......w.. w.......w.. vvvvvvvvv..",
            "........... ........... ^^^^^^^^^.. w.......w.. w.......w.. vvvvvvvvv.. ...........",
            "........... ........... ........... ^^^^^^^^^.. vvvvvvvvv.. ........... ...........",
        ),
        listOf(
            "..Cs.e.e.e. ccccccccccc cpppppppppc cpppppppppc cpppppppppc cpppppppppc ccccccccccc",
            "........... lclDlclclcl cAu.z<z<z<c c.8.rrrrrrc c...rrrrrrc c.uXz<z<z<c lclclclclcl",
            "..n.n...... l|l.l|l|l|l w...T.T.T.w w.........| w.........| w.t.....t.w lwl|l|l|l|l",
            "..---...... PPPPPPP^^^^ w.....w...w w.....w...w w.....w...w w.....w...w PPPPPPPvvvv",
            "........... ^^^^^^^.... w.....w^^^^ w.....wn..w w.....w...w w.....wvvvv vvvvvvv....",
            "........... ........... PPPPPPP.... w.....w^^^^ w.....wvvvv PPPPPPP.... ...........",
            "........... ........... ^^^^^^^.... |.....|.... |.....|.... vvvvvvv.... ...........",
            "........... ........... ........... ^^^^^^^.... vvvvvvv.... ........... ...........",
        ),
        listOf(
            "..Cs.eeeee. ###c####### #ppppppppp# #pppppppppk #pppppppppk #ppppppppp# ###########",
            "........... l#lDl#l#l#l #Au.z<z<z<# #.8.rrrrrrk #...rrrrrrk #huXz<z<z<# l#l#l#l#l#l",
            "..n.n...... l|l.l|l|l|l w...T.T.T.w w.........k w.........k wht.....t.w lwl|l|l|l|l",
            "..---...... -------^^^^ /ppppp/...w /ppppp/...k /ppppp/...k /hpppp/...w -------vvvv",
            "........... lwlwlwl.... w.....w^^^^ w...z<un..k w...z<u...k w.....wvvvv lwlwlwl....",
            "........... l|l|l|l.... w.....w.... |.....w^^^k |.....wvvvk w.....w.... lwl|l|l....",
            "........... PPPPPPP.... w.....w.... w.....w...k w.....w...k w.....w.... PPPPPPP....",
            "........... ^^^^^^^.... w.....w.... w.....w...k w.....w...k w.....w.... vvvvvvv....",
            "........... ........... PPPPPPP.... w.....w.... w.....w.... PPPPPPP.... ...........",
            "........... ........... ^^^^^^^.... |..n..|.... |.....|.... vvvvvvv.... ...........",
            "........... ........... ........... ^^^^^^^.... vvvvvvv.... ........... ...........",
        ),
        listOf(
            "..Cseeeeeee ###c####### #ppppppppp# #pppppppppk #pppppppppk #ppppppppp# ###########",
            "........... l#lDl#l#l#l #Xu.z<z<z<# #.8.rrrrrrk #...rrrrrrk #huXz<z<z<# l#l#l#l#l#l",
            "..n.n...... l|l.l|l|l|l w.u.T.T.T.w w.........k w.........k wht.....t.w lwl|l|l|l|l",
            "SS---SS.... -------^^^^ /ppppp/...w /ppppp/...k /ppppp/...k /hpppp/...w -------vvvv",
            "ee.N.ee.... lwlwlwl.... w.rrrrw^^^^ w.z<z<un..k w.z<z<u...k w.rrrrwvvvv lwlwlwl....",
            "........... l|l|l|l.... w.....w.... |.....w^^^k |.....wvvvk w.....w.... lwl|l|l....",
            "........... PPPPPPP.... w.....w.... w.....w...k w.....w...k w.....w.... PPPPPPP....",
            "........... ^^^^^^^.... w.....w.... w.....w...k w.....w...k w.....w.... vvvvvvv....",
            "........... ........... PPPPPPP.... w.....w.... w.....w.... PPPPPPP.... ...........",
            "........... ........... ^^^^^^^.... |..n..|.... |.....|.... vvvvvvv.... ...........",
            "........... ........... ........... ^^^^^^^.... vvvvvvv.... ........... ...........",
            "........... ........... ........... ..PPP...... ..PPP...... ........... ...........",
            "........... ........... ........... ..l|l...... ..l|l...... ........... ...........",
            "........... ........... ........... ..<P>...... ..<P>...... ........... ...........",
            "........... ........... ........... ...fRR..... ........... ........... ...........",
            "........... ........... ........... ...fRR..... ........... ........... ...........",
        ),
        style = MEDIEVAL,
    ),
    levels(
        "school", "School", core = 'C',
        listOf(
            "..Cs....... ccccccc.... cpppppc.... cpppppc.... cpppppc.... cpppppc.... ccccccc....",
            "........... l-lDl-l.... /...z</.... /.8.../.... /...../.... /...z</.... l-l-l-l....",
            "........... l|l.l|l.... /...T./.... /.....|.... /.....|.... /.t.../.... l-l|l|l....",
            "........... S_____S.... P=====P.... w.....w.... w.....w.... P=====P.... S_____S....",
            "........... ........... ........... -------.... -------.... ........... ...........",
            "........... ........... ........... >.....<.... >.....<.... ........... ...........",
        ),
        listOf(
            "..Cs.e..... ccccccccc.. cpppppppc.. cpppppppc.. cpppppppc.. cpppppppc.. ccccccccc..",
            "........... l-lDl-l-l.. /A..z<z</.. /.8...../.. /......./.. /...z<z</.. l-l-l-l-l..",
            "..n.n...... l|l.l|l|l.. /...T.T./.. /.......|.. /.......|.. /.t...../.. l-l|l|l|l..",
            "..zzz...... S_______S.. P=======P.. w.......w.. w.......w.. P=======P.. S_______S..",
            "........... ........... ........... ---------.. ---------.. ........... ...........",
            "........... ........... ........... >.......<.. >.......<.. ........... ...........",
        ),
        listOf(
            "..Cs.e.e.e. ccccccccccc cpppppppppc cpppppppppc cpppppppppc cpppppppppc ccccccccccc",
            "........... l-lDl-l-l-l /Au.z<z<z</ /.8.rrrrrr/ /...rrrrrr/ /.uXz<z<z</ l-l-l-l-l-l",
            "..n.n...... l|l.l|l|l|l /...T.T.T./ /.........| /.........| /.t.....t./ l-l|l|l|l|l",
            "..zzz...... S_________S P=========P w......n..w w.........w P=========P S_________S",
            "........... ........... ........... ----------- ----------- ........... ...........",
            "........... ........... ........... >.........< >.........< ........... ...........",
        ),
        listOf(
            "..Cs.eeeee. ###c####### #ppppppppp# #pppppppppk #pppppppppk #ppppppppp# ###########",
            "........... l-lDl-l-l-l /Au.z<z<z</ /.8.rrrrrrk /...rrrrrrk /huXz<z<z</ l-l-l-l-l-l",
            "..n.n...... l|l.l|l|l|l /...T.T.T./ /.........k /.........k /ht.....t./ l-l|l|l|l|l",
            "..zzz...... -------___S /ppppp/===P /ppppp/n..k /ppppp/...k /hpppp/===P -------___S",
            "........... l-l-l-l.... /...../.... w...z<u---k w...z<u---k /...../.... l-l-l-l....",
            "........... l|l|l|l.... /...../.... |...../...k |...../...k /...../.... l-l|l|l....",
            "........... S_____S.... P=====P.... w..n..w...k w.....w...k P=====P.... S_____S....",
            "........... ........... ........... -------...k -------...k ........... ...........",
            "........... ........... ........... >.....<.... >.....<.... ........... ...........",
        ),
        listOf(
            "..Cseeeeeee ###c####### #ppppppppp# #pppppppppk #pppppppppk #ppppppppp# ###########",
            "........... l-lDl-l-l-l /Xu.z<z<z</ /.8.rrrrrrk /...rrrrrrk /huXz<z<z</ l-l-l-l-l-l",
            "..n.n...... l|l.l|l|l|l /.u.T.T.T./ /.........k /.........k /ht.....t./ l-l|l|l|l|l",
            "SSzzzSS.... -------___S /ppppp/===P /ppppp/n..k /ppppp/...k /hpppp/===P -------___S",
            "ee.N.ee.... l-l-l-l.... /.rrrr/.... w.z<z<u---k w.z<z<u---k /.rrrr/.... l-l-l-l....",
            "........... l|l|l|l.... /...../.... |...../...k |...../...k /...../.... l-l|l|l....",
            "........... S_____S.... P=====P.... w..n..w...k w.....w...k P=====P.... S_____S....",
            "........... ........... ........... -------...k -------...k ........... ...........",
            "........... ........... ........... >.PPP.<.... >.PPP.<.... ........... ...........",
            "........... ........... ........... ..l|l...... ..l|l...... ........... ...........",
            "........... ........... ........... ..S-S...... ..S-S...... ........... ...........",
            "........... ........... ........... ...fRR..... ........... ........... ...........",
            "........... ........... ........... ...fRR..... ........... ........... ...........",
        ),
        style = NORDIC,
    ),
).flatten()
