package jp.contest.winter.world

import jp.contest.winter.api.BlockPos
import jp.contest.winter.core.RecoveryLockCoordinator
import jp.contest.winter.core.RecoveryPhase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class RecoveryLockAndNotificationTest {
    @TempDir lateinit var dir: Path

    @Test
    fun `修復中は stop・ロビー復帰・開始がロックされ完了時に解除と通知と遅延帰還が発火する`() {
        val file = dir.resolve("block-rollback.wal")
        val blocks = mutableMapOf<WorldBlock, String>()
        val worldId = UUID.randomUUID()
        val storage = object : BlockStorage {
            override fun loaded(id: UUID) = true
            override fun restore(key: WorldBlock, snapshot: BlockSnapshot) {
                blocks[key] = snapshot.data
            }
        }
        val rollback = WorldBlockRollbackService(BlockRollbackJournal(file), storage)
        try {
            assertEquals(0, rollback.awaitRecovery())
            rollback.include(worldId)
            repeat(250) { i ->
                rollback.remember(WorldBlock(worldId, BlockPos(i, 64, 0))) { BlockSnapshot("stone") }
            }
            rollback.finish()

            val coordinator = RecoveryLockCoordinator { rollback.isRecovering }
            var completedCallbackCount = 0
            var notifiedMessage: String? = null
            var deferredLobbyReturned = false

            rollback.onRecoveryCompleted = { restored ->
                completedCallbackCount++
                assertFalse(rollback.isRecovering)
                coordinator.onRecoveryCompleted(
                    restoredCount = restored,
                    notify = { msg, _ -> notifiedMessage = msg },
                    executeDeferredLobbyReturn = { deferredLobbyReturned = true }
                )
            }

            coordinator.onRecoveryStarted(notifyWhenDone = true)
            assertEquals(RecoveryPhase.RECOVERING, coordinator.phase)
            assertEquals(RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE, coordinator.checkStopAllowed())
            assertEquals(RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE, coordinator.checkStartAllowed())
            assertEquals(RecoveryLockCoordinator.RECOVERY_LOCK_MESSAGE, coordinator.checkLobbyReturnAllowed())

            coordinator.requestDeferredLobbyReturn()
            assertTrue(coordinator.pendingAutoReturnToLobby)

            val seenPercents = mutableListOf<Int>()
            val restored = rollback.awaitRecovery(afterTick = {
                rollback.recoveryProgress()?.let { seenPercents.add(it.percent) }
            })

            assertEquals(250, restored)
            assertEquals(1, completedCallbackCount)
            assertFalse(coordinator.isRecovering)
            assertEquals(RecoveryPhase.IDLE, coordinator.phase)
            assertNull(coordinator.checkStopAllowed())
            assertNull(coordinator.checkStartAllowed())
            assertNull(coordinator.checkLobbyReturnAllowed())
            assertEquals(RecoveryLockCoordinator.RECOVERY_COMPLETE_MESSAGE, notifiedMessage)
            assertTrue(deferredLobbyReturned)
            assertNotNull(seenPercents.firstOrNull())
        } finally {
            rollback.shutdown()
        }
    }

    @Test
    fun `進捗パーセントは準備中0で復元中は0から99に収まる`() {
        assertEquals(0, RecoveryProgress(0, 0, preparing = true).percent)
        assertEquals(0, RecoveryProgress(0, 100).percent)
        assertEquals(50, RecoveryProgress(50, 100).percent)
        assertEquals(99, RecoveryProgress(100, 100).percent)
    }
}
