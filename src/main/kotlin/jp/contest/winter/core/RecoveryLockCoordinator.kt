package jp.contest.winter.core

enum class RecoveryPhase {
    IDLE,
    RECOVERING
}

/**
 * ブロック修復中の操作ロック・完了通知・遅延ロビー帰還予約を管理する純粋コーディネーター。
 */
class RecoveryLockCoordinator(
    private val rollbackRecoveringProvider: () -> Boolean = { false }
) {
    companion object {
        const val RECOVERY_LOCK_MESSAGE = "現在マップを修復中です。完了までお待ちください"
        const val RECOVERY_COMPLETE_MESSAGE = "マップの修復が完了しました！次のゲームを開始できます"
    }

    private var active: Boolean = false
    private var notifyOnComplete: Boolean = false
    var pendingAutoReturnToLobby: Boolean = false

    val isRecovering: Boolean
        get() = active || rollbackRecoveringProvider()

    val phase: RecoveryPhase
        get() = if (isRecovering) RecoveryPhase.RECOVERING else RecoveryPhase.IDLE

    fun onRecoveryStarted(notifyWhenDone: Boolean) {
        active = true
        if (notifyWhenDone) {
            notifyOnComplete = true
        }
    }

    fun checkStopAllowed(): String? = if (isRecovering) RECOVERY_LOCK_MESSAGE else null

    fun checkStartAllowed(): String? = if (isRecovering) RECOVERY_LOCK_MESSAGE else null

    fun checkLobbyReturnAllowed(): String? = if (isRecovering) RECOVERY_LOCK_MESSAGE else null

    fun requestDeferredLobbyReturn() {
        if (isRecovering) {
            pendingAutoReturnToLobby = true
        }
    }

    fun onRecoveryCompleted(
        restoredCount: Int,
        notify: (message: String, restoredCount: Int) -> Unit,
        executeDeferredLobbyReturn: () -> Unit
    ) {
        val shouldNotify = notifyOnComplete || restoredCount > 0
        val shouldReturn = pendingAutoReturnToLobby
        active = false
        notifyOnComplete = false
        pendingAutoReturnToLobby = false
        if (shouldNotify) {
            notify(RECOVERY_COMPLETE_MESSAGE, restoredCount)
        }
        if (shouldReturn) {
            executeDeferredLobbyReturn()
        }
    }

    fun onRecoveryAborted() {
        active = false
        notifyOnComplete = false
        pendingAutoReturnToLobby = false
    }
}
