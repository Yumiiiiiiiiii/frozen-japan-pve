package jp.contest.winter

import jp.contest.winter.core.springDisplay
import jp.contest.winter.api.BossHud
import org.bukkit.configuration.file.YamlConfiguration
import jp.contest.winter.combat.TwoHandedStanceService
import jp.contest.winter.combat.WeaponDebug
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import jp.contest.winter.api.BaseDefenseService
import jp.contest.winter.api.CombatService
import jp.contest.winter.api.DisplayFacade
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.HudService
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.SkillService
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.WeaponRegistry
import jp.contest.winter.api.WinterService
import jp.contest.winter.api.WinterServices
import jp.contest.winter.combat.AllySummonService
import jp.contest.winter.combat.BeanMachineGunHandler
import jp.contest.winter.combat.CombatServiceImpl
import jp.contest.winter.combat.DefaultWeaponRegistry
import jp.contest.winter.combat.KotatsuTrapService
import jp.contest.winter.combat.MochiLauncherHandler
import jp.contest.winter.combat.WeaponUseListener
import jp.contest.winter.cooking.MochiUsuStation
import jp.contest.winter.cooking.NabeStationService
import jp.contest.winter.core.LobbyVoteService
import jp.contest.winter.core.RecoveryLockCoordinator
import jp.contest.winter.core.SessionServiceImpl
import jp.contest.winter.core.SleepController
import jp.contest.winter.core.ItemCatalog
import jp.contest.winter.core.SessionDrops
import jp.contest.winter.core.WinterCommand
import jp.contest.winter.display.DefaultDisplayFacade
import jp.contest.winter.display.HearthVisualService
import jp.contest.winter.display.PropModels
import jp.contest.winter.display.bettermodel.BetterModelAssetDeployer
import jp.contest.winter.display.bettermodel.ModelBridge
import jp.contest.winter.display.bettermodel.ModelBridgeFactory
import jp.contest.winter.display.bettermodel.ModelConfig
import jp.contest.winter.display.bettermodel.ModelConfigLoader
import jp.contest.winter.display.bettermodel.NoOpModelBridge
import jp.contest.winter.resourcepack.ResourcePackService
import jp.contest.winter.setup.LobbyItemController
import jp.contest.winter.setup.MapConfigManager
import jp.contest.winter.setup.SetupDialog
import jp.contest.winter.setup.SetupWandController
import jp.contest.winter.shrine.ShrineBoxStation
import jp.contest.winter.skill.ItemUseListener
import jp.contest.winter.skill.VanillaItemGuard
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.temp.PlayerDownedService
import jp.contest.winter.temp.TemperatureServiceImpl
import jp.contest.winter.ui.dialog.DialogService
import jp.contest.winter.ui.dialog.DialogStationController
import jp.contest.winter.ui.hud.HudServiceImpl
import jp.contest.winter.world.BaseDefenseServiceImpl
import jp.contest.winter.world.ChunkTicketRegistry
import jp.contest.winter.world.HarvestableBlockRule
import jp.contest.winter.world.CaveGeneratorService
import jp.contest.winter.world.HarvestableBlockService
import jp.contest.winter.world.WorldBlockListener
import jp.contest.winter.world.SnowControl
import jp.contest.winter.world.HearthTemplateManager
import jp.contest.winter.world.MapStageServiceImpl
import jp.contest.winter.world.VehicleBalance
import jp.contest.winter.world.SnowVehicleService
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.plugin.java.JavaPlugin

class DefaultWinterServices(
    private val configProvider: () -> GameConfig,
    override val session: SessionService,
    override val mapStage: MapStageService,
    override val baseDefense: BaseDefenseService,
    override val temperature: TemperatureService,
    override val skill: SkillService,
    override val weaponRegistry: WeaponRegistry,
    override val combat: CombatService,
    override val hud: HudService,
    override val display: DisplayFacade
) : WinterServices {
    override val config: GameConfig
        get() = configProvider()
    fun orderedServices(): List<WinterService> = listOf(
        hud,
        display,
        skill,
        weaponRegistry,
        mapStage,
        baseDefense,
        temperature,
        combat,
        session
    )
}

class WinterPlugin : JavaPlugin() {

    lateinit var services: WinterServices
        private set

    private lateinit var serviceContainer: DefaultWinterServices
    private lateinit var sessionImpl: SessionServiceImpl
    private lateinit var baseDefenseImpl: BaseDefenseServiceImpl
    private lateinit var temperatureImpl: TemperatureServiceImpl
    private lateinit var downedService: PlayerDownedService
    private lateinit var hudImpl: HudServiceImpl
    private lateinit var skillImpl: SkillServiceImpl
    private lateinit var itemCatalog: ItemCatalog
    private lateinit var nabeStationService: NabeStationService
    private lateinit var mochiUsuStation: MochiUsuStation
    private lateinit var shrineBoxStation: ShrineBoxStation
    private lateinit var dialogService: DialogService
    private lateinit var dialogStationController: DialogStationController
    private lateinit var sleepController: SleepController
    private lateinit var mapConfigManager: MapConfigManager
    private lateinit var setupWandController: SetupWandController
    private lateinit var setupDialog: SetupDialog
    private lateinit var caveGenerator: CaveGeneratorService
    private lateinit var lobbyItemController: LobbyItemController
    private lateinit var lobbyVoteService: LobbyVoteService
    private lateinit var resourcePackService: ResourcePackService
    private lateinit var twoHandedStance: TwoHandedStanceService
    private lateinit var kotatsuTrapService: KotatsuTrapService
    private lateinit var allySummonService: AllySummonService
    private lateinit var snowVehicleService: SnowVehicleService
    private lateinit var hearthTemplateManager: HearthTemplateManager
    private lateinit var hearthVisualService: HearthVisualService
    private lateinit var chunkTickets: ChunkTicketRegistry
    private lateinit var modelAssetDeployer: BetterModelAssetDeployer
    private var startupChangedModelIds: Set<String> = emptySet()
    private var modelBridge: ModelBridge = NoOpModelBridge
    private var modelConfig: ModelConfig = ModelConfig.EMPTY
    private var disabling: Boolean = false

    override fun onLoad() {
        modelAssetDeployer = BetterModelAssetDeployer(this)
        startupChangedModelIds = modelAssetDeployer.deploy().changedModelIds
    }

