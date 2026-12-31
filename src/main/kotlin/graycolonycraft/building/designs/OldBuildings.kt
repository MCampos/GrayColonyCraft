package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Blueprints

// The buildings that were there before this package. Their first level stands in worlds and is not drawn again here.

/** It gets a porch, then an upper floor that reaches over it, then stone and a chimney, then a drawing room with a balcony. */
val BUILDERS_HUT_LEVELS: List<Blueprint> = levelsAfter(
    Blueprints.BUILDERS_HUT, core = 'C',
    listOf(
        "fCs.f ccccc cpppc cpppc ccccc",
        "f...f lwDwl wzrxw wzraw lwwwl",
        "f..nf lw.wl g...g w.t.w lwwwl",
        "<ppp> <ppp> <ppp> <ppp> <ppp>",
        ".<p>. .<p>. .<p>. .<p>. .<p>.",
    ),
    listOf(
        "fCs.f ccccc cpppc cpppc ccccc",
        "f...f lwDwl wzrxw whraw lwwwl",
        "f..nf lw.wl g...g wht.w lwwwl",
        "lpppl ppppp ppppp phppp lpppl",
        "lwgwl wuzuw gr^rg w.r.w lwwwl",
        "lwgwl w...w g...g w.t.w lwgwl",
        "<www> <...> <...> <...> <www>",
        ".<p>. .<p>. .<p>. .<p>. .<p>.",
    ),
    listOf(
        "fCs.f ##c## #ppp# #ppp# #####",
        "f...f lwDwl wzrxw whraw lwwwl",
        "fn.nf lw.wl g...g wht.w lwwwl",
        "lpppl ppppp ppppp phppp lpppl",
        "lgggl wuzuw gr^rg w.riw lwwwl",
        "lgggl w...w g...g w.tkw lwgwl",
        "<www> <...> <...> <..k> <www>",
        ".<p>. .<p>. .<p>. .<pk. .<p>.",
        "..... ..... ..... ...k. .....",
        "..... ..... ..... ...K. .....",
    ),
    listOf(
        "fCs.f ##c## #ppp# #ppp# #####",
        "f...f lwDwl wzrxw whraw lwwwl",
        "fn.nf lw.wl g...g wht.w lwwwl",
        "lpppl ppppp ppppp phppp lpppl",
        "lgggl wuzuw gr^rg whriw lwwwl",
        "lgggl w...w g...g whtkw lwgwl",
        "lpppl ppppp ppppp phpkp lpppl",
        "lfffl lwDwl wa.zw w..kw lwwwl",
        "l...l lw.wl g..Ng w..kw lwgwl",
        "<www> <...> <...> <..k> <www>",
        ".<p>. .<p>. .<p>. .<pk. .<p>.",
        "..... ..... ..... ...k. .....",
        "..... ..... ..... ...K. .....",
    ),
)

private const val HALL_WALL = "lwwlwlwwl w.......w w.......w w.......w w.......w lwwlwlwwl"
private const val HALL_ROOF_4 = "......... <wwwwwww> <.......> <.......> <.......> <.......> <wwwwwww>"
private const val HALL_ROOF_5 = "......... .<wwgww>. .<.....>. .<.....>. .<.....>. .<.....>. .<wwgww>."
private const val HALL_ROOF_6 = "......... ..<www>.. ..<...>.. ..<...>.. ..<.n.>.. ..<...>.. ..<www>.."
private const val HALL_TOWER = "......... ...l.l... ......... ...l.l... ......... ......... ........."
private const val HALL_TOWER_LAMP = "......... ...l.l... ....n.... ...l.l... ......... ......... ........."
private const val HALL_TOWER_ROOF = "......... ...<p>... ...<p>... ...<p>... ......... ......... ........."

