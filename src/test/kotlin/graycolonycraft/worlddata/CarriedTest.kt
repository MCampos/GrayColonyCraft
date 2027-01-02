package graycolonycraft.worlddata

import graycolonycraft.GrayColonyCraftPlugin
import graycolonycraft.building.Body
import graycolonycraft.building.BodyRegistry
import graycolonycraft.building.Building
import graycolonycraft.building.BuildingState
import graycolonycraft.building.Builds
import graycolonycraft.building.Hands
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Look
import graycolonycraft.building.Stores
import graycolonycraft.colony.BlockPosition
import graycolonycraft.colony.Colonist
import graycolonycraft.colony.Colony
import graycolonycraft.colony.ColonyService
import graycolonycraft.colony.MemoryStorage
import graycolonycraft.colony.untilStored
import graycolonycraft.feature.Features
import graycolonycraft.feature.Pump
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.life.Mortals
import graycolonycraft.npc.Population
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Chest
import org.bukkit.damage.DamageType
import org.bukkit.entity.Entity
import org.bukkit.entity.Item
import org.bukkit.entity.LivingEntity
import org.bukkit.event.HandlerList
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import org.mockbukkit.mockbukkit.ServerMock
import org.mockbukkit.mockbukkit.block.BlockMock
import org.mockbukkit.mockbukkit.damage.DamageSourceMock
import org.mockbukkit.mockbukkit.entity.PlayerMock
import org.mockbukkit.mockbukkit.world.WorldMock
import java.time.Instant
import java.util.UUID

private const val DIRT = 8
private const val WORLD = 1
private const val CHEST = 2
private const val GROUND = 4
private const val ALL = 7

/**
 * The worker of the [Pump] carries dirt from one chunk to the chest in another one. Something happens to him or to his building while he has some in his
 * hands, and then the server is gone at once. Before that and after it some parts of the world were saved, and others were not.
 */
internal class CarriedTest {
    private class Part(val things: List<ItemStack?>, val dirt: List<BlockPosition>, val lying: List<Pair<Location, ItemStack>>, val number: Long?, val lines: String?)

