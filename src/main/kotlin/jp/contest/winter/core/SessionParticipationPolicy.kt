package jp.contest.winter.core

import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.SeasonStage
import org.bukkit.GameMode
import java.util.UUID

sealed interface MidSessionJoinDecision {
    data object IgnoreExcluded : MidSessionJoinDecision
    data object ReconnectParticipant : MidSessionJoinDecision
    data object JoinAsNewParticipant : MidSessionJoinDecision
    data object JoinAsLateSpectator : MidSessionJoinDecision
    data class JoinLobby(val restoreFromLateSpectator: Boolean) : MidSessionJoinDecision
}

/**
 * ゲーム開始時の参加対象フィルタと、第1〜2節/第3節以降の途中参加振り分けを行う純粋ロジック。
 */
object SessionParticipationPolicy {
    const val LATE_JOIN_SPECTATOR_MESSAGE = "第3節以降は観戦モードになります。次の試合から参加できます"

    /**
     * ゲーム開始時・ロビー投票の対象になるゲームモードか。
     * CREATIVE / SPECTATOR は完全除外する。
     */
    fun isEligibleForStart(mode: GameMode): Boolean =
        mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE

    /**
     * 第1節（師走）・第2節（正月）のみ未登録者の途中参戦を許可する。
     */
    fun allowsMidSessionCombatJoin(stage: SeasonStage): Boolean =
        stage == SeasonStage.SHIWASU || stage == SeasonStage.SHOGATSU

    fun decideMidSessionJoin(
        phase: GamePhase,
        stage: SeasonStage,
        gameMode: GameMode,
        isRegisteredParticipant: Boolean,
        isPluginLateSpectator: Boolean
    ): MidSessionJoinDecision {
        // 管理者等のクリエイティブモードは常に除外
        if (gameMode == GameMode.CREATIVE) {
            return MidSessionJoinDecision.IgnoreExcluded
        }
        // プラグイン由来ではない元からのスペクテイターは除外
        if (gameMode == GameMode.SPECTATOR && !isPluginLateSpectator && !isRegisteredParticipant) {
            return MidSessionJoinDecision.IgnoreExcluded
        }

        return when (phase) {
            GamePhase.LOBBY -> MidSessionJoinDecision.JoinLobby(restoreFromLateSpectator = isPluginLateSpectator)
            GamePhase.ACTIVE, GamePhase.TRANSITIONING -> when {
                isRegisteredParticipant -> MidSessionJoinDecision.ReconnectParticipant
                allowsMidSessionCombatJoin(stage) -> MidSessionJoinDecision.JoinAsNewParticipant
                else -> MidSessionJoinDecision.JoinAsLateSpectator
            }
            GamePhase.CLEAR, GamePhase.FAILED -> when {
                isRegisteredParticipant -> MidSessionJoinDecision.ReconnectParticipant
                else -> MidSessionJoinDecision.JoinAsLateSpectator
            }
        }
    }
}

/**
 * 第3節以降の途中参加でプラグイン側が SPECTATOR へ切り替えたプレイヤーのみを追跡し、
 * ロビー復帰時に確実に SURVIVAL へ戻すためのトラッカー。
 */
class LateJoinSpectatorTracker {
    val lateJoinSpectators: MutableSet<UUID> = linkedSetOf()

    fun markSpectator(playerId: UUID) {
        lateJoinSpectators.add(playerId)
    }

    fun isPluginSpectator(playerId: UUID, hasPdcFlag: Boolean = false): Boolean =
        playerId in lateJoinSpectators || hasPdcFlag

    fun unmark(playerId: UUID) {
        lateJoinSpectators.remove(playerId)
    }

    /**
     * ロビー復帰時に SURVIVAL へ戻すべきオンラインプレイヤー UUID 集合を返し、内部セットを空にする。
     * CREATIVE へ変更済みの管理者や、元から SPECTATOR だった管理者は対象外とする。
     */
    fun consumeRestorablePlayers(
        onlineModes: Map<UUID, GameMode>,
        pdcFlaggedIds: Set<UUID> = emptySet()
    ): Set<UUID> {
        val candidates = linkedSetOf<UUID>()
        candidates.addAll(lateJoinSpectators)
        candidates.addAll(pdcFlaggedIds)
        lateJoinSpectators.clear()
        return candidates.filterTo(linkedSetOf()) { id ->
            val mode = onlineModes[id]
            mode != null && mode != GameMode.CREATIVE
        }
    }
}
