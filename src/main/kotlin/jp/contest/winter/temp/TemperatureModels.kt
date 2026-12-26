package jp.contest.winter.temp

import jp.contest.winter.api.DangerLevel
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.PresetsConfig
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.ZoneId
import jp.contest.winter.skill.ArmorSlotKind
import jp.contest.winter.skill.FoodEffects
import jp.contest.winter.skill.WinterCoatLogic
import org.bukkit.GameMode

/**
 * 耐寒診断Dialog等へそのまま渡せるプレイヤー耐寒力の内訳データ。
 */
data class ColdResistanceBreakdown(
    val baseResistanceC: Double,
    val armorBonusC: Double,
    val foodBuffBonusC: Double,
    val offhandBonusC: Double,
    val huddleBonusC: Double,
    val foodBuffRemainingSeconds: Int,
    val vehicleBonusC: Double = 0.0,
    val blessingBonusC: Double = 0.0,
    val handWarmerBonusC: Double = 0.0
) {
    val totalResistanceC: Double
        get() = baseResistanceC + armorBonusC + foodBuffBonusC + offhandBonusC + huddleBonusC + vehicleBonusC + blessingBonusC + handWarmerBonusC
}

/**
 * 料理等による一時的な耐寒バフ状態。
 */
data class WarmthBuff(
    val bonusResistanceC: Double,
    var remainingTicks: Long,
    val sourceItem: ItemId?
)

internal class FoodWarmth {
    private data class Entry(val resistance: Double, val until: Long, val source: ItemId?)
    private val entries = mutableListOf<Entry>()

    fun add(now: Long, resistance: Double, seconds: Int, source: ItemId?) {
        if (!resistance.isFinite() || resistance <= 0.0 || seconds <= 0) return
        val until = now + seconds * 20L
        entries.removeAll { it.until <= now }
        if (entries.any { it.resistance >= resistance && it.until >= until }) return
        entries.removeAll { it.resistance <= resistance && it.until <= until }
        entries.add(Entry(resistance, until, source))
    }

    fun strongest(now: Long): WarmthBuff? {
        entries.removeAll { it.until <= now }
        return entries.maxByOrNull { it.resistance }?.let { WarmthBuff(it.resistance, it.until - now, it.source) }
    }
}

/**
 * 町内会レスキュー復帰後に付与される「くしゃみデバフ」。
 */
data class SneezeDebuff(
    var remainingTicks: Long,
    var ticksUntilNextSneeze: Long
)

/**
 * 氷漬けダウン中の進行状態。
 */
data class FrozenState(
    var thawProgress: Double = 0.0,
    var frozenElapsedTicks: Long = 0L,
    var sosMessageIndex: Int = 0,
    var lastShakeMillis: Long = 0L
)

/**
 * ItemId ごとの防寒・解凍定義表。
 */
object ColdItemValues {
    /**
     * 単体代表値（既存互換）。実装備4スロットの合計は [calculateEquippedArmorResistance] を使用する。
     */
    fun armorResistance(itemId: ItemId?): Double = when (itemId) {
        ItemId.WINTER_COAT_T1 -> 8.0
        ItemId.WINTER_COAT_T2 -> 16.0
        else -> 0.0
    }

    /**
     * 防寒着各部位1スロット分の耐寒寄与値（4部位合計で T1=8℃, T2=16℃）。
     */
    fun armorSlotPieceResistance(itemId: ItemId?): Double {
        val tier = WinterCoatLogic.coatTierOf(itemId) ?: return 0.0
        return WinterCoatLogic.pieceBonusC(tier)
    }

    /**
     * 装備中4スロットから耐寒ボーナスを算出する。
     * - 4部位×単体値（8×4=32℃等）の二重・四重加算を防止し、T1全身=+8℃ / T2全身=+16℃ に一致させる。
     * - 同一部位種別の重複は最大値のみ採用する。
     */
    fun calculateEquippedArmorResistance(armorItemIds: Iterable<ItemId?>): Double {
        val perSlotBest = mutableMapOf<ArmorSlotKind, Double>()
        for (itemId in armorItemIds) {
            val slot = WinterCoatLogic.slotOf(itemId) ?: continue
            val bonus = armorSlotPieceResistance(itemId)
            val prev = perSlotBest[slot] ?: 0.0
            if (bonus > prev) perSlotBest[slot] = bonus
        }
        return perSlotBest.values.sum().coerceIn(0.0, 16.0)
    }

    fun offhandResistance(itemId: ItemId?): Double = when (itemId) {
        ItemId.ROASTED_SWEET_POTATO -> 5.0
        ItemId.AMAZAKE -> 3.0
        ItemId.TONJIRU -> 4.0
        ItemId.ODEN -> 4.0
        ItemId.SUPREME_NABE -> 6.0
        else -> FoodEffects[itemId]?.offhandResistance?.toDouble() ?: 0.0
    }