    private inner class Trial : AutoCloseable {
        private val server: ServerMock
        private val world: WorldMock
        private val plugin: GrayColonyCraftPlugin
        private val storage = MemoryStorage()
        private val registry = BodyRegistry()
        private val bodies = mutableListOf<FakeBody>()
        private val home: Colony
        private val first: Building
        private val corners = listOf(BlockPosition("", 0, 70, 0), BlockPosition("", 0, 70, 20))
        private lateinit var service: ColonyService
        private lateinit var people: Population
        private lateinit var crew: Running
        private lateinit var mortals: Mortals

        /** What is on the disk. */
        private var data = Entries.NONE
        private val parts = HashMap<Pair<Int, Int>, Part>()

        private val pump get() = service.buildingsOf(home).single { it.id == first.id }
        private val worker get() = service.workerOf(pump)!!

        private inner class FakeBody(private val who: UUID, start: Location) : Body {
            private var at: Location? = start.clone()
            private var target: Location? = null
            private var since = server.currentTick
            private val entity = PlayerMock(server, "Body${bodies.size}").also { it.location = start }
            override val being: LivingEntity? get() = at?.let { entity.apply { location = it.clone() } }
            override fun isSeenAs(entity: Entity) = this.entity == entity
            override val settledFor get() = server.currentTick - since
            override val location get() = at?.clone()
            override val walking get() = target != null
            override fun mayBeHurt(yes: Boolean) = Unit
            override fun lookAhead() = Unit
            override fun workAt(block: Location) = Unit
            override fun rename(name: String) = Unit

            override fun walkTo(place: Location, slowly: Boolean) {
                target = place.clone()
            }

            override fun putAt(place: Location) {
                target = null
                since = server.currentTick
                at = place.clone()
            }

            override fun remove() {
                registry.remove(who)
                at = null
                target = null
            }

            fun tick() {
                val to = target ?: return
                val here = at ?: return
                val way = to.toVector().subtract(here.toVector())
                if (way.length() < 0.01) target = null else here.add(way.multiply(minOf(0.25, way.length()) / way.length()))
            }
        }

        init {
            Features.use(Features.standard + Pump)
            server = MockBukkit.mock()
            plugin = MockBukkit.load(GrayColonyCraftPlugin::class.java)
            server.scheduler.cancelTasks(plugin)
            world = object : WorldMock(Material.GRASS_BLOCK, 69) {
                override fun save() = saved(ALL)
            }
            server.addWorld(world)
            for (x in -2..2) for (z in -2..2) world.loadChunk(x, z)
            val player = server.addPlayer()
            player.location = Location(world, 0.5, 70.0, 5.5)
            home = Colony(UUID.randomUUID(), player.uniqueId, "Alpha", corners[0].copy(world = world.key.toString()), 1, Instant.EPOCH)
            first = Building(UUID.randomUUID(), home.id, "pump", 1, home.centre, Look.SOUTH, BuildingState.FINISHED, Instant.EPOCH)
            storage.stored += home
            storage.buildings += first
            corners.forEach { world.getBlockAt(it.x, it.y, it.z).type = Material.CHEST }
            setDirt(List(DIRT) { home.centre.copy(x = 17 + it) })
            Journal.begin(world, 12_000)
            saved(ALL)
            begin()
        }

        private fun setDirt(places: List<BlockPosition>) {
            for (x in 17 until 17 + DIRT) world.getBlockAt(x, 70, 0).type = Material.AIR
            places.forEach { (world.getBlockAt(it.x, it.y, it.z).apply { type = Material.DIRT } as BlockMock).setDrops(listOf(ItemStack.of(Material.DIRT))) }
            Pump.dirt.clear()
            Pump.dirt += places
        }

        private fun begin() {
            server.scheduler.runTaskTimer(plugin, Runnable { bodies.forEach { it.tick() } }, 1, 1)
            service = ColonyService(storage, { server.scheduler.runTask(plugin, it) }, plugin.logger)
            people = Population(plugin, service, { crew.activities + mortals.activities }) { who, _, place ->
                registry.add(who.id)
                FakeBody(who.id, place).also { bodies += it }
            }
            val builds = Builds(plugin, service, { 6000 }) { _, _, _ -> InstantBuilder }
            val shared = Shared(plugin, service, builds, Stores(service), people, { listOf(crew, mortals) }) { _, _ -> }
            crew = Pump.start(shared)
            mortals = Mortals(shared)
            people.start()
        }

        private fun chestAt(z: Int) = (world.getBlockAt(0, 70, z).getState(false) as? Chest)?.blockInventory

        /** The server saves these [which] parts now: each is as it is in this moment. */
        fun saved(which: Int) {
            if (which and WORLD != 0) {
                Journal.of(world)?.save()
                data = Entries.of(world.persistentDataContainer)
            }
            for (x in -2..2) for (z in -2..2) {
                if (which and (if (x >= 1) GROUND else CHEST) == 0) continue
                fun isHere(place: Location) = place.blockX shr 4 == x && place.blockZ shr 4 == z
                val own = world.getChunkAt(x, z).persistentDataContainer
                parts[x to z] = Part(
                    if (x == 0) corners.find { it.z shr 4 == z }?.let { chestAt(it.z) }?.contents.orEmpty().map { it?.clone() } else emptyList(),
                    (17 until 17 + DIRT).filter { it shr 4 == x && z == 0 && world.getBlockAt(it, 70, 0).type == Material.DIRT }.map { home.centre.copy(x = it) },
                    world.entities.filterIsInstance<Item>().filter { it.isValid && isHere(it.location) }.map { it.location to it.itemStack.clone() },
                    own.get(NUMBER, PersistentDataType.LONG), own.get(LINES, PersistentDataType.STRING),
                )
            }
        }

        /** The process is gone: nobody puts anything down. Then the next start. */
        fun crash() {
            service.untilStored(storage)
            server.scheduler.cancelTasks(plugin)
            HandlerList.unregisterAll(crew as? org.bukkit.event.Listener ?: mortals)
            HandlerList.unregisterAll(mortals)
            service.close()
            bodies.forEach { it.remove() }
            bodies.clear()
            val stale = world.persistentDataContainer
            stale.keys.toList().forEach(stale::remove)
            Entries.putInto(stale, data)
            world.entities.filterIsInstance<Item>().forEach { it.remove() }
            setDirt(parts.values.flatMap { it.dirt }.sortedBy { it.x })
            for ((place, part) in parts) {
                val (x, z) = place
                if (part.things.isNotEmpty()) chestAt(corners.single { it.z shr 4 == z }.z)!!.contents = part.things.map { it?.clone() }.toTypedArray()
                part.lying.forEach { (at, item) -> world.dropItem(at, item.clone()) }
                world.getChunkAt(x, z).persistentDataContainer.run {
                    if (part.number == null) remove(NUMBER) else set(NUMBER, PersistentDataType.LONG, part.number)
                    if (part.lines == null) remove(LINES) else set(LINES, PersistentDataType.STRING, part.lines)
                }
            }
            AfterCrash(plugin, world, storage.stored.map { it.claim }).run()
            Journal.begin(world, 12_000)
            world.save()
            begin()
        }

        fun until(what: String, most: Int = 2400, done: () -> Boolean) {
            repeat(most) {
                if (done()) return
                server.scheduler.performTicks(2)
                Thread.sleep(1)
            }
            assertTrue(done(), "$what: ${crew.stateOf(first)}")
        }

        private fun inHands() = crew.carriedBy(worker)?.goods?.get(Material.DIRT) ?: 0

        fun untilHeHas(count: Int, inChest: Int) = until("he has $count") { service.workerOf(pump) != null && inHands() == count && inChest() == inChest }

        private fun inChest() = corners.sumOf { at -> chestAt(at.z)?.contents.orEmpty().filterNotNull().sumOf { it.amount } }

        private fun lying() = world.entities.filterIsInstance<Item>().filter { it.isValid }.sumOf { it.itemStack.amount }

        /** All of it, when everybody has had the time to put down what he has. */
        fun all(): Int {
            server.scheduler.performTicks(20 * 200)
            Journal.of(world)?.save()
            return inChest() + lying() + Pump.dirt.size + world.persistentDataContainer.keys.filter { it.key.startsWith(Hands.ITEMS) }
                .sumOf { key -> Hands.lotsIn(world.persistentDataContainer, world, UUID.fromString(key.key.removePrefix(Hands.ITEMS))).sumOf { it.count } }
        }

        // ---- What may happen

        fun dies() {
            val who = worker
            val body = people.personOf(who)!!.body!!
            until("he can be hurt") { body.settledFor > 80 }
            val source = DamageSourceMock(DamageType.FALL, null, null, null)
            server.pluginManager.callEvent(EntityDamageEvent(body.being!!, EntityDamageEvent.DamageCause.FALL, source, 50.0))
            service.untilStored(storage)
            until("he is gone") { who !in service.colonistsOf(home) }
        }

        fun changesJob() {
            val other = service.colonistsOf(home).first { it.id != worker.id && !service.isLastBuilder(it) }
            assertEquals(null, service.send(other, pump, worker) { crew.handsOver(it) })
        }

        fun movesHouse() = service.change(worker) { it.copy(home = UUID.randomUUID()) }

        fun isRemoved() {
            var gone = false
            service.remove(pump) { gone = true }
            service.untilStored(storage)
            until("it is gone") { gone }
            server.scheduler.performTicks(40)
        }

        /** What lay in the old chest goes over, and the world is saved, as it is at a move. */
        fun isMoved() {
            val before = pump
            val now = before.copy(corner = before.corner.copy(z = corners[1].z))
            var done = false
            service.replace(now) { done = true }
            service.untilStored(storage)
            until("it has moved") { done }
            crew.hasMoved(before, now)
            chestAt(corners[1].z)!!.contents = chestAt(0)!!.contents
            chestAt(0)!!.clear()
            world.save()
            server.scheduler.performTicks(40)
        }

        override fun close() {
            try {
                service.close()
            } finally {
                Journal.endAll()
                MockBukkit.unmock()
                Features.use(Features.standard)
                Pump.dirt.clear()
            }
        }
    }

