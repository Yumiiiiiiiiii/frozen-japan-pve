package jp.contest.winter.combat

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.SeasonStage
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 味方NPC種別。
 */
enum class AllyType(
    val key: String,
    val displayName: String,
    val maxActive: Int,
    val initialWarmthSeconds: Int,
    val maxWarmthSeconds: Int
) {
    SNOWMAN(
        key = "snowman",
        displayName = "カラクリ雪だるま",
        maxActive = AllySummonBalance.MAX_SNOWMEN,
        initialWarmthSeconds = 110,
        maxWarmthSeconds = 180
    ),
    DOG(
        key = "dog",
        displayName = "町内会の救助犬",
        maxActive = AllySummonBalance.MAX_DOGS,
        initialWarmthSeconds = 100,
        maxWarmthSeconds = 180
    );

    companion object {
        fun fromKey(key: String?): AllyType? =
            key?.let { raw -> entries.firstOrNull { it.key.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true) } }
    }
}

/**
 * 味方NPC召喚システムのバランス調整定数。
 */
object AllySummonBalance {
    const val MAX_SNOWMEN: Int = 2
    const val MAX_DOGS: Int = 1

    val SNOWMAN_SUMMON_COST: Map<ItemId, Int> = mapOf(
        ItemId.FIREWOOD to 2,
        ItemId.SCRAP to 3,
        ItemId.FRESH_MOCHI to 2
    )
    val DOG_SUMMON_COST: Map<ItemId, Int> = mapOf(
        ItemId.FIREWOOD to 2,
        ItemId.SCRAP to 2,
        ItemId.SNOW_VEGETABLE to 2
    )

    // ---- カラクリ雪だるま（固定お餅砲台） ----
    const val SNOWMAN_FIRE_INTERVAL_TICKS: Long = 40L
    const val SNOWMAN_RANGE: Double = 15.0
    const val SNOWMAN_PROJECTILE_SPEED: Double = 1.45
    // CombatBalance.HEAD_HIT_HEIGHT_RATIO (0.58) より明確に低い胴体狙い
    const val SNOWMAN_TORSO_AIM_HEIGHT_RATIO: Double = 0.38
    const val ALLY_TURRET_DAMAGE: Double = 1.5

    // ---- 町内会の救助犬（解凍・回収・索敵） ----
    const val DOG_FROZEN_SEARCH_RADIUS: Double = 48.0
    const val DOG_RESCUE_REACH: Double = 2.6
    const val DOG_THAW_AMOUNT_PER_10TICKS: Double = 25.0
    const val DOG_DROP_SEARCH_RADIUS: Double = 24.0
    const val DOG_PICKUP_REACH: Double = 2.2
    const val DOG_SCOUT_RADIUS: Double = 20.0
    const val DOG_BARK_INTERVAL_TICKS: Long = 240L
    const val DOG_GLOW_DURATION_TICKS: Int = 80
    const val DOG_MOVE_SPEED_RESCUE: Double = 1.35
    const val DOG_MOVE_SPEED_FETCH: Double = 1.25
    const val DOG_MOVE_SPEED_PATROL: Double = 1.0

    fun costFor(type: AllyType): Map<ItemId, Int> = when (type) {
        AllyType.SNOWMAN -> SNOWMAN_SUMMON_COST
        AllyType.DOG -> DOG_SUMMON_COST
    }

    fun kitItemFor(type: AllyType): ItemId = when (type) {
        AllyType.SNOWMAN -> ItemId.KARAKURI_SNOWMAN_KIT
        AllyType.DOG -> ItemId.RESCUE_DOG_WHISTLE
    }
}

/**
 * メモリ上で管理する味方NPCの状態。
 * 見た目（KarakuriSnowmanView / RescueDogView）から分離し、4ワールド切替時もそのまま引き継ぐ。
 */
data class AllyState(
    val allyId: String,
    val type: AllyType,
    var anchor: AnchorPoint,
    var worldName: String = "",
    var warmthTicks: Double = type.initialWarmthSeconds * 20.0,
    val maxWarmthTicks: Double = type.maxWarmthSeconds * 20.0,
    var fireCooldownTicks: Long = 20L,
    var barkCooldownTicks: Long = 40L,
    var patrolIndex: Int = 0,
    val summonerId: UUID? = null
) {
    fun remainingSeconds(): Int = ceil(warmthTicks / 20.0).toInt().coerceAtLeast(0)

    fun warmthGaugeRatio(): Double =
        (warmthTicks / (type.initialWarmthSeconds * 20.0).coerceAtLeast(1.0)).coerceIn(0.0, 1.0)

    fun renderDirtyKey(): String = "${type.name}|${remainingSeconds()}|${(warmthGaugeRatio() * 10).roundToInt()}"
}

