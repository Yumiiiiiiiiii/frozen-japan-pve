package jp.contest.winter.core

import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PresetEntry
import jp.contest.winter.api.TimePreset
import java.util.UUID

internal enum class ResultRank { S, A, B, C }

internal enum class ContributionTitle(val label: String) {
    MOCHI("お餅スナイパー"),
    COOKING("山麓の名料理長"),
    COMMUNITY("町内会の救世主"),
    BOSS("雪鬼バスター")
}

internal data class PlayerContribution(
    val id: UUID,
    val name: String,
    val mochiCriticals: Int = 0,
    val bossCancels: Int = 0,
    val cookingActions: Int = 0,
    val rescues: Int = 0,
    val repairMaterials: Int = 0,
    val bossDamage: Double = 0.0,
    val bearKills: Int = 0
) {
    fun score(title: ContributionTitle): Double = when (title) {
        ContributionTitle.MOCHI -> (mochiCriticals + bossCancels).toDouble()
        ContributionTitle.COOKING -> cookingActions.toDouble()
        ContributionTitle.COMMUNITY -> rescues * 5.0 + repairMaterials
        ContributionTitle.BOSS -> bossDamage
    }
}

internal data class ContributionAward(val title: ContributionTitle, val player: PlayerContribution)
internal data class ResultAwards(val mvp: PlayerContribution?, val titles: List<ContributionAward>)

internal fun selectResultAwards(players: Collection<PlayerContribution>): ResultAwards {
    val ordered = players.sortedWith(compareBy({ it.name.lowercase() }, { it.id }))
    val titles = ContributionTitle.entries
    val leaders = titles.mapNotNull { title ->
        ordered.maxByOrNull { it.score(title) }
            ?.takeIf { it.score(title) > 0 }
            ?.let { ContributionAward(title, it) }
    }
    // 単位の異なる部門を、各部門首位に対する貢献率で均等に評価する。
    val mvp = ordered.maxByOrNull { player ->
        leaders.sumOf { player.score(it.title) / it.player.score(it.title) }
    }?.takeIf { leaders.isNotEmpty() || ordered.size == 1 }
    if (ordered.size != 1) return ResultAwards(mvp, leaders)

    // ソロでは部門ごとの目安に対して最も伸びた実績を一つ選ぶ。
    val best = leaders.maxByOrNull {
        val unit = when (it.title) {
            ContributionTitle.MOCHI -> 1.0
            ContributionTitle.COOKING -> 4.0
            ContributionTitle.COMMUNITY -> 5.0
            ContributionTitle.BOSS -> 10.0
        }
        it.player.score(it.title) / unit
    }
    return ResultAwards(mvp, listOfNotNull(best))
}

internal fun calculateResultRank(
    outcome: GamePhase,
    hearthRatio: Double,
    mochiCriticals: Int,
    rescues: Int,
    elapsedSeconds: Long,
    targetSeconds: Long
): ResultRank? {
    if (outcome != GamePhase.CLEAR) return null
    val timeRatio = elapsedSeconds.toDouble() / targetSeconds.coerceAtLeast(1L)
    val timePoints = (30.0 - 15.0 * timeRatio).coerceIn(0.0, 30.0)
    val teamwork = (mochiCriticals * 3.0 + rescues * 4.0).coerceIn(0.0, 20.0)
    val score = 60.0 * hearthRatio.coerceIn(0.0, 1.0) + timePoints + teamwork
    return when {
        score >= 90.0 -> ResultRank.S
        score >= 75.0 -> ResultRank.A
        score >= 55.0 -> ResultRank.B
        else -> ResultRank.C
    }
}

internal class SessionResultSnapshot(
    val sessionId: String,
    val outcome: GamePhase,
    val elapsedSeconds: Long,
    val preset: TimePreset,
    val presetEntry: PresetEntry,
    val hearthHp: Double,
    val hearthMaxHp: Double,
    val bandits: Int,
    val oniMinions: Int,
    val snowOni: Int,
    val mochiCriticals: Int,
    val bossCancels: Int,
    val nabeCompleted: Int,
    val mochiCompleted: Int,
    val rescues: Int,
    val autoRepairs: Int,
    val repairMaterials: Int,
    val gateResult: String?,
    players: Collection<PlayerContribution>,
    val bears: Int = 0
) {
    val players: List<PlayerContribution> = java.util.List.copyOf(players)
    val hearthRatio = if (hearthMaxHp > 0) (hearthHp / hearthMaxHp).coerceIn(0.0, 1.0) else 0.0
    // 節分には制限時間がないため、ランク用にボス戦の目安を3分加える。
    val rank = calculateResultRank(
        outcome, hearthRatio, mochiCriticals, rescues, elapsedSeconds,
        presetEntry.shiwasuSeconds.toLong() + presetEntry.shogatsuSeconds + 180L
    )
    fun awards(): ResultAwards = selectResultAwards(players)
}