    override fun onEnable() {
        val mm = MiniMessage.miniMessage()
        mapConfigManager = MapConfigManager(this)
        val configProvider: () -> GameConfig = { mapConfigManager.runtime }

        lateinit var sessionRef: SessionServiceImpl
        lateinit var temperatureRef: TemperatureServiceImpl
        val sessionProxy = object : SessionService {
            override val sessionId: String get() = sessionRef.sessionId
            override val phase get() = sessionRef.phase
            override val currentStage get() = sessionRef.currentStage
            override val selectedPreset get() = sessionRef.selectedPreset
            override val activePresetEntry get() = sessionRef.activePresetEntry
            override val remainingSeconds get() = sessionRef.remainingSeconds
            override fun selectPreset(preset: jp.contest.winter.api.TimePreset) = sessionRef.selectPreset(preset)
            override fun applyCustomSettings(entry: jp.contest.winter.api.PresetEntry) = sessionRef.applyCustomSettings(entry)
            override fun startSession(initiator: org.bukkit.entity.Player?) = sessionRef.startSession(initiator)
            override fun endSession(resultPhase: jp.contest.winter.api.GamePhase) = sessionRef.endSession(resultPhase)
            override fun resetToLobby() = sessionRef.resetToLobby()
            override fun getParticipants() = sessionRef.getParticipants()
            override fun setSleeping(playerId: java.util.UUID, sleeping: Boolean) = sessionRef.setSleeping(playerId, sleeping)
            override fun isSleeping(playerId: java.util.UUID) = sessionRef.isSleeping(playerId)
            override fun getSleepStatus() = sessionRef.getSleepStatus()
            override fun forceAdvanceStage() = sessionRef.forceAdvanceStage()
        }

        modelConfig = ModelConfigLoader.load(this)
        modelBridge = ModelBridgeFactory.create(this)
        PropModels.enabled = modelConfig.itemProps
        logger.info(
            "Loaded models.yml: enemies=${modelConfig.enemies.size}, props=${modelConfig.props.size}, " +
                "betterModelAvailable=${modelBridge.isAvailable}"
        )

        val displayFacade = DefaultDisplayFacade(this)
        displayFacade.defaultSessionIdProvider = { sessionRef.sessionId }
        displayFacade.modelBridge = modelBridge
        displayFacade.modelConfig = modelConfig
        chunkTickets = ChunkTicketRegistry(this)
        lateinit var hudRef: HudServiceImpl
        lateinit var allySummonRef: AllySummonService
        lateinit var downedRef: PlayerDownedService
        val skillService = SkillServiceImpl(this) { hudRef }
        skillImpl = skillService
        val weaponRegistry = DefaultWeaponRegistry(skillService)
        lateinit var baseDefenseRef: BaseDefenseServiceImpl
        var bossHud: () -> BossHud? = { null }
        val hudService = HudServiceImpl(
            plugin = this,
            configProvider = configProvider,
            sessionProvider = { sessionRef },
            baseDefenseProvider = { baseDefenseRef },
            temperatureProvider = { temperatureRef },
            weaponRegistry = weaponRegistry,
            skillService = skillService,
            allyCountProvider = { allySummonRef.getActiveCounts() },
            downedSnapshotProvider = { playerId -> downedRef.getHudSnapshot(playerId) },
            bossProvider = { bossHud() }
        )
        hudService.zoneProvider = mapConfigManager::zoneAt
        hudRef = hudService
        val mapStageService = MapStageServiceImpl(this, { mapConfigManager.currentConfig }, hudService) {
            mapConfigManager.spawns.run { bandits + oni + bears + waypoints }
        }
        mapStageService.tickets = chunkTickets
        mapStageService.radius = { mapConfigManager.forceLoadChunkRadius }
        mapStageService.mapperProvider = { mapConfigManager.mapper }
        mapStageService.extraRegions = mapConfigManager::allLocalRegions
        mapConfigManager.activeStage = { mapStageService.activeStage }
        mapStageService.extraAnchors = {
            mapConfigManager.mochiUsus + mapConfigManager.shrineBoxes +
                listOfNotNull(mapConfigManager.dashboardAnchor, mapConfigManager.garageAnchor)
        }
        mapStageService.zoneProvider = mapConfigManager::zoneAt
        mapStageService.onWorldLeaving = { oldWorldName ->
            if (::setupWandController.isInitialized) setupWandController.stopPreviews()
            modelBridge.purgeWorldTrackers(oldWorldName)
        }
        val baseDefenseService = BaseDefenseServiceImpl(this, configProvider, mapStageService, skillService)
        baseDefenseService.isSpringDisplay = { sessionProxy.springDisplay }
        baseDefenseService.destructiblesProvider = mapConfigManager::destructibles
        baseDefenseService.modelBridge = modelBridge
        baseDefenseService.modelConfig = modelConfig
        baseDefenseService.hearthRegionProvider = { mapConfigManager.placement.shift(mapConfigManager.hearthRegion) }
        baseDefenseService.presetProvider = { sessionRef.selectedPreset }
        baseDefenseService.participantCountProvider = { sessionRef.activePlayerCount() }
        baseDefenseRef = baseDefenseService
        hearthTemplateManager = HearthTemplateManager(this, baseDefenseService.rollback)
        hearthVisualService = HearthVisualService(
            plugin = this,
            sessionProvider = { sessionRef },
            mapStageService = mapStageService,
            baseDefenseService = baseDefenseService,
            hudService = hudService,
            templateManager = hearthTemplateManager
        )

        val temperatureService = TemperatureServiceImpl(
            plugin = this,
            configProvider = configProvider,
            sessionService = sessionProxy,
            mapStageService = mapStageService,
            baseDefenseService = baseDefenseService,
            skillService = skillService,
            hudService = hudService
        )
        temperatureService.caveAreas = { mapConfigManager.localCaves(it) }
        temperatureService.baseHearth = { mapConfigManager.hearthRegion }
        temperatureService.baseLocation = mapConfigManager::base
        temperatureService.stagePoint = { mapConfigManager.placement.shift(it) }
        temperatureRef = temperatureService
        val playerDownedService = PlayerDownedService(
            plugin = this,
            configProvider = configProvider,
            sessionService = sessionProxy,
            mapStageService = mapStageService,
            baseDefenseService = baseDefenseService,
            temperatureService = temperatureService,
            hudService = hudService
        )
        downedRef = playerDownedService
        downedService = playerDownedService
        temperatureService.downedCheckProvider = playerDownedService::isDowned
        playerDownedService.preventColdDowning = temperatureService::preventColdDowning
        val combatService = CombatServiceImpl(
            spawnPoints = { mapConfigManager.runtimeSpawns },
            plugin = this,
            configProvider = configProvider,
            sessionService = sessionProxy,
            mapStageService = mapStageService,
            baseDefenseService = baseDefenseService,
            temperatureService = temperatureService,
            skillService = skillService,
            hudService = hudService,
            displayFacade = displayFacade,
            onSnowOniDefeated = { sessionRef.onSnowOniDefeated() }
        )
        bossHud = combatService::snowOniHud
        kotatsuTrapService = KotatsuTrapService(
            sessionProvider = { sessionRef },
            mapStageService = mapStageService,
            temperatureService = temperatureService,
            skillService = skillService,
            hudService = hudService,
            displayFacade = displayFacade
        )
        combatService.setGateNegotiationEnabled(mapConfigManager.gateNegotiationEnabled)
        mapConfigManager.onGateNegotiationChanged = combatService::setGateNegotiationEnabled
        combatService.combatTuning = jp.contest.winter.combat.CombatTuning.load(this)
        combatService.baseDefenseImpl = baseDefenseService
        combatService.mochiUsusProvider = { mapConfigManager.mochiUsus.map(mapConfigManager.placement::shift) }
        combatService.shrineBoxesProvider = { mapConfigManager.shrineBoxes.map(mapConfigManager.placement::shift) }
        combatService.modelBridge = modelBridge
        combatService.modelConfig = modelConfig
        combatService.hearthRegionProvider = { mapConfigManager.placement.shift(mapConfigManager.hearthRegion) }
        allySummonService = AllySummonService(
            configProvider = configProvider,
            sessionProvider = { sessionRef },
            mapStageService = mapStageService,
            baseDefenseService = baseDefenseService,
            temperatureService = temperatureService,
            skillService = skillService,
            hudService = hudService,
            displayFacade = displayFacade
        )
        allySummonRef = allySummonService
        allySummonService.isSleepingInKotatsuProvider = { enemyId -> kotatsuTrapService.isEnemySleeping(enemyId) }
        displayFacade.isEnemyDisplaced = combatService::isEnemyDisplaced
        combatService.kotatsuTrapService = kotatsuTrapService
        combatService.allySummonService = allySummonService
        combatService.isDownedProvider = playerDownedService::isDowned
        kotatsuTrapService.chunkTickets = chunkTickets
        allySummonService.chunkTickets = chunkTickets
        allySummonService.downedService = playerDownedService
        temperatureService.extraHeatProvider = { loc -> kotatsuTrapService.getWarmthBonusAt(loc) }

        snowVehicleService = SnowVehicleService(
            plugin = this,
            configProvider = configProvider,
            garageAnchorProvider = { mapConfigManager.garageAnchor?.let(mapConfigManager.placement::shift) },
            sessionProvider = { sessionRef },
            mapStageService = mapStageService,
            baseDefenseService = baseDefenseService,
            temperatureService = temperatureService,
            skillService = skillService,
            hudService = hudService,
            onBumperHit = { target, origin, driver ->
                combatService.damageEnemy(target, VehicleBalance.BUMPER_DAMAGE, driver)
                combatService.applyEnemyImpact(target, origin, blownAway = true)
            }
        )
        temperatureService.extraPlayerResistanceProvider = { player ->
            snowVehicleService.getWarmthBonusForPlayer(player.uniqueId)
        }
        snowVehicleService.chunkTickets = chunkTickets
        snowVehicleService.downedService = playerDownedService

        sessionImpl = SessionServiceImpl(
            plugin = this,
            configProvider = configProvider,
            mapStageService = mapStageService,
            baseDefenseService = baseDefenseService,
            temperatureService = temperatureService,
            combatService = combatService,
            hudService = hudService,
            displayFacade = displayFacade
        )
        sessionRef = sessionImpl
        mapStageService.transitionPlayers = sessionImpl::onlineTransitionPlayers
        combatService.activePlayerCountProvider = sessionImpl::activePlayerCount
        temperatureService.activeParticipantsProvider = sessionImpl::activeParticipants
        playerDownedService.activeParticipantsProvider = sessionImpl::activeParticipants
        temperatureService.isSessionPaused = { sessionImpl.isEmptyPaused }
        playerDownedService.isSessionPaused = { sessionImpl.isEmptyPaused }
        baseDefenseService.isSessionPaused = { sessionImpl.isEmptyPaused }
        sessionImpl.onEmptyPauseChanged = { paused ->
            combatService.setSessionPaused(paused)
            if (paused) baseDefenseService.stopAutoRepairTask()
            else if (sessionImpl.phase == jp.contest.winter.api.GamePhase.ACTIVE ||
                sessionImpl.phase == jp.contest.winter.api.GamePhase.TRANSITIONING
            ) baseDefenseService.startAutoRepairTask()
            mapStageService.setBlackoutPaused(paused)
        }
        sessionImpl.onParticipantDepartureRecheck = {
            temperatureService.reevaluateFrozenRescues()
            playerDownedService.reevaluateEmergencyTransport()
            hudService.tickUpdate()
        }
        sessionImpl.downedIdsProvider = playerDownedService::getDownedPlayerIds
        baseDefenseService.stats = sessionImpl.stats
        temperatureService.stats = sessionImpl.stats
        combatService.stats = sessionImpl.stats
        playerDownedService.stats = sessionImpl.stats
        playerDownedService.onEmergencyTimePenalty = { sec -> sessionImpl.applyRemainingTimePenalty(sec) }
        baseDefenseImpl = baseDefenseService
        temperatureImpl = temperatureService
        hudImpl = hudService
        sleepController = SleepController(configProvider, sessionImpl, temperatureService)
        sessionImpl.sleepController = sleepController

        mochiUsuStation = MochiUsuStation(
            anchorProvider = { mapConfigManager.mochiUsus.map(mapConfigManager.placement::shift) },
            sessionProvider = { sessionImpl },
            mapStageService = mapStageService,
            skillService = skillService,
            chunkTickets = chunkTickets
        )
        shrineBoxStation = ShrineBoxStation(
            plugin = this,
            anchorProvider = { mapConfigManager.shrineBoxes.map(mapConfigManager.placement::shift) },
            sessionProvider = { sessionImpl },
            mapStage = mapStageService,
            skills = skillService,
            temperature = temperatureService,
            hearth = baseDefenseService,
            hud = hudService,
            isDowned = { playerDownedService.isDowned(it.uniqueId) },
            chunkTickets = chunkTickets,
            display = displayFacade,
            bearSummoner = { combatService.spawnBearNear(it) != null }
        )
        nabeStationService = NabeStationService(
            plugin = this,
            configProvider = configProvider,
            sessionProvider = { sessionImpl },
            mapStageService = mapStageService,
            baseDefenseService = baseDefenseService,
            skillService = skillService,
            chunkTickets = chunkTickets,
            mochiUsuStation = mochiUsuStation,
            temperature = temperatureService,
            isDowned = playerDownedService::isDowned,
            openRecipes = { player, pot -> dialogService.openRecipes(player, pot) }
        )
        mochiUsuStation.stats = sessionImpl.stats
        nabeStationService.stats = sessionImpl.stats
        lobbyVoteService = LobbyVoteService(
            plugin = this,
            sessionProvider = { sessionImpl },
            gateEnabledProvider = { mapConfigManager.gateNegotiationEnabled },
            applyGateEnabled = { enabled -> mapConfigManager.setGateNegotiationEnabled(enabled) },
            validateBeforeStart = { mapConfigManager.validate().isReady }
        )
        dialogService = DialogService(
            plugin = this,
            combat = combatService,
            configManager = mapConfigManager,
            sessionProvider = { sessionImpl },
            baseDefenseProvider = { baseDefenseService },
            temperatureProvider = { temperatureService },
            skillProvider = { skillService },
            allySummonProvider = { allySummonService },
            snowVehicleProvider = { snowVehicleService },
            nabe = nabeStationService,
            setupValidator = { mapConfigManager.validate() },
            lobbyVoteProvider = { lobbyVoteService }
        )
        sessionImpl.onShowResult = { player, result -> dialogService.openResult(player, result) }
        sessionImpl.onResultPresented = { lobbyVoteService.onResultPresented() }
        sessionImpl.onLobbyEntered = { lobbyVoteService.onLobbyEntered() }
        sessionImpl.onSessionStartedVoteReset = { lobbyVoteService.onSessionStarted() }
        sessionImpl.onParticipantLeftForVote = {
            if (sessionImpl.phase == GamePhase.ACTIVE || sessionImpl.phase == GamePhase.TRANSITIONING) {
                if (lobbyVoteService.engine.reevaluateGiveUpAfterDeparture(lobbyVoteService.getGiveUpEligibleIds())) {
                    lobbyVoteService.engine.resetGiveUpVotes()
                    sessionImpl.tryStopSession()
                }
            }
        }
        dialogStationController = DialogStationController(
            plugin = this,
            configProvider = configProvider,
            dashboardAnchorProvider = { stage -> mapConfigManager.dashboardAnchor?.let { mapConfigManager.mapper.toStagePoint(it, stage) } },
            sessionProvider = { sessionImpl },
            baseDefenseProvider = { baseDefenseService },
            mapStageService = mapStageService,
            temperatureService = temperatureService,
            skillService = skillService,
            dialogService = dialogService,
            weaponRegistry = weaponRegistry
        )
        setupWandController = SetupWandController(this, mapConfigManager) {
            sessionImpl.phase == jp.contest.winter.api.GamePhase.LOBBY
        }
        setupDialog = SetupDialog(mapConfigManager, setupWandController)
        lobbyItemController = LobbyItemController({ sessionImpl }, dialogService)
        resourcePackService = ResourcePackService(this)

        val snowControl = SnowControl(mapConfigManager, baseDefenseService.rollback) {
            mapStageService.getWorld(sessionImpl.currentStage)
        }
        mapStageService.registerBlackoutHook("snow_scan", 110) { _, _, _ -> snowControl.reset() }
        mapConfigManager.onSpawnsChanged = setupWandController.visualizer::refresh
        mapConfigManager.onConfigChanged = { _ ->
            snowControl.reset()
            setupWandController.visualizer.refresh()
            mapStageService.onConfigReloaded()
            mapStageService.syncAllMapForceLoadedChunks()
            baseDefenseService.reloadDestructibles()
            val world = mapStageService.getWorld(sessionImpl.currentStage)
            if (world != null) {
                nabeStationService.syncAnchorsAndRespawn(world, sessionImpl.sessionId)
                mochiUsuStation.spawn(world, sessionImpl.sessionId)
                shrineBoxStation.spawn(world, sessionImpl.sessionId)
                dialogStationController.spawnAll(world, sessionImpl.sessionId)
                baseDefenseService.spawnRepairDepotInteraction(world)
                sleepController.spawnFutonInteractions(world, sessionImpl.sessionId)
                snowVehicleService.spawnGarageStation(world, sessionImpl.sessionId)
                hearthVisualService.rebuildInWorld(world, sessionImpl.sessionId, applyTemplate = false)
            }
        }

        val itemUseListener = ItemUseListener(
            plugin = this,
            skillService = skillService,
            temperatureService = temperatureService,
            sessionService = sessionProxy,
            inStageWorld = { it.world == mapStageService.getWorld(sessionImpl.currentStage) },
            isDownedProvider = playerDownedService::isDowned
        )
        skillService.canCookDirectly = itemUseListener::canUse
        skillService.currentItemSessionId = {
            sessionImpl.sessionId.takeIf { sessionImpl.phase == GamePhase.ACTIVE || sessionImpl.phase == GamePhase.TRANSITIONING }
        }
        playerDownedService.onBeforeEnterDowned = { player ->
            sleepController.wakePlayer(player.uniqueId, notify = false)
            itemUseListener.clearFoodPotions(player)
        }

        val mochiLauncherHandler = MochiLauncherHandler(
            sessionService = sessionProxy,
            skillService = skillService,
            temperatureService = temperatureService,
            hudService = hudService,
            displayFacade = displayFacade,
            shockwave = combatService::applyShockwave
        )
        val beanMachineGunHandler = BeanMachineGunHandler(
            sessionService = sessionProxy,
            skillService = skillService,
            temperatureService = temperatureService,
            hudService = hudService,
            displayFacade = displayFacade
        )
        sessionImpl.onParticipantCleanup = { player ->
            val id = player.uniqueId
            snowVehicleService.releaseOccupant(id)
            playerDownedService.clearDepartingPlayer(player)
            temperatureService.clearDepartingPlayer(player)
            mochiLauncherHandler.resetState(id)
            beanMachineGunHandler.resetState(id)
        }
        sessionImpl.onStarterKit = { player ->
            lobbyItemController.removeFrom(player)
            skillService.removeSessionItems(player)
            skillService.grantStarterKit(player)
        }
        sessionImpl.onRemoveLobbyItems = { player ->
            lobbyItemController.removeFrom(player)
        }
        sessionImpl.onExpiredParticipant = { player -> skillService.removeSessionItems(player) }
        displayFacade.addTwoTickHook(beanMachineGunHandler::tickTwoTick)
        val launcherConfig = loadLauncherConfig()
        WeaponDebug.enabled = launcherConfig.getBoolean("debug-log", false)
        WeaponDebug.sink = logger::info
        twoHandedStance = TwoHandedStanceService(this, skillService, launcherConfig.getBoolean("two-handed.pose", true))
        val weaponUseListener = WeaponUseListener(
            weaponRegistry, skillService, combatService::isAttributedWeaponDamage,
            dialogStationController::handleHearthRightClick
        )

        val rollback = baseDefenseService.rollback
        caveGenerator = CaveGeneratorService(this, mapConfigManager, mapStageService, chunkTickets) {
            sessionImpl.phase == jp.contest.winter.api.GamePhase.LOBBY && !rollback.pendingRecovery && !rollback.active
        }
        fun spawnAllBaseStations(world: World, sid: String) {
            baseDefenseService.bindSessionContext(sid) { mapStageService.getWorld(sessionImpl.currentStage) }
            nabeStationService.syncAnchorsAndRespawn(world, sid)
            mochiUsuStation.spawn(world, sid)
            shrineBoxStation.spawn(world, sid)
            dialogStationController.spawnAll(world, sid)
            baseDefenseService.spawnRepairDepotInteraction(world)
            sleepController.spawnFutonInteractions(world, sid)
            snowVehicleService.spawnGarageStation(world, sid)
            hearthVisualService.rebuildInWorld(world, sid, applyTemplate = true)
        }

        val harvest = HarvestableBlockService(
            listOf(HarvestableBlockRule.logs(mapConfigManager.logRespawnSeconds)) + HarvestableBlockRule.ores()
        )
        mapStageService.registerBlackoutHook("winter_harvest_restore", priority = 90) { _, _, _ ->
            harvest.restoreAll()
        }
        server.pluginManager.registerEvents(snowControl, this)
        server.pluginManager.registerEvents(
            WorldBlockListener(mapConfigManager, rollback, harvest, snowControl, skillService, chunkTickets,
                itemUseListener::canUse) { sessionImpl.sessionId }, this
        )
        mapStageService.registerBlackoutHook("winter_item_reward_cleanup", priority = 121) { from, to, targetWorld ->
            mapStageService.getWorld(from)?.let { oldWorld ->
                if (to == jp.contest.winter.api.SeasonStage.RISSHUN) SessionDrops.clearOverflow(oldWorld, sessionImpl.sessionId)
                else SessionDrops.migrateOverflow(oldWorld, targetWorld,
                    mapConfigManager.hearthRegion.safeRespawnPoint().toLocation(targetWorld), sessionImpl.sessionId)
            }
        }
        sessionImpl.onWorldTick = { ticks ->
            harvest.tick(ticks)
            snowControl.tick()
            shrineBoxStation.refresh()
        }

        var recoveryTask: org.bukkit.scheduler.BukkitTask? = null
        var recoveryHudTask: org.bukkit.scheduler.BukkitTask? = null
        var recoveryBar: net.kyori.adventure.bossbar.BossBar? = null
        var afterRecovery: (() -> Unit)? = null

        fun stopRecoveryHud() {
            recoveryHudTask?.cancel()
            recoveryHudTask = null
            val bar = recoveryBar ?: return
            Bukkit.getOnlinePlayers().forEach { it.hideBossBar(bar) }
            recoveryBar = null
        }

        fun startRecoveryHud() {
            stopRecoveryHud()
            val bar = net.kyori.adventure.bossbar.BossBar.bossBar(
                mm.deserialize("<yellow><bold>マップ修復中... 0%</bold></yellow>"),
                0.0f,
                net.kyori.adventure.bossbar.BossBar.Color.YELLOW,
                net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS
            )
            recoveryBar = bar
            Bukkit.getOnlinePlayers().forEach { it.showBossBar(bar) }
            // 共有 10tick スケジューラで修復進捗をリアルタイム更新
            recoveryHudTask = server.scheduler.runTaskTimer(this, Runnable {
                val progress = rollback.recoveryProgress()
                if (progress == null) {
                    stopRecoveryHud()
                    return@Runnable
                }
                val pct = progress.percent
                val msg = mm.deserialize("<yellow><bold>マップ修復中... $pct%</bold></yellow>")
                bar.name(msg)
                bar.progress((pct / 100.0f).coerceIn(0.0f, 1.0f))
                Bukkit.getOnlinePlayers().forEach { player ->
                    player.showBossBar(bar)
                    player.sendActionBar(msg)
                }
            }, 10L, 10L)
        }

        fun notifyRecoveryComplete(message: String) {
            val chat = mm.deserialize("<green><bold>[修復完了]</bold></green> <white>$message</white>")
            val toast = mm.deserialize("<green><bold>$message</bold></green>")
            hudService.pushToast(toast, jp.contest.winter.api.ToastPriority.EVENT, 80L)
            val completeBar = net.kyori.adventure.bossbar.BossBar.bossBar(
                toast,
                1.0f,
                net.kyori.adventure.bossbar.BossBar.Color.GREEN,
                net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS
            )
            val online = Bukkit.getOnlinePlayers().toList()
            online.forEach { p ->
                p.sendMessage(chat)
                p.sendActionBar(toast)
                p.showBossBar(completeBar)
                p.playSound(p.location, org.bukkit.Sound.ENTITY_PLAYER_LEVELUP, 0.5f, 1.2f)
            }
            if (!disabling) {
                server.scheduler.runTaskLater(this, Runnable {
                    Bukkit.getOnlinePlayers().forEach { it.hideBossBar(completeBar) }
                }, 60L)
            }
        }

        rollback.onRecoveryCompleted = { count ->
            stopRecoveryHud()
            if (count > 0) logger.info("ブロックを ${count} 件復元しました。")
            if (sessionImpl.phase == jp.contest.winter.api.GamePhase.LOBBY ||
                sessionImpl.phase == jp.contest.winter.api.GamePhase.FAILED
            ) {
                mapStageService.getWorld(sessionImpl.currentStage)?.let {
                    spawnAllBaseStations(it, sessionImpl.sessionId)
                }
            }
            sessionImpl.recoveryLock.onRecoveryCompleted(
                restoredCount = count,
                notify = { msg, _ -> notifyRecoveryComplete(msg) },
                executeDeferredLobbyReturn = { sessionImpl.resetToLobby() }
            )
        }

        fun recoverWorldChanges(notifyWhenDone: Boolean = false): Boolean {
            if (!rollback.pendingRecovery) return true
            if (recoveryTask != null || disabling) return false
            sessionImpl.recoveryLock.onRecoveryStarted(notifyWhenDone)
            rollback.beginRecovery()
            startRecoveryHud()
            recoveryTask = server.scheduler.runTaskTimer(this, Runnable {
                val count = try {
                    rollback.tickRecovery {
                        val warning = mm.deserialize(
                            "<yellow><bold>[修復中]</bold></yellow> <white>マップのブロック復元を開始します。完了までお待ちください。</white>"
                        )
                        server.onlinePlayers.forEach { it.sendMessage(warning) }
                    }
                } catch (e: Exception) {
                    recoveryTask?.cancel()
                    recoveryTask = null
                    afterRecovery = null
                    stopRecoveryHud()
                    sessionImpl.recoveryLock.onRecoveryAborted()
                    logger.log(java.util.logging.Level.SEVERE,
                        "ブロック復旧を保留しました。block-rollback.wal を保持し、復旧まで試合開始を停止します。", e)
                    return@Runnable
                } ?: return@Runnable
                recoveryTask?.cancel()
                recoveryTask = null
                val resume = afterRecovery
                afterRecovery = null
                resume?.invoke()
            }, 1L, 1L)
            return false
        }

        fun finishWorldChanges() {
            snowControl.reset()
            harvest.restoreAll()
            temperatureService.clearHandWarmers()
            rollback.finish()
            if (!disabling) recoverWorldChanges(notifyWhenDone = true)
        }

        sessionImpl.setupInProgress = { caveGenerator.busy }
        sessionImpl.recoverBeforeStart = { recoverWorldChanges(notifyWhenDone = true) }
        sessionImpl.deferReplayUntilRecovered = { replay ->
            if (recoverWorldChanges(notifyWhenDone = true)) false else {
                afterRecovery = replay
                true
            }
        }
        sessionImpl.beforeSessionStart = {
            setupWandController.stopPreviews()
            val warnings = mapConfigManager.spawns.warnings(mapConfigManager.currentConfig.mapAnchors)
            for (warning in warnings) {
                logger.warning(warning)
                server.onlinePlayers.filter { it.isOp || it.hasPermission("winter.admin") }.forEach {
                    it.sendMessage(net.kyori.adventure.text.Component.text("⚠ $warning", net.kyori.adventure.text.format.NamedTextColor.RED))
                }
            }
        }
        sessionImpl.onSessionStarted = { startWorld, sid ->
            rollback.include(startWorld.uid)
            jp.contest.winter.api.SeasonStage.entries.forEach { stage ->
                mapStageService.getDedicatedWorld(stage)?.let { rollback.include(it.uid) }
            }
            // 参加者からロビーアイテムを撤去（CREATIVE/SPECTATOR には触れない）
            // 前試合の大鍋の具材・完成品、料理/技術スキル Lv を持ち越さない
            nabeStationService.resetAll()
            mochiUsuStation.reset()
            shrineBoxStation.endSession()
            skillService.resetAllSkills()
            playerDownedService.resetAll()
            nabeStationService.syncAnchorsAndRespawn(startWorld, sid)
            mochiUsuStation.spawn(startWorld, sid)
            shrineBoxStation.spawn(startWorld, sid)
            dialogStationController.spawnAll(startWorld, sid)
            snowVehicleService.spawnGarageStation(startWorld, sid)
            hearthVisualService.rebuildInWorld(startWorld, sid, applyTemplate = true)
        }
        val sessionDrops = SessionDrops(
            stageWorlds = { jp.contest.winter.api.SeasonStage.entries.mapNotNull { mapStageService.getWorld(it) }.distinct() },
            activeSession = {
                sessionImpl.sessionId.takeIf {
                    sessionImpl.phase == jp.contest.winter.api.GamePhase.ACTIVE ||
                        sessionImpl.phase == jp.contest.winter.api.GamePhase.TRANSITIONING
                }
            }
        )
        mapStageService.sessionId = { sessionImpl.sessionId }
        mapStageService.movingAnchors = {
            snowVehicleService.positions() + baseDefenseService.getBrokenBlocks().map {
                jp.contest.winter.api.AnchorPoint(it.x.toDouble(), it.y.toDouble(), it.z.toDouble())
            }
        }
        sessionImpl.sessionDrops = sessionDrops
        itemCatalog = ItemCatalog(this, skillImpl)
        server.pluginManager.registerEvents(sessionDrops, this)
        server.pluginManager.registerEvents(itemCatalog, this)
        sessionImpl.onSessionStopped = {
            hearthVisualService.despawn()
            snowVehicleService.despawnGarageStation()
            Bukkit.getOnlinePlayers().forEach(itemUseListener::clearFoodPotions)
            playerDownedService.resetAll()
            mochiLauncherHandler.resetAll()
            beanMachineGunHandler.resetAll()
            kotatsuTrapService.clearAll()
            allySummonService.clearAll()
            snowVehicleService.clearAll()
            combatService.clearAllCombatEntities(clearDrops = false)
            nabeStationService.resetAll()
            nabeStationService.despawnAll()
            mochiUsuStation.reset()
            mochiUsuStation.despawn()
            shrineBoxStation.endSession()
            finishWorldChanges()
            skillService.resetAllSkills()
            dialogStationController.despawnAll()
            modelBridge.clearAll()
            chunkTickets.releaseAll()
            if (!disabling) {
                // 前試合で作成したカスタム装備・武器・車両・設置キット等を整理してからロビーアイテムを配布
                Bukkit.getOnlinePlayers()
                    .filter { it.gameMode != org.bukkit.GameMode.CREATIVE && it.gameMode != org.bukkit.GameMode.SPECTATOR }
                    .forEach { skillService.removeSessionItems(it) }
                lobbyItemController.giveToAllOnline()
            }
        }
        sessionImpl.onSpringStationsRespawn = ::spawnAllBaseStations
        sessionImpl.onSessionEnded = { resultPhase ->
            // 敗北時は大囲炉裏(鎮火状態)・拠点ステーションの DisplayEntity を空白化させず維持する
            if (resultPhase != GamePhase.FAILED) {
                baseDefenseService.despawnRepairDepot()
                snowVehicleService.despawnGarageStation()
                hearthVisualService.despawn()
                dialogStationController.despawnAll()
                sleepController.despawnFutonInteractions()
                nabeStationService.despawnAll()
                mochiUsuStation.despawn()
            } else {
                hearthVisualService.updateOverheadTextIfDirty()
            }
            // 敗北・クリア後は味方NPC・こたつ・車両・ダウン状態も撤去し、試合外でのトースト継続を防ぐ
            Bukkit.getOnlinePlayers().forEach(itemUseListener::clearFoodPotions)
            sessionImpl.getParticipants().forEach(temperatureService::resetPlayerState)
            playerDownedService.resetAll()
            mochiLauncherHandler.resetAll()
            beanMachineGunHandler.resetAll()
            kotatsuTrapService.clearAll()
            allySummonService.clearAll()
            snowVehicleService.clearAll()
            combatService.clearAllCombatEntities(clearDrops = false)
            if (!sessionImpl.springDisplay) {
                nabeStationService.resetAll()
                mochiUsuStation.reset()
            }
            shrineBoxStation.endSession()
            finishWorldChanges()
            modelBridge.clearAll()
            chunkTickets.releaseAll()
        }
        sessionImpl.onLobbyStationsRespawn = { lobbyWorld, sid ->
            spawnAllBaseStations(lobbyWorld, sid)
        }

        baseDefenseImpl.onStructureBroken = { category, brokenCount ->
            hudImpl.pushToast(
                mm.deserialize("<yellow>${category.label}が破壊された！（破損 $brokenCount 箇所）</yellow>"),
                jp.contest.winter.api.ToastPriority.EVENT,
                60L
            )
        }
        baseDefenseImpl.onHearthDanger = { hp, maxHp ->
            hudImpl.pushToast(
                mm.deserialize("<red><bold>大囲炉裏が危険！（残り ${hp.toInt()}/${maxHp.toInt()}）</bold></red>"),
                jp.contest.winter.api.ToastPriority.CRITICAL,
                80L
            )
        }
        baseDefenseImpl.onHearthFuelAdded = { hearthVisualService.onFuelAdded() }
        baseDefenseImpl.onHearthDamaged = { cause ->
            if (cause == "snow_oni_boulder") hearthVisualService.onSnowHit()
        }
        baseDefenseImpl.onHearthLevelUp = { newLevel, spec, isDebug ->
            if (!isDebug && spec.upgradeBlessingDurationSec > 0 && spec.upgradeBlessingResistBonus > 0.0) {
                temperatureImpl.grantHearthBlessingToAll(
                    bonusResistanceC = spec.upgradeBlessingResistBonus,
                    durationSeconds = spec.upgradeBlessingDurationSec
                )
            }
            val activeWorld = mapStageService.getWorld(sessionImpl.currentStage)
            if (activeWorld != null) {
                hearthVisualService.playLevelUpBurst(activeWorld, newLevel, spec, isDebug)
            }
        }
        baseDefenseImpl.onHearthUpgradesReloaded = {
            hearthVisualService.updateOverheadTextIfDirty()
            hudImpl.tickUpdate()
        }

        // 武器登録: お餅ランチャー・豆まきマシンガン
        weaponRegistry.register(mochiLauncherHandler)
        weaponRegistry.register(beanMachineGunHandler)

        serviceContainer = DefaultWinterServices(
            configProvider = configProvider,
            session = sessionImpl,
            mapStage = mapStageService,
            baseDefense = baseDefenseService,
            temperature = temperatureService,
            skill = skillService,
            weaponRegistry = weaponRegistry,
            combat = combatService,
            hud = hudService,
            display = displayFacade
        )
        services = serviceContainer

        serviceContainer.orderedServices().forEach { it.onEnable() }
        playerDownedService.onEnable()
        kotatsuTrapService.onEnable()
        allySummonService.onEnable()
        snowVehicleService.onEnable()
        nabeStationService.onEnable()
        mochiUsuStation.onEnable()
        shrineBoxStation.onEnable()
        dialogStationController.onEnable()
        hearthVisualService.onEnable()
        setupWandController.onEnable()
        resourcePackService.onEnable()
        lobbyVoteService.onEnable()

        server.pluginManager.registerEvents(displayFacade, this)
        server.pluginManager.registerEvents(sessionImpl, this)
        server.pluginManager.registerEvents(baseDefenseImpl, this)
        server.pluginManager.registerEvents(sleepController, this)
        server.pluginManager.registerEvents(weaponUseListener, this)
        server.pluginManager.registerEvents(temperatureImpl, this)
        server.pluginManager.registerEvents(playerDownedService, this)
        server.pluginManager.registerEvents(hudImpl, this)
        server.pluginManager.registerEvents(dialogService, this)
        server.pluginManager.registerEvents(itemUseListener, this)
        server.pluginManager.registerEvents(VanillaItemGuard(sessionProxy), this)
        server.pluginManager.registerEvents(twoHandedStance, this)
        twoHandedStance.onEnable()
        server.pluginManager.registerEvents(combatService, this)
        server.pluginManager.registerEvents(kotatsuTrapService, this)
        server.pluginManager.registerEvents(allySummonService, this)
        server.pluginManager.registerEvents(snowVehicleService, this)
        server.pluginManager.registerEvents(nabeStationService, this)
        server.pluginManager.registerEvents(mochiUsuStation, this)
        server.pluginManager.registerEvents(shrineBoxStation, this)
        server.pluginManager.registerEvents(dialogStationController, this)
        server.pluginManager.registerEvents(hearthVisualService, this)
        server.pluginManager.registerEvents(setupWandController, this)
        server.pluginManager.registerEvents(lobbyItemController, this)
        server.pluginManager.registerEvents(lobbyVoteService, this)
        server.pluginManager.registerEvents(resourcePackService, this)

        lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            WinterCommand.register(
                event.registrar(),
                services,
                sessionImpl,
                baseDefenseImpl,
                temperatureImpl,
                hudImpl,
                sleepController,
                skillImpl,
                nabeStationService,
                mochiUsuStation,
                shrineBoxStation,
                dialogService,
                mapConfigManager,
                setupWandController,
                setupDialog,
                combatService,
                resourcePackService,
                kotatsuTrapService,
                allySummonService,
                snowVehicleService,
                modelBridge,
                modelConfig,
                modelAssetDeployer,
                ::requestBetterModelReload,
                hearthVisualService,
                hearthTemplateManager,
                caveGenerator,
                itemCatalog,
                lobbyVoteService
            )
        }