/** The hall itself stays as it is. It is furnished, then it gets a tower on its roof, then stone, a chimney and a flag, then an upper hall. */
val TOWN_HALL_LEVELS: List<Blueprint> = levelsAfter(
    Blueprints.TOWN_HALL, core = 'L',
    listOf(
        "feLssseef ccccccccc cpppppppc cpppppppc cpppppppc cpppppppc ccccccccc",
        "f.......f lwwlDlwwl w...r...w w>z<r>z<w w>z<r>z<w wzz.r.zzw lwwlwlwwl",
        "N..t.t..N lggl.lggl w.......w g.......g g.......g w.t...t.w lwwlwlwwl",
        "......... $HALL_WALL",
        HALL_ROOF_4,
        HALL_ROOF_5,
        HALL_ROOF_6,
        "......... ...<p>... ...<p>... ...<p>... ...<p>... ...<p>... ...<p>...",
    ),
    listOf(
        "feLssseef ccccccccc cpppppppc cpppppppc cpppppppc cpppppppc ccccccccc",
        "f.......f lwwlDlwwl w...r...w w>z<r>z<w w>z<r>z<w wuu.r.uuw lwwlwlwwl",
        "N..t.t..N lggl.lggl g.......g g.......g g.......g g.t...t.g lwwlwlwwl",
        "..SSSSS.. $HALL_WALL",
        HALL_ROOF_4,
        HALL_ROOF_5,
        HALL_ROOF_6,
        "......... ...lwl... ...wpw... ...lwl... ...<p>... ...<p>... ...<p>...",
        HALL_TOWER,
        HALL_TOWER_LAMP,
        HALL_TOWER_ROOF,
    ),
    listOf(
        "feLssseef ####c#### #ppppppp# #ppppppp# #ppppppp# #ppppppp# #########",
        "f.......f lwwlDlwwl wurrrrruw w>z<r>z<w w>z<r>z<w wuu.r..iw lwwlwlwwl",
        "N..t.t..N lggl.lggl g.......g g.......g g.......g g.t...tkg lwwlwlwwl",
        "..SSSSS.. lgglwlggl w.......w g.......g g.......g w......kw lwwlwlwwl",
        "......... <wwwwwww> <.......> <.......> <.......> <......k> <wwwwwww>",
        "......... .<wgggw>. .<.....>. .<.....>. .<.....>. .<.....k. .<wwgww>.",
        "......... ..<www>.. ..<...>.. ..<...>.. ..<.n.>.. ..<...>k. ..<www>..",
        "......... ...lgl... ...gpg... ...lgl... ...<p>... ...<p>.k. ...<p>...",
        "......... ...l.l... ......... ...l.l... ......... .......K. .........",
        HALL_TOWER_LAMP,
        HALL_TOWER_ROOF,
        "......... ......... ....f.... ......... ......... ......... .........",
        "......... ......... ....fRRR. ......... ......... ......... .........",
        "......... ......... ....fRRR. ......... ......... ......... .........",
    ),
    listOf(
        "feLssseef ####c#### #ppppppp# #ppppppp# #ppppppp# #ppppppp# #########",
        "f.......f lwwlDlwwl wurrrrruw w>z<r>z<w w>z<r>z<w wuu.r.hiw lwwlwlwwl",
        "N..t.t..N lggl.lggl g.......g g.......g g.......g g.t.t.hkg lwwlwlwwl",
        "......... lgglwlggl w.......w g.......g g.......g w.....hkw lwwlwlwwl",
        "..zzzzz.. PPPPPPPPP PpppppppP PpppppppP PpppppppP PppppphkP PPPPPPPPP",
        "..fffff.. lwwlDlwwl wu..r..uw wu>zzz<uw w.>zzz<.w wA.....kw lwwlwlwwl",
        "..N...N.. lggl.lggl g.......g g.......g g.......g gt.....kg lgwlwlwgl",
        "......... <wwwwwww> <.......> <.......> <.......> <......k> <wwwwwww>",
        "......... .<wgggw>. .<.....>. .<.....>. .<.....>. .<.....k. .<wwgww>.",
        "......... ..<www>.. ..<...>.. ..<...>.. ..<.n.>.. ..<...>k. ..<www>..",
        "......... ...lgl... ...gpg... ...lgl... ...<p>... ...<p>.k. ...<p>...",
        "......... ...l.l... ......... ...l.l... ......... .......K. .........",
        "......... ...l.l... ....n.... ...l.l... ......... ......... .........",
        "......... ...<p>... ...<p>... ...<p>... ......... ......... .........",
        "......... ......... ....f.... ......... ......... ......... .........",
        "......... ......... ....fRRR. ......... ......... ......... .........",
        "......... ......... ....fRRR. ......... ......... ......... .........",
    ),
)