/**
 * 差し入れ判定の結果。
 */
data class FeedingResult(
    val consumed: Boolean,
    val addedSeconds: Int,
    val newRemainingSeconds: Int,
    val rejectedReason: String? = null
)

/**
 * カラクリ雪だるまの射撃候補スナップショット。
 */
data class SnowmanTargetCandidate(
    val entityId: UUID,
    val type: EnemyType,
    val distanceToTurret: Double,
    val distanceSqToHearth: Double,
    val isSleepingInKotatsu: Boolean = false
)

/**
 * 救助犬の氷漬け救出候補スナップショット。
 */
data class FrozenPlayerCandidate(
    val playerId: UUID,
    val distanceToDog: Double
)

/**
 * 救助犬のドロップ資材回収候補スナップショット。
 */
data class DroppedResourceCandidate(
    val itemEntityId: UUID,
    val itemId: ItemId,
    val repairPoints: Int,
    val distanceToDog: Double
)

/**
 * 救助犬の優先行動決定結果。
 */
sealed interface DogAction {
    data class RescueFrozenPlayer(val playerId: UUID, val distance: Double) : DogAction
    data class FetchResource(val itemEntityId: UUID, val distance: Double) : DogAction
    data object ScoutBark : DogAction
    data object Patrol : DogAction
}

/**
 * 味方NPC召喚システムの純粋ロジック（JUnit 5 単体テスト対象）。
 */
object AllySummonLogic {

    fun canSummon(
        type: AllyType,
        activeSnowmen: Int,
        activeDogs: Int
    ): Boolean = when (type) {
        AllyType.SNOWMAN -> activeSnowmen < AllySummonBalance.MAX_SNOWMEN
        AllyType.DOG -> activeDogs < AllySummonBalance.MAX_DOGS
    }

    /**
     * 季節（極寒度合い）に応じた温かさ減衰倍率。
     * 第1節 < 第2節 < 第3節の順に減りが少し速く、立春では減らない。
     */
    fun stageWarmthDecayMultiplier(stage: SeasonStage): Double = when (stage) {
        SeasonStage.SHIWASU -> 1.0
        SeasonStage.SHOGATSU -> 1.15
        SeasonStage.SETSUBUN -> 1.35
        SeasonStage.RISSHUN -> 0.0
    }

    /**
     * 温かさタイマーを deltaTicks 分減衰させる。0以下になり帰還が必要な場合に true を返す。
     */
    fun tickWarmth(
        state: AllyState,
        stage: SeasonStage,
        deltaTicks: Long,
        hearthDecayMultiplier: Double = 1.0
    ): Boolean {
        val safeDelta = deltaTicks.coerceAtLeast(0L)
        val decay = safeDelta * stageWarmthDecayMultiplier(stage) * hearthDecayMultiplier.coerceAtLeast(0.0)
        state.warmthTicks = (state.warmthTicks - decay).coerceAtLeast(0.0)
        return state.warmthTicks <= 0.0
    }

    /**
     * 差し入れアイテムによる温かさ延長秒数を計算する。対象外アイテムは 0。
     */
    fun warmthExtensionSeconds(
        itemId: ItemId?,
        isYaminabe: Boolean = false,
        qualityTier: Int = 1
    ): Int {
        val baseSeconds = if (isYaminabe) {
            30
        } else {
            when (itemId) {
                ItemId.ROASTED_SWEET_POTATO -> 35
                ItemId.AMAZAKE -> 40
                ItemId.TONJIRU -> 55
                ItemId.ODEN -> 65
                ItemId.SUPREME_NABE -> 90
                ItemId.ROASTED_MOCHI -> 25
                else -> 0
            }
        }
        if (baseSeconds <= 0) return 0
        val safeTier = qualityTier.coerceIn(1, 3)
        val multiplier = 1.0 + (safeTier - 1) * 0.25
        return (baseSeconds * multiplier).roundToInt()
    }

