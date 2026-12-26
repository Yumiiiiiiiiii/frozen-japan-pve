package jp.contest.winter.combat

import jp.contest.winter.display.bettermodel.ModelBridge
import org.bukkit.entity.LivingEntity

/**
 * 敵1体ぶんのモデル適用の再試行状態。
 * モデル未読込(BetterModel の再読み込み中など)は数秒続くため、失敗回数に数えず間隔を空けて待つ。
 * 適用そのものの失敗は [MAX_FAILURES] 回で打ち切る。
 */
internal class EnemyModelAttachState {
    private var failures = 0
    private var waitTicks = 0L

    val givenUp: Boolean get() = failures >= MAX_FAILURES

    /** このtickで適用を試すか。 */
    fun ready(elapsedTicks: Long): Boolean {
        if (waitTicks > 0L) {
            waitTicks -= elapsedTicks
            return false
        }
        return !givenUp
    }

    fun succeeded() {
        failures = 0
        waitTicks = 0L
    }

    fun failed(modelLoaded: Boolean) {
        if (modelLoaded) failures++ else waitTicks = RETRY_WAIT_TICKS
    }

    /** 付いていたモデルが失われた。数え直し、作り直しの連発を避けて少し待つ。 */
    fun lost() {
        failures = 0
        waitTicks = RETRY_WAIT_TICKS
    }

    fun giveUp() {
        failures = MAX_FAILURES
    }

    companion object {
        const val MAX_FAILURES = 3
        const val RETRY_WAIT_TICKS = 20L
    }
}

internal fun tryAttachEnemyModel(bridge: ModelBridge, mob: LivingEntity, modelId: String, scale: Float): Boolean {
    if (bridge.isAvailable && bridge.isModelLoaded(modelId) &&
        bridge.attachEntityModel(mob, modelId, scale) && bridge.hasEntityModel(mob.uniqueId)
    ) return true
    bridge.detachModel(mob)
    mob.isInvisible = false
    return false
}
