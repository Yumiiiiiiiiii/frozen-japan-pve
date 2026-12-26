package jp.contest.winter.core

import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SessionService

internal fun springDisplay(phase: GamePhase, stage: SeasonStage) =
    phase == GamePhase.CLEAR && stage == SeasonStage.RISSHUN

internal val SessionService.springDisplay get() = springDisplay(phase, currentStage)

/** 同じセッションの表示も一括削除されるため、立春の常設設備は掃除の後に描画する。 */
internal fun finishSessionScene(
    phase: GamePhase, stage: SeasonStage,
    cleanup: () -> Unit, showSpring: () -> Unit, releaseChunks: () -> Unit
) {
    cleanup()
    if (springDisplay(phase, stage)) showSpring() else releaseChunks()
}
