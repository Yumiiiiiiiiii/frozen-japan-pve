package jp.contest.winter.core

import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PresetEntry
import jp.contest.winter.api.TimePreset
import jp.contest.winter.api.WinterService
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerGameModeChangeEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.time.Duration
import java.util.UUID
import kotlin.math.ceil

data class WinningLobbySettings(
    val preset: TimePreset,
    val customEntry: PresetEntry?,
    val gateEnabled: Boolean,
    val wasTieBreak: Boolean,
    val votes: Int
)

data class VoteToggleResult(
    val accepted: Boolean,
    val triggered: Boolean,
    val currentVotes: Int,
    val requiredVotes: Int,
    val voted: Boolean,
    val errorMessage: String? = null,
    val eligibleCount: Int = requiredVotes
)

data class ReadyVoteResult(
    val accepted: Boolean,
    val isReady: Boolean,
    val readyCount: Int,
    val requiredCount: Int,
    val eligibleCount: Int,
    val countdownSeconds: Int?,
    val shortened: Boolean = false,
    val cancelled: Boolean = false,
    val errorMessage: String? = null
)

data class LobbyVoteSnapshot(
    val presetCounts: Map<TimePreset, Int>,
    val myPresetVote: TimePreset?,
    val gateVotesOn: Int,
    val gateVotesOff: Int,
    val readyCount: Int,
    val requiredReadyCount: Int,
    val eligibleCount: Int,
    val isReady: Boolean,
    val countdownSeconds: Int?,
    val resultReturnVotes: Int,
    val resultReturnRequired: Int,
    val resultReturnRemainingSeconds: Int?,
    val giveUpVotes: Int,
    val giveUpRequired: Int,
    val resultEligibleCount: Int = resultReturnRequired,
    val giveUpEligibleCount: Int = giveUpRequired
)

/**
 * ロビー設定投票・開始準備OK投票＆カウントダウン・リザルト帰還投票＆自動帰還・
 * 試合中ギブアップ投票を管理する純粋状態機械（単体テスト対象）。
 */
class LobbyVoteEngine {
    companion object {
        const val SOLO_COUNTDOWN_SECONDS = 5
        const val MAJORITY_COUNTDOWN_SECONDS = 15
        const val ALL_READY_SHORTEN_SECONDS = 5
        const val RESULT_AUTO_RETURN_SECONDS = 60

        fun requiredMajority(eligibleCount: Int): Int =
            if (eligibleCount <= 0) 0 else ceil(eligibleCount / 2.0).toInt().coerceAtLeast(1)

        fun requiredStrictMajority(eligibleCount: Int): Int = when {
            eligibleCount <= 0 -> 0
            eligibleCount == 1 -> 1
            else -> (eligibleCount / 2) + 1
        }
    }

    private val presetVotes = linkedMapOf<UUID, TimePreset>()
    private val presetReachOrder = mutableMapOf<TimePreset, Long>()
    private var orderCounter = 0L

    private val customVotes = linkedMapOf<UUID, PresetEntry>()
    private val gateVotes = linkedMapOf<UUID, Boolean>()

    private val readyPlayers = linkedSetOf<UUID>()
    var countdownSeconds: Int? = null
        private set

    private val resultReturnVotes = linkedSetOf<UUID>()
    var resultAutoReturnSeconds: Int? = null
        private set

    private val giveUpVotes = linkedSetOf<UUID>()

    fun resetLobbyVotes() {
        presetVotes.clear()
        presetReachOrder.clear()
        orderCounter = 0L
        customVotes.clear()
        gateVotes.clear()
        readyPlayers.clear()
        countdownSeconds = null
    }

    fun resetResultVotes() {
        resultReturnVotes.clear()
        resultAutoReturnSeconds = null
    }

    fun resetGiveUpVotes() {
        giveUpVotes.clear()
    }

    fun resetAll() {
        resetLobbyVotes()
        resetResultVotes()
        resetGiveUpVotes()
    }

    fun votePreset(playerId: UUID, preset: TimePreset, eligibleIds: Set<UUID>): Boolean {
        if (playerId !in eligibleIds) return false
        presetVotes[playerId] = preset
        val count = presetVotes.entries.count { it.key in eligibleIds && it.value == preset }
        if (count > 0) {
            presetReachOrder[preset] = ++orderCounter
        }
        return true
    }

