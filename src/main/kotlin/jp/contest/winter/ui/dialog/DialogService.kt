package jp.contest.winter.ui.dialog

import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PresetEntry
import jp.contest.winter.combat.AllySummonService
import jp.contest.winter.combat.CombatServiceImpl
import jp.contest.winter.combat.GateSelection
import jp.contest.winter.cooking.NabeStationService
import jp.contest.winter.core.LobbyVoteService
import jp.contest.winter.core.RecoveryLockCoordinator
import jp.contest.winter.core.SessionResultSnapshot
import jp.contest.winter.core.SessionServiceImpl
import jp.contest.winter.setup.MapConfigManager
import jp.contest.winter.setup.SetupValidationReport
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.temp.TemperatureServiceImpl
import jp.contest.winter.world.BaseDefenseServiceImpl
import jp.contest.winter.world.SnowVehicleService
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin

/**
 * MVP 5画面＋カスタム設定 Dialog の生成・表示ファサード。
 */
class DialogService(
    private val plugin: JavaPlugin,
    private val combat: CombatServiceImpl,
    private val configManager: MapConfigManager,
    private val sessionProvider: () -> SessionServiceImpl,
    private val baseDefenseProvider: () -> BaseDefenseServiceImpl,
    private val temperatureProvider: () -> TemperatureServiceImpl,
    private val skillProvider: () -> SkillServiceImpl,
    private val allySummonProvider: () -> AllySummonService,
    private val snowVehicleProvider: () -> SnowVehicleService,
    nabe: NabeStationService,
    private val setupValidator: () -> SetupValidationReport = { SetupValidationReport(emptyList(), emptyList()) },
    private val lobbyVoteProvider: () -> LobbyVoteService? = { null }
) : org.bukkit.event.Listener {
    @org.bukkit.event.EventHandler
    fun onQuit(event: org.bukkit.event.player.PlayerQuitEvent) = hub.forget(event.player)

    private val hub = jp.contest.winter.ui.engine.UiClickRouter(
        sessionProvider, baseDefenseProvider, temperatureProvider, skillProvider, allySummonProvider, nabe
    ) { player, screen ->
        when (screen) {
            "base" -> showBaseDashboard(player)
            "craft" -> showRecipeCraft(player)
            "cold" -> showColdDiagnosis(player)
            "ally" -> showAllySummon(player)
        }
    }

    fun uiClick(player: Player, screen: String, action: String) = hub.click(player, screen, action)
    fun uiHeight(player: Player, pixels: Int) = hub.height(player, pixels)
    fun uiShader(player: Player, enabled: Boolean) = hub.shader(player, enabled)

    fun openGallery(player: Player, previewHud: (Player) -> Unit) {
        if (!isAdmin(player)) return
        hub.show(player, "gallery", "画面確認", emptyList()) { actor, action ->
            if (isAdmin(actor)) when (action) {
                "hud" -> {
                    actor.closeDialog()
                    previewHud(actor)
                }
                "hub" -> openRecipeCraft(actor)
                "recipes" -> openRecipes(actor)
                "lobby" -> openLobby(actor)
                "negotiate" -> openGateNegotiation(actor, debug = true)
                "sos" -> openFrozenSos(actor)
                "clear" -> openResultPreview(actor, GamePhase.CLEAR)
                "failed" -> openResultPreview(actor, GamePhase.FAILED)
            }
        }
    }

    fun openLatestResult(player: Player) {
        val result = sessionProvider().stats.latest
        if (result == null) {
            player.sendMessage(Component.text("まだセッションの戦績がありません。"))
            return
        }
        openResult(player, result)
    }

    fun openResultPreview(player: Player, outcome: GamePhase) {
        openResult(player, ResultDialog.sample(outcome), preview = true)
    }

    internal fun openResult(player: Player, result: SessionResultSnapshot, preview: Boolean = false) {
        val session = sessionProvider()
        val voteService = lobbyVoteProvider()
        val voteSnap = voteService?.snapshot(player.uniqueId)
        val canAct = preview || session.isCurrentResult(result)
        val actions: ((Player, ResultAction) -> Unit)? = if (canAct) { actor, action ->
            onResultClick(player, actor, result, preview) {
                if (session.isRecovering) {
                    actor.sendMessage(Component.text(RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE))
                    return@onResultClick
                }
                val presetHint = if (action == ResultAction.REPLAY) result.preset else null
                if (voteService != null) {
                    val res = voteService.handleResultReturnClick(actor, presetHint)
                    if (res.accepted && !res.triggered) {
                        openResult(actor, result, preview = false)
                    }
                } else {
                    val replay = action == ResultAction.REPLAY
                    if (!session.actOnResult(result, replay)) {
                        actor.sendMessage(Component.text("このリザルトの操作はすでに終了しています。"))
                    }
                }
            }
        } else null
        ResultDialog.show(
            hub, player, result, actions,
            returnVotes = voteSnap?.resultReturnVotes ?: 0,
            returnRequired = voteSnap?.resultEligibleCount ?: 1,
            autoReturnSeconds = voteSnap?.resultReturnRemainingSeconds,
            isRecovering = session.isRecovering
        )
        if (!preview) {
            session.markResultShown(player, result)
            player.sendMessage(Component.text("/winter result でいつでもリザルトを再確認できます。"))
        }
    }

    private fun onResultClick(
        viewer: Player,
        actor: Player,
        result: SessionResultSnapshot,
        preview: Boolean,
        handle: () -> Unit
    ) {
        val task = Runnable {
            if (viewer.uniqueId != actor.uniqueId || !actor.isOnline) return@Runnable
            when {
                preview -> actor.sendMessage(Component.text("プレビュー表示です。セッションは操作できません。"))
                !sessionProvider().isCurrentResult(result) ->
                    actor.sendMessage(Component.text("このリザルトの操作はすでに終了しています。"))
                else -> handle()
            }
        }
        if (Bukkit.isPrimaryThread()) task.run() else Bukkit.getScheduler().runTask(plugin, task)
    }

    private fun isAdmin(player: Player): Boolean = player.isOp || player.hasPermission("winter.admin")

    private fun toggleGate(player: Player) {
        if (!isAdmin(player) && !player.hasPermission(jp.contest.winter.core.WinterPermissions.LOBBY)) {
            player.sendMessage(Component.text("ロビー設定の権限がありません。"))
        } else if (sessionProvider().phase == GamePhase.LOBBY &&
            !configManager.setGateNegotiationEnabled(!configManager.gateNegotiationEnabled)) {
            player.sendMessage(Component.text("門前交渉イベントの設定を保存できませんでした。"))
        }
    }

    fun openLobby(player: Player) {
        val session = sessionProvider()
        val voteService = lobbyVoteProvider()
        LobbyDialog.show(
            hub, player,
            gateEnabled = configManager.gateNegotiationEnabled,
            onToggleGate = { p ->
                if (voteService != null) voteService.toggleGateVote(p)
                else toggleGate(p)
            },
            session = session,
            validateBeforeStart = setupValidator,
            onOpenCustom = { openCustomConfig(it) },
            onReopen = { openLobby(it) },
            isRecovering = session.isRecovering,
            voteSnapshot = voteService?.snapshot(player.uniqueId),
            onVotePreset = { p, preset ->
                if (voteService != null) voteService.votePreset(p, preset)
                else session.selectPreset(preset)
            },
            onToggleReady = { actor ->
                if (voteService != null) {
                    voteService.toggleReady(actor)
                } else if (session.isRecovering) {
                    actor.sendMessage(Component.text(RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE))
                } else {
                    val report = setupValidator()
                    if (!report.isReady) actor.sendMessage("開始不可 /winter setup で設定してください。 " + report.errors.joinToString(" / "))
                    else if (!session.startSession(actor)) actor.sendMessage("セッションを開始できませんでした。")
                }
            }
        )
    }

    fun openCustomConfig(player: Player, draft: PresetEntry? = null) {
        val voteService = lobbyVoteProvider()
        val dialog = CustomConfigDialog.create(
            session = sessionProvider(),
            gateEnabled = configManager.gateNegotiationEnabled,
            draft = draft,
            onToggleGate = { p, currentDraft ->
                if (sessionProvider().phase != GamePhase.LOBBY) {
                    p.sendMessage(Component.text("試合進行中のため変更できません。"))
                } else {
                    if (voteService != null) voteService.toggleGateVote(p) else toggleGate(p)
                    openCustomConfig(p, currentDraft)
                }
            },
            onBackToLobby = { openLobby(it) },
            onApplyCustom = { p, entry ->
                if (voteService != null) voteService.voteCustomPreset(p, entry)
                else sessionProvider().applyCustomSettings(entry)
            }
        )
        player.showDialog(dialog)
    }

    fun openBaseDashboard(player: Player) = hub.open(player, "base")

    private fun showBaseDashboard(player: Player) {
        val voteService = lobbyVoteProvider()
        val voteSnap = voteService?.snapshot(player.uniqueId)
        val dialog = BaseDashboardDialog.create(
            player = player,
            session = sessionProvider(),
            baseDefense = baseDefenseProvider(),
            temperature = temperatureProvider(),
            skill = skillProvider(),
            onOpenCold = { openColdDiagnosis(it) },
            onOpenRecipe = { openRecipeCraft(it) },
            onOpenAllySummon = { openAllySummon(it) },
            onSummonVehicleAtGarage = { p -> snowVehicleProvider().trySummonAtGarage(p) },
            onReopen = { openBaseDashboard(it) },
            onOpenNegotiation = if (combat.gateRound(player) != null) {
                { p -> openGateNegotiation(p) }
            } else null,
            onGiveUpVote = voteService?.let { vs -> { p -> vs.handleGiveUpVote(p) } },
            giveUpVotes = voteSnap?.giveUpVotes ?: 0,
            giveUpRequired = voteSnap?.giveUpEligibleCount ?: 1,
            allyCounts = allySummonProvider().getActiveCounts()
        )
        player.showDialog(dialog)
    }

    fun openGateNegotiation(player: Player, debug: Boolean = false) {
        val enabled = configManager.gateNegotiationEnabled
        if (!enabled) {
            player.sendMessage(Component.text("現在、門前交渉イベントは無効になっています"))
            if (!debug) return
        }
        val round = if (debug) null else combat.gateRound(player)
        if (round == null && !debug) {
            player.sendMessage(Component.text("現在、参加できる門前交渉はありません。"))
            return
        }
        val skill = skillProvider()
        GateNegotiationDialog.show(hub, player, skill, preview = round == null) { actor, choice ->
            val applyChoice = Runnable {
                if (actor.uniqueId != player.uniqueId || !actor.isOnline) return@Runnable
                if (round == null) {
                    actor.sendMessage(Component.text("デバッグ表示で選択肢を確認しました。"))
                    return@Runnable
                }
                when (combat.selectGateChoice(actor, round, choice) { GateNegotiationDialog.consume(actor, skill, choice) }) {
                    GateSelection.ACCEPTED -> Unit
                    GateSelection.CLOSED -> actor.sendMessage(Component.text("この門前交渉はすでに終了しました。"))
                    GateSelection.MISSING_ITEMS -> actor.sendMessage(Component.text("必要なアイテムが不足しています。"))
                }
            }
            if (Bukkit.isPrimaryThread()) applyChoice.run() else Bukkit.getScheduler().runTask(plugin, applyChoice)
        }
    }

    fun openAllySummon(player: Player) = hub.open(player, "ally")

    private fun showAllySummon(player: Player) {
        val dialog = AllySummonDialog.create(
            player = player,
            session = sessionProvider(),
            allySummon = allySummonProvider(),
            skill = skillProvider(),
            onReopen = { openAllySummon(it) },
            onBackToBase = { openBaseDashboard(it) }
        )
        player.showDialog(dialog)
    }

    fun openColdDiagnosis(player: Player) = hub.open(player, "cold")

    private fun showColdDiagnosis(player: Player) {
        val dialog = ColdDiagnosisDialog.create(
            player = player,
            temperature = temperatureProvider(),
            onBackToBase = { openBaseDashboard(it) },
            onOpenRecipe = { openRecipeCraft(it) }
        )
        player.showDialog(dialog)
    }

    fun openRecipes(player: Player, pot: java.util.UUID? = null) = hub.openRecipes(player, pot = pot)

    fun openRecipeCraft(player: Player) = hub.open(player, "craft")

    private fun showRecipeCraft(player: Player) {
        val dialog = RecipeCraftDialog.create(
            player = player,
            session = sessionProvider(),
            skill = skillProvider(),
            temperature = temperatureProvider(),
            onReopen = { openRecipeCraft(it) },
            onBackToBase = { openBaseDashboard(it) }
        )
        player.showDialog(dialog)
    }

    fun openFrozenSos(player: Player) {
        FrozenSosDialog.show(hub, player, temperatureProvider(), ::openFrozenSos)
    }
}
