package graycolonycraft

import graycolonycraft.border.BorderCommand
import graycolonycraft.building.Blueprint
import graycolonycraft.building.Builder
import graycolonycraft.building.BuildingItem
import graycolonycraft.building.Builds
import graycolonycraft.building.InstantBuilder
import graycolonycraft.building.Job
import graycolonycraft.building.NobodyBuilds
import graycolonycraft.building.PlacedGround
import graycolonycraft.building.Site
import graycolonycraft.building.Stores
import graycolonycraft.building.Tool
import graycolonycraft.building.WalkingBuilder
import graycolonycraft.colony.ColonyService
import graycolonycraft.command.BuildCommand
import graycolonycraft.command.ColonyCommand
import graycolonycraft.command.CreateCommand
import graycolonycraft.command.HelloCommand
import graycolonycraft.command.InfoCommand
import graycolonycraft.command.RenameCommand
import graycolonycraft.command.UnavailableCommand
import graycolonycraft.feature.Feature
import graycolonycraft.feature.Features
import graycolonycraft.feature.LooseThings
import graycolonycraft.feature.Running
import graycolonycraft.feature.Shared
import graycolonycraft.friends.FriendsCommand
import graycolonycraft.friends.FriendsOf
import graycolonycraft.home.Entrances
import graycolonycraft.home.Guided
import graycolonycraft.lumber.PlacedLogs
import graycolonycraft.npc.CITIZENS
import graycolonycraft.npc.ChunkHolds
import graycolonycraft.npc.CitizensBody
import graycolonycraft.npc.FailedWalks
import graycolonycraft.npc.Population
import graycolonycraft.npc.Roads
import graycolonycraft.placing.CoreGuard
import graycolonycraft.placing.Placing
import graycolonycraft.protection.protectClaims
import graycolonycraft.skill.ToolLimit
import graycolonycraft.skill.toolLimitOf
import graycolonycraft.skill.toolsLastFor
import graycolonycraft.storage.SqliteColonyStorage
import graycolonycraft.worlddata.Journal
import graycolonycraft.worlddata.Journals
import graycolonycraft.worlddata.WorldCopies
import graycolonycraft.worlddata.isOnDisk
import org.bukkit.World
import org.bukkit.entity.LivingEntity
import org.bukkit.plugin.IllegalPluginAccessException
import org.bukkit.plugin.java.JavaPlugin
import java.nio.file.Path
import java.util.logging.Level

private const val DEFAULT_AUTOSAVE_TICKS = 6000

/** Open because MockBukkit subclasses the plugin class in the tests. */
open class GrayColonyCraftPlugin : JavaPlugin() {
    /** Null while the plugin is off or the database cannot be used. */
    private var colonies: ColonyService? = null
    private var builds: Builds? = null
    private var placing: Placing? = null
    private var population: Population? = null
    private var copies: WorldCopies? = null
    private var entrances: Entrances? = null

    /** The features that run. */
    private var running: List<Running> = emptyList()

    override fun onEnable() {
        // Before anything reads the data of a world.
        val copies = WorldCopies(this, ::autosaveTicks).also { it.start() }
        this.copies = copies
        server.pluginManager.registerEvents(copies, this)
        val service = openColonies()
        colonies = service
        service?.let(copies::tellOwners)
        // Before anybody takes up what he had in his hands.
        server.pluginManager.registerEvents(Journals(this, service, ::autosaveTicks).also { it.start() }, this)
        val holds = ChunkHolds(this)
        val failed = FailedWalks(this)
        val roads = Roads(this)
        population = service?.let {
            Population(this, it, { running.flatMap { feature -> feature.activities } }) { colonist, name, place ->
                if (citizensRuns()) Guided(CitizensBody(holds, failed, roads, name, colonist.id, place)) { entrances } else null
            }
        }
        val stores = service?.let(::Stores)
        val builds = service?.let { Builds(this, it, ::autosaveTicks, stores!!, ::newBuilder) }
        this.builds = builds
        if (!citizensRuns()) logger.warning("The plugin $CITIZENS is not running: no colonist is seen, and buildings go up without a builder")
        else CitizensBody.findCosts()
        val colony = ColonyCommand(
            listOf(
                HelloCommand(pluginMeta.name, pluginMeta.version),
                if (service != null) CreateCommand() else UnavailableCommand(CreateCommand.NAME, CreateCommand.PERMISSION),
                service?.let(::RenameCommand) ?: UnavailableCommand(RenameCommand.NAME, RenameCommand.PERMISSION),
                builds?.let { InfoCommand(service, it) { running } }
                    ?: UnavailableCommand(InfoCommand.NAME, InfoCommand.PERMISSION),
                builds?.let { BuildCommand(service, it) }
                    ?: UnavailableCommand(BuildCommand.NAME, BuildCommand.PERMISSION),
                service?.let { FriendsCommand(it) { running.firstNotNullOfOrNull { one -> one as? FriendsOf } } }
                    ?: UnavailableCommand(FriendsCommand.NAME, FriendsCommand.PERMISSION),
                BorderCommand { running },
            ),
        )
        val command = checkNotNull(getCommand("colony")) { "plugin.yml does not declare the colony command" }
        command.setExecutor(colony)
        command.tabCompleter = colony
        BuildingItem.addRecipes(server)
        server.onlinePlayers.forEach(BuildingItem::showRecipes)
        // Without colonies too: a building block must never go down as an ordinary one.
        val placing = Placing(this, service, builds) { running }.also { server.pluginManager.registerEvents(it, this) }
        this.placing = placing
        // The mark is in the block, so it is guarded without colonies too.
        server.pluginManager.registerEvents(CoreGuard(builds, service), this)
        protectClaims(this, service)
        // Without colonies too: what somebody puts down now is his later.
        server.pluginManager.registerEvents(PlacedLogs, this)
        server.pluginManager.registerEvents(PlacedGround, this)
        server.pluginManager.registerEvents(LooseThings, this)
        if (service == null) return
        stores!!.instead = { building, own -> running.fold(own) { store, feature -> feature.storeFor(building, store) } }
        builds!!.workIn = { building -> running.firstNotNullOfOrNull { it.stateOf(building) } }
        builds.resume()
        population!!.start()
        val shared = Shared(this, service, builds, stores, population!!, { running }, placing::open).also { it.holds = holds }
        entrances = shared.entrances
        Features.all.forEach { feature -> start(feature, shared)?.let { running += it } }
    }