    fun voteCustomPreset(playerId: UUID, entry: PresetEntry, eligibleIds: Set<UUID>): Boolean {
        if (!votePreset(playerId, TimePreset.CUSTOM, eligibleIds)) return false
        customVotes[playerId] = entry
        return true
    }

    fun voteGate(playerId: UUID, enabled: Boolean, eligibleIds: Set<UUID>): Boolean {
        if (playerId !in eligibleIds) return false
        gateVotes[playerId] = enabled
        return true
    }

    fun getPresetVoteCounts(eligibleIds: Set<UUID>): Map<TimePreset, Int> {
        val counts = TimePreset.entries.associateWith { 0 }.toMutableMap()
        for ((id, preset) in presetVotes) {
            if (id in eligibleIds) {
                counts[preset] = (counts[preset] ?: 0) + 1
            }
        }
        return counts
    }

    fun getGateVoteCounts(eligibleIds: Set<UUID>): Pair<Int, Int> {
        var onCount = 0
        var offCount = 0
        for ((id, enabled) in gateVotes) {
            if (id !in eligibleIds) continue
            if (enabled) onCount++ else offCount++
        }
        return onCount to offCount
    }

    fun resolveWinningSettings(
        eligibleIds: Set<UUID>,
        defaultPreset: TimePreset,
        defaultCustomEntry: PresetEntry?,
        defaultGate: Boolean
    ): WinningLobbySettings {
        val counts = getPresetVoteCounts(eligibleIds)
        val maxVotes = counts.values.maxOrNull() ?: 0
        val (winnerPreset, wasTie) = if (maxVotes <= 0) {
            defaultPreset to false
        } else {
            val tied = counts.filterValues { it == maxVotes }.keys
            if (tied.size == 1) {
                tied.first() to false
            } else {
                tied.minBy { presetReachOrder[it] ?: Long.MAX_VALUE } to true
            }
        }

        val winningCustom = if (winnerPreset == TimePreset.CUSTOM) {
            customVotes.entries.lastOrNull { it.key in eligibleIds }?.value ?: defaultCustomEntry
        } else {
            defaultCustomEntry
        }

        val (gateOn, gateOff) = getGateVoteCounts(eligibleIds)
        val winningGate = when {
            gateOn == 0 && gateOff == 0 -> defaultGate
            gateOn > gateOff -> true
            gateOff > gateOn -> false
            else -> defaultGate
        }

        return WinningLobbySettings(
            preset = winnerPreset,
            customEntry = winningCustom,
            gateEnabled = winningGate,
            wasTieBreak = wasTie,
            votes = maxVotes
        )
    }

    fun toggleReady(
        playerId: UUID,
        eligibleIds: Set<UUID>,
        isRecovering: Boolean
    ): ReadyVoteResult {
        if (isRecovering) {
            return ReadyVoteResult(
                accepted = false,
                isReady = playerId in readyPlayers,
                readyCount = readyPlayers.count { it in eligibleIds },
                requiredCount = requiredMajority(eligibleIds.size),
                eligibleCount = eligibleIds.size,
                countdownSeconds = countdownSeconds,
                errorMessage = RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE
            )
        }
        if (playerId !in eligibleIds) {
            return ReadyVoteResult(
                accepted = false,
                isReady = false,
                readyCount = readyPlayers.count { it in eligibleIds },
                requiredCount = requiredMajority(eligibleIds.size),
                eligibleCount = eligibleIds.size,
                countdownSeconds = countdownSeconds,
                errorMessage = "観戦・クリエイティブ中は出撃投票に参加できません。"
            )
        }
        val nowReady = if (playerId in readyPlayers) {
            readyPlayers.remove(playerId)
            false
        } else {
            readyPlayers.add(playerId)
            true
        }
        val eval = reevaluateReadyCountdown(eligibleIds)
        return eval.copy(accepted = true, isReady = nowReady)
    }

