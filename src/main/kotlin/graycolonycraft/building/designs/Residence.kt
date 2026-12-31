package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint

/**
 * A cottage, then with a porch, then with an upper floor, then with stone, a chimney and flower boxes, then with a second upper floor. It has one
 * bed for each level.
 * Those that stand from before have two for each: every place of these has a bed, or furniture that such a bed counts for (1, 2 and 3 in the
 * drawing) and that is the same up to the last level or gives way to a planned bed.
 */
val RESIDENCE_LEVELS: List<Blueprint> = levels(
    "residence", "Residence", core = 'C',
    listOf(
        ".C.s... ccccccc cpppppc cpppppc cpppppc cpppppc ccccccc",
        "....... lwwDwwl wx..>zw w.....w wb...2w w....3w lwwwwwl",
        "....... lgw.wgl w.....w g.....g w.....w w..t..w lwgwgwl",
        "....... ^^^^^^^ w.....w w.....w w.....w w.....w vvvvvvv",
        "....... ....... ^^^^^^^ g.....g g.....g vvvvvvv .......",
        "....... ....... ....... ^^^^^^^ vvvvvvv ....... .......",
    ),
    listOf(
        "fC.seef ccccccc cpppppc cpppppc cpppppc cpppppc ccccccc",
        "f.....f lwwDwwl wxrr>zw w.rrr.w wb1.1bw w.3.3.w lwwwwwl",
        "fn...nf lgw.wgl w.....w g.....g w.....w w..t..w lwgwgwl",
        "SSSSSSS ^^^^^^^ w.....w w.....w w.....w w.....w vvvvvvv",
        "....... ....... ^^^^^^^ g.....g g.....g vvvvvvv .......",
        "....... ....... ....... ^^^^^^^ vvvvvvv ....... .......",
    ),
    listOf(
        "fC.seef ccccccc cpppppc cpppppc cpppppc cpppppc ccccccc",
        "f.....f lwwDwwl wxrr>zw w.rrr.w wb1.1bw w.3h3.w lwwwwwl",
        "fn...nf lgw.wgl wu...nw g.....g w.....w w..h..w lwgwgwl",
        "SSSSSSS ppppppp ppppppp ppppppp ppppppp ppphppp ppppppp",
        "....... lwwwwwl wu.r^zw w.rrr.w wb...2w w....3w lwwwwwl",
        "....... lgwgwgl w.....w g.....g w.....w w..t..w lwgwgwl",
        "....... ^^^^^^^ w.....w w.....w w.....w w.....w vvvvvvv",
        "....... ....... ^^^^^^^ g.....g g.....g vvvvvvv .......",
        "....... ....... ....... ^^^^^^^ vvvvvvv ....... .......",
    ),
    listOf(
        "fC.seef ###c### #ppppp# #ppppp# #ppppp# #ppppp# #######",
        "f.....f lwwDwwl wxrr>zw w.rrr.w wb1.1bw w.3h3.w lwwwwwl",
        "fn...nf lgw.wgl wu...nw g.....g w.....w w..h..w lwgwgwl",
        "SSSSSSS ppppppp ppppppp ppppppp ppppppp ppphppp ppppppp",
        "eee.eee lwwwwwl wurrriw w.rrr.w wb1.1bw w.3.3.w lwwwwwl",
        "....... lggwggl wu...kw g.....g g.....g w..t..w lwgwgwl",
        "....... ^^^^^^^ w....kw w.....w w.....w w.....w vvvvvvv",
        "....... ....... ^^^^^k^ g..n..g g.....g vvvvvvv .......",
        "....... ....... .....k. ^^^^^^^ vvvvvvv ....... .......",
        "....... ....... .....k. ....... ....... ....... .......",
        "....... ....... .....K. ....... ....... ....... .......",
    ),
    listOf(
        "fC.seef ###c### #ppppp# #ppppp# #ppppp# #ppppp# #######",
        "f.....f lwwDwwl wxrr>zw w.rrr.w wb1.1bw w.3h3.w lwwwwwl",
        "fn...nf lgw.wgl wu...nw g.....g w.....w w..h..w lwgwgwl",
        "SSSSSSS ppppppp ppppppp ppppppp ppppppp ppphppp ppppppp",
        "eee.eee lwwwwwl wurrriw w.rrr.w wb1.1bw w.3h3.w lwwwwwl",
        "....... lggwggl wu...kw g.....g g.....g w..h..w lwgwgwl",
        ".SS.SS. ppppppp pppppkp ppppppp ppppppp ppphppp ppppppp",
        ".ee.ee. lwwwwwl wu..zkw wrrr..w wb.r..w w....xw lwwwwwl",
        "....... lggwggl w....kw g.....g g.....g w....Nw lwgwgwl",
        "....... ^^^^^^^ w....kw w.....w w.....w w.....w vvvvvvv",
        "....... ....... ^^^^^k^ g..n..g g.....g vvvvvvv .......",
        "....... ....... .....k. ^^^^^^^ vvvvvvv ....... .......",
        "....... ....... .....k. ....... ....... ....... .......",
        "....... ....... .....K. ....... ....... ....... .......",
    ),
)
