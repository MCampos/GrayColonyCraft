package graycolonycraft.building

import graycolonycraft.colony.BlockPosition
import graycolonycraft.skill.Act
import graycolonycraft.skill.ToolLimit
import org.bukkit.entity.LivingEntity
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin
import java.util.logging.Level

/** Who does the steps of one job. The job places the block itself, once the builder is there. */
interface Builder {
    /** About how many ticks it is on its way for each step. They come on top of [STEP_TICKS]. */
    val ticksOnTheWay: Int

    /** What the owner should know about it at the start. Empty, or a sentence with a space before it. */
    val remark: String

    /** What it does instead of work, as in "sleeps". Then it is not asked to go anywhere. */
    val calledAway: String? get() = null

    /** It stands still for a moment, see [Person.isHeld]. Then the job does nothing and counts nothing. */
    val isHeld: Boolean get() = false

    /** It is still on its way, however long that takes, and will answer. Then the job does not ask again. */
    val isOnItsWay: Boolean get() = false

    /** How fast it works, see [Person.speed]. */
    val speed: Double get() = 1.0

    /** How fast it takes blocks away. */
    val diggingSpeed: Double get() = speed

    /** What it carries, and out of which the steps are paid. Null: it carries nothing, and each one is paid out of the chest when it is done. */
    val hands: Hands? get() = null

    /**
     * Goes to where [place] can be reached, then calls [answer] on the server thread, at once or later: true when it is
     * there, false when it cannot get there. A builder that does not answer is asked again after a while.
     * The job asks for one place at a time; a new request takes the place of an open one.
     */
    fun goTo(place: BlockPosition, answer: (Boolean) -> Unit)

    /** The same for the [chest] in [building], which is loaded. */
    fun goToChest(chest: BlockPosition, building: Building, answer: (Boolean) -> Unit) = answer(true)

    /** [tool] is seen in its hand from now on; null: nothing. */
    fun hold(tool: ItemStack?) = Unit

    /** Which tools it may use. */
    val toolLimit: ToolLimit get() = ToolLimit.NONE

    /** How many times as long a tool lasts in its hands. */
    val toolsLast: Double get() = 1.0

    /**
     * [being] stands where the next block comes, and has not gone for a while. When that is another builder, who may be waiting for this one in the same way,
     * he is put beside the building. False: it is somebody else, or there is no place.
     */
    fun putsAside(being: LivingEntity): Boolean = false

    /** It has done [act], and learns by that. Only for what is really done, see [Act]. */
    fun learns(act: Act) = Unit

    /** The job has ended, or its world is gone. Answers after this are ignored. */
    fun release()
}

/** Lets go of a worker with [release]. When that fails it is logged: what he and the others have in their hands is dealt with all the same. */
internal fun letGo(plugin: Plugin, release: () -> Unit) {
    try {
        release()
    } catch (e: Exception) {
        plugin.logger.log(Level.WARNING, "A worker could not be released", e)
    }
}

/** The colony has nobody who can build, because somebody has died. The building waits; the job asks for another builder each time. */
object NobodyBuilds : Builder {
    override val ticksOnTheWay get() = 0
    override val remark get() = " Work starts when somebody in the colony is free to build."
    override val calledAway get() = "is missing, because nobody in the colony is free for this work"

    override fun goTo(place: BlockPosition, answer: (Boolean) -> Unit) = answer(false)

    override fun goToChest(chest: BlockPosition, building: Building, answer: (Boolean) -> Unit) = answer(false)

    override fun release() = Unit
}

/** Nobody is seen, and the blocks go up all the same: for a server without NPCs. */
object InstantBuilder : Builder {
    override val ticksOnTheWay get() = 0
    override val remark get() = " Nobody is seen building it, because the plugin Citizens is not running here."

    override fun goTo(place: BlockPosition, answer: (Boolean) -> Unit) = answer(true)

    override fun release() = Unit
}