    fun reevaluateReadyCountdown(eligibleIds: Set<UUID>): ReadyVoteResult {
        readyPlayers.retainAll(eligibleIds)
        val eligibleCount = eligibleIds.size
        val readyCount = readyPlayers.size
        val required = requiredMajority(eligibleCount)
        var shortened = false
        var cancelled = false

        when {
            eligibleCount == 0 || readyCount < required -> {
                if (countdownSeconds != null) {
                    countdownSeconds = null
                    cancelled = true
                }
            }
            eligibleCount == 1 -> {
                if (countdownSeconds == null) {
                    countdownSeconds = SOLO_COUNTDOWN_SECONDS
                }
            }
            readyCount >= eligibleCount -> {
                val current = countdownSeconds
                if (current == null) {
                    countdownSeconds = ALL_READY_SHORTEN_SECONDS
                } else if (current > ALL_READY_SHORTEN_SECONDS) {
                    countdownSeconds = ALL_READY_SHORTEN_SECONDS
                    shortened = true
                }
            }
            else -> {
                if (countdownSeconds == null) {
                    countdownSeconds = MAJORITY_COUNTDOWN_SECONDS
                }
            }
        }

        return ReadyVoteResult(
            accepted = true,
            isReady = false,
            readyCount = readyCount,
            requiredCount = required,
            eligibleCount = eligibleCount,
            countdownSeconds = countdownSeconds,
            shortened = shortened,
            cancelled = cancelled
        )
    }

    fun tickLobbyCountdown(eligibleIds: Set<UUID>): Boolean {
        val current = countdownSeconds ?: return false
        val eval = reevaluateReadyCountdown(eligibleIds)
        if (eval.cancelled || countdownSeconds == null) return false
        val next = (current - 1).coerceAtLeast(0)
        countdownSeconds = if (next <= 0) null else next
        return next <= 0
    }

    fun startResultAutoReturnTimer() {
        resultReturnVotes.clear()
        resultAutoReturnSeconds = RESULT_AUTO_RETURN_SECONDS
    }

    fun toggleResultReturnVote(
        playerId: UUID,
        eligibleIds: Set<UUID>,
        isRecovering: Boolean
    ): VoteToggleResult {
        if (isRecovering) {
            return VoteToggleResult(
                accepted = false,
                triggered = false,
                currentVotes = resultReturnVotes.count { it in eligibleIds },
                requiredVotes = requiredStrictMajority(eligibleIds.size),
                voted = playerId in resultReturnVotes,
                errorMessage = RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE
            )
        }
        if (playerId !in eligibleIds) {
            return VoteToggleResult(
                accepted = false,
                triggered = false,
                currentVotes = resultReturnVotes.count { it in eligibleIds },
                requiredVotes = requiredStrictMajority(eligibleIds.size),
                voted = false,
                errorMessage = "観戦・クリエイティブ中は帰還投票に参加できません。"
            )
        }
        val voted = if (playerId in resultReturnVotes) {
            resultReturnVotes.remove(playerId)
            false
        } else {
            resultReturnVotes.add(playerId)
            true
        }
        resultReturnVotes.retainAll(eligibleIds)
        val required = requiredStrictMajority(eligibleIds.size)
        val current = resultReturnVotes.size
        val triggered = eligibleIds.isNotEmpty() && current >= required
        return VoteToggleResult(
            accepted = true,
            triggered = triggered,
            currentVotes = current,
            requiredVotes = required,
            voted = voted,
            eligibleCount = eligibleIds.size
        )
    }

    fun tickResultAutoReturn(): Boolean {
        val current = resultAutoReturnSeconds ?: return false
        val next = (current - 1).coerceAtLeast(0)
        resultAutoReturnSeconds = if (next <= 0) null else next
        return next <= 0
    }

    fun getResultReturnCounts(eligibleIds: Set<UUID>): Pair<Int, Int> =
        resultReturnVotes.count { it in eligibleIds } to requiredStrictMajority(eligibleIds.size)