    /**
     * 温かい料理・飲み物の差し入れによる温かさタイマー延長処理。
     */
    fun tryFeedWarmItem(
        state: AllyState,
        itemId: ItemId?,
        isYaminabe: Boolean = false,
        qualityTier: Int = 1
    ): FeedingResult {
        val extSec = warmthExtensionSeconds(itemId, isYaminabe, qualityTier)
        if (extSec <= 0) {
            return FeedingResult(
                consumed = false,
                addedSeconds = 0,
                newRemainingSeconds = state.remainingSeconds(),
                rejectedReason = "温かい料理・飲み物（焼き芋・豚汁・おでん・甘酒等）を持って右クリックしてください"
            )
        }
        if (state.warmthTicks >= state.maxWarmthTicks - 0.5) {
            return FeedingResult(
                consumed = false,
                addedSeconds = 0,
                newRemainingSeconds = state.remainingSeconds(),
                rejectedReason = "${state.type.displayName} はすでにぽかぽかです！"
            )
        }
        val beforeSec = state.remainingSeconds()
        state.warmthTicks = (state.warmthTicks + extSec * 20.0).coerceAtMost(state.maxWarmthTicks)
        val afterSec = state.remainingSeconds()
        return FeedingResult(
            consumed = true,
            addedSeconds = (afterSec - beforeSec).coerceAtLeast(0),
            newRemainingSeconds = afterSec
        )
    }

    /**
     * カラクリ雪だるまの胴体狙い Y 座標を計算する（頭部判定より明確に下）。
     */
    fun computeTorsoAimY(entityY: Double, entityHeight: Double): Double =
        entityY + entityHeight.coerceAtLeast(0.5) * AllySummonBalance.SNOWMAN_TORSO_AIM_HEIGHT_RATIO

    /**
     * 射程内で最も大囲炉裏に近い起きている防衛対象の敵を選択する。
     */
    fun selectSnowmanTarget(
        candidates: List<SnowmanTargetCandidate>,
        range: Double = AllySummonBalance.SNOWMAN_RANGE
    ): SnowmanTargetCandidate? = candidates
        .filter { c ->
            c.type != EnemyType.WINTER_BEAR && !c.isSleepingInKotatsu &&
                c.distanceToTurret.isFinite() &&
                c.distanceSqToHearth.isFinite() &&
                c.distanceToTurret <= range
        }
        .minWithOrNull(
            compareBy<SnowmanTargetCandidate> { it.distanceSqToHearth }
                .thenBy { it.distanceToTurret }
        )

    /**
     * ドロップ資源アイテムを修復資材プールへ納品する際のポイント換算。
     */
    fun repairPointsForDrop(itemId: ItemId?): Int = when (itemId) {
        ItemId.FIREWOOD -> 2
        ItemId.SCRAP -> 2
        ItemId.REPAIR_KIT -> 5
        else -> 0
    }

    /**
     * 町内会の救助犬の優先行動を決定する。
     * 1. 最寄り氷漬け味方レスキュー
     * 2. 最寄りドロップ資材回収
     * 3. 索敵吠え（クールダウン0かつ周囲20m以内に敵あり）
     * 4. 拠点〜橋パトロール
     */
    fun decideDogAction(
        frozenPlayers: List<FrozenPlayerCandidate>,
        droppedResources: List<DroppedResourceCandidate>,
        nearbyEnemyCountWithinScout: Int,
        barkCooldownTicks: Long
    ): DogAction {
        val nearestFrozen = frozenPlayers
            .filter { it.distanceToDog.isFinite() && it.distanceToDog <= AllySummonBalance.DOG_FROZEN_SEARCH_RADIUS }
            .minByOrNull { it.distanceToDog }
        if (nearestFrozen != null) {
            return DogAction.RescueFrozenPlayer(nearestFrozen.playerId, nearestFrozen.distanceToDog)
        }

        val nearestDrop = droppedResources
            .filter {
                it.repairPoints > 0 &&
                    it.distanceToDog.isFinite() &&
                    it.distanceToDog <= AllySummonBalance.DOG_DROP_SEARCH_RADIUS
            }
            .minByOrNull { it.distanceToDog }
        if (nearestDrop != null) {
            return DogAction.FetchResource(nearestDrop.itemEntityId, nearestDrop.distanceToDog)
        }

        if (barkCooldownTicks <= 0L && nearbyEnemyCountWithinScout > 0) {
            return DogAction.ScoutBark
        }

        return DogAction.Patrol
    }
}
