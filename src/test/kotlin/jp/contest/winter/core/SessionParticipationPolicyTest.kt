package jp.contest.winter.core

import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.SeasonStage
import org.bukkit.GameMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class SessionParticipationPolicyTest {
    private val latePlayer = UUID(0, 1)
    private val adminSpectator = UUID(0, 2)
    private val adminCreative = UUID(0, 3)

    @Test
    fun `開始対象は SURVIVAL と ADVENTURE のみで CREATIVE と SPECTATOR は除外する`() {
        assertTrue(SessionParticipationPolicy.isEligibleForStart(GameMode.SURVIVAL))
        assertTrue(SessionParticipationPolicy.isEligibleForStart(GameMode.ADVENTURE))
        assertFalse(SessionParticipationPolicy.isEligibleForStart(GameMode.CREATIVE))
        assertFalse(SessionParticipationPolicy.isEligibleForStart(GameMode.SPECTATOR))
    }

    @Test
    fun `第1節と第2節は新規途中参戦し第3節以降は観戦になり既登録者の再接続は復帰する`() {
        assertEquals(
            MidSessionJoinDecision.JoinAsNewParticipant,
            SessionParticipationPolicy.decideMidSessionJoin(
                GamePhase.ACTIVE, SeasonStage.SHIWASU, GameMode.SURVIVAL, false, false
            )
        )
        assertEquals(
            MidSessionJoinDecision.JoinAsNewParticipant,
            SessionParticipationPolicy.decideMidSessionJoin(
                GamePhase.ACTIVE, SeasonStage.SHOGATSU, GameMode.ADVENTURE, false, false
            )
        )
        assertEquals(
            MidSessionJoinDecision.JoinAsLateSpectator,
            SessionParticipationPolicy.decideMidSessionJoin(
                GamePhase.ACTIVE, SeasonStage.SETSUBUN, GameMode.SURVIVAL, false, false
            )
        )
        assertEquals(
            MidSessionJoinDecision.JoinAsLateSpectator,
            SessionParticipationPolicy.decideMidSessionJoin(
                GamePhase.CLEAR, SeasonStage.RISSHUN, GameMode.SURVIVAL, false, false
            )
        )
        assertEquals(
            MidSessionJoinDecision.ReconnectParticipant,
            SessionParticipationPolicy.decideMidSessionJoin(
                GamePhase.ACTIVE, SeasonStage.SETSUBUN, GameMode.SURVIVAL, true, false
            )
        )
        assertEquals(
            MidSessionJoinDecision.IgnoreExcluded,
            SessionParticipationPolicy.decideMidSessionJoin(
                GamePhase.ACTIVE, SeasonStage.SHIWASU, GameMode.CREATIVE, false, false
            )
        )
        assertEquals(
            MidSessionJoinDecision.IgnoreExcluded,
            SessionParticipationPolicy.decideMidSessionJoin(
                GamePhase.ACTIVE, SeasonStage.SHIWASU, GameMode.SPECTATOR, false, false
            )
        )
    }

    @Test
    fun `ロビー復帰時はプラグイン起因の観戦者のみ SURVIVAL へ戻し元からの管理者は維持する`() {
        val tracker = LateJoinSpectatorTracker()
        tracker.markSpectator(latePlayer)

        val restored = tracker.consumeRestorablePlayers(
            mapOf(
                latePlayer to GameMode.SPECTATOR,
                adminSpectator to GameMode.SPECTATOR,
                adminCreative to GameMode.CREATIVE
            )
        )
        assertEquals(setOf(latePlayer), restored)
        assertTrue(tracker.lateJoinSpectators.isEmpty())
    }
}