/** It gets a porch with firewood, then an upper floor with a balcony, then stone and a chimney, then a second upper floor. */
val LUMBERJACKS_HUT_LEVELS: List<Blueprint> = levelsAfter(
    Blueprints.LUMBERJACKS_HUT, core = 'C',
    listOf(
        "fC.sllf ccccccc cpppppc cpppppc cpppppc ccccccc",
        "f....lf lllDlll l>z...l l.rrr.l lz..xal lllllll",
        "f.....f lgl.lgl l.....l g.....g l..t..l lglllgl",
        "<.....> <lllll> <.....> <.....> <.....> <lllll>",
        ".<.n.>. .<lgl>. .<...>. .<...>. .<...>. .<lgl>.",
        "..<p>.. ..<p>.. ..<p>.. ..<p>.. ..<p>.. ..<p>..",
    ),
    listOf(
        "fC.sllf ccccccc cpppppc cpppppc cpppppc ccccccc",
        "f....lf lllDlll l>z..ul l.rrr.l lh..xal lllllll",
        "f.....f lgl.lgl l.....l g.....g lh.t..l lglllgl",
        "ppppppp lllllll lpppppl lpppppl lhppppl lllllll",
        "fffffff lglDlgl lu..>zl l.rrr.l l.....l lllllll",
        "....... lgl.lgl l.....l g.....g l..t..l lglllgl",
        "<.....> <lllll> <.....> <.....> <.....> <lllll>",
        ".<.n.>. .<lgl>. .<...>. .<...>. .<...>. .<lgl>.",
        "..<p>.. ..<p>.. ..<p>.. ..<p>.. ..<p>.. ..<p>..",
    ),
    listOf(
        "fC.sllf ###c### #ppppp# #ppppp# #ppppp# #######",
        "f....lf lllDlll l>z..ul l.rrr.l lh..xal lllllll",
        "f.....f lgl.lgl l.....l g.....g lh.t..l lglllgl",
        "ppppppp lllllll lpppppl lpppppl lhppppl lllllll",
        "fffffff lglDlgl lu..>zl l.rrr.l l....il lllllll",
        "N.....N lgl.lgl g.....g g.....g l..t.kl lglllgl",
        "<.....> <lllll> <.....> <.....> <....k> <lllll>",
        ".<.n.>. .<lgl>. .<...>. .<...>. .<...k. .<lgl>.",
        "..<p>.. ..<p>.. ..<p>.. ..<p>.. ..<p>k. ..<p>..",
        "....... ....... ....... ....... .....K. .......",
    ),
    listOf(
        "fC.sllf ###c### #ppppp# #ppppp# #ppppp# #######",
        "f....lf lllDlll l>z..ul l.rrr.l lh..xal lllllll",
        "f.....f lgl.lgl l.....l g.....g lh.t..l lglllgl",
        "ppppppp lllllll lpppppl lpppppl lhppppl lllllll",
        "fffffff lglDlgl lu..>zl l.rrr.l lh...il lllllll",
        "N.....N lgl.lgl g.....g g.....g lh.t.kl lglllgl",
        "lllllll lpppppl lpppppl lpppppl lhpppkl lllllll",
        "lllllll lu...al l.rrr.l l.....l l..zJkl lllllll",
        "lglglgl l.....l g.....g g.....g l..N.kl lglllgl",
        "<lllll> <.....> <.....> <.....> <....k> <lllll>",
        ".<lgl>. .<...>. .<.n.>. .<...>. .<...k. .<lgl>.",
        "..<p>.. ..<p>.. ..<p>.. ..<p>.. ..<p>k. ..<p>..",
        "....... ....... ....... ....... .....K. .......",
    ),
)
