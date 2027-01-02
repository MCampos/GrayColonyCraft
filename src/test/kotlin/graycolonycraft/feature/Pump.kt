package graycolonycraft.feature

import graycolonycraft.building.Blueprint
import graycolonycraft.building.Building
import graycolonycraft.building.Job
import graycolonycraft.building.Part
import graycolonycraft.building.Piece
import graycolonycraft.building.Tool
import graycolonycraft.building.Workplace
import graycolonycraft.building.blockAt
import graycolonycraft.building.canStandAt
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colony
import graycolonycraft.placing.picture
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.inventory.RecipeChoice
import org.mockbukkit.mockbukkit.block.BlockMock

private val legend = mapOf(
    'C' to Piece(Part("chest", mapOf("type" to "single"))),
    'o' to Piece(Part("oak_planks")),
    's' to Piece(Part("spruce_planks")),
    'c' to Piece(Part("cobblestone")),
)

/** Its neighbours hear when it is taken away, as on a server, and do [then], once. A world has to answer with it at its place. */
internal class HeardBlock(place: Location, private val then: () -> Unit) : BlockMock(Material.AIR, place) {
    private var heard = false

    override fun setType(type: Material) = listens { super.setType(type) }
    override fun setType(type: Material, applyPhysics: Boolean) = listens { super.setType(type, applyPhysics) }

    private fun listens(change: () -> Unit) {
        val stood = !type.isAir
        change()
        if (heard || !stood || !type.isAir) return
        heard = true
        then()
    }
}

/** A feature that is in no plan: everything of it is in this file. Its worker takes dirt away and brings it to the chest of its building. */
internal object Pump : Feature {
    val level1 = Blueprint("pump", listOf(listOf("Cos"), listOf(".o.")), legend, title = "Pump", core = 'C')

    /** The wood in the middle becomes stone, and what is on it goes to the side. */
    val level2 = Blueprint("pump", listOf(listOf("Ccs"), listOf("..c")), legend, title = "Pump", core = 'C', level = 2)

    /** What its worker is to take away. */
    val dirt = mutableListOf<BlockPosition>()
    var activities = listOf<Activity>()
    var clicks = 0
    var tool: Tool? = null

    /** So many steps it stands too deep to walk to its chest. */
    var deep = 0

    override val designs = listOf(level1, level2)
    override val workplaces = listOf(Workplace("pump", Job("pumper", "Pumper", "Pumper ", Material.BUCKET)))
    override fun recipes() = listOf(CoreRecipe(level1, RecipeChoice.MaterialChoice(Material.BUCKET)))

    override fun start(shared: Shared): Running {
        val crew = Crew(shared, "pump") { Pumper(it) }
        return object : Running by crew {
            override val activities get() = Pump.activities
            override fun info(colony: Colony) = listOf("Water: enough")
            override fun menu(colony: Colony) = listOf(MenuEntry(picture(Material.BUCKET, "Clicks: $clicks", emptyList())) { clicks++ })
            override fun stateOf(building: Building) = crew.stateOf(building)
        }
    }

    private class Pumper(at: Workshop) : Labourer(at) {
        override val doing get() = "the pumper works"
        override val tool get() = Pump.tool
        override fun canWalkToChest(world: World, of: Building) = deep == 0 || --deep == 0

        override fun work(world: World, owner: Player) {
            val store = store(world)
            if (hands.contents.values.sum() >= 2 || (dirt.isEmpty() && !hands.isEmpty)) {
                deliver(world, store)
                return
            }
            val next = dirt.firstOrNull() ?: throw Waits("there is no dirt")
            val beside = next.copy(z = next.z + 1)
            if (!isAt(world, next) { beside.takeIf(world::canStandAt) }) return
            if (!takeAway(world.blockAt(next), owner)) throw Waits("somebody refuses it")
            dirt.removeFirst()
            pause(20)
        }
    }
}
