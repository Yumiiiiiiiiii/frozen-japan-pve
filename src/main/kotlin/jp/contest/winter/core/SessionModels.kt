package jp.contest.winter.core

import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.PlayerScalingConfig
import jp.contest.winter.api.PresetEntry
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SleepStatus
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.util.UUID

/**
 * 制限時間到達による強制移行時の未就寝プレイヤーの扱い。
 */
enum class UnsleptTimeoutPolicy {
    STAY_IN_PLACE,
    RETURN_TO_BASE;

    companion object {
        fun fromString(raw: String?): UnsleptTimeoutPolicy = when (raw?.trim()?.uppercase()) {
            "RETURN_TO_BASE" -> RETURN_TO_BASE
            else -> STAY_IN_PLACE
        }
    }
}

/**
 * `config/presets.yml` から読み込む core 向け追加設定（凍結 api/ を変更せずに保持）。
 */
data class CoreRuntimeSettings(
    val sleepNoticeRemainingSeconds: Int = 40,
    val unsleptTimeoutPolicy: UnsleptTimeoutPolicy = UnsleptTimeoutPolicy.STAY_IN_PLACE,
    val emptyGraceSeconds: Int = 60
) {
    companion object {
        fun load(plugin: JavaPlugin): CoreRuntimeSettings {
            val file = File(plugin.dataFolder, GameConfig.PRESETS_RESOURCE_PATH)
            if (!file.exists()) return CoreRuntimeSettings()
            val yaml = YamlConfiguration.loadConfiguration(file)
            return CoreRuntimeSettings(
                sleepNoticeRemainingSeconds = yaml.getInt("sleep-notice-remaining-seconds", 40).coerceAtLeast(0),
                unsleptTimeoutPolicy = UnsleptTimeoutPolicy.fromString(yaml.getString("unslept-timeout-policy")),
                emptyGraceSeconds = yaml.getInt("empty-session-grace-seconds", 60).coerceAtLeast(1)
            )
        }
    }
}

/**
 * セッション進行・就寝完了判定の純粋ロジック（単体テスト対象）。
 */
object StageProgressionLogic {

    fun initialRemainingSeconds(stage: SeasonStage, entry: PresetEntry): Int? = when (stage) {
        SeasonStage.SHIWASU -> entry.shiwasuSeconds.coerceAtLeast(1)
        SeasonStage.SHOGATSU -> entry.shogatsuSeconds.coerceAtLeast(1)
        SeasonStage.SETSUBUN, SeasonStage.RISSHUN -> null
    }

    /**
     * 行動可能なオンライン参加者（氷漬けダウン中のプレイヤーは分母から除外）から就寝状況を集計する。
     */
    fun computeSleepStatus(
        participants: Set<UUID>,
        onlineIds: Set<UUID>,
        frozenIds: Set<UUID>,
        sleepingIds: Set<UUID>,
        scaling: PlayerScalingConfig
    ): SleepStatus {
        val eligible = participants
            .filter { it in onlineIds && it !in frozenIds }
            .toSet()
        val required = scaling.requiredSleepingPlayers(eligible.size)
        val sleepingCount = sleepingIds.count { it in eligible }
        return SleepStatus(
            sleepingCount = sleepingCount,
            requiredCount = required,
            eligiblePlayers = eligible
        )
    }

    /**
     * 制限時間ありのステージ（第1・第2節）で、行動可能な参加者の必要人数が全員就寝したか判定する。
     * 第3節（SETSUBUN）はボス撃破でのみ遷移するため常に false。
     * 全員氷漬け（eligiblePlayers が空）のときは誤進行を防ぐため false。
     */
    fun isAllEligibleSleeping(stage: SeasonStage, status: SleepStatus): Boolean {
        if (!stage.hasTimeLimit) return false
        if (status.eligiblePlayers.isEmpty()) return false
        if (status.requiredCount <= 0) return false
        return status.sleepingCount >= status.requiredCount
    }

    fun shouldNotifySleepPrompt(
        stage: SeasonStage,
        remainingSeconds: Int?,
        thresholdSeconds: Int,
        alreadySent: Boolean
    ): Boolean {
        if (!stage.hasTimeLimit || alreadySent || remainingSeconds == null) return false
        return remainingSeconds in 1..thresholdSeconds
    }

    fun findUnsleptParticipants(
        onlineParticipants: Set<UUID>,
        sleepingIds: Set<UUID>
    ): Set<UUID> = onlineParticipants.filter { it !in sleepingIds }.toSet()
}