/** ゲームのメインスレッドで記録し、終了時に値だけをコピーする。 */
internal class SessionStatsTracker(private val nanoTime: () -> Long = System::nanoTime) {
    private class Match(
        val id: String,
        val preset: TimePreset,
        val entry: PresetEntry,
        val startedAt: Long,
        participants: Map<UUID, String>
    ) {
        val players = participants.mapValuesTo(linkedMapOf()) { (id, name) -> PlayerContribution(id, name) }
        val kills = mutableMapOf<EnemyType, Int>()
        var criticals = 0
        var cancels = 0
        var nabe = 0
        var mochi = 0
        var rescues = 0
        var repairs = 0
        var materials = 0
        var gate: String? = null
        var pausedAt: Long? = null
        var pausedNanos = 0L

        fun credit(id: UUID?, update: (PlayerContribution) -> PlayerContribution) {
            if (id == null) return
            val current = players[id] ?: return
            players[id] = update(current)
        }
    }

    private var match: Match? = null
    var latest: SessionResultSnapshot? = null
        private set

    fun start(id: String, preset: TimePreset, entry: PresetEntry, participants: Map<UUID, String>) {
        match = Match(id, preset, entry, nanoTime(), participants)
    }

    fun registerParticipant(id: UUID, name: String) {
        match?.players?.putIfAbsent(id, PlayerContribution(id, name))
    }

    fun pause() {
        val current = match ?: return
        if (current.pausedAt == null) current.pausedAt = nanoTime()
    }

    fun resume() {
        val current = match ?: return
        val started = current.pausedAt ?: return
        current.pausedNanos += nanoTime() - started
        current.pausedAt = null
    }

    fun stop() { match = null }

    fun finish(outcome: GamePhase, hp: Double, maxHp: Double): SessionResultSnapshot? {
        if (outcome != GamePhase.CLEAR && outcome != GamePhase.FAILED) return null
        val current = match ?: return null
        val snapshot = with(current) {
            SessionResultSnapshot(
                id, outcome, (((pausedAt ?: nanoTime()) - startedAt - pausedNanos) / 1_000_000_000L).coerceAtLeast(0),
                preset, entry, hp, maxHp, kills[EnemyType.BANDIT] ?: 0, kills[EnemyType.ONI_MINION] ?: 0,
                kills[EnemyType.SNOW_ONI] ?: 0, criticals, cancels, nabe, mochi, rescues,
                repairs, materials, gate, players.values, kills[EnemyType.WINTER_BEAR] ?: 0
            )
        }
        latest = snapshot
        match = null
        return snapshot
    }

    fun enemyDefeated(sessionId: String?, type: EnemyType, killer: UUID? = null) {
        val current = match?.takeIf { it.id == sessionId } ?: return
        current.kills.merge(type, 1, Int::plus)
        if (type == EnemyType.WINTER_BEAR) current.credit(killer) { it.copy(bearKills = it.bearKills + 1) }
    }

    fun mochiCritical(sessionId: String?, player: UUID?, cancelled: Boolean) {
        val current = match?.takeIf { it.id == sessionId } ?: return
        current.criticals++
        val cancel = if (cancelled) 1 else 0
        current.cancels += cancel
        current.credit(player) { it.copy(mochiCriticals = it.mochiCriticals + 1, bossCancels = it.bossCancels + cancel) }
    }

    fun damageBoss(sessionId: String?, player: UUID, damage: Double) {
        if (damage <= 0.0 || !damage.isFinite()) return
        match?.takeIf { it.id == sessionId }?.credit(player) { it.copy(bossDamage = it.bossDamage + damage) }
    }

    fun assistCooking(player: UUID) {
        match?.credit(player) { it.copy(cookingActions = it.cookingActions + 1) }
    }

    fun completeNabe() { match?.let { it.nabe++ } }
    fun completeMochi() { match?.let { it.mochi++ } }
    fun autoRepair() { match?.let { it.repairs++ } }
    fun gateResult(label: String) { match?.gate = label }

    fun rescue(target: UUID, helper: UUID?) {
        val current = match ?: return
        if (target !in current.players) return
        current.rescues++
        if (helper != target) current.credit(helper) { it.copy(rescues = it.rescues + 1) }
    }

    fun deposit(amount: Int, player: UUID?) {
        val current = match ?: return
        if (amount <= 0) return
        current.materials += amount
        current.credit(player) { it.copy(repairMaterials = it.repairMaterials + amount) }
    }
}