    /** [mayLose]: so much at most, of what he had and of what had changed since the last save. */
    private fun each(mayLose: Int, what: Trial.() -> Unit) {
        for (before in listOf(0, WORLD, CHEST or GROUND, ALL)) for (after in 0..ALL) Trial().use { trial ->
            trial.untilHeHas(1, inChest = 2)
            trial.saved(before)
            trial.what()
            trial.saved(after)
            trial.crash()
            val all = trial.all()
            assertTrue(all in DIRT - mayLose..DIRT, "saved $before before it, $after after it: $all of $DIRT")
        }
    }

    @Test
    fun `a crash doubles nothing when nothing has happened before`() = each(0) {}

    @Test
    fun `a crash doubles nothing when somebody has died`() = each(0) { dies() }

    @Test
    fun `a crash doubles nothing when another one has got his job`() = each(0) { changesJob() }

    @Test
    fun `a crash doubles nothing when he has moved into another house`() = each(0) { movesHouse() }

    @Test
    fun `a crash doubles nothing when his building was removed`() = each(0) { isRemoved() }

    @Test
    fun `a crash doubles nothing when his building has moved`() = each(0) { isMoved() }

    /** Before this each of them was lost. */
    @Test
    fun `after a crash he brings what he had in his hands when the world was saved`() = Trial().use { trial ->
        trial.untilHeHas(1, inChest = 2)
        trial.saved(ALL)
        trial.crash()
        trial.untilHeHas(1, inChest = 2)
        assertEquals(DIRT, trial.all())
    }
}