    fun isHotSoupForInstantThaw(itemId: ItemId?): Boolean = when (itemId) {
        ItemId.TONJIRU,
        ItemId.ODEN,
        ItemId.SUPREME_NABE,
        ItemId.AMAZAKE -> true
        else -> FoodEffects[itemId]?.thawsAlly == true
    }

    fun isSneezeCureItem(itemId: ItemId?): Boolean = when (itemId) {
        ItemId.AMAZAKE,
        ItemId.TONJIRU,
        ItemId.ODEN,
        ItemId.SUPREME_NABE,
        ItemId.ROASTED_SWEET_POTATO -> true
        else -> FoodEffects[itemId]?.curesSneeze == true
    }
}

/**
 * 実効気温・耐寒力・体温増減・危険度・レスキュー時間の純粋計算ロジック。
 */
object TemperatureLogic {
    const val BASE_RESISTANCE_C: Double = 5.0
    const val HEARTH_HEAT_RADIUS: Double = 14.0
    const val MAX_HEARTH_HEAT_BONUS: Double = 28.0
    const val HUDDLE_RADIUS: Double = 4.0
    const val HUDDLE_BONUS_PER_ALLY: Double = 2.0
    const val HUDDLE_BONUS_MAX: Double = 6.0
    const val COMFORT_THRESHOLD_C: Double = 0.0
    const val RESCUE_BODY_TEMP: Double = 60.0
    const val NORMAL_THAW_BODY_TEMP: Double = 45.0
    const val NORMAL_RESCUE_TICKS: Long = 900L // 45秒
    const val FAST_RESCUE_TICKS: Long = 300L // 15秒（ソロ / 全員氷漬け時）
    const val SNEEZE_DEBUFF_TICKS: Long = 600L // 30秒
    const val SNEEZE_INTERVAL_TICKS: Long = 100L // 5秒
    const val HAND_HIT_THAW_AMOUNT: Double = 12.0

    val SOS_MESSAGES: List<String> = listOf("凍った！", "汁物ください！", "たすけてー！")

    fun calculateHearthHeatBonus(
        distanceToHearth: Double,
        hearthHpRatio: Double,
        extraRadius: Double = 0.0,
        heatRadiusResistBonus: Double = 0.0
    ): Double {
        if (distanceToHearth.isNaN() || hearthHpRatio.isNaN()) return 0.0
        val effectiveRadius = (HEARTH_HEAT_RADIUS + extraRadius.coerceAtLeast(0.0)).coerceAtLeast(1.0)
        val distanceFactor = (1.0 - distanceToHearth / effectiveRadius).coerceIn(0.0, 1.0)
        val hpFactor = hearthHpRatio.coerceIn(0.0, 1.0)
        val radiusResist = if (distanceToHearth <= effectiveRadius && hpFactor > 0.0) {
            heatRadiusResistBonus.coerceAtLeast(0.0)
        } else {
            0.0
        }
        return MAX_HEARTH_HEAT_BONUS * distanceFactor * hpFactor + radiusResist
    }

    fun calculateEffectiveTempWithHearth(
        zone: ZoneId,
        ambientWithHearthC: Double,
        totalResistanceC: Double,
        hearthAlive: Boolean,
        townWideResistBonus: Double = 0.0,
        townWideColdImmunity: Boolean = false,
        townWideMinEffectiveTemp: Double = 15.0,
        debugOverride: Double? = null
    ): Double {
        val townBonus = if (debugOverride == null && hearthAlive && zone == ZoneId.BASE_TOWN) {
            townWideResistBonus.coerceAtLeast(0.0)
        } else {
            0.0
        }
        val raw = ambientWithHearthC + totalResistanceC + townBonus
        return if (debugOverride == null && hearthAlive && zone == ZoneId.BASE_TOWN && townWideColdImmunity) {
            maxOf(raw, townWideMinEffectiveTemp)
        } else {
            raw
        }
    }

    fun calculateAmbientWithoutHearth(
        zone: ZoneId,
        stage: SeasonStage,
        presets: PresetsConfig
    ): Double {
        val base = presets.stageBaseTemperatures[stage] ?: -5.0
        val zoneOffset = presets.zoneTemperatureOffsets[zone] ?: 0.0
        return base + zoneOffset
    }

