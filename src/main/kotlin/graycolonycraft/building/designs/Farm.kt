package graycolonycraft.building.designs

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Styles

private const val NONE = ".............."
private const val NONE_4 = "$NONE $NONE $NONE $NONE"
private const val SHED_ROOF = "zzzzz......... zzzzz......... zzzzz......... zzzzz........."

/**
 * A house on the left and a field on the right: earth one block above the ground, with water in it, a fence around it and a gate with a step.
 * The field has 7 by 5 blocks, from the second level on 7 by 7. The crops are the farmer's work: the cells above the earth stay empty. The
 * house gets a shed for the hay, then an upper floor and lamps, then stone and a chimney.
 * These are the farms that stood before [LARGE_FARM_LEVELS]. Nobody can order one any more, and level 4 is their last.
 */
val FARM_LEVELS: List<Blueprint> = levels(
    "farm", "Farm", core = 'B',
    listOf(
        "B.s..ffffGffff cccccfdddsdddf cpppcfdddddddf cpppcfdddddddf cccccfddd~dddf .....fdddddddf .o...fffffffff $NONE $NONE",
        "$NONE lwDwl......... w..xw......... w.>zw......... lwwwl......... $NONE_4",
        "$NONE lw.wl......... g...g......... w.t.w......... lwwwl......... $NONE_4",
        "$NONE ^^^^^......... w...w......... w...w......... vvvvv......... $NONE_4",
        "$NONE $NONE ^^^^^......... vvvvv......... $NONE $NONE_4",
    ),
    listOf(
        "B.s..ffffGffff cccccfdddsdddf cpppcfdddddddf cpppcfdddddddf cccccfddd~dddf " +
            ".....fdddddddf .o.yyfdddddddf ....yfdddddddf f...ffffffffff",
        "$NONE lwDwl......... wrrxw......... wzraw......... lwwwl......... $NONE $NONE $NONE f...f.........",
        "....n......... lw.wl......... g...g......... w.t.w......... lwwwl......... $SHED_ROOF",
        "SSSSS......... ^^^^^......... w...w......... w...w......... vvvvv......... $NONE_4",
        "$NONE $NONE ^^^^^......... vvvvv......... $NONE $NONE_4",
    ),
    listOf(
        "B.s..ffffGffff cccccfdddsdddf cpppcfdddddddf cpppcfdddddddf cccccfddd~dddf " +
            ".....fdddddddf .o.yyfdddddddf ...yyfdddddddf f...ffffffffff",
        ".............N lwDwl......... wrrxw......... whraw......... lwwwl......... $NONE ....y......... ...yy......... f...fN...f...N",
        "....n......... lw.wl......... g...g......... wht.w......... lwwwl......... " +
            "zzzzz......... zzzzz......... zzzzz......... zzzzz....j....",
        "SSSSS......... ppppp......... ppppp......... phppp......... ppppp......... $NONE_4",
        "$NONE lwgwl......... wr^zw......... w..uw......... lwwwl......... $NONE_4",
        "$NONE lwgwl......... g...g......... w.t.w......... lwgwl......... $NONE_4",
        "$NONE ^^^^^......... w...w......... w...w......... vvvvv......... $NONE_4",
        "$NONE $NONE ^^^^^......... vvvvv......... $NONE $NONE_4",
    ),
    listOf(
        "B.s.effffGffff ##c##fdddsdddf #ppp#fdddddddf #ppp#fdddddddf #####fddd~dddf " +
            ".....fdddddddf .o.yyfdddddddf ...yyfdddddddf f...ffffffffff",
        "........N.N..N lwDwl......... wrrxw......... whraw......... lwwwl......... $NONE ....y......... ...yy......... f...fN...f...N",
        "n...n......... lw.wl......... g...g......... wht.w......... lwwwl......... " +
            "zzzzz......... zzzzz......... zzzzz......... zzzzz....j....",
        "SSSSS......... ppppp......... ppppp......... phppp......... ppppp......... $NONE_4",
        "ee.ee......... lgggl......... wr^zw......... w..iw......... lwwwl......... $NONE_4",
        "$NONE lgggl......... g..ug......... w.tkw......... lwgwl......... $NONE_4",
        "$NONE ^^^^^......... w...w......... w..kw......... vvvvv......... $NONE_4",
        "$NONE $NONE ^^^^^......... vvvkv......... $NONE $NONE_4",
        "$NONE $NONE $NONE ...k.......... $NONE $NONE_4",
        "$NONE $NONE $NONE ...K.......... $NONE $NONE_4",
    ),
    style = Styles.SMALL,
)
