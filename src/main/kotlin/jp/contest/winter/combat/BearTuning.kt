package jp.contest.winter.combat

import jp.contest.winter.api.SeasonStage
import org.bukkit.configuration.file.YamlConfiguration

/** 速度はモデル資料と同じブロック毎秒。攻撃の判定時刻はクリップに固定する。 */
data class BearTuning(
    val bothDamage: Double = 9.0,
    val chargeDamage: Double = 8.0,
    val returnSpeed: Double = 2.0,
    val chargeSpeed: Double = 9.0,
    val roamRadius: Double = 10.0,
    val noticeRange: Double = 14.0,
    val swipeRange: Double = 2.8,
    val bothRange: Double = 3.6,
    val chargeMin: Double = 6.0,
    val chargeMax: Double = 14.0,
    val chargeRadius: Double = 1.6,
    val chargeTicks: Long = 36,
    val chargeCooldown: Long = 160,
    val hurtCooldownTicks: Long = 60,
    val leashRange: Double = 32.0,
    val leashTicks: Long = 60,
    val maxConcurrent: Int = 2,
    val firstSeconds: Long = 20,
    val checkSeconds: Long = 5,
    val respawnSeconds: Long = 90,
    val spawnMin: Double = 18.0,
    val spawnMax: Double = 70.0,
    val stages: Set<SeasonStage> = setOf(SeasonStage.SHIWASU, SeasonStage.SHOGATSU)
) {
    // 通常地面の定速は移動属性 a に対し毎秒約 43a² ブロック。帰巣だけは毎秒の指定を属性に換算する。
    internal fun movementSpeed(stats: EnemyStats, running: Boolean, returning: Boolean = false) = when {
        running -> stats.runSpeed
        returning -> kotlin.math.sqrt(returnSpeed / 43.0)
        else -> stats.walkSpeed
    }

    internal fun animationSpeed(action: BearAction, returning: Boolean, stats: EnemyStats): Float = when (action) {
        BearAction.WALK -> ((if (returning) returnSpeed else 43.0 * stats.walkSpeed * stats.walkSpeed) / 0.67).coerceIn(0.5, 2.2)
        BearAction.RUN -> (43.0 * stats.runSpeed * stats.runSpeed / 3.72).coerceIn(0.5, 2.5)
        BearAction.CHARGE_LOOP -> (chargeSpeed / 4.63).coerceIn(0.5, 2.5)
        else -> 1.0
    }.toFloat()

    companion object {
        const val HARD_CAP = 3

        fun read(yaml: YamlConfiguration, warn: (String) -> Unit): BearTuning {
            val d = BearTuning()
            val section = yaml.getConfigurationSection("winter-bear")
            if (section == null) {
                if (yaml.contains("winter-bear")) warn("winter-bear の設定形式が不正です。標準値を使います")
                return d
            }
            val unused = section.getKeys(false).toMutableSet()
            fun invalid(key: String) = warn("winter-bear.$key の値が不正なため無視しました")
            fun number(key: String, default: Double, min: Double = 0.1, max: Double = 128.0, integer: Boolean = false): Double {
                unused.remove(key)
                val raw = section.get(key) ?: return default
                val n = (raw as? Number)?.toDouble()
                if (n != null && n in min..max && (!integer || n % 1.0 == 0.0)) return n
                invalid(key)
                return default
            }
            fun ticks(key: String, default: Long, min: Int = 1, max: Int = 3600) =
                number(key, default.toDouble(), min.toDouble(), max.toDouble(), true).toLong()
            fun range(prefix: String, min: Double, max: Double): Pair<Double, Double> {
                val low = number("$prefix-min", min)
                val high = number("$prefix-max", max)
                if (low <= high) return low to high
                invalid("$prefix-min / $prefix-max")
                return min to max
            }
            val charge = range("charge", d.chargeMin, d.chargeMax)
            val spawn = range("spawn", d.spawnMin, d.spawnMax)
            unused.remove("stages")
            val stages = when (val raw = section.get("stages")) {
                null -> d.stages
                is List<*> -> raw.mapNotNull { value ->
                    SeasonStage.entries.find { it.isNight && it.name == (value as? String)?.trim()?.uppercase() }
                        .also { if (it == null) invalid("stages ($value)") }
                }.toSet()
                else -> {
                    invalid("stages")
                    d.stages
                }
            }
            return BearTuning(
                bothDamage = number("both-damage", d.bothDamage),
                chargeDamage = number("charge-damage", d.chargeDamage),
                returnSpeed = number("return-speed", d.returnSpeed, max = 12.0),
                chargeSpeed = number("charge-speed", d.chargeSpeed, max = 12.0),
                roamRadius = number("roam-radius", d.roamRadius),
                noticeRange = number("notice-range", d.noticeRange),
                swipeRange = number("swipe-range", d.swipeRange),
                bothRange = number("both-range", d.bothRange),
                chargeMin = charge.first,
                chargeMax = charge.second,
                chargeRadius = number("charge-radius", d.chargeRadius),
                chargeTicks = ticks("charge-ticks", d.chargeTicks),
                chargeCooldown = ticks("charge-cooldown-ticks", d.chargeCooldown),
                hurtCooldownTicks = ticks("hurt-cooldown-ticks", d.hurtCooldownTicks, 0, 600),
                leashRange = number("leash-range", d.leashRange),
                leashTicks = ticks("leash-ticks", d.leashTicks),
                maxConcurrent = ticks("max-concurrent", d.maxConcurrent.toLong(), 0, HARD_CAP).toInt(),
                firstSeconds = ticks("first-seconds", d.firstSeconds, 20),
                checkSeconds = ticks("check-seconds", d.checkSeconds),
                respawnSeconds = ticks("respawn-seconds", d.respawnSeconds, 0),
                spawnMin = spawn.first,
                spawnMax = spawn.second,
                stages = stages
            ).also { unused.forEach { warn("不明な設定 winter-bear.$it を無視しました") } }
        }
    }
}