    fun toggleGiveUpVote(
        playerId: UUID,
        eligibleIds: Set<UUID>,
        isRecovering: Boolean
    ): VoteToggleResult {
        if (isRecovering) {
            return VoteToggleResult(
                accepted = false,
                triggered = false,
                currentVotes = giveUpVotes.count { it in eligibleIds },
                requiredVotes = requiredStrictMajority(eligibleIds.size),
                voted = playerId in giveUpVotes,
                errorMessage = RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE
            )
        }
        if (playerId !in eligibleIds) {
            return VoteToggleResult(
                accepted = false,
                triggered = false,
                currentVotes = giveUpVotes.count { it in eligibleIds },
                requiredVotes = requiredStrictMajority(eligibleIds.size),
                voted = false,
                errorMessage = "現在の試合参加者のみ投票できます。"
            )
        }
        val voted = if (playerId in giveUpVotes) {
            giveUpVotes.remove(playerId)
            false
        } else {
            giveUpVotes.add(playerId)
            true
        }
        giveUpVotes.retainAll(eligibleIds)
        val required = requiredStrictMajority(eligibleIds.size)
        val current = giveUpVotes.size
        val triggered = eligibleIds.isNotEmpty() && current >= required
        return VoteToggleResult(
            accepted = true,
            triggered = triggered,
            currentVotes = current,
            requiredVotes = required,
            voted = voted
        )
    }

    fun reevaluateGiveUpAfterDeparture(eligibleIds: Set<UUID>): Boolean {
        giveUpVotes.retainAll(eligibleIds)
        val required = requiredStrictMajority(eligibleIds.size)
        return eligibleIds.isNotEmpty() && giveUpVotes.size >= required
    }

    fun getGiveUpCounts(eligibleIds: Set<UUID>): Pair<Int, Int> =
        giveUpVotes.count { it in eligibleIds } to requiredStrictMajority(eligibleIds.size)

    fun removePlayer(playerId: UUID) {
        presetVotes.remove(playerId)
        customVotes.remove(playerId)
        gateVotes.remove(playerId)
        readyPlayers.remove(playerId)
        resultReturnVotes.remove(playerId)
        giveUpVotes.remove(playerId)
    }

    fun snapshot(
        viewerId: UUID,
        lobbyEligibleIds: Set<UUID>,
        resultEligibleIds: Set<UUID>,
        giveUpEligibleIds: Set<UUID>
    ): LobbyVoteSnapshot {
        val (gateOn, gateOff) = getGateVoteCounts(lobbyEligibleIds)
        val (resVotes, resReq) = getResultReturnCounts(resultEligibleIds)
        val (guVotes, guReq) = getGiveUpCounts(giveUpEligibleIds)
        return LobbyVoteSnapshot(
            presetCounts = getPresetVoteCounts(lobbyEligibleIds),
            myPresetVote = presetVotes[viewerId],
            gateVotesOn = gateOn,
            gateVotesOff = gateOff,
            readyCount = readyPlayers.count { it in lobbyEligibleIds },
            requiredReadyCount = requiredMajority(lobbyEligibleIds.size),
            eligibleCount = lobbyEligibleIds.size,
            isReady = viewerId in readyPlayers,
            countdownSeconds = countdownSeconds,
            resultReturnVotes = resVotes,
            resultReturnRequired = resReq,
            resultReturnRemainingSeconds = resultAutoReturnSeconds,
            giveUpVotes = guVotes,
            giveUpRequired = guReq,
            resultEligibleCount = resultEligibleIds.size,
            giveUpEligibleCount = giveUpEligibleIds.size
        )
    }
}

/**
 * Hypixel 型 24 時間サーバー用のロビー投票・カウントダウン・リザルト帰還・ギブアップ投票サービス。
 * 共有 20tick（1秒）スケジューラ 1 本のみで全カウントダウンを駆動する。
 */
