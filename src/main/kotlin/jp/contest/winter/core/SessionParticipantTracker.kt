package jp.contest.winter.core

import jp.contest.winter.api.SeasonStage
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

internal data class ParticipantRecord(
    var starterKitGranted: Boolean = false,
    var wasDownedOnQuit: Boolean = false,
    var wasFrozenOnQuit: Boolean = false,
    var lastStage: SeasonStage,
    var online: Boolean = true
)

internal class SessionParticipantTracker(private val nowNanos: () -> Long = System::nanoTime) {
    enum class Presence { RUNNING, EMPTY_PAUSED }

    data class Arrival(
        val reconnecting: Boolean,
        val previousStage: SeasonStage,
        val recoveryPenalty: Boolean,
        val resumed: Boolean
    )

    private val records = linkedMapOf<UUID, ParticipantRecord>()
    private var emptySince: Long? = null
    val presence get() = if (emptySince == null) Presence.RUNNING else Presence.EMPTY_PAUSED
    val ids get() = records.keys.toSet()

    fun isRegistered(id: UUID): Boolean = id in records
    fun isOnline(id: UUID): Boolean = records[id]?.online == true
    fun hasOnlineParticipants(): Boolean = records.values.any { it.online }

    fun arrive(id: UUID, stage: SeasonStage): Arrival? {
        val previous = records[id]
        if (previous?.online == true) return null
        val record = previous ?: ParticipantRecord(lastStage = stage).also { records[id] = it }
        val resumed = cancelGrace()
        val arrival = Arrival(previous != null, record.lastStage, record.wasDownedOnQuit || record.wasFrozenOnQuit, resumed)
        record.online = true
        record.lastStage = stage
        record.wasDownedOnQuit = false
        record.wasFrozenOnQuit = false
        return arrival
    }

    fun grantStarterKit(id: UUID, grant: () -> Unit) {
        val record = records[id] ?: return
        if (record.starterKitGranted) return
        grant()
        record.starterKitGranted = true
    }

    fun leave(id: UUID, stage: SeasonStage, downed: Boolean, frozen: Boolean): Boolean {
        val record = records[id]?.takeIf { it.online } ?: return false
        record.lastStage = stage
        record.wasDownedOnQuit = downed
        record.wasFrozenOnQuit = frozen
        record.online = false
        return true
    }

    fun afterDeparture(onEmpty: () -> Unit, onRemaining: () -> Unit) {
        if (hasOnlineParticipants()) {
            onRemaining()
        } else if (emptySince == null) {
            emptySince = nowNanos()
            onEmpty()
        }
    }

    fun expireGrace(graceSeconds: Int, stop: () -> Unit): Boolean {
        val since = emptySince ?: return false
        if (nowNanos() - since < graceSeconds.seconds.inWholeNanoseconds) return false
        cancelGrace()
        stop()
        return true
    }

    fun cancelGrace(): Boolean {
        if (emptySince == null) return false
        emptySince = null
        return true
    }

    fun clear() {
        records.clear()
        emptySince = null
    }
}
