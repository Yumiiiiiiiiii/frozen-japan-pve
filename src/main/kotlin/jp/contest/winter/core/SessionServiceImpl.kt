package jp.contest.winter.core

import jp.contest.winter.api.CombatService
import jp.contest.winter.api.DisplayFacade
import jp.contest.winter.api.FadeStyle
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.HudService
import jp.contest.winter.api.HudToast
import jp.contest.winter.api.PresetEntry
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.SleepStatus
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.TimePreset
import jp.contest.winter.api.ToastPriority
import jp.contest.winter.world.BaseDefenseServiceImpl
import jp.contest.winter.world.MapStageServiceImpl
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.Component
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Player
import org.bukkit.entity.Monster
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.persistence.PersistentDataType
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.time.Duration

/**
 * セッション進行・制限時間・就寝遷移・第3節雪鬼撃破→立春クリア・敗北処理を統括するサービス。
 */
class SessionServiceImpl(
    private val plugin: JavaPlugin,
    private val configProvider: () -> GameConfig,
    private val mapStageService: MapStageServiceImpl,
    private val baseDefenseService: BaseDefenseServiceImpl,
    private val temperatureService: TemperatureService,
    private val combatService: CombatService,
    private val hudService: HudService,
    private val displayFacade: DisplayFacade
) : SessionService, Listener {

    private val config: GameConfig get() = configProvider()

    private val mm = MiniMessage.miniMessage()

    var sleepController: SleepController? = null
    var downedIdsProvider: () -> Set<UUID> = { emptySet() }
    internal var onParticipantCleanup: (Player) -> Unit = {}
    internal var onParticipantDepartureRecheck: () -> Unit = {}
    internal var onStarterKit: (Player) -> Unit = {}
    internal var onExpiredParticipant: (Player) -> Unit = {}
    internal var onEmptyPauseChanged: (Boolean) -> Unit = {}
    internal var recoverBeforeStart: (() -> Boolean)? = null
    internal var setupInProgress: (() -> Boolean)? = null
    internal var deferReplayUntilRecovered: ((() -> Unit) -> Boolean)? = null
    var beforeSessionStart: (() -> Unit)? = null
    internal var onWorldTick: ((Long) -> Unit)? = null
    var onSessionStarted: ((World, String) -> Unit)? = null
    var onSessionStopped: (() -> Unit)? = null
    var onSessionEnded: ((GamePhase) -> Unit)? = null
    internal var onSpringStationsRespawn: ((World, String) -> Unit)? = null
    var onLobbyStationsRespawn: ((World, String) -> Unit)? = null
    internal val stats = SessionStatsTracker()
    private val miningModes = SessionMiningModes()
    internal var onShowResult: ((Player, SessionResultSnapshot) -> Unit)? = null
    internal var onResultPresented: (() -> Unit)? = null
    internal var onLobbyEntered: (() -> Unit)? = null
    internal var onSessionStartedVoteReset: (() -> Unit)? = null
    internal var onParticipantLeftForVote: (() -> Unit)? = null
    internal var onRemoveLobbyItems: ((Player) -> Unit)? = null
    internal val recoveryLock = RecoveryLockCoordinator { baseDefenseService.rollback.isRecovering }
    val isRecovering: Boolean
        get() = recoveryLock.isRecovering
    internal val lateSpectatorTracker = LateJoinSpectatorTracker()
    val lateJoinSpectators: MutableSet<UUID>
        get() = lateSpectatorTracker.lateJoinSpectators
    private val lateJoinSpectatorKey = NamespacedKey(plugin, "late_join_spectator")
    private val resultLifecycle = ResultLifecycle { ticks, task ->
        val pending = Bukkit.getScheduler().runTaskLater(plugin, Runnable { task() }, ticks)
        pending::cancel
    }
    private val resultShown = mutableSetOf<UUID>()
    private var resultReady = false

    private var runtimeSettings: CoreRuntimeSettings = CoreRuntimeSettings()
    private var tickTask: BukkitTask? = null
    private var halfSecondCounter: Int = 0
    private var sleepNoticeSent: Boolean = false
    internal var sessionDrops: SessionDrops? = null
    private var shutdownCompleted: Boolean = false
    val isSleepNoticeActive: Boolean
        get() = sleepNoticeSent

    override var sessionId: String = newSessionId()
        private set

    override var phase: GamePhase = GamePhase.LOBBY
        private set

    override var currentStage: SeasonStage = SeasonStage.SHIWASU
        private set

    override var selectedPreset: TimePreset = configProvider().presets.defaultPreset
        private set

    private var customEntry: PresetEntry =
        configProvider().presets.presets[TimePreset.CUSTOM] ?: PresetEntry(480, 600, 90, 120.0, 1.0, 1.0)
    private var runningEntry: PresetEntry? = null

    override val activePresetEntry: PresetEntry
        get() = runningEntry ?: if (selectedPreset == TimePreset.CUSTOM) {
            customEntry
        } else {
            config.presets.presets[selectedPreset] ?: customEntry
        }

    override var remainingSeconds: Int? = null
        private set

    private val participantTracker = SessionParticipantTracker()
    private val participantSessionKey = NamespacedKey(plugin, "participant_session")
    private val participantIds get() = participantTracker.ids
    internal val isEmptyPaused get() = participantTracker.presence == SessionParticipantTracker.Presence.EMPTY_PAUSED
    private val waitingForResume = linkedSetOf<UUID>()
    private val unsafeReturnBlocks = setOf(
        Material.FIRE, Material.SOUL_FIRE, Material.POWDER_SNOW, Material.LAVA, Material.MAGMA_BLOCK,
        Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.CACTUS, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE
    )
    private val sleepingPlayers: MutableSet<UUID> = linkedSetOf()

    internal fun onlineParticipants(): List<Player> = Bukkit.getOnlinePlayers().filter {
        participantTracker.isOnline(it.uniqueId)
    }

    internal fun onlineTransitionPlayers(): List<Player> = Bukkit.getOnlinePlayers().filter {
        participantTracker.isOnline(it.uniqueId) || it.uniqueId in lateJoinSpectators
    }

    internal fun activeParticipants(): List<Player> = onlineParticipants().filter { it.gameMode != GameMode.SPECTATOR }

    internal fun activePlayerCount(): Int = activeParticipants().size.coerceAtLeast(1)

    internal fun isPluginLateSpectator(player: Player): Boolean =
        lateSpectatorTracker.isPluginSpectator(
            player.uniqueId,
            player.persistentDataContainer.has(lateJoinSpectatorKey, PersistentDataType.BYTE)
        )

    private fun markLateSpectator(player: Player) {
        lateSpectatorTracker.markSpectator(player.uniqueId)
        player.persistentDataContainer.set(lateJoinSpectatorKey, PersistentDataType.BYTE, 1.toByte())
    }

    private fun unmarkLateSpectator(player: Player) {
        lateSpectatorTracker.unmark(player.uniqueId)
        player.persistentDataContainer.remove(lateJoinSpectatorKey)
    }

    override fun onEnable() {
        runtimeSettings = CoreRuntimeSettings.load(plugin)

        mapStageService.preTeleportHook = {
            sleepController?.wakeAll()
        }
        mapStageService.registerBlackoutHook(id = "winter_core_sync", priority = 100) { from, to, targetWorld ->
            baseDefenseService.moveRegistrations(mapStageService.mapper.delta(from, to))
            if (baseDefenseService.rollback.active) baseDefenseService.rollback.include(targetWorld.uid)
            targetWorld.players.forEach(::syncMiningMode)
            // 立春は破損を転写せず、クリア時の一括掃除後に設備を設置する。
            if (to == SeasonStage.RISSHUN) return@registerBlackoutHook
            baseDefenseService.syncBrokenBlocksToActiveWorld(targetWorld)
            baseDefenseService.spawnRepairDepotInteraction(targetWorld)
            sleepController?.spawnFutonInteractions(targetWorld, sessionId)
            (displayFacade as? jp.contest.winter.display.DefaultDisplayFacade)?.translateStations(mapStageService.mapper.delta(from, to))
            displayFacade.respawnAllStationsInWorld(targetWorld, sessionId)
        }
        baseDefenseService.onHearthDefeated = {
            onHearthDestroyed()
        }
    }

    override fun onDisable() {
        // WinterPlugin.onDisable が先に shutdownForDisable() を呼んでいれば二重停止しない
        if (!shutdownCompleted) {
            stopSession(respawnLobbyStations = false)
        }
        mapStageService.unregisterBlackoutHook("winter_core_sync")
        mapStageService.preTeleportHook = null
        baseDefenseService.onHearthDefeated = null
    }

    /**
     * プラグイン無効化時専用の停止処理。他サービスがまだ有効なうちに呼び出し、
     * ロビー用拠点ステーションの再生成（孤児エンティティ化）を行わずに終了する。
     */
    fun shutdownForDisable() {
        if (shutdownCompleted) return
        stopSession(respawnLobbyStations = false)
        shutdownCompleted = true
    }

    override fun selectPreset(preset: TimePreset) {
        selectedPreset = preset
    }

    override fun applyCustomSettings(entry: PresetEntry) {
        customEntry = entry
        selectedPreset = TimePreset.CUSTOM
    }

    override fun startSession(initiator: Player?): Boolean = startSessionWithEntry()

    private fun startSessionWithEntry(entry: PresetEntry? = null): Boolean {
        if (phase == GamePhase.ACTIVE || phase == GamePhase.TRANSITIONING) {
            return false
        }
        recoveryLock.checkStartAllowed()?.let { lockMsg ->
            broadcast("<yellow>$lockMsg</yellow>")
            return false
        }
        if (phase == GamePhase.CLEAR || phase == GamePhase.FAILED) {
            stopSession()
            if (isRecovering) {
                broadcast("<yellow>${RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE}</yellow>")
                return false
            }
        }

        if (setupInProgress?.invoke() == true) {
            broadcast("<red>マップのセットアップ処理が完了してから試合を開始してください。</red>")
            return false
        }
        if (recoverBeforeStart?.invoke() == false) {
            broadcast("<yellow>${RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE}</yellow>")
            return false
        }
        val missing = SeasonStage.entries.firstOrNull { mapStageService.mapper[it].shifted && mapStageService.getDedicatedWorld(it) == null }
        if (missing != null) {
            broadcast("<red>${missing.displayName}の配置先ワールドが未ロードです。</red>")
            return false
        }

        // プラグイン起因の観戦者が残っていた場合は先に戻してから参加判定
        restoreLateJoinSpectators()
        val eligiblePlayers = Bukkit.getOnlinePlayers().filter {
            SessionParticipationPolicy.isEligibleForStart(it.gameMode)
        }
        if (eligiblePlayers.isEmpty()) {
            broadcast("<red>参加対象（サバイバル／アドベンチャー）のプレイヤーがいないため、ゲームを開始できません。</red>")
            return false
        }

        beforeSessionStart?.invoke()
        onSessionStartedVoteReset?.invoke()
        resultLifecycle.cancelPresentation()
        resultReady = false
        resultShown.clear()
        runningEntry = entry ?: activePresetEntry
        sessionId = newSessionId()
        phase = GamePhase.ACTIVE
        currentStage = SeasonStage.SHIWASU
        mapStageService.activeStage = currentStage
        remainingSeconds = StageProgressionLogic.initialRemainingSeconds(SeasonStage.SHIWASU, activePresetEntry)
        halfSecondCounter = 0
        sleepNoticeSent = false
        sleepingPlayers.clear()
        participantTracker.clear()
        waitingForResume.clear()

        stats.start(sessionId, selectedPreset, activePresetEntry, eligiblePlayers.associate { it.uniqueId to it.name })
        eligiblePlayers.forEach { player ->
            participantTracker.arrive(player.uniqueId, currentStage)
            markParticipant(player)
            resetPlayerForMatch(player)
            hudService.attachPlayer(player)
        }

        val scaledMaxHp = config.presets.playerScaling.scaleHearthHp(
            activePresetEntry.hearthMaxHp,
            activePlayerCount()
        )
        baseDefenseService.resetForNewSession(scaledMaxHp)
        baseDefenseService.bindSessionContext(sessionId) { mapStageService.getWorld(currentStage) }

        val startWorld = mapStageService.getWorld(SeasonStage.SHIWASU)
        if (startWorld != null) {
            mapStageService.updateForceLoadedChunks(startWorld)
            mapStageService.applyWorldEnvironment(startWorld, SeasonStage.SHIWASU)
            val scannedCount = baseDefenseService.scanDestructiblesFromWorld(startWorld)
            baseDefenseService.spawnRepairDepotInteraction(startWorld)
            sleepController?.spawnFutonInteractions(startWorld, sessionId)
            onSessionStarted?.invoke(startWorld, sessionId)
            plugin.logger.info("[SessionService] 破壊可能ブロック登録数: $scannedCount")

            val spawns = config.mapAnchors.playerSpawns
            val hearthCenter = baseDefenseService.hearthRegion.center()
            val safeFallback = baseDefenseService.hearthRegion.safeRespawnPoint()
            eligiblePlayers.forEachIndexed { index, player ->
                val rawSpawn = if (spawns.isEmpty()) safeFallback else spawns[index % spawns.size]
                val distFromHearth = kotlin.math.hypot(rawSpawn.x - hearthCenter.x, rawSpawn.z - hearthCenter.z)
                val chosenSpawn = if (distFromHearth <= 64.0) {
                    rawSpawn
                } else {
                    spawns.firstOrNull { kotlin.math.hypot(it.x - hearthCenter.x, it.z - hearthCenter.z) <= 64.0 }
                        ?: safeFallback
                }
                val targetLoc = resolveSafeLandingLocation(chosenSpawn.toLocation(startWorld))
                player.closeDialog()
                if (player.isInsideVehicle) player.leaveVehicle()
                player.fallDistance = 0f
                player.velocity = org.bukkit.util.Vector(0.0, 0.0, 0.0)
                player.teleport(targetLoc)
                player.fallDistance = 0f
                player.noDamageTicks = maxOf(player.noDamageTicks, 60)
                syncMiningMode(player)
            }
        }

        baseDefenseService.startAutoRepairTask()
        eligiblePlayers.forEach { player ->
            onRemoveLobbyItems?.invoke(player)
            grantStarterKit(player)
        }
        combatService.startStageSpawning(SeasonStage.SHIWASU, activePlayerCount())
        startTickScheduler()

        broadcast("<gold><bold>[極寒ニッポン防衛記]</bold></gold> <yellow>${currentStage.displayName}</yellow> が開始されました！（プリセット: ${selectedPreset.displayName}）")
        return true
    }

    /**
     * 操作ロックを確認した上でセッションを停止する（/winter stop・投票帰還用）。
     * 修復中であればロックメッセージを返し、停止・中断を行わない。
     */
    fun tryStopSession(): String? {
        recoveryLock.checkStopAllowed()?.let { return it }
        stopSession(respawnLobbyStations = true)
        return null
    }

    fun stopSession(respawnLobbyStations: Boolean = true) {
        restoreMiningModes()
        resultLifecycle.cancelPresentation()
        resultReady = false
        resultShown.clear()
        stats.stop()
        runningEntry = null
        mapStageService.cancelPendingTransition()
        stopTickScheduler()
        combatService.stopSpawning()
        combatService.despawnAllEnemies(sessionId)
        sleepController?.wakeAll()
        sleepController?.despawnFutonInteractions()
        // 氷漬け・体温・バフ状態を全員分リセット（ロビーでの透明拘束を防止）
        val resetTargets = linkedSetOf<UUID>()
        resetTargets.addAll(participantIds)
        Bukkit.getOnlinePlayers().forEach { resetTargets.add(it.uniqueId) }
        resetTargets.forEach { temperatureService.resetPlayerState(it) }
        baseDefenseService.reset()
        try {
            onSessionStopped?.invoke()
        } finally {
            sessionDrops?.cleanup()
        }
        displayFacade.cleanupSessionEntities(sessionId)
        hudService.clearAll()
        mapStageService.stopCherryParticles()
        mapStageService.clearAllWorldsWeather()
        mapStageService.releaseTransientForceLoadedChunks()

        val returningParticipants = LinkedHashSet(participantIds)
        val restoredSpectators = restoreLateJoinSpectators()
        returningParticipants.addAll(restoredSpectators)
        if (respawnLobbyStations) onlineParticipants().forEach { it.persistentDataContainer.remove(participantSessionKey) }
        participantTracker.clear()
        waitingForResume.clear()
        sleepingPlayers.clear()
        remainingSeconds = null
        sleepNoticeSent = false
        currentStage = SeasonStage.SHIWASU
        mapStageService.activeStage = SeasonStage.SHIWASU
        phase = GamePhase.LOBBY
        sessionId = newSessionId()
        onEmptyPauseChanged(false)
        if (!respawnLobbyStations) return
        onLobbyEntered?.invoke()
        resetAllPlayersVitals()
        mapStageService.getWorld(SeasonStage.SHIWASU)?.let { lobbyWorld ->
            returnPlayersToLobby(lobbyWorld, returningParticipants)
            onLobbyStationsRespawn?.invoke(lobbyWorld, sessionId)
        }
    }

    /**
     * プラグイン側が第3節以降の途中参加で SPECTATOR にしたプレイヤーのみ SURVIVAL へ戻す。
     * 元から SPECTATOR / CREATIVE だった管理者は戻さない。
     */
    private fun restoreLateJoinSpectators(): Set<UUID> {
        val online = Bukkit.getOnlinePlayers()
        val modes = online.associate { it.uniqueId to it.gameMode }
        val pdcFlagged = online
            .filter { it.persistentDataContainer.has(lateJoinSpectatorKey, PersistentDataType.BYTE) }
            .mapTo(linkedSetOf()) { it.uniqueId }
        val restored = lateSpectatorTracker.consumeRestorablePlayers(modes, pdcFlagged)
        for (id in restored) {
            val player = Bukkit.getPlayer(id) ?: continue
            player.persistentDataContainer.remove(lateJoinSpectatorKey)
            if (player.gameMode == GameMode.SPECTATOR) {
                player.gameMode = GameMode.SURVIVAL
            }
        }
        return restored
    }

    /**
     * 参加者と第2・第3節・立春ワールドに残っているプレイヤーをロビーの待機所へ戻す。
     * CREATIVE / 元からの SPECTATOR 管理者はテレポートしない。
     */
    private fun returnPlayersToLobby(lobbyWorld: World, returningParticipants: Set<UUID>) {
        val stageWorldNames = SeasonStage.entries
            .mapNotNull { mapStageService.getDedicatedWorld(it)?.name }
            .toSet()
        val lobbyLoc = config.mapAnchors.lobbySpawn.toLocation(lobbyWorld)
        for (player in Bukkit.getOnlinePlayers()) {
            if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) continue
            if (player.uniqueId !in returningParticipants && (player.world == lobbyWorld || player.world.name !in stageWorldNames)) continue
            if (player.isInsideVehicle) player.leaveVehicle()
            player.teleport(lobbyLoc)
        }
    }

    override fun endSession(resultPhase: GamePhase) = endSession(resultPhase, 0L)

    private fun endSession(resultPhase: GamePhase, remainingFadeTicks: Long) {
        if (phase == resultPhase) return
        val result = stats.finish(resultPhase, baseDefenseService.hearthHp, baseDefenseService.hearthMaxHp)
        // 暗転フェード待機中の遷移を破棄（敗北後に次ワールドで試合が復活するのを防止）
        mapStageService.cancelPendingTransition()
        phase = resultPhase
        if (participantTracker.cancelGrace()) {
            onEmptyPauseChanged(false)
            waitingForResume.clear()
        }
        restoreMiningModes()
        remainingSeconds = null
        sleepNoticeSent = false
        sleepController?.wakeAll()
        combatService.stopSpawning()
        baseDefenseService.stopAutoRepairTask()
        baseDefenseService.restoreAllDestructiblesAcrossWorlds()
        mapStageService.clearAllWorldsWeather()
        finishSessionScene(resultPhase, currentStage, cleanup = {
            try {
                onSessionEnded?.invoke(resultPhase)
                if (resultPhase == GamePhase.FAILED) {
                    (displayFacade as? jp.contest.winter.display.DefaultDisplayFacade)?.clearCombatDisplays(sessionId)
                } else {
                    displayFacade.cleanupSessionEntities(sessionId)
                }
            } finally {
                sessionDrops?.cleanup()
            }
        }, showSpring = {
            mapStageService.getWorld(currentStage)?.let { onSpringStationsRespawn?.invoke(it, sessionId) }
        }, releaseChunks = mapStageService::releaseTransientForceLoadedChunks)
        resetAllPlayersVitals()
        sleepController?.updateFutonDisplaysIfDirty()
        stopTickScheduler()
        if (result != null) {
            resultLifecycle.present(resultPhase, remainingFadeTicks, celebrate = {
                showResultTitle(result)
            }, show = {
                resultReady = true
                onResultPresented?.invoke()
                for (player in result.players.mapNotNull { Bukkit.getPlayer(it.id) }) {
                    showResultOnce(player, result)
                }
            })
        }
    }

    internal fun isCurrentResult(result: SessionResultSnapshot): Boolean =
        stats.latest === result && sessionId == result.sessionId && phase == result.outcome

    internal fun markResultShown(player: Player, result: SessionResultSnapshot) {
        if (isCurrentResult(result)) resultShown.add(player.uniqueId)
    }

    private fun showResultOnce(player: Player, result: SessionResultSnapshot) {
        if (player.uniqueId !in resultShown && isCurrentResult(result)) onShowResult?.invoke(player, result)
    }

    internal fun actOnResult(result: SessionResultSnapshot, replay: Boolean): Boolean =
        resultLifecycle.runAction(result.sessionId, sessionId.takeIf { isCurrentResult(result) }) {
            stopSession()
            if (replay) {
                val lobbySession = sessionId
                fun restart(): Boolean {
                    selectPreset(result.preset)
                    if (result.preset == TimePreset.CUSTOM) applyCustomSettings(result.presetEntry)
                    return startSessionWithEntry(result.presetEntry)
                }
                deferReplayUntilRecovered?.invoke {
                    if (phase == GamePhase.LOBBY && sessionId == lobbySession) restart()
                } == true || restart()
            } else {
                true
            }
        }

    private fun showResultTitle(result: SessionResultSnapshot) {
        val clear = result.outcome == GamePhase.CLEAR
        val title = if (clear) "<#FFB7C5><bold>立春到来！</bold>" else "<#B5DFFF><bold>大囲炉裏が消えてしまった…</bold>"
        val subtitle = if (clear) "<#EDD08A>冬の町に春が戻った</#EDD08A>" else "<#ADC3E6>防衛失敗</#ADC3E6>"
        val times = Title.Times.times(Duration.ofMillis(250), Duration.ofSeconds(2), Duration.ofMillis(500))
        if (!clear) {
            mapStageService.getWorld(currentStage)?.let { world ->
                val hearth = config.mapAnchors.hearth.toLocation(world).add(0.0, 0.8, 0.0)
                world.spawnParticle(Particle.SMOKE, hearth, 30, 0.6, 0.5, 0.6, 0.05)
            }
        }
        for (player in result.players.mapNotNull { Bukkit.getPlayer(it.id) }) {
            val location = player.location
            player.showTitle(Title.title(mm.deserialize(title), mm.deserialize(subtitle), times))
            if (clear) {
                player.playSound(location, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1.15f)
                player.world.spawnParticle(Particle.CHERRY_LEAVES, location.add(0.0, 3.0, 0.0), 30, 2.8, 1.4, 2.8, 0.04)
            } else {
                player.playSound(location, Sound.BLOCK_FIRE_EXTINGUISH, 0.9f, 0.8f)
            }
        }
    }

    override fun resetToLobby() {
        val blocked = tryStopSession()
        if (blocked != null) {
            broadcast("<yellow>$blocked</yellow>")
        }
    }

    override fun getParticipants(): Set<UUID> = participantIds

    override fun setSleeping(playerId: UUID, sleeping: Boolean) {
        if (sleeping) {
            sleepingPlayers.add(playerId)
        } else {
            sleepingPlayers.remove(playerId)
        }
    }

    override fun isSleeping(playerId: UUID): Boolean = playerId in sleepingPlayers

    override fun getSleepStatus(): SleepStatus {
        // アクティブステージのワールドにいない参加者（旧ワールド取り残し等）は分母から除外する
        val activeWorldName = mapStageService.getWorld(currentStage)?.name
        val onlineIds = activeParticipants()
            .filter { activeWorldName == null || it.world.name == activeWorldName }
            .map { it.uniqueId }
            .toSet()
        val frozenIds = participantIds.filter { temperatureService.isFrozen(it) }.toSet() + downedIdsProvider()
        return StageProgressionLogic.computeSleepStatus(
            participants = participantIds,
            onlineIds = onlineIds,
            frozenIds = frozenIds,
            sleepingIds = sleepingPlayers,
            scaling = config.presets.playerScaling
        )
    }

    fun applyRemainingTimePenalty(penaltySeconds: Int) {
        if (penaltySeconds <= 0) return
        val current = remainingSeconds ?: return
        remainingSeconds = (current - penaltySeconds).coerceAtLeast(1)
    }

    override fun forceAdvanceStage() {
        val next = currentStage.nextStage() ?: return
        val style = if (next == SeasonStage.RISSHUN) FadeStyle.WHITEOUT else FadeStyle.BLACKOUT
        transitionToStage(next, style, isTimeoutForced = false)
    }

    fun transitionToStage(
        targetStage: SeasonStage,
        fadeStyle: FadeStyle = if (targetStage == SeasonStage.RISSHUN) FadeStyle.WHITEOUT else FadeStyle.BLACKOUT,
        isTimeoutForced: Boolean = false
    ) {
        if (mapStageService.isTransitioning || isEmptyPaused) return
        phase = GamePhase.TRANSITIONING

        if (isTimeoutForced && runtimeSettings.unsleptTimeoutPolicy == UnsleptTimeoutPolicy.RETURN_TO_BASE) {
            val onlineParticipantIds = activeParticipants()
                .map { it.uniqueId }
                .toSet()
            val unsleptIds = StageProgressionLogic.findUnsleptParticipants(onlineParticipantIds, sleepingPlayers)
            if (unsleptIds.isNotEmpty()) {
                val spawns = config.mapAnchors.playerSpawns.ifEmpty { listOf(baseDefenseService.hearthRegion.safeRespawnPoint()) }
                val from = currentStage
                mapStageService.participantTeleportOverride = { player, targetWorld ->
                    if (player.uniqueId in unsleptIds) {
                        val idx = Math.floorMod(player.uniqueId.hashCode(), spawns.size)
                        mapStageService.mapper.translate(spawns[idx], from, targetStage).toLocation(targetWorld)
                    } else {
                        null
                    }
                }
            }
        }

        mapStageService.transitionTo(
            targetStage = targetStage,
            fadeStyle = fadeStyle,
            onBlackout = {
                if (phase == GamePhase.TRANSITIONING) {
                    currentStage = targetStage
                    sleepingPlayers.clear()
                    sleepNoticeSent = false
                    remainingSeconds = StageProgressionLogic.initialRemainingSeconds(targetStage, activePresetEntry)
                }
            },
            onComplete = {
                if (phase != GamePhase.TRANSITIONING) {
                    // 遷移中に敗北・強制終了した場合は試合を再開しない
                    plugin.logger.info("[SessionService] 遷移完了時に phase=$phase のため試合再開をスキップしました。")
                } else if (currentStage != targetStage) {
                    phase = GamePhase.ACTIVE
                    combatService.startStageSpawning(currentStage, activePlayerCount())
                } else if (targetStage == SeasonStage.RISSHUN) {
                    combatService.stopSpawning()
                    combatService.despawnAllEnemies(sessionId)
                    baseDefenseService.stopAutoRepairTask()
                    val remainingFade = mapStageService.fadeTicksAfterBlackout(fadeStyle)
                    endSession(GamePhase.CLEAR, remainingFade)
                    broadcast("<gold><bold>[クリア]</bold></gold> 暖かい朝が訪れました。<yellow>立春</yellow> です！")
                } else {
                    phase = GamePhase.ACTIVE
                    combatService.startStageSpawning(targetStage, activePlayerCount())
                    sleepController?.updateFutonDisplaysIfDirty()
                    when (targetStage) {
                        SeasonStage.SHOGATSU -> hudService.pushToast(
                            mm.deserialize("<yellow>第2節【正月】開始！敵の拠点襲撃に備えよ！</yellow>"),
                            ToastPriority.EVENT,
                            70L
                        )
                        SeasonStage.SETSUBUN -> hudService.pushToast(
                            mm.deserialize("<aqua><bold>第3節【節分】大寒波到来！雪鬼を討伐せよ！</bold></aqua>"),
                            ToastPriority.CRITICAL,
                            80L
                        )
                        else -> Unit
                    }
                    broadcast("<aqua>[ステージ移行]</aqua> <yellow>${targetStage.displayName}</yellow> が始まりました。")
                }
            }
        )
    }

    /**
     * ボス「雪鬼」撃破時に呼び出す。第3節（SETSUBUN）からのみ立春（CLEAR）へ白転移行する。
     */
    fun onSnowOniDefeated() {
        if (phase != GamePhase.ACTIVE) return
        if (currentStage != SeasonStage.SETSUBUN) {
            plugin.logger.warning("[SessionService] 第3節（SETSUBUN）以外で雪鬼撃破通知を受信しました: current=$currentStage")
            return
        }
        broadcast("<gold><bold>[雪鬼撃破]</bold></gold> 冬の災厄を打ち払いました！夜が明けます……")
        playGlobalSound(Sound.BLOCK_BELL_USE, 1.0f, 1.2f)
        transitionToStage(SeasonStage.RISSHUN, FadeStyle.WHITEOUT, isTimeoutForced = false)
    }

    /**
     * 大囲炉裏 HP が 0 に到達した時の敗北処理。
     */
    fun onHearthDestroyed() {
        if (phase != GamePhase.ACTIVE && phase != GamePhase.TRANSITIONING) return
        endSession(GamePhase.FAILED)
        hudService.pushToast(
            mm.deserialize("<red><bold>大囲炉裏の火が消えた… 防衛失敗！</bold></red>"),
            ToastPriority.CRITICAL,
            100L
        )
        broadcast("<red><bold>[敗北]</bold></red> 大囲炉裏の HP が 0 になりました。`/winter stop` でリセットできます。")
        playGlobalSound(Sound.BLOCK_ANVIL_USE, 0.9f, 0.6f)
    }

    @EventHandler(priority = EventPriority.LOW)
    fun onParticipantJoin(event: PlayerJoinEvent) {
        expireEmptyGrace()
        val player = event.player
        val id = player.uniqueId
        val marker = player.persistentDataContainer.get(participantSessionKey, PersistentDataType.STRING)
        val playing = phase == GamePhase.ACTIVE || phase == GamePhase.TRANSITIONING
        val previousMatch = marker != null && (marker != sessionId || !playing)
        if (previousMatch) {
            onExpiredParticipant(player)
            player.persistentDataContainer.remove(participantSessionKey)
        }

        val isRegistered = participantTracker.isRegistered(id)
        val isLateSpec = isPluginLateSpectator(player)
        val decision = SessionParticipationPolicy.decideMidSessionJoin(
            phase = phase,
            stage = currentStage,
            gameMode = player.gameMode,
            isRegisteredParticipant = isRegistered,
            isPluginLateSpectator = isLateSpec
        )

        when (decision) {
            MidSessionJoinDecision.IgnoreExcluded -> return
            MidSessionJoinDecision.JoinAsLateSpectator -> {
                if (phase == GamePhase.CLEAR) joinSpringAsSpectator(player)
                else joinLateSpectator(player)
            }
            is MidSessionJoinDecision.JoinLobby -> {
                if (decision.restoreFromLateSpectator) {
                    unmarkLateSpectator(player)
                    if (player.gameMode == GameMode.SPECTATOR) {
                        player.gameMode = GameMode.SURVIVAL
                    }
                    resetPlayerVitals(player)
                    val lobby = mapStageService.getWorld(SeasonStage.SHIWASU)
                    joinAt(player, lobby?.let { config.mapAnchors.lobbySpawn.toLocation(it) }, sessionId) {}
                } else {
                    resetPlayerVitals(player)
                    if (previousMatch) {
                        val lobby = mapStageService.getWorld(SeasonStage.SHIWASU)
                        joinAt(player, lobby?.let { config.mapAnchors.lobbySpawn.toLocation(it) }, sessionId) {}
                    }
                }
            }
            MidSessionJoinDecision.JoinAsNewParticipant -> {
                if (isEmptyPaused) {
                    waitingForResume.add(id)
                    player.sendMessage(Component.text("参加者の復帰を待っています。"))
                } else {
                    joinBattle(player)
                }
            }
            MidSessionJoinDecision.ReconnectParticipant -> when {
                phase == GamePhase.CLEAR -> joinSpring(player)
                phase == GamePhase.FAILED -> {
                    participantTracker.arrive(id, currentStage)
                    resetPlayerVitals(player)
                    if (previousMatch) {
                        val lobby = mapStageService.getWorld(SeasonStage.SHIWASU)
                        joinAt(player, lobby?.let { config.mapAnchors.lobbySpawn.toLocation(it) }, sessionId) {
                            if (resultReady) stats.latest?.let { showResultOnce(player, it) }
                        }
                    } else if (resultReady) {
                        stats.latest?.let { showResultOnce(player, it) }
                    }
                }
                else -> joinBattle(player)
            }
        }
    }

    private fun joinLateSpectator(player: Player) {
        markLateSpectator(player)
        player.gameMode = GameMode.SPECTATOR
        val base = safeStageBase()
        joinAt(player, base, sessionId) {
            player.sendMessage(
                mm.deserialize("<aqua>[観戦モード]</aqua> <white>${SessionParticipationPolicy.LATE_JOIN_SPECTATOR_MESSAGE}</white>")
            )
            hudService.attachPlayer(player)
        }
    }

    private fun joinSpringAsSpectator(player: Player) {
        markLateSpectator(player)
        player.gameMode = GameMode.SPECTATOR
        joinAt(player, safeStageBase(), sessionId) {
            player.sendMessage(
                mm.deserialize("<aqua>[観戦モード]</aqua> <white>${SessionParticipationPolicy.LATE_JOIN_SPECTATOR_MESSAGE}</white>")
            )
            hudService.attachPlayer(player)
        }
    }

    private fun joinSpring(player: Player) {
        participantTracker.arrive(player.uniqueId, currentStage)
        resetPlayerVitals(player)
        joinAt(player, safeStageBase(), sessionId) {
            hudService.attachPlayer(player)
            if (resultReady) stats.latest?.let { showResultOnce(player, it) }
        }
    }

    private fun joinBattle(player: Player) {
        val id = player.uniqueId
        val arrival = participantTracker.arrive(id, currentStage) ?: return
        unmarkLateSpectator(player)
        markParticipant(player)
        stats.registerParticipant(id, player.name)
        if (!arrival.reconnecting) {
            resetPlayerForMatch(player)
        }
        if (arrival.recoveryPenalty && !player.isDead) {
            val maxHealth = player.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0
            player.health = maxHealth * 0.5
            player.addPotionEffect(PotionEffect(PotionEffectType.SLOWNESS, 100, 0))
            player.addPotionEffect(PotionEffect(PotionEffectType.WEAKNESS, 100, 0))
        }
        val base = safeStageBase()
        val needsBase = !arrival.reconnecting || arrival.recoveryPenalty ||
            arrival.previousStage != currentStage || !isSafeReturn(player, base?.world)
        val joiningSession = sessionId
        joinAt(player, base.takeIf { needsBase }, joiningSession) {
            if (phase == GamePhase.ACTIVE || phase == GamePhase.TRANSITIONING) {
                syncMiningMode(player)
                if (!arrival.reconnecting) onRemoveLobbyItems?.invoke(player)
                grantStarterKit(player)
                hudService.attachPlayer(player)
                val message = if (arrival.reconnecting) " が戦線に復帰した！" else " が拠点に合流した！"
                participantToast(player.name + message)
            } else if (phase == GamePhase.CLEAR) {
                hudService.attachPlayer(player)
            }
        }
        if (arrival.resumed) {
            stats.resume()
            onEmptyPauseChanged(false)
            val waiting = waitingForResume.mapNotNull { Bukkit.getPlayer(it) }
            waitingForResume.clear()
            when (phase) {
                GamePhase.ACTIVE, GamePhase.TRANSITIONING -> waiting.forEach { wp ->
                    if (SessionParticipationPolicy.allowsMidSessionCombatJoin(currentStage)) joinBattle(wp)
                    else joinLateSpectator(wp)
                }
                GamePhase.CLEAR -> waiting.forEach(::joinSpringAsSpectator)
                else -> Unit
            }
        }
    }

    private fun resolveSafeLandingLocation(raw: Location): Location {
        val world = raw.world ?: return raw
        val x = raw.blockX
        val z = raw.blockZ
        if (!world.isChunkLoaded(x shr 4, z shr 4)) {
            world.getChunkAt(x shr 4, z shr 4)
        }
        val minY = world.minHeight + 1
        val maxY = world.maxHeight - 2
        val baseY = raw.blockY.coerceIn(minY, maxY)

        fun isStandable(y: Int): Boolean {
            if (y !in minY..maxY) return false
            val feet = world.getBlockAt(x, y, z)
            val head = world.getBlockAt(x, y + 1, z)
            val floor = world.getBlockAt(x, y - 1, z)
            return floor.type.isSolid &&
                floor.type !in unsafeReturnBlocks &&
                feet.isPassable && !feet.isLiquid && feet.type !in unsafeReturnBlocks &&
                head.isPassable && !head.isLiquid && head.type !in unsafeReturnBlocks
        }

        if (isStandable(baseY)) return raw
        for (dy in 1..4) {
            if (isStandable(baseY + dy)) return Location(world, raw.x, (baseY + dy).toDouble(), raw.z, raw.yaw, raw.pitch)
        }
        for (dy in 1..32) {
            if (isStandable(baseY - dy)) return Location(world, raw.x, (baseY - dy).toDouble(), raw.z, raw.yaw, raw.pitch)
        }
        val highestY = world.getHighestBlockYAt(x, z) + 1
        if (isStandable(highestY)) return Location(world, raw.x, highestY.toDouble(), raw.z, raw.yaw, raw.pitch)
        return raw
    }

    private fun resetPlayerForMatch(player: Player) {
        if (player.isInsideVehicle) player.leaveVehicle()
        player.gameMode = GameMode.SURVIVAL
        player.inventory.clear()
        player.inventory.armorContents = arrayOfNulls(4)
        player.inventory.setItemInOffHand(null)
        player.setItemOnCursor(null)
        player.activePotionEffects.forEach { player.removePotionEffect(it.type) }
        player.fireTicks = 0
        player.freezeTicks = 0
        temperatureService.resetPlayerState(player.uniqueId)
        temperatureService.setBodyTemperature(player.uniqueId, 100.0)
        resetPlayerVitals(player)
    }

    private fun grantStarterKit(player: Player) {
        participantTracker.grantStarterKit(player.uniqueId) { onStarterKit(player) }
    }

    private fun markParticipant(player: Player) {
        player.persistentDataContainer.set(participantSessionKey, PersistentDataType.STRING, sessionId)
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onParticipantQuit(event: PlayerQuitEvent) {
        val player = event.player
        val id = player.uniqueId
        waitingForResume.remove(id)
        if (participantTracker.leave(id, currentStage, id in downedIdsProvider(), temperatureService.isFrozen(id))) {
            sleepController?.wakePlayer(id, notify = false)
            sleepingPlayers.remove(id)
            onParticipantCleanup(player)
            hudService.detachPlayer(player)
            if (phase == GamePhase.ACTIVE || phase == GamePhase.TRANSITIONING) {
                participantToast("${player.name} が一時離脱した")
                checkDeparture()
                onParticipantLeftForVote?.invoke()
            }
        }
        applyMiningMode(player, false)
    }

    private fun checkDeparture() {
        participantTracker.afterDeparture(
            onEmpty = {
                stats.pause()
                onEmptyPauseChanged(true)
            },
            onRemaining = {
                baseDefenseService.reconcileUpgradeCosts()
                onParticipantDepartureRecheck()
                advanceIfEveryoneSleeping()
            }
        )
    }

    private fun participantToast(message: String) {
        hudService.pushToast(HudToast(Component.text(message), ToastPriority.INFO, 60L), onlineParticipants())
    }

    private fun safeStageBase(): Location? = mapStageService.getWorld(currentStage)?.let {
        baseDefenseService.hearthRegion.safeRespawnPoint().toLocation(it)
    }

    private fun isSafeReturn(player: Player, activeWorld: World?): Boolean {
        val world = player.world
        val position = player.location
        if (world != activeWorld || position.blockY <= world.minHeight || position.blockY >= world.maxHeight - 1 ||
            !world.isChunkLoaded(position.blockX shr 4, position.blockZ shr 4) ||
            !world.worldBorder.isInside(position) || player.fireTicks > 0 || player.isDead) return false

        val feet = position.block
        val head = feet.getRelative(0, 1, 0)
        val floor = feet.getRelative(0, -1, 0)
        if (!feet.isPassable || !head.isPassable || feet.isLiquid || head.isLiquid || !floor.type.isSolid) return false
        if (feet.type in unsafeReturnBlocks || head.type in unsafeReturnBlocks || floor.type in unsafeReturnBlocks) return false
        return world.getNearbyEntities(position, 8.0, 4.0, 8.0).none { it is Monster && !it.isDead }
    }

    private fun joinAt(player: Player, destination: Location?, expectedSession: String, complete: () -> Unit) {
        val targetWorld = destination?.world
        if (destination == null || targetWorld == null) {
            complete()
            return
        }
        val chunkX = destination.blockX shr 4
        val chunkZ = destination.blockZ shr 4
        val expectedStage = currentStage
        fun arrive() {
            if (sessionId != expectedSession || Bukkit.getPlayer(player.uniqueId) !== player) return
            if (currentStage != expectedStage) {
                joinAt(player, safeStageBase(), expectedSession, complete)
                return
            }
            val safeDest = resolveSafeLandingLocation(destination)
            player.fallDistance = 0f
            player.velocity = org.bukkit.util.Vector(0.0, 0.0, 0.0)
            if (!player.teleport(safeDest)) {
                plugin.logger.warning("参加者 ${player.name} を合流地点へ移動できませんでした。")
            } else {
                player.fallDistance = 0f
                player.noDamageTicks = maxOf(player.noDamageTicks, 60)
            }
            complete()
        }
        if (targetWorld.isChunkLoaded(chunkX, chunkZ)) {
            arrive()
        } else {
            val mainThread = Bukkit.getScheduler().getMainThreadExecutor(plugin)
            targetWorld.getChunkAtAsync(chunkX, chunkZ).whenCompleteAsync({ _, error ->
                if (error == null) arrive()
                else plugin.logger.log(java.util.logging.Level.WARNING, "合流地点のチャンクを読み込めませんでした。", error)
            }, mainThread)
        }
    }

    private fun syncMiningMode(player: Player) {
        val playing = (phase == GamePhase.ACTIVE || phase == GamePhase.TRANSITIONING) &&
            participantTracker.isOnline(player.uniqueId) && baseDefenseService.rollback.tracks(player.world.uid)
        applyMiningMode(player, playing)
    }

    private fun restoreMiningModes() {
        Bukkit.getOnlinePlayers().forEach { applyMiningMode(it, false) }
    }

    private fun applyMiningMode(player: Player, playing: Boolean) {
        val applied = miningModes.sync(player.uniqueId, player.gameMode, playing) { target ->
            player.gameMode = target
            player.gameMode == target
        }
        if (!applied) plugin.logger.warning("ゲームモード変更が拒否されました ${player.name} 試合参加中=$playing")
    }

    @EventHandler
    fun onMiningWorldChange(event: PlayerChangedWorldEvent) = syncMiningMode(event.player)

    private fun startTickScheduler() {
        stopTickScheduler()
        tickTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { tickLoop() },
            10L,
            10L
        )
    }

    private fun stopTickScheduler() {
        tickTask?.cancel()
        tickTask = null
    }

    private fun expireEmptyGrace(): Boolean =
        participantTracker.expireGrace(runtimeSettings.emptyGraceSeconds) { stopSession() }

    private fun advanceIfEveryoneSleeping(): Boolean {
        if (phase != GamePhase.ACTIVE || isEmptyPaused) return false
        if (!currentStage.hasTimeLimit) return false
        if (!StageProgressionLogic.isAllEligibleSleeping(currentStage, getSleepStatus())) return false
        val next = currentStage.nextStage() ?: return false
        broadcast("<aqua>[就寝完了]</aqua> 行動可能な全員が就寝したため、次の節へ移行します。")
        transitionToStage(next, FadeStyle.BLACKOUT, isTimeoutForced = false)
        return true
    }

    private fun tickLoop() {
        if (expireEmptyGrace() || isEmptyPaused) return
        onWorldTick?.invoke(10L)
        if (phase != GamePhase.ACTIVE || advanceIfEveryoneSleeping()) return

        // 秒単位カウント（10tick * 2 = 20tick = 1秒）
        halfSecondCounter++
        if (halfSecondCounter < 2) return
        halfSecondCounter = 0

        val currentRemaining = remainingSeconds ?: return
        val nextRemaining = (currentRemaining - 1).coerceAtLeast(0)
        remainingSeconds = nextRemaining

        if (StageProgressionLogic.shouldNotifySleepPrompt(
                stage = currentStage,
                remainingSeconds = nextRemaining,
                thresholdSeconds = runtimeSettings.sleepNoticeRemainingSeconds,
                alreadySent = sleepNoticeSent
            )
        ) {
            sleepNoticeSent = true
            hudService.pushToast(
                mm.deserialize("<yellow>夜明けまで残り ${nextRemaining}秒！布団で就寝してください！</yellow>"),
                ToastPriority.EVENT,
                80L
            )
            broadcast("<yellow>[就寝指示]</yellow> 残り <white>${nextRemaining}秒</white> です。布団で就寝してください！")
            playGlobalSound(Sound.BLOCK_BELL_USE, 1.0f, 1.0f)
            playGlobalSound(Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.25f)
        }

        if (nextRemaining <= 0) {
            val next = currentStage.nextStage() ?: return
            broadcast("<gold>[時間切れ]</gold> 強制暗転して <yellow>${next.displayName}</yellow> へ移行します。")
            transitionToStage(next, FadeStyle.BLACKOUT, isTimeoutForced = true)
        }
    }

    private fun broadcast(miniMessageText: String) {
        val component = mm.deserialize(miniMessageText)
        Bukkit.getOnlinePlayers().forEach { it.sendMessage(component) }
    }

    private fun playGlobalSound(sound: Sound, volume: Float, pitch: Float) {
        Bukkit.getOnlinePlayers().forEach { player ->
            player.playSound(player.location, sound, volume, pitch)
        }
    }

    private fun resetPlayerVitals(player: Player) {
        if (player.isDead) return
        val maxHealth = player.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0
        player.health = maxHealth
        player.foodLevel = 20
        player.saturation = 5.0f
        player.exhaustion = 0.0f
    }

    private fun resetAllPlayersVitals() {
        Bukkit.getOnlinePlayers()
            .filter { it.gameMode != GameMode.CREATIVE && it.gameMode != GameMode.SPECTATOR }
            .forEach(::resetPlayerVitals)
    }

    private fun newSessionId(): String = "session-${UUID.randomUUID().toString().take(8)}"
}