class LobbyVoteService(
    private val plugin: JavaPlugin,
    private val sessionProvider: () -> SessionServiceImpl,
    private val gateEnabledProvider: () -> Boolean,
    private val applyGateEnabled: (Boolean) -> Boolean,
    private val validateBeforeStart: () -> Boolean
) : WinterService, Listener {

    private val mm = MiniMessage.miniMessage()
    val engine = LobbyVoteEngine()

    private var tickTask: BukkitTask? = null
    private var countdownBar: BossBar? = null
    private val barViewers = mutableSetOf<UUID>()

    override fun onEnable() {
        tickTask?.cancel()
        tickTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { tickOneSecond() },
            20L,
            20L
        )
    }

    override fun onDisable() {
        tickTask?.cancel()
        tickTask = null
        hideCountdownBar()
        engine.resetAll()
    }

    fun getLobbyEligibleIds(): Set<UUID> =
        Bukkit.getOnlinePlayers()
            .filter { SessionParticipationPolicy.isEligibleForStart(it.gameMode) }
            .mapTo(linkedSetOf()) { it.uniqueId }

    fun getResultEligibleIds(): Set<UUID> {
        val session = sessionProvider()
        val participants = Bukkit.getOnlinePlayers()
            .filter { it.gameMode != GameMode.CREATIVE && it.uniqueId in session.getParticipants() }
            .mapTo(linkedSetOf()) { it.uniqueId }
        return participants.ifEmpty { getLobbyEligibleIds() }
    }

    fun getGiveUpEligibleIds(): Set<UUID> =
        sessionProvider().activeParticipants()
            .filter { it.gameMode != GameMode.CREATIVE && it.gameMode != GameMode.SPECTATOR }
            .mapTo(linkedSetOf()) { it.uniqueId }

    fun snapshot(viewerId: UUID): LobbyVoteSnapshot =
        engine.snapshot(
            viewerId = viewerId,
            lobbyEligibleIds = getLobbyEligibleIds(),
            resultEligibleIds = getResultEligibleIds(),
            giveUpEligibleIds = getGiveUpEligibleIds()
        )

    fun onLobbyEntered() {
        engine.resetResultVotes()
        engine.resetGiveUpVotes()
        engine.resetLobbyVotes()
        hideCountdownBar()
    }

    fun onSessionStarted() {
        engine.resetLobbyVotes()
        engine.resetResultVotes()
        engine.resetGiveUpVotes()
        hideCountdownBar()
    }

    fun onResultPresented() {
        engine.resetLobbyVotes()
        engine.resetGiveUpVotes()
        engine.startResultAutoReturnTimer()
        hideCountdownBar()
    }

    fun votePreset(player: Player, preset: TimePreset): Boolean {
        val session = sessionProvider()
        if (session.phase != GamePhase.LOBBY) {
            player.sendMessage(mm.deserialize("<gray>試合中はロビー設定を変更できません。</gray>"))
            return false
        }
        val eligible = getLobbyEligibleIds()
        if (!engine.votePreset(player.uniqueId, preset, eligible)) {
            player.sendMessage(mm.deserialize("<yellow>クリエイティブ／観戦モード中は投票対象外です。</yellow>"))
            return false
        }
        val counts = engine.getPresetVoteCounts(eligible)
        player.playSound(player.location, Sound.UI_BUTTON_CLICK, 0.5f, 1.2f)
        player.sendMessage(
            mm.deserialize("<aqua>[設定投票]</aqua> <yellow>${preset.displayName}</yellow> に投票しました <gray>[${counts[preset] ?: 0}票]</gray>")
        )
        return true
    }

    fun voteCustomPreset(player: Player, entry: PresetEntry): Boolean {
        val session = sessionProvider()
        if (session.phase != GamePhase.LOBBY) {
            player.sendMessage(mm.deserialize("<gray>試合中はロビー設定を変更できません。</gray>"))
            return false
        }
        val eligible = getLobbyEligibleIds()
        if (!engine.voteCustomPreset(player.uniqueId, entry, eligible)) {
            player.sendMessage(mm.deserialize("<yellow>クリエイティブ／観戦モード中は投票対象外です。</yellow>"))
            return false
        }
        session.applyCustomSettings(entry)
        player.playSound(player.location, Sound.UI_BUTTON_CLICK, 0.5f, 1.2f)
        player.sendMessage(mm.deserialize("<aqua>[設定投票]</aqua> <yellow>カスタム設定</yellow> に投票しました"))
        return true
    }

    fun toggleGateVote(player: Player): Boolean {
        val session = sessionProvider()
        if (session.phase != GamePhase.LOBBY) {
            player.sendMessage(mm.deserialize("<gray>試合中はロビー設定を変更できません。</gray>"))
            return false
        }
        val eligible = getLobbyEligibleIds()
        val next = !gateEnabledProvider()
        if (!engine.voteGate(player.uniqueId, next, eligible)) {
            player.sendMessage(mm.deserialize("<yellow>クリエイティブ／観戦モード中は投票対象外です。</yellow>"))
            return false
        }
        val (onVotes, offVotes) = engine.getGateVoteCounts(eligible)
        val winner = when {
            onVotes > offVotes -> true
            offVotes > onVotes -> false
            else -> next
        }
        applyGateEnabled(winner)
        player.playSound(player.location, Sound.UI_BUTTON_CLICK, 0.5f, 1.15f)
        player.sendMessage(
            mm.deserialize("<aqua>[設定投票]</aqua> 門前交渉 <yellow>${if (next) "ON" else "OFF"}</yellow> に投票しました <gray>(ON:$onVotes / OFF:$offVotes)</gray>")
        )
        return true
    }

    fun toggleReady(player: Player): ReadyVoteResult {
        val session = sessionProvider()
        if (session.phase != GamePhase.LOBBY) {
            return ReadyVoteResult(false, false, 0, 0, 0, null, errorMessage = "現在はロビー待機中ではありません。")
        }
        if (!validateBeforeStart()) {
            player.sendMessage(mm.deserialize("<red>開始不可: /winter setup でマップ設定を完了してください。</red>"))
            return ReadyVoteResult(false, false, 0, 0, 0, null, errorMessage = "マップ設定未完了")
        }
        val eligible = getLobbyEligibleIds()
        val prevCountdown = engine.countdownSeconds
        val result = engine.toggleReady(player.uniqueId, eligible, session.isRecovering)
        if (!result.accepted) {
            result.errorMessage?.let { player.sendMessage(mm.deserialize("<yellow>$it</yellow>")) }
            return result
        }

        val statusLabel = if (result.isReady) "<green>準備OK</green>" else "<gray>準備解除</gray>"
        val remainToStart = (result.requiredCount - result.readyCount).coerceAtLeast(0)
        val startHint = if (result.countdownSeconds == null && remainToStart > 0 && result.eligibleCount >= 2) {
            " <gray>(あと${remainToStart}人で開始カウント)</gray>"
        } else ""
        broadcast("<aqua>[出撃投票]</aqua> <white>${player.name}</white> が $statusLabel <gray>(${result.readyCount}/${result.eligibleCount}人)</gray>$startHint")

        when {
            result.cancelled -> {
                hideCountdownBar()
                broadcast("<yellow>[開始キャンセル]</yellow> 準備OKが過半数未満になったため、カウントダウンを中止しました。")
            }
            result.shortened -> {
                broadcast("<gold><bold>[全員準備OK！]</bold></gold> カウントダウンを残り <yellow>${result.countdownSeconds}秒</yellow> に短縮します！")
                updateCountdownBar(result.countdownSeconds ?: 0)
            }
            prevCountdown == null && result.countdownSeconds != null -> {
                broadcast("<gold><bold>[出撃準備完了]</bold></gold> <yellow>${result.countdownSeconds}秒後</yellow> にゲームを開始します！")
                updateCountdownBar(result.countdownSeconds)
            }
            result.countdownSeconds != null -> updateCountdownBar(result.countdownSeconds)
        }
        return result
    }

    fun handleResultReturnClick(player: Player, presetHint: TimePreset? = null): VoteToggleResult {
        val session = sessionProvider()
        if (session.phase != GamePhase.CLEAR && session.phase != GamePhase.FAILED) {
            return VoteToggleResult(false, false, 0, 0, false, "現在はリザルト表示中ではありません。")
        }
        val eligible = getResultEligibleIds()
        val result = engine.toggleResultReturnVote(player.uniqueId, eligible, session.isRecovering)
        if (!result.accepted) {
            result.errorMessage?.let { player.sendMessage(mm.deserialize("<yellow>$it</yellow>")) }
            return result
        }
        if (result.triggered) {
            broadcast("<green>[ロビー帰還]</green> 過半数に達したためロビーへ戻ります！ <gray>(${result.currentVotes}/${result.eligibleCount})</gray>")
            executeReturnToLobby(presetHint)
        } else {
            val actionText = if (result.voted) "賛成" else "取り消し"
            broadcast("<aqua>[ロビー帰還投票]</aqua> <white>${player.name}</white> が $actionText <gray>(${result.currentVotes}/${result.eligibleCount})</gray>")
        }
        return result
    }

    fun handleGiveUpVote(player: Player): VoteToggleResult {
        val session = sessionProvider()
        if (session.phase != GamePhase.ACTIVE && session.phase != GamePhase.TRANSITIONING) {
            player.sendMessage(mm.deserialize("<gray>試合中のみ終了投票できます。</gray>"))
            return VoteToggleResult(false, false, 0, 0, false, "試合中ではありません。")
        }
        val eligible = getGiveUpEligibleIds()
        val result = engine.toggleGiveUpVote(player.uniqueId, eligible, session.isRecovering)
        if (!result.accepted) {
            result.errorMessage?.let { player.sendMessage(mm.deserialize("<yellow>$it</yellow>")) }
            return result
        }
        if (result.triggered) {
            broadcast("<yellow><bold>[ゲーム終了投票]</bold></yellow> 過半数が賛成したため、試合を終了してロビーへ戻ります。<gray>(${result.currentVotes}/${result.eligibleCount})</gray>")
            engine.resetGiveUpVotes()
            val blocked = session.tryStopSession()
            if (blocked != null) {
                broadcast("<yellow>$blocked</yellow>")
            }
        } else {
            val actionText = if (result.voted) "賛成" else "取り消し"
            broadcast("<yellow>[ゲーム終了投票]</yellow> <white>${player.name}</white> が終了投票に $actionText <gray>(${result.currentVotes}/${result.eligibleCount})</gray>")
        }
        return result
    }

    private fun tickOneSecond() {
        val session = sessionProvider()
        when (session.phase) {
            GamePhase.LOBBY -> {
                if (session.isRecovering) {
                    if (engine.countdownSeconds != null) {
                        engine.reevaluateReadyCountdown(emptySet())
                        hideCountdownBar()
                        broadcast("<yellow>[開始待機]</yellow> マップ修復中のためカウントダウンを中断しました。")
                    }
                    return
                }
                val eligible = getLobbyEligibleIds()
                val current = engine.countdownSeconds ?: return
                val reachedZero = engine.tickLobbyCountdown(eligible)
                val next = engine.countdownSeconds
                if (reachedZero) {
                    hideCountdownBar()
                    startSessionWithWinningSettings(eligible)
                } else if (next == null) {
                    hideCountdownBar()
                    broadcast("<yellow>[開始キャンセル]</yellow> 準備OKが過半数未満になったため、カウントダウンを中止しました。")
                } else {
                    updateCountdownBar(next)
                    if (next <= 5) {
                        val title = Title.title(
                            mm.deserialize("<gold><bold>$next</bold></gold>"),
                            mm.deserialize("<aqua>まもなくゲーム開始！</aqua>"),
                            Title.Times.times(Duration.ZERO, Duration.ofMillis(1100), Duration.ofMillis(200))
                        )
                        Bukkit.getOnlinePlayers().forEach { p ->
                            if (p.uniqueId in eligible) {
                                p.showTitle(title)
                                p.playSound(p.location, Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f, if (next <= 1) 1.5f else 1.0f)
                            }
                        }
                    } else if (current == LobbyVoteEngine.MAJORITY_COUNTDOWN_SECONDS) {
                        updateCountdownBar(next)
                    }
                }
            }
            GamePhase.CLEAR, GamePhase.FAILED -> {
                val triggered = engine.tickResultAutoReturn()
                if (triggered) {
                    if (session.isRecovering) {
                        session.recoveryLock.requestDeferredLobbyReturn()
                        broadcast("<yellow>自動帰還時間になりました。マップ修復が完了次第ロビーへ移動します。</yellow>")
                    } else {
                        broadcast("<aqua>[自動帰還]</aqua> 一定時間経過したため、ロビーへ移動します。")
                        executeReturnToLobby(null)
                    }
                }
            }
            else -> {
                hideCountdownBar()
            }
        }
    }

    private fun startSessionWithWinningSettings(eligible: Set<UUID>) {
        val session = sessionProvider()
        val winning = engine.resolveWinningSettings(
            eligibleIds = eligible,
            defaultPreset = session.selectedPreset,
            defaultCustomEntry = session.activePresetEntry,
            defaultGate = gateEnabledProvider()
        )
        session.selectPreset(winning.preset)
        if (winning.preset == TimePreset.CUSTOM && winning.customEntry != null) {
            session.applyCustomSettings(winning.customEntry)
        }
        applyGateEnabled(winning.gateEnabled)
        val tieNote = if (winning.wasTieBreak) "（同票のため先着決定）" else ""
        broadcast(
            "<gold><bold>[設定確定]</bold></gold> プリセット: <yellow>${winning.preset.displayName}</yellow>$tieNote / " +
                "門前交渉: <white>${if (winning.gateEnabled) "ON" else "OFF"}</white>"
        )
        if (!session.startSession(null)) {
            broadcast("<red>ゲームを開始できませんでした。マップ設定や修復状態を確認してください。</red>")
        }
    }

    private fun executeReturnToLobby(presetHint: TimePreset?) {
        val session = sessionProvider()
        val blocked = session.tryStopSession()
        if (blocked != null) {
            broadcast("<yellow>$blocked</yellow>")
            return
        }
        if (presetHint != null) {
            session.selectPreset(presetHint)
        }
    }

    private fun updateCountdownBar(seconds: Int) {
        val bar = countdownBar ?: BossBar.bossBar(
            mm.deserialize("<gold>ゲーム開始まで ${seconds}秒</gold>"),
            1.0f,
            BossBar.Color.BLUE,
            BossBar.Overlay.PROGRESS
        ).also { countdownBar = it }
        val maxSec = LobbyVoteEngine.MAJORITY_COUNTDOWN_SECONDS.toFloat()
        bar.name(mm.deserialize("<gold><bold>ゲーム開始まで ${seconds}秒</bold></gold>"))
        bar.progress((seconds / maxSec).coerceIn(0.0f, 1.0f))
        bar.color(if (seconds <= 5) BossBar.Color.GREEN else BossBar.Color.BLUE)
        val online = Bukkit.getOnlinePlayers()
        val onlineIds = online.mapTo(mutableSetOf()) { it.uniqueId }
        barViewers.retainAll(onlineIds)
        for (p in online) {
            if (barViewers.add(p.uniqueId)) {
                p.showBossBar(bar)
            }
        }
    }

    private fun hideCountdownBar() {
        val bar = countdownBar ?: return
        for (id in barViewers) {
            Bukkit.getPlayer(id)?.hideBossBar(bar)
        }
        barViewers.clear()
        countdownBar = null
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val id = event.player.uniqueId
        barViewers.remove(id)
        engine.removePlayer(id)
        reevaluateAfterMembershipChange()
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val bar = countdownBar
        if (bar != null && sessionProvider().phase == GamePhase.LOBBY) {
            if (barViewers.add(event.player.uniqueId)) {
                event.player.showBossBar(bar)
            }
        }
    }

    @EventHandler
    fun onGameModeChange(event: PlayerGameModeChangeEvent) {
        val id = event.player.uniqueId
        if (event.newGameMode == GameMode.CREATIVE || event.newGameMode == GameMode.SPECTATOR) {
            engine.removePlayer(id)
            Bukkit.getScheduler().runTask(plugin, Runnable { reevaluateAfterMembershipChange() })
        }
    }

    private fun reevaluateAfterMembershipChange() {
        val session = sessionProvider()
        when (session.phase) {
            GamePhase.LOBBY -> {
                val eval = engine.reevaluateReadyCountdown(getLobbyEligibleIds())
                if (eval.cancelled) {
                    hideCountdownBar()
                    broadcast("<yellow>[開始キャンセル]</yellow> 準備OKが過半数未満になったため、カウントダウンを中止しました。")
                } else if (eval.shortened && eval.countdownSeconds != null) {
                    broadcast("<gold><bold>[全員準備OK！]</bold></gold> カウントダウンを残り <yellow>${eval.countdownSeconds}秒</yellow> に短縮します！")
                    updateCountdownBar(eval.countdownSeconds)
                }
            }
            GamePhase.ACTIVE, GamePhase.TRANSITIONING -> {
                val eligible = getGiveUpEligibleIds()
                if (engine.reevaluateGiveUpAfterDeparture(eligible)) {
                    broadcast("<yellow><bold>[ゲーム終了投票]</bold></yellow> 参加者の退出により過半数へ達したため、試合を終了します。")
                    engine.resetGiveUpVotes()
                    session.tryStopSession()
                }
            }
            else -> Unit
        }
    }

    private fun broadcast(miniMessageText: String) {
        val component = mm.deserialize(miniMessageText)
        Bukkit.getOnlinePlayers().forEach { it.sendMessage(component) }
    }
}
