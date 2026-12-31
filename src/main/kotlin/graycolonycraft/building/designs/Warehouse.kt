package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint

/**
 * An open shed with 4 chests, then a barn with 8, then one with an upper floor and 12, then with stone and 16, then with one floor more and 20. No
 * chest joins another.
 */
val WAREHOUSE_LEVELS: List<Blueprint> = levels(
    "warehouse", "Warehouse", core = 'B',
    listOf(
        "..Bsss... ccccccccc cpppppppc cpppppppc cpppppppc cpppppppc ccccccccc",
        "......... l.l...l.l ......... ....xz... ......... .X.X.X.X. lwwwlwwwl",
        "......... l.l...l.l ......... ......... ......... ..t...t.. lwwwlwwwl",
        "......... l.l...l.l ......... zzzzzzzzz zzzzzzzzz SSSSSSSSS SSSSSSSSS",
        "......... SSSSSSSSS SSSSSSSSS ......... ......... ......... .........",
    ),
    listOf(
        "..Bsss... ccccccccc cpppppppc cpppppppc cpppppppc cpppppppc ccccccccc",
        "......... lwl...lwl wX.....Xw wX.zxz.Xw w.......w wX.X.X.Xw lwwwlwwwl",
        "......... lgl...lgl w.......w g.......g g.......g w.t...t.w lwwwlwwwl",
        "......... lwlwwwlwl w.......w w.......w w.......w w.......w lwwwlwwwl",
        "......... sssssssss w.......w w.......w w.......w w.......w qqqqqqqqq",
        "......... ......... sssssssss g...n...g g.......g qqqqqqqqq .........",
        "......... ......... ......... sssssssss qqqqqqqqq ......... .........",
    ),
    listOf(
        "..Bsss... ccccccccc cpppppppc cpppppppc cpppppppc cpppppppc ccccccccc",
        "......... lwl...lwl wX.....Xw wX.zxz.Xw w.......w wX.XhX.Xw lwwwlwwwl",
        "......... lgl...lgl w.......w g.......g g.......g w.t.h.t.w lwwwlwwwl",
        "......... lwlwwwlwl w.......w w...n...w w.......w w...h...w lwwwlwwwl",
        "......... ppppppppp ppppppppp ppppppppp ppppppppp pppphpppp ppppppppp",
        "......... lwlwwwlwl wX.....Xw wX.>z<.Xw w.......w wu.....uw lwwwlwwwl",
        "......... lglggglgl w.......w g.......g g.......g w.t...t.w lgwwlwwgl",
        "......... sssssssss w.......w w.......w w.......w w.......w qqqqqqqqq",
        "......... ......... sssssssss g...n...g g.......g qqqqqqqqq .........",
        "......... ......... ......... sssssssss qqqqqqqqq ......... .........",
    ),
    listOf(
        "eeBssseee ######### #ppppppp# #ppppppp# #ppppppp# #ppppppp# #########",
        "......... #w#...#w# wX.rrr.Xw wX.zxz.Xw w.rrrrr.w wX.XhX.Xw #wwwlwww#",
        "..n...n.. #g#...#g# w.......w g.......g g.......g w.t.h.t.w #wwwlwww#",
        "..SSSSS.. #w#www#w# w.......w w...n...w w.......w w...h...w #wwwlwww#",
        "......... ppppppppp ppppppppp ppppppppp ppppppppp pppphpppp ppppppppp",
        "......... lwlwwwlwl wX.uuu.Xw wX.>z<.Xw w.rrrrr.w wX.X.X.Xw lwwwlwwwl",
        "......... lglggglgl g.......g g.......g g.......g g.t...t.g lgwwlwwgl",
        "......... sssssssss w.......w w.......w w.......w w.......w qqqqqqqqq",
        "......... ......... sssssssss g.n...n.g g.......g qqqqqqqqq .........",
        "......... ......... ......... ssswwwsss qqqwwwqqq ......... .........",
        "......... ......... ......... ...sss... ...qqq... ......... .........",
    ),
    listOf(
        "eeBssseee ######### #ppppppp# #ppppppp# #ppppppp# #ppppppp# #########",
        "......... #w#...#w# wX.rrr.Xw wX.zxz.Xw w.rrrrr.w wX.XhX.Xw #wwwlwww#",
        "..n...n.. #g#...#g# w.......w g.......g g.......g w.t.h.t.w #wwwlwww#",
        "..SSSSS.. #w#www#w# w.......w w...n...w w.......w w...h...w #wwwlwww#",
        "......... ppppppppp ppppppppp ppppppppp ppppppppp pppphpppp ppppppppp",
        "......... lwlwwwlwl wX.uuu.Xw wX.>z<.Xw w.rrrrr.w wX.XhX.Xw lwwwlwwwl",
        "......... lglggglgl g.......g g.......g g.......g g.t.h.t.g lgwwlwwgl",
        "......... ppppppppp ppppppppp ppppppppp ppppppppp pppphpppp ppppppppp",
        "......... lwlwwwlwl wX.....Xw w..>z<..w w.......w wX.....Xw lwwwlwwwl",
        "......... lglggglgl g.......g g.......g g.......g g.t...t.g lgwwlwwgl",
        "......... sssssssss w.......w w.......w w.......w w.......w qqqqqqqqq",
        "......... ......... sssssssss g.n...n.g g.......g qqqqqqqqq .........",
        "......... ......... ......... ssswwwsss qqqwwwqqq ......... .........",
        "......... ......... ......... ...sss... ...qqq... ......... .........",
    ),
)