    fun calculateLocationTemp(
        zone: ZoneId,
        stage: SeasonStage,
        distanceToHearth: Double,
        hearthHpRatio: Double,
        presets: PresetsConfig,
        debugOverride: Double?,
        extraHearthRadius: Double = 0.0
    ): Double {
        if (debugOverride != null) return debugOverride
        val ambient = calculateAmbientWithoutHearth(zone, stage, presets)
        return ambient + calculateHearthHeatBonus(distanceToHearth, hearthHpRatio, extraHearthRadius)
    }

    fun calculateHuddleBonus(nearbyUnfrozenCount: Int): Double =
        (nearbyUnfrozenCount.coerceAtLeast(0) * HUDDLE_BONUS_PER_ALLY).coerceAtMost(HUDDLE_BONUS_MAX)

    fun calculateResistanceBreakdown(
        armorBonusC: Double,
        foodBuffBonusC: Double,
        foodBuffRemainingSeconds: Int,
        offhandBonusC: Double,
        nearbyUnfrozenCount: Int,
        vehicleBonusC: Double = 0.0,
        blessingBonusC: Double = 0.0
    ): ColdResistanceBreakdown = ColdResistanceBreakdown(
        baseResistanceC = BASE_RESISTANCE_C,
        armorBonusC = armorBonusC.coerceAtLeast(0.0),
        foodBuffBonusC = foodBuffBonusC.coerceAtLeast(0.0),
        offhandBonusC = offhandBonusC.coerceAtLeast(0.0),
        huddleBonusC = calculateHuddleBonus(nearbyUnfrozenCount),
        foodBuffRemainingSeconds = foodBuffRemainingSeconds.coerceAtLeast(0),
        vehicleBonusC = vehicleBonusC.coerceAtLeast(0.0),
        blessingBonusC = blessingBonusC.coerceAtLeast(0.0)
    )

    fun calculateBodyTempDelta(
        effectiveTempC: Double,
        stage: SeasonStage,
        coldSeverityMultiplier: Double,
        intervalSeconds: Double,
        townWideImmunityActive: Boolean = false
    ): Double {
        if (intervalSeconds <= 0.0) return 0.0
        if (stage == SeasonStage.RISSHUN) {
            return 8.0 * intervalSeconds
        }
        val raw = if (effectiveTempC >= COMFORT_THRESHOLD_C) {
            val warmthFactor = (effectiveTempC - COMFORT_THRESHOLD_C).coerceAtLeast(1.0)
            (2.0 + warmthFactor * 0.35).coerceAtMost(10.0) * intervalSeconds
        } else {
            val coldDeficit = COMFORT_THRESHOLD_C - effectiveTempC
            -(0.6 + coldDeficit * 0.22) * coldSeverityMultiplier.coerceAtLeast(0.1) * intervalSeconds
        }
        return if (townWideImmunityActive) raw.coerceAtLeast(0.0) else raw
    }

    fun isColdExemptGameMode(gameMode: GameMode?): Boolean =
        gameMode == GameMode.CREATIVE || gameMode == GameMode.SPECTATOR

    /**
     * ゲームモードを考慮した体温1ステップ更新。
     * CREATIVE / SPECTATOR の場合は常に (100.0, 0.0) を返し、体温低下・凍結進行を完全無効化する。
     */
    fun stepBodyTemperatureForMode(
        currentBodyTemp: Double,
        gameMode: GameMode,
        effectiveTempC: Double,
        stage: SeasonStage,
        coldSeverityMultiplier: Double,
        intervalSeconds: Double,
        townWideImmunityActive: Boolean = false
    ): Pair<Double, Double> {
        if (isColdExemptGameMode(gameMode)) {
            return 100.0 to 0.0
        }
        val delta = calculateBodyTempDelta(
            effectiveTempC = effectiveTempC,
            stage = stage,
            coldSeverityMultiplier = coldSeverityMultiplier,
            intervalSeconds = intervalSeconds,
            townWideImmunityActive = townWideImmunityActive
        )
        val updated = (currentBodyTemp + delta).coerceIn(0.0, 100.0)
        return updated to delta
    }

    fun computeDangerLevel(bodyTemp: Double, isFrozen: Boolean): DangerLevel {
        if (isFrozen) return DangerLevel.FROZEN
        return when {
            bodyTemp < 15.0 -> DangerLevel.CRITICAL
            bodyTemp < 30.0 -> DangerLevel.WARNING
            bodyTemp < 60.0 -> DangerLevel.CAUTION
            else -> DangerLevel.SAFE
        }
    }

    fun requiredRescueTicks(onlineParticipantCount: Int, frozenParticipantCount: Int): Long {
        return if (onlineParticipantCount <= 1 || frozenParticipantCount >= onlineParticipantCount) {
            FAST_RESCUE_TICKS
        } else {
            NORMAL_RESCUE_TICKS
        }
    }
}