        // 遅れて読み込まれるステージも UUID で照合し、復旧後にロビーを描画する。
        fun prepareLobby() {
            if (rollback.active || !recoverWorldChanges()) return
            mapStageService.getWorld(sessionImpl.currentStage)?.let {
                spawnAllBaseStations(it, sessionImpl.sessionId)
            }
        }
        server.pluginManager.registerEvents(object : Listener {
            @EventHandler
            fun onWorldLoad(event: WorldLoadEvent) {
                server.scheduler.runTask(this@WinterPlugin, Runnable {
                    mapStageService.syncAllMapForceLoadedChunks()
                    if (rollback.pendingRecovery) prepareLobby()
                })
            }
        }, this)

        Bukkit.getScheduler().runTask(
            this,
            Runnable {
                mapStageService.syncAllMapForceLoadedChunks()
                displayFacade.cleanupSessionEntities()
                combatService.despawnAllEnemies()
                prepareLobby()
            }
        )

        val changedModelIds = startupChangedModelIds
        startupChangedModelIds = emptySet()
        if (changedModelIds.isNotEmpty() && server.pluginManager.isPluginEnabled("BetterModel")) {
            server.scheduler.runTaskLater(this, Runnable {
                val missingIds = changedModelIds - modelBridge.getLoadedModelIds()
                if (missingIds.isNotEmpty()) {
                    logger.info("BetterModel の起動時読み込みを再試行します。未ロード: ${missingIds.joinToString()}")
                    requestBetterModelReload()
                }
            }, 40L)
        }