    /** Null, with an error in the log, when it fails: the others go on without it. */
    private fun start(feature: Feature, shared: Shared): Running? = try {
        feature.start(shared)
    } catch (e: Exception) {
        leftOut(feature, e)
    } catch (e: LinkageError) {
        leftOut(feature, e)
    }

    private fun leftOut(feature: Feature, cause: Throwable): Running? {
        logger.log(Level.SEVERE, "${feature.javaClass.simpleName} does not start and is left out", cause)
        return null
    }

    override fun onDisable() {
        running.reversed().forEach {
            try {
                it.close()
            } catch (e: Exception) {
                // What the others have in their hands must be saved all the same.
                logger.log(Level.SEVERE, "${it.javaClass.simpleName} failed when it stopped", e)
            }
        }
        running = emptyList()
        entrances = null
        placing?.close()
        placing = null
        builds?.close()
        builds = null
        // After all who carry something.
        Journal.endAll { world ->
            copies?.saveAll(world) ?: world.save(true)
            colonies?.isOnDisk(world)
        }
        population?.close()
        population = null
        colonies?.close()
        colonies = null
        copies?.close()
        copies = null
    }

    private fun citizensRuns() = server.pluginManager.isPluginEnabled(CITIZENS)

    private fun newBuilder(world: World, site: Site, blueprint: Blueprint): Builder {
        val people = population
        if (!citizensRuns() || people == null) return InstantBuilder
        val person = builds?.builderAt(site)?.let(people::personOf) ?: return NobodyBuilds
        val building = colonies?.run { all().flatMap(::buildingsOf).find { it.corner == site.corner } }
        // His main skill goes for all his tools.
        fun limit() = people.colonistOf(person)?.let { colonies?.skills?.toolLimitOf(it, Tool.PICKAXE) } ?: ToolLimit.NONE
        fun lasting() = people.colonistOf(person)?.let { colonies?.skills?.toolsLastFor(it, bow = false) } ?: 1.0
        fun builder(being: LivingEntity) =
            people.whoIs(being)?.takeIf { who -> colonies?.lifeOf(who)?.job == Job.BUILDER.id }?.let(people::personOf)?.body
        return WalkingBuilder(this, world.uid, site, blueprint, person, builds?.handsAt(world, site), building?.isInUse == true, ::limit, ::lasting, ::builder, { entrances }) { act ->
            people.colonistOf(person)?.let { colonies?.skills?.learns(it, act) }
        }
    }

    /** From bukkit.yml. The API does not tell what the Paper settings of a single world say instead. */
    @Suppress("DEPRECATION") // The API has no other way to ask.
    private fun autosaveTicks(): Int {
        val configured = try {
            server.spigot().bukkitConfig.getInt("ticks-per.autosave")
        } catch (_: UnsupportedOperationException) {
            0 // What the API does on a server without it.
        }
        // With 0 or less the server writes changed chunks in every tick, so this is long enough too.
        return if (configured > 0) configured else DEFAULT_AUTOSAVE_TICKS
    }

    private fun openColonies(): ColonyService? {
        val file = dataPath.resolve("colonies.db")
        return try {
            val storage = SqliteColonyStorage(file)
            try {
                ColonyService(storage, ::onServerThread, logger)
            } catch (e: Throwable) {
                storage.close()
                throw e
            }
        } catch (e: Exception) {
            coloniesOff(file, e)
        } catch (e: LinkageError) {
            // The server has no SQLite driver, or its native part does not load here.
            coloniesOff(file, e)
        }
    }

    private fun coloniesOff(file: Path, cause: Throwable): ColonyService? {
        logger.log(Level.SEVERE, "Colonies are switched off, $file cannot be used: ${cause.message}", cause)
        return null
    }

    private fun onServerThread(work: Runnable) {
        try {
            server.scheduler.runTask(this, work)
        } catch (_: IllegalPluginAccessException) {
            // The plugin is stopping. What was stored is stored; it is loaded at the next start.
            logger.info("The plugin stopped before it could go on with what the database had just done")
        }
    }
}