        logger.info("FrozenJapanPvE enabled. (preset=${mapConfigManager.currentConfig.presets.defaultPreset})")
    }

    private fun requestBetterModelReload(): Boolean {
        if (!server.pluginManager.isPluginEnabled("BetterModel")) return false
        return try {
            server.dispatchCommand(server.consoleSender, "bm reload").also { dispatched ->
                if (!dispatched) logger.warning("BetterModel の再読み込みコマンドを実行できませんでした。")
            }
        } catch (e: Exception) {
            logger.warning("BetterModel の再読み込みコマンドを実行できませんでした: ${e.message}")
            false
        }
    }

    private fun loadLauncherConfig(): YamlConfiguration {
        val path = "config/launcher.yml"
        if (!dataFolder.resolve(path).exists()) saveResource(path, false)
        return YamlConfiguration.loadConfiguration(dataFolder.resolve(path))
    }

    override fun onDisable() {
        if (::caveGenerator.isInitialized) caveGenerator.close()
        if (::mapConfigManager.isInitialized) mapConfigManager.close()
        disabling = true
        if (::itemCatalog.isInitialized) itemCatalog.closeAll()
        // 1. 他サービスがまだ有効なうちにセッションを停止（ロビー用ステーションの再生成は行わない）
        try {
            if (::serviceContainer.isInitialized && ::sessionImpl.isInitialized) sessionImpl.shutdownForDisable()
        } finally {
            if (::baseDefenseImpl.isInitialized) {
                runCatching { baseDefenseImpl.rollback.shutdown() }.onFailure {
                    logger.log(java.util.logging.Level.SEVERE, "ブロック復元記録のフラッシュに失敗しました", it)
                }
            }
        }
        if (!::serviceContainer.isInitialized) return
        // 2. 拡張サービスを停止
        if (::twoHandedStance.isInitialized) twoHandedStance.onDisable()
        if (::setupWandController.isInitialized) setupWandController.onDisable()
        if (::downedService.isInitialized) downedService.onDisable()
        if (::nabeStationService.isInitialized) nabeStationService.onDisable()
        if (::mochiUsuStation.isInitialized) mochiUsuStation.onDisable()
        if (::shrineBoxStation.isInitialized) shrineBoxStation.onDisable()
        if (::dialogStationController.isInitialized) dialogStationController.onDisable()
        if (::hearthVisualService.isInitialized) hearthVisualService.onDisable()
        if (::resourcePackService.isInitialized) resourcePackService.onDisable()
        if (::lobbyVoteService.isInitialized) lobbyVoteService.onDisable()
        if (::kotatsuTrapService.isInitialized) kotatsuTrapService.onDisable()
        if (::allySummonService.isInitialized) allySummonService.onDisable()
        if (::snowVehicleService.isInitialized) snowVehicleService.onDisable()
        if (::sleepController.isInitialized) sleepController.despawnFutonInteractions()
        if (::baseDefenseImpl.isInitialized) baseDefenseImpl.despawnRepairDepot()
        // 3. コアサービスを逆順停止した後、最後に残留エンティティを一括掃除
        val ordered = serviceContainer.orderedServices()
        for (i in ordered.lastIndex downTo 0) {
            ordered[i].onDisable()
        }
        serviceContainer.display.cleanupSessionEntities()
        serviceContainer.combat.despawnAllEnemies()
        modelBridge.clearAll()
        if (::chunkTickets.isInitialized) chunkTickets.releaseAll()
        logger.info("FrozenJapanPvE disabled.")
    }
}
