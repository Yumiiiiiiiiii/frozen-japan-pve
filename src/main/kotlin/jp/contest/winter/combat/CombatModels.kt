package jp.contest.winter.combat

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.BoundingBox3i
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.PlayerScalingConfig
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.world.HearthRegion
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import kotlin.math.sqrt

/**
 * 戦闘・武器・湧き・バランス調整定数（調整はこの1箇所で行う）。
 */
object CombatBalance {
    // ---- お餅ランチャー ----
    const val MOCHI_COOLDOWN_MILLIS: Long = 700L
    const val MOCHI_COOLDOWN_TICKS: Int = 14
    const val MOCHI_PROJECTILE_SPEED: Double = 1.65
    const val MOCHI_DAMAGE_NORMAL: Double = 5.0
    const val MOCHI_DAMAGE_BOSS: Double = 6.0
    const val ROASTED_MOCHI_DAMAGE_NORMAL: Double = 8.0
    const val ROASTED_MOCHI_DAMAGE_BOSS: Double = 12.0
    const val ZUNDA_MOCHI_DIRECT_DAMAGE_NORMAL: Double = 3.0
    const val ZUNDA_MOCHI_DIRECT_DAMAGE_BOSS: Double = 4.0
    const val ZUNDA_ZONE_RADIUS: Double = 3.8
    const val ZUNDA_ZONE_MAX_Y_DIFF: Double = 2.0
    const val ZUNDA_ZONE_DURATION_TICKS: Long = 140L
    const val ZUNDA_ZONE_MAX_CONCURRENT: Int = 6
    const val ZUNDA_ZONE_DOT_DAMAGE_NORMAL: Double = 2.0
    const val ZUNDA_ZONE_DOT_DAMAGE_BOSS: Double = 1.8
    const val ZUNDA_EXIT_GRACE_TICKS: Long = 20L
    const val DRY_FIRE_MESSAGE_COOLDOWN_MILLIS: Long = 1_200L

    // ---- 豆まきマシンガン（節分・鬼特効高速連射） ----
    const val BEAN_FIRE_INTERVAL_TICKS: Long = 2L
    const val BEAN_BURST_EXTENSION_TICKS: Long = 6L
    const val BEAN_SPREAD_DEGREES: Double = 2.5
    const val BEAN_PROJECTILE_SPEED: Double = 2.35
    const val BEAN_PROJECTILE_MAX_LIFETIME_TICKS: Int = 30
    const val BEAN_BASE_DAMAGE: Double = 1.8
    const val BEAN_ONI_MULTIPLIER: Double = 1.5
    const val BEAN_HIT_NO_DAMAGE_TICKS: Int = 2
    const val BEAN_DRY_FIRE_MESSAGE_COOLDOWN_MILLIS: Long = 1_200L

    // ---- AI 共有スケジューラ ----
    const val AI_TICK_INTERVAL: Long = 10L

    // ---- 吹雪の野盗（BANDIT） ----
    const val BANDIT_MELEE_COOLDOWN_TICKS: Long = 4L
    const val BANDIT_BLOCK_HITS_TO_BREAK: Int = 2

    // ---- 雪鬼の子分（ONI_MINION） ----
    const val ONI_MINION_BLOCK_HITS_TO_BREAK: Int = 2

    // ---- 雪鬼（SNOW_ONI: 第3節ボス） ----
    const val SNOW_ONI_SWEEP_PLAYER_DAMAGE: Double = 14.5
    const val SNOW_ONI_STOMP_PLAYER_DAMAGE: Double = 11.0
    const val SNOW_ONI_SWEEP_HEARTH_DAMAGE: Double = 24.0
    const val SNOW_ONI_STOMP_HEARTH_DAMAGE: Double = 20.0
    const val SNOW_ONI_MELEE_COOLDOWN_TICKS: Long = 6L
    const val SNOW_ONI_MODEL_SCALE_DEFAULT: Double = 1.5
    const val SNOW_ONI_ENTITY_SCALE_OVERRIDE_DEFAULT: Double = 5.1
    const val SNOW_ONI_STEP_HEIGHT: Double = 2.2
    const val SNOW_ONI_PLAYER_MELEE_RANGE: Double = 8.2
    const val SNOW_ONI_HEARTH_MELEE_RANGE: Double = 6.2
    const val SNOW_ONI_REACH_LEFT_RIGHT: Double = 6.8
    const val SNOW_ONI_REACH_SWEEP: Double = 9.0
    const val SNOW_ONI_REACH_STOMP: Double = 7.2
    const val SNOW_ONI_REACH_OBSTACLE_HIT: Double = 7.5
    const val SNOW_ONI_BOULDER_INITIAL_COOLDOWN_TICKS: Long = 30L
    const val SNOW_ONI_BOULDER_COOLDOWN_TICKS: Long = 55L
    const val SNOW_ONI_QUICK_THROW_WINDUP_TICKS: Long = 12L
    const val SNOW_ONI_BOULDER_SPEED: Double = 2.35
    const val SNOW_ONI_BOULDER_HEARTH_DAMAGE: Double = 16.0
    const val SNOW_ONI_BOULDER_PLAYER_DAMAGE: Double = 11.0
    const val SNOW_ONI_BOULDER_BODY_TEMP_DROP: Double = 26.0
    const val SNOW_ONI_BOULDER_SPLASH_RADIUS: Double = 3.4
    const val SNOW_ONI_BOULDER_HEARTH_HIT_RADIUS: Double = 4.0
    const val SNOW_ONI_SUMMON_INITIAL_COOLDOWN_TICKS: Long = 100L
    const val SNOW_ONI_SUMMON_COOLDOWN_TICKS: Long = 150L
    const val SNOW_ONI_CRUSH_INTERVAL_TICKS: Long = 6L
    const val SNOW_ONI_CRUSH_FORWARD_REACH: Double = 0.95
    const val SNOW_ONI_CRUSH_WIDTH_MARGIN: Double = 0.65
    const val SNOW_ONI_CRUSH_MAX_BLOCKS_PER_STEP: Int = 10
    const val SNOW_ONI_CRUSH_STALL_TICKS: Long = 10L
    const val SNOW_ONI_MAX_STEP_CLIMB_BLOCKS: Int = 2
    const val SNOW_ONI_JUMP_INITIAL_COOLDOWN_TICKS: Long = 30L
    const val SNOW_ONI_JUMP_COOLDOWN_TICKS: Long = 80L
    const val SNOW_ONI_ASSAULT_JUMP_COOLDOWN_TICKS: Long = 150L
    const val SNOW_ONI_JUMP_WINDUP_TICKS: Long = 8L
    const val SNOW_ONI_JUMP_MAX_HEIGHT_BLOCKS: Int = 6
    const val SNOW_ONI_JUMP_MIN_TARGET_DISTANCE: Double = 5.5
    const val SNOW_ONI_JUMP_MAX_TARGET_DISTANCE: Double = 28.0
    const val SNOW_ONI_JUMP_LAND_DAMAGE: Double = 11.0
    const val SNOW_ONI_JUMP_LAND_RADIUS: Double = 5.5

    // ---- 開口予備動作・餅詰まりクリティカル・大技キャンセル ----
    const val BANDIT_MOUTH_OPEN_INITIAL_MIN_TICKS: Long = 260L
    const val BANDIT_MOUTH_OPEN_INITIAL_MAX_TICKS: Long = 520L
    const val BANDIT_MOUTH_OPEN_INTERVAL_MIN_TICKS: Long = 420L
    const val BANDIT_MOUTH_OPEN_INTERVAL_MAX_TICKS: Long = 600L
    const val BANDIT_MOUTH_OPEN_DURATION_TICKS: Long = 30L
    const val BANDIT_STUFFED_STUN_TICKS: Long = 80L
    const val BANDIT_STUFFED_BONUS_DAMAGE: Double = 10.0
    const val SNOW_ONI_MOUTH_OPEN_INITIAL_TICKS: Long = 180L
    const val SNOW_ONI_MOUTH_OPEN_INTERVAL_MIN_TICKS: Long = 320L
    const val SNOW_ONI_MOUTH_OPEN_INTERVAL_MAX_TICKS: Long = 420L
    const val SNOW_ONI_WINDUP_DURATION_TICKS: Long = 40L
    const val SNOW_ONI_CANCEL_STUN_TICKS: Long = 50L
    const val SNOW_ONI_CANCEL_BONUS_DAMAGE: Double = 16.0
    const val FORCE_OPEN_DURATION_TICKS: Long = 100L
    const val HEAD_HIT_HEIGHT_RATIO: Double = 0.58
    const val FRONT_HIT_DOT_THRESHOLD: Double = 0.15

    // ---- 飛び道具識別PDC値 ----
    const val PROJECTILE_MOCHI: String = "mochi_shot"
    const val PROJECTILE_BEAN: String = "bean_shot"
    const val PROJECTILE_ONI_BOULDER: String = "oni_snow_boulder"
    val KEY_MOCHI_SHOOTER_TYPE: NamespacedKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_mochi_shooter_type")
    val KEY_MOCHI_AMMO_TYPE: NamespacedKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_mochi_ammo_type")
    val KEY_INTENTIONAL_BURN_UNTIL: NamespacedKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_intentional_burn_until")
    /** 抽選済みの個体種。実行状態を作り直すときに同じモデルへ戻す。 */
    val KEY_ENEMY_MODEL: NamespacedKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_enemy_model")
}

internal class SnowOniBreakBudget(configuredLimit: Int) {
    var remaining: Int = configuredLimit.coerceIn(1, CombatBalance.SNOW_ONI_CRUSH_MAX_BLOCKS_PER_STEP)
        private set

    fun reserve(blocks: Int): Boolean {
        if (blocks > remaining) return false
        remaining -= blocks
        return true
    }
}

/**
 * `config/combat.yml` から読み込む敵戦闘バランス調整パラメータ。
 */
data class CombatTuning(
    val banditMeleeCooldownTicks: Long = CombatBalance.BANDIT_MELEE_COOLDOWN_TICKS,
    val banditBlockHitsToBreak: Int = CombatBalance.BANDIT_BLOCK_HITS_TO_BREAK,
    val banditMouthOpenIntervalMinTicks: Long = CombatBalance.BANDIT_MOUTH_OPEN_INTERVAL_MIN_TICKS,
    val banditMouthOpenIntervalMaxTicks: Long = CombatBalance.BANDIT_MOUTH_OPEN_INTERVAL_MAX_TICKS,
    val banditMouthOpenDurationTicks: Long = CombatBalance.BANDIT_MOUTH_OPEN_DURATION_TICKS,
    val oniMinionBlockHitsToBreak: Int = CombatBalance.ONI_MINION_BLOCK_HITS_TO_BREAK,
    val snowOniStepHeight: Double = CombatBalance.SNOW_ONI_STEP_HEIGHT,
    val snowOniMeleeCooldownTicks: Long = CombatBalance.SNOW_ONI_MELEE_COOLDOWN_TICKS,
    val snowOniAttackDamageSweep: Double = CombatBalance.SNOW_ONI_SWEEP_PLAYER_DAMAGE,
    val snowOniAttackDamageStomp: Double = CombatBalance.SNOW_ONI_STOMP_PLAYER_DAMAGE,
    val snowOniHearthDamageSweep: Double = CombatBalance.SNOW_ONI_SWEEP_HEARTH_DAMAGE,
    val snowOniHearthDamageStomp: Double = CombatBalance.SNOW_ONI_STOMP_HEARTH_DAMAGE,
    val snowOniPlayerMeleeRange: Double = CombatBalance.SNOW_ONI_PLAYER_MELEE_RANGE,
    val snowOniHearthMeleeRange: Double = CombatBalance.SNOW_ONI_HEARTH_MELEE_RANGE,
    val snowOniReachLeftRight: Double = CombatBalance.SNOW_ONI_REACH_LEFT_RIGHT,
    val snowOniReachSweep: Double = CombatBalance.SNOW_ONI_REACH_SWEEP,
    val snowOniReachStomp: Double = CombatBalance.SNOW_ONI_REACH_STOMP,
    val snowOniReachObstacleHit: Double = CombatBalance.SNOW_ONI_REACH_OBSTACLE_HIT,
    val snowOniBoulderCooldownTicks: Long = CombatBalance.SNOW_ONI_BOULDER_COOLDOWN_TICKS,
    val snowOniBoulderWindupTicks: Long = CombatBalance.SNOW_ONI_QUICK_THROW_WINDUP_TICKS,
    val snowOniBoulderSpeed: Double = CombatBalance.SNOW_ONI_BOULDER_SPEED,
    val snowOniBoulderPlayerDamage: Double = CombatBalance.SNOW_ONI_BOULDER_PLAYER_DAMAGE,
    val snowOniBoulderHearthDamage: Double = CombatBalance.SNOW_ONI_BOULDER_HEARTH_DAMAGE,
    val snowOniBoulderBodyTempDrop: Double = CombatBalance.SNOW_ONI_BOULDER_BODY_TEMP_DROP,
    val snowOniBoulderSplashRadius: Double = CombatBalance.SNOW_ONI_BOULDER_SPLASH_RADIUS,
    val snowOniBoulderHearthHitRadius: Double = CombatBalance.SNOW_ONI_BOULDER_HEARTH_HIT_RADIUS,
    val snowOniSummonCooldownTicks: Long = CombatBalance.SNOW_ONI_SUMMON_COOLDOWN_TICKS,
    val snowOniMouthOpenIntervalMinTicks: Long = CombatBalance.SNOW_ONI_MOUTH_OPEN_INTERVAL_MIN_TICKS,
    val snowOniMouthOpenIntervalMaxTicks: Long = CombatBalance.SNOW_ONI_MOUTH_OPEN_INTERVAL_MAX_TICKS,
    val snowOniMouthOpenDurationTicks: Long = CombatBalance.SNOW_ONI_WINDUP_DURATION_TICKS,
    val snowOniCrushIntervalTicks: Long = CombatBalance.SNOW_ONI_CRUSH_INTERVAL_TICKS,
    val snowOniCrushForwardReach: Double = CombatBalance.SNOW_ONI_CRUSH_FORWARD_REACH,
    val snowOniCrushWidthMargin: Double = CombatBalance.SNOW_ONI_CRUSH_WIDTH_MARGIN,
    val snowOniCrushMaxBlocksPerStep: Int = CombatBalance.SNOW_ONI_CRUSH_MAX_BLOCKS_PER_STEP,
    val snowOniCrushStallTicks: Long = CombatBalance.SNOW_ONI_CRUSH_STALL_TICKS,
    val snowOniMaxStepClimbBlocks: Int = CombatBalance.SNOW_ONI_MAX_STEP_CLIMB_BLOCKS,
    val snowOniJumpCooldownTicks: Long = CombatBalance.SNOW_ONI_JUMP_COOLDOWN_TICKS,
    val snowOniAssaultJumpCooldownTicks: Long = CombatBalance.SNOW_ONI_ASSAULT_JUMP_COOLDOWN_TICKS,
    val snowOniJumpWindupTicks: Long = CombatBalance.SNOW_ONI_JUMP_WINDUP_TICKS,
    val snowOniJumpMaxHeightBlocks: Int = CombatBalance.SNOW_ONI_JUMP_MAX_HEIGHT_BLOCKS,
    val snowOniJumpMinTargetDistance: Double = CombatBalance.SNOW_ONI_JUMP_MIN_TARGET_DISTANCE,
    val snowOniJumpMaxTargetDistance: Double = CombatBalance.SNOW_ONI_JUMP_MAX_TARGET_DISTANCE,
    val snowOniJumpLandDamage: Double = CombatBalance.SNOW_ONI_JUMP_LAND_DAMAGE,
    val snowOniJumpLandRadius: Double = CombatBalance.SNOW_ONI_JUMP_LAND_RADIUS,
    val bear: BearTuning = BearTuning()
) {
    companion object {
        const val RESOURCE_PATH = "config/combat.yml"
        val DEFAULT = CombatTuning()

        fun load(plugin: JavaPlugin): CombatTuning {
            val file = File(plugin.dataFolder, RESOURCE_PATH)
            if (!file.exists()) {
                file.parentFile?.mkdirs()
                if (plugin.getResource(RESOURCE_PATH) != null) {
                    plugin.saveResource(RESOURCE_PATH, false)
                }
            }
            val yaml = if (file.exists()) {
                file.reader(StandardCharsets.UTF_8).use(YamlConfiguration::loadConfiguration)
            } else {
                val stream = plugin.getResource(RESOURCE_PATH) ?: return DEFAULT
                InputStreamReader(stream, StandardCharsets.UTF_8).use(YamlConfiguration::loadConfiguration)
            }
            return fromYaml(yaml, plugin.logger::warning)
        }

        fun fromYaml(yaml: YamlConfiguration, warn: (String) -> Unit = {}): CombatTuning {
            val d = DEFAULT
            val b = yaml.getConfigurationSection("bandit")
            val m = yaml.getConfigurationSection("oni-minion")
            val s = yaml.getConfigurationSection("snow-oni")
            val bMin = (b?.getLong("mouth-open-interval-min-ticks", d.banditMouthOpenIntervalMinTicks)
                ?: d.banditMouthOpenIntervalMinTicks).coerceAtLeast(20L)
            val bMax = (b?.getLong("mouth-open-interval-max-ticks", d.banditMouthOpenIntervalMaxTicks)
                ?: d.banditMouthOpenIntervalMaxTicks).coerceAtLeast(bMin)
            val sMin = (s?.getLong("mouth-open-interval-min-ticks", d.snowOniMouthOpenIntervalMinTicks)
                ?: d.snowOniMouthOpenIntervalMinTicks).coerceAtLeast(20L)
            val sMax = (s?.getLong("mouth-open-interval-max-ticks", d.snowOniMouthOpenIntervalMaxTicks)
                ?: d.snowOniMouthOpenIntervalMaxTicks).coerceAtLeast(sMin)

            return CombatTuning(
                bear = BearTuning.read(yaml, warn),
                banditMeleeCooldownTicks = (b?.getLong("melee-cooldown-ticks", d.banditMeleeCooldownTicks)
                    ?: d.banditMeleeCooldownTicks).coerceAtLeast(0L),
                banditBlockHitsToBreak = (b?.getInt("block-hits-to-break", d.banditBlockHitsToBreak)
                    ?: d.banditBlockHitsToBreak).coerceAtLeast(1),
                banditMouthOpenIntervalMinTicks = bMin,
                banditMouthOpenIntervalMaxTicks = bMax,
                banditMouthOpenDurationTicks = (b?.getLong("mouth-open-duration-ticks", d.banditMouthOpenDurationTicks)
                    ?: d.banditMouthOpenDurationTicks).coerceAtLeast(10L),
                oniMinionBlockHitsToBreak = (m?.getInt("block-hits-to-break", d.oniMinionBlockHitsToBreak)
                    ?: d.oniMinionBlockHitsToBreak).coerceAtLeast(1),
                snowOniStepHeight = (s?.getDouble("step-height", d.snowOniStepHeight)
                    ?: d.snowOniStepHeight).coerceAtLeast(0.6),
                snowOniMeleeCooldownTicks = (s?.getLong("melee-cooldown-ticks", d.snowOniMeleeCooldownTicks)
                    ?: d.snowOniMeleeCooldownTicks).coerceAtLeast(0L),
                snowOniAttackDamageSweep = s?.getDouble("attack-damage-sweep", d.snowOniAttackDamageSweep)
                    ?: d.snowOniAttackDamageSweep,
                snowOniAttackDamageStomp = s?.getDouble("attack-damage-stomp", d.snowOniAttackDamageStomp)
                    ?: d.snowOniAttackDamageStomp,
                snowOniHearthDamageSweep = s?.getDouble("hearth-damage-sweep", d.snowOniHearthDamageSweep)
                    ?: d.snowOniHearthDamageSweep,
                snowOniHearthDamageStomp = s?.getDouble("hearth-damage-stomp", d.snowOniHearthDamageStomp)
                    ?: d.snowOniHearthDamageStomp,
                snowOniPlayerMeleeRange = s?.getDouble("player-melee-range", d.snowOniPlayerMeleeRange)
                    ?: d.snowOniPlayerMeleeRange,
                snowOniHearthMeleeRange = s?.getDouble("hearth-melee-range", d.snowOniHearthMeleeRange)
                    ?: d.snowOniHearthMeleeRange,
                snowOniReachLeftRight = s?.getDouble("reach-left-right", d.snowOniReachLeftRight) ?: d.snowOniReachLeftRight,
                snowOniReachSweep = s?.getDouble("reach-sweep", d.snowOniReachSweep) ?: d.snowOniReachSweep,
                snowOniReachStomp = s?.getDouble("reach-stomp", d.snowOniReachStomp) ?: d.snowOniReachStomp,
                snowOniReachObstacleHit = s?.getDouble("reach-obstacle-hit", d.snowOniReachObstacleHit)
                    ?: d.snowOniReachObstacleHit,
                snowOniBoulderCooldownTicks = (s?.getLong("boulder-cooldown-ticks", d.snowOniBoulderCooldownTicks)
                    ?: d.snowOniBoulderCooldownTicks).coerceAtLeast(10L),
                snowOniBoulderWindupTicks = (s?.getLong("boulder-windup-ticks", d.snowOniBoulderWindupTicks)
                    ?: d.snowOniBoulderWindupTicks).coerceAtLeast(2L),
                snowOniBoulderSpeed = (s?.getDouble("boulder-speed", d.snowOniBoulderSpeed)
                    ?: d.snowOniBoulderSpeed).coerceAtLeast(0.5),
                snowOniBoulderPlayerDamage = s?.getDouble("boulder-player-damage", d.snowOniBoulderPlayerDamage)
                    ?: d.snowOniBoulderPlayerDamage,
                snowOniBoulderHearthDamage = s?.getDouble("boulder-hearth-damage", d.snowOniBoulderHearthDamage)
                    ?: d.snowOniBoulderHearthDamage,
                snowOniBoulderBodyTempDrop = s?.getDouble("boulder-body-temp-drop", d.snowOniBoulderBodyTempDrop)
                    ?: d.snowOniBoulderBodyTempDrop,
                snowOniBoulderSplashRadius = (s?.getDouble("boulder-splash-radius", d.snowOniBoulderSplashRadius)
                    ?: d.snowOniBoulderSplashRadius).coerceAtLeast(1.0),
                snowOniBoulderHearthHitRadius = (s?.getDouble("boulder-hearth-hit-radius", d.snowOniBoulderHearthHitRadius)
                    ?: d.snowOniBoulderHearthHitRadius).coerceAtLeast(1.0),
                snowOniSummonCooldownTicks = (s?.getLong("summon-cooldown-ticks", d.snowOniSummonCooldownTicks)
                    ?: d.snowOniSummonCooldownTicks).coerceAtLeast(20L),
                snowOniMouthOpenIntervalMinTicks = sMin,
                snowOniMouthOpenIntervalMaxTicks = sMax,
                snowOniMouthOpenDurationTicks = (s?.getLong("mouth-open-duration-ticks", d.snowOniMouthOpenDurationTicks)
                    ?: d.snowOniMouthOpenDurationTicks).coerceAtLeast(10L),
                snowOniCrushIntervalTicks = (s?.getLong("crush-interval-ticks", d.snowOniCrushIntervalTicks)
                    ?: d.snowOniCrushIntervalTicks).coerceIn(4L, 6L),
                snowOniCrushForwardReach = (s?.getDouble("crush-forward-reach", d.snowOniCrushForwardReach)
                    ?: d.snowOniCrushForwardReach).coerceAtLeast(0.5),
                snowOniCrushWidthMargin = (s?.getDouble("crush-width-margin", d.snowOniCrushWidthMargin)
                    ?: d.snowOniCrushWidthMargin).coerceAtLeast(0.0),
                snowOniCrushMaxBlocksPerStep = (s?.getInt("crush-max-blocks-per-step", d.snowOniCrushMaxBlocksPerStep)
                    ?: d.snowOniCrushMaxBlocksPerStep).coerceAtLeast(1),
                snowOniCrushStallTicks = (s?.getLong("crush-stall-ticks", d.snowOniCrushStallTicks)
                    ?: d.snowOniCrushStallTicks).coerceAtLeast(2L),
                snowOniMaxStepClimbBlocks = (s?.getInt("max-step-climb-blocks", d.snowOniMaxStepClimbBlocks)
                    ?: d.snowOniMaxStepClimbBlocks).coerceIn(0, 3),
                snowOniJumpCooldownTicks = (s?.getLong("jump-cooldown-ticks", d.snowOniJumpCooldownTicks)
                    ?: d.snowOniJumpCooldownTicks).coerceAtLeast(20L),
                snowOniAssaultJumpCooldownTicks = (s?.getLong("assault-jump-cooldown-ticks", d.snowOniAssaultJumpCooldownTicks)
                    ?: d.snowOniAssaultJumpCooldownTicks).coerceAtLeast(40L),
                snowOniJumpWindupTicks = (s?.getLong("jump-windup-ticks", d.snowOniJumpWindupTicks)
                    ?: d.snowOniJumpWindupTicks).coerceAtLeast(2L),
                snowOniJumpMaxHeightBlocks = (s?.getInt("jump-max-height-blocks", d.snowOniJumpMaxHeightBlocks)
                    ?: d.snowOniJumpMaxHeightBlocks).coerceIn(2, 10),
                snowOniJumpMinTargetDistance = (s?.getDouble("jump-min-target-distance", d.snowOniJumpMinTargetDistance)
                    ?: d.snowOniJumpMinTargetDistance).coerceAtLeast(2.0),
                snowOniJumpMaxTargetDistance = (s?.getDouble("jump-max-target-distance", d.snowOniJumpMaxTargetDistance)
                    ?: d.snowOniJumpMaxTargetDistance).coerceAtLeast(8.0),
                snowOniJumpLandDamage = s?.getDouble("jump-land-damage", d.snowOniJumpLandDamage) ?: d.snowOniJumpLandDamage,
                snowOniJumpLandRadius = (s?.getDouble("jump-land-radius", d.snowOniJumpLandRadius)
                    ?: d.snowOniJumpLandRadius).coerceAtLeast(1.5)
            )
        }
    }
}

/**
 * 敵によるブロック破壊の保護例外・領域判定・ロールバック記録順序保証（純粋ロジック）。
 */
object EnemyBlockBreakRules {
    private val unbreakableMaterials: Set<Material> = setOf(
        Material.BEDROCK,
        Material.BARRIER,
        Material.WATER,
        Material.LAVA,
        Material.BUBBLE_COLUMN,
        Material.FIRE,
        Material.SOUL_FIRE,
        Material.LIGHT,
        Material.STRUCTURE_VOID,
        Material.STRUCTURE_BLOCK,
        Material.JIGSAW,
        Material.COMMAND_BLOCK,
        Material.REPEATING_COMMAND_BLOCK,
        Material.CHAIN_COMMAND_BLOCK,
        Material.END_PORTAL,
        Material.END_PORTAL_FRAME,
        Material.END_GATEWAY,
        Material.NETHER_PORTAL,
        Material.REINFORCED_DEEPSLATE,
        Material.MOVING_PISTON
    )

    private val passableObstacles: Set<Material> = setOf(
        Material.COBWEB,
        Material.POWDER_SNOW,
        Material.SWEET_BERRY_BUSH
    )

    private val airMaterials: Set<Material> = setOf(
        Material.AIR,
        Material.CAVE_AIR,
        Material.VOID_AIR
    )

    fun isUnbreakableMaterial(material: Material): Boolean =
        material in airMaterials || material in unbreakableMaterials

    fun isProtectedStationFoundation(pos: BlockPos, stationAnchors: Iterable<AnchorPoint>): Boolean =
        stationAnchors.any { anchor ->
            val base = anchor.toBlockPos()
            pos.x == base.x && pos.z == base.z && pos.y in (base.y - 1)..base.y
        }

    private val exactSurfaceCovers: Set<Material> = setOf(
        Material.SNOW,
        Material.MOSS_CARPET,
        Material.SHORT_GRASS,
        Material.TALL_GRASS,
        Material.FERN,
        Material.LARGE_FERN,
        Material.DEAD_BUSH,
        Material.PINK_PETALS,
        Material.LEAF_LITTER,
        Material.WILDFLOWERS,
        Material.BUSH,
        Material.FIREFLY_BUSH,
        Material.SHORT_DRY_GRASS,
        Material.TALL_DRY_GRASS,
        Material.BROWN_MUSHROOM,
        Material.RED_MUSHROOM,
        Material.CRIMSON_FUNGUS,
        Material.WARPED_FUNGUS,
        Material.CRIMSON_ROOTS,
        Material.WARPED_ROOTS,
        Material.NETHER_SPROUTS,
        Material.TORCH,
        Material.SOUL_TORCH,
        Material.REDSTONE_TORCH,
        Material.REDSTONE_WIRE,
        Material.REPEATER,
        Material.COMPARATOR,
        Material.LEVER,
        Material.FLOWER_POT,
        Material.SWEET_BERRY_BUSH,
        Material.RAIL,
        Material.POWERED_RAIL,
        Material.DETECTOR_RAIL,
        Material.ACTIVATOR_RAIL
    )

    /**
     * 下のブロックが空気になると本来崩落・脱落する接地依存ブロック（積雪・カーペット・草花・松明・レール等）。
     * `RegistryAccess` 非依存の Enum / 名前判定のみで実装する。
     */
    fun isDependentSurfaceCover(material: Material): Boolean {
        if (material in exactSurfaceCovers) return true
        val n = material.name
        if (n.endsWith("_CARPET")) return true
        if (n.endsWith("_PRESSURE_PLATE")) return true
        if (n.endsWith("_SAPLING")) return true
        if (n.endsWith("_TULIP") || n.endsWith("_ORCHID") || n.endsWith("_DAISY")) return true
        if (n.endsWith("_CANDLE")) return true
        if (n.startsWith("POTTED_")) return true
        if (n.endsWith("_SIGN") && !n.contains("_WALL_") && !n.contains("_HANGING_")) return true
        if (n.endsWith("_BANNER") && !n.contains("_WALL_")) return true
        return false
    }

    /**
     * 上のブロックが空気になると浮遊する垂れ下がり装飾（つらら・吊り看板・吊りランタン等）。
     */
    fun isHangingUnderCover(material: Material, isHangingLantern: Boolean = false): Boolean {
        if (material == Material.POINTED_DRIPSTONE || material == Material.VINE) return true
        if (material.name.endsWith("_HANGING_SIGN")) return true
        return isHangingLantern && (material == Material.LANTERN || material == Material.SOUL_LANTERN)
    }

    fun canEnemyBreakBlock(
        enemyType: EnemyType,
        pos: BlockPos,
        material: Material,
        isPassable: Boolean,
        enemyFeetY: Int,
        hearthRegion: HearthRegion,
        protectedStationAnchors: Iterable<AnchorPoint>,
        baseTownZone: BoundingBox3i?,
        isPreRegisteredBarricade: Boolean = false
    ): Boolean {
        if (enemyType == EnemyType.WINTER_BEAR) return false
        if (isPassable && material !in passableObstacles) return false
        if (isUnbreakableMaterial(material)) return false
        if (pos.y < enemyFeetY) return false
        if (hearthRegion.containsBlock(pos.x, pos.y, pos.z)) return false
        if (isProtectedStationFoundation(pos, protectedStationAnchors)) return false
        if (enemyType == EnemyType.SNOW_ONI) return true
        return baseTownZone?.contains(pos.x, pos.y, pos.z) == true || isPreRegisteredBarricade
    }

    /**
     * 保護判定を通過したときのみ、必ず `recordBeforeChange()` → `replaceWithAir()` の順で実行する。
     */
    fun tryBreakBlockWithRollback(
        enemyType: EnemyType,
        pos: BlockPos,
        material: Material,
        isPassable: Boolean,
        enemyFeetY: Int,
        hearthRegion: HearthRegion,
        protectedStationAnchors: Iterable<AnchorPoint>,
        baseTownZone: BoundingBox3i?,
        isPreRegisteredBarricade: Boolean = false,
        recordBeforeChange: () -> Unit,
        replaceWithAir: () -> Unit
    ): Boolean {
        if (!canEnemyBreakBlock(
                enemyType = enemyType,
                pos = pos,
                material = material,
                isPassable = isPassable,
                enemyFeetY = enemyFeetY,
                hearthRegion = hearthRegion,
                protectedStationAnchors = protectedStationAnchors,
                baseTownZone = baseTownZone,
                isPreRegisteredBarricade = isPreRegisteredBarricade
            )
        ) {
            return false
        }
        recordBeforeChange()
        replaceWithAir()
        return true
    }
}

/**
 * お餅弾の射撃主体区分。プレイヤー手動射撃のみ餅詰まりクリティカルを発動可能。
 */
enum class MochiShooterType {
    PLAYER,
    ALLY_TURRET
}

/**
 * お餅ランチャーの弾種区分。
 */
enum class MochiAmmoType(val itemId: ItemId) {
    FRESH(ItemId.FRESH_MOCHI),
    ROASTED(ItemId.ROASTED_MOCHI),
    ZUNDA(ItemId.ZUNDA_MOCHI);

    fun next(): MochiAmmoType = when (this) {
        FRESH -> ROASTED
        ROASTED -> ZUNDA
        ZUNDA -> FRESH
    }
}

/**
 * ずんだ餅弾着弾で展開されるエリアデータ（純粋ロジック）。
 */
data class ZundaZoneData(
    val id: Long,
    val worldName: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val radius: Double = CombatBalance.ZUNDA_ZONE_RADIUS,
    val maxYDiff: Double = CombatBalance.ZUNDA_ZONE_MAX_Y_DIFF,
    var remainingTicks: Long = CombatBalance.ZUNDA_ZONE_DURATION_TICKS,
    val ownerId: java.util.UUID? = null,
    val sessionId: String = ""
) {
    fun contains(targetWorldName: String, tx: Double, ty: Double, tz: Double): Boolean {
        if (targetWorldName != worldName) return false
        if (!tx.isFinite() || !ty.isFinite() || !tz.isFinite()) return false
        if (!x.isFinite() || !y.isFinite() || !z.isFinite() || !radius.isFinite() || radius <= 0.0) return false
        if (kotlin.math.abs(ty - y) > maxYDiff) return false
        val dx = tx - x
        val dz = tz - z
        return (dx * dx + dz * dz) <= radius * radius
    }
}

/**
 * 展開中のずんだエリア上限・寿命・ワールド移行を管理する純粋トラッカー。
 */
class ZundaZoneTracker(
    private val maxConcurrent: Int = CombatBalance.ZUNDA_ZONE_MAX_CONCURRENT
) {
    private var nextId: Long = 1L
    private val zones = ArrayDeque<ZundaZoneData>()

    fun addZone(
        worldName: String,
        x: Double,
        y: Double,
        z: Double,
        radius: Double = CombatBalance.ZUNDA_ZONE_RADIUS,
        maxYDiff: Double = CombatBalance.ZUNDA_ZONE_MAX_Y_DIFF,
        durationTicks: Long = CombatBalance.ZUNDA_ZONE_DURATION_TICKS,
        ownerId: java.util.UUID? = null,
        sessionId: String = ""
    ): Pair<ZundaZoneData, List<ZundaZoneData>> {
        val evicted = mutableListOf<ZundaZoneData>()
        while (maxConcurrent > 0 && zones.size >= maxConcurrent) {
            evicted.add(zones.removeFirst())
        }
        val zone = ZundaZoneData(
            id = nextId++,
            worldName = worldName,
            x = x,
            y = y,
            z = z,
            radius = radius,
            maxYDiff = maxYDiff,
            remainingTicks = durationTicks.coerceAtLeast(1L),
            ownerId = ownerId,
            sessionId = sessionId
        )
        if (maxConcurrent > 0) {
            zones.addLast(zone)
        }
        return zone to evicted
    }

    fun tick(deltaTicks: Long): List<ZundaZoneData> {
        if (zones.isEmpty()) return emptyList()
        val expired = mutableListOf<ZundaZoneData>()
        val iter = zones.iterator()
        while (iter.hasNext()) {
            val z = iter.next()
            z.remainingTicks -= deltaTicks
            if (z.remainingTicks <= 0L) {
                expired.add(z)
                iter.remove()
            }
        }
        return expired
    }

    fun findContainingZone(worldName: String, x: Double, y: Double, z: Double): ZundaZoneData? =
        zones.firstOrNull { it.contains(worldName, x, y, z) }

    fun migrateWorld(newWorldName: String, delta: jp.contest.winter.world.StagePlacement = jp.contest.winter.world.StagePlacement(newWorldName)): List<ZundaZoneData> {
        if (zones.isEmpty()) return emptyList()
        val migrated = zones.map { it.copy(worldName = newWorldName, x = it.x + delta.offsetX, y = it.y + delta.offsetY, z = it.z + delta.offsetZ) }
        zones.clear()
        migrated.forEach { zones.addLast(it) }
        return migrated
    }

    fun clear(): List<ZundaZoneData> {
        val removed = zones.toList()
        zones.clear()
        return removed
    }

    fun activeZones(): List<ZundaZoneData> = zones.toList()
    fun isEmpty(): Boolean = zones.isEmpty()
    val size: Int get() = zones.size
}

/**
 * 雪鬼の大ジャンプ軌道計算結果（純粋ロジック）。
 */
data class BigJumpTrajectory(
    val dirX: Double,
    val dirZ: Double,
    val horizontalSpeed: Double,
    val launchVy: Double
)

/**
 * 雪鬼の段差乗り越え判定・構造バリケード判定・大ジャンプ軌道計算（純粋ロジック）。
 */
object SnowOniMovementLogic {

    /**
     * 自然地形の段差ではなく「壊すべき構造バリケード（柵・扉・ガラス等）」かどうかを判定する。
     */
    fun isStructuralBarrierMaterial(material: Material): Boolean {
        if (material == Material.IRON_BARS || material == Material.COBWEB) return true
        val n = material.name
        return n.endsWith("_FENCE") ||
            n.endsWith("_FENCE_GATE") ||
            n.endsWith("_DOOR") ||
            n.endsWith("_TRAPDOOR") ||
            n.endsWith("_WALL") ||
            n.contains("GLASS") ||
            n.endsWith("_PANE")
    }

    /**
     * 前方1カラム（`columnMaterials[dy]` = `feetY + dy`）を見て、雪鬼が破壊せず歩いて登れる段差高さ（`1..maxStepBlocks`）を返す。
     * 登れない壁・バリケード・すでに通過可能な平坦地は `0` を返す。
     */
    fun computeClimbableStepRise(
        columnMaterials: List<Material>,
        columnPassable: List<Boolean>,
        maxStepBlocks: Int = CombatBalance.SNOW_ONI_MAX_STEP_CLIMB_BLOCKS,
        requiredHeadroom: Int = 3
    ): Int {
        val count = minOf(columnMaterials.size, columnPassable.size)
        if (count == 0 || maxStepBlocks <= 0) return 0

        fun isClear(dy: Int): Boolean {
            if (dy < 0 || dy >= count) return false
            val mat = columnMaterials[dy]
            return columnPassable[dy] ||
                EnemyBlockBreakRules.isDependentSurfaceCover(mat) ||
                mat == Material.AIR || mat == Material.CAVE_AIR || mat == Material.VOID_AIR
        }

        // 足元(dy=0)がすでに通れるなら段差ではない
        if (isClear(0)) return 0

        for (rise in 1..maxStepBlocks) {
            if (rise >= count) break
            // 途中に柵・扉などの構造バリケードが含まれる場合は自然段差として保護しない
            if ((0 until rise).any { isStructuralBarrierMaterial(columnMaterials[it]) }) {
                return 0
            }
            val hasHeadroom = (rise until minOf(count, rise + requiredHeadroom)).all(::isClear)
            if (hasHeadroom) return rise
        }
        return 0
    }

    /**
     * 目標座標・障害物高さから雪鬼の大ジャンプ軌道（方向・水平速度・上昇初速）を算出する。
     */
    fun computeBigJumpTrajectory(
        dx: Double,
        dy: Double,
        dz: Double,
        obstacleRise: Int,
        maxLeapDist: Double = 14.0
    ): BigJumpTrajectory? {
        if (!dx.isFinite() || !dy.isFinite() || !dz.isFinite()) return null
        val horizDist = sqrt(dx * dx + dz * dz)
        if (!horizDist.isFinite() || horizDist < 0.25) return null
        val dirX = dx / horizDist
        val dirZ = dz / horizDist
        val leapDist = horizDist.coerceIn(3.5, maxLeapDist.coerceAtLeast(3.5))
        val desiredPeak = maxOf(dy, obstacleRise.toDouble()).coerceIn(1.5, 6.5) + 1.4
        val launchVy = (0.42 + sqrt(2.0 * 0.085 * desiredPeak) * 0.72).coerceIn(0.92, 1.42)
        val horizSpeed = (leapDist / 18.0).coerceIn(0.34, 0.58)
        return BigJumpTrajectory(dirX, dirZ, horizSpeed, launchVy)
    }
}

/**
 * 敵のアクション状態。
 */
enum class EnemyActionState {
    NORMAL,
    ATTACKING,
    KNOCKBACK,
    BLOWN_AWAY,
    RECOVERING,
    MOUTH_OPEN,
    MOUTH_STUFFED_STUN,
    JUMPING
}

/**
 * 雪鬼の予備動作付き大技種別。
 */
enum class SnowOniWindupSkill {
    BOULDER,
    SUMMON
}

/**
 * お餅ランチャー発射時の弾薬チェック結果。
 */
enum class AmmoCheckResult {
    FIRE_NO_CONSUME,
    FIRE_CONSUME_ONE,
    OUT_OF_AMMO
}

/**
 * 弾種優先度を加味したお餅弾選択結果。
 */
data class MochiAmmoSelection(
    val check: AmmoCheckResult,
    val ammoType: MochiAmmoType?
)

/**
 * ステージ・経過時間・参加人数に応じた湧き制御プラン。
 */
data class StageSpawnPlan(
    val maxConcurrentBandits: Int,
    val maxConcurrentMinions: Int,
    val waveBanditCount: Int,
    val waveMinionCount: Int,
    val waveIntervalTicks: Long,
    val escalationTier: Int
)

/**
 * `/winter combat status` 出力用の戦闘状態スナップショット。
 */
data class CombatStatusSnapshot(
    val activeStage: SeasonStage,
    val spawningActive: Boolean,
    val escalationTier: Int,
    val totalEnemies: Int,
    val banditCount: Int,
    val snowOniCount: Int,
    val minionCount: Int,
    val snowOniHp: Double?,
    val snowOniMaxHp: Double?,
    val activeStretchingMochiCount: Int,
    val bearCount: Int = 0
)

/**
 * 戦闘・武器・スケーリング・同士討ち防止の純粋ロジック（JUnit 5 単体テスト対象）。
 */
object CombatLogic {

    /**
     * セッション内の敵同士（冬熊を含む）かどうかを判定する。
     * 第3節での雪鬼・子分・野盗の実質共闘を保証するため true の場合はタゲ・ダメージを無効化する。
     */
    fun isFriendlyEnemyPair(attackerType: EnemyType?, victimType: EnemyType?): Boolean =
        attackerType != null && victimType != null

    /**
     * セッション敵の自然燃焼（日光など）をキャンセルすべきかを判定する。
     * ブロック由来・エンティティ由来・焼き餅弾による意図的な炎上中は維持する。
     */
    fun shouldCancelEnemyCombust(
        hasSessionId: Boolean,
        isCombustByBlock: Boolean,
        isCombustByEntity: Boolean,
        hasIntentionalBurnFlag: Boolean
    ): Boolean = hasSessionId && !isCombustByBlock && !isCombustByEntity && !hasIntentionalBurnFlag

    /**
     * AI周期でセッション敵の意図しない自然炎上を消火すべきかを判定する。
     */
    fun shouldExtinguishEnemyFire(
        hasSessionId: Boolean,
        currentFireTicks: Int,
        intentionalBurnUntilTick: Long,
        currentTick: Long
    ): Boolean = hasSessionId && currentFireTicks > 0 && currentTick > intentionalBurnUntilTick

    fun computeCooldownRemainingMillis(
        nowMillis: Long,
        lastFiredMillis: Long?,
        cooldownMillis: Long = CombatBalance.MOCHI_COOLDOWN_MILLIS
    ): Long {
        if (lastFiredMillis == null || cooldownMillis <= 0L) return 0L
        val elapsed = (nowMillis - lastFiredMillis).coerceAtLeast(0L)
        return (cooldownMillis - elapsed).coerceAtLeast(0L)
    }

    fun canFireWeapon(
        nowMillis: Long,
        lastFiredMillis: Long?,
        cooldownMillis: Long = CombatBalance.MOCHI_COOLDOWN_MILLIS
    ): Boolean = computeCooldownRemainingMillis(nowMillis, lastFiredMillis, cooldownMillis) <= 0L

    fun decideAmmoCheck(isCreative: Boolean, inventoryAmmoCount: Int): AmmoCheckResult = when {
        isCreative -> AmmoCheckResult.FIRE_NO_CONSUME
        inventoryAmmoCount > 0 -> AmmoCheckResult.FIRE_CONSUME_ONE
        else -> AmmoCheckResult.OUT_OF_AMMO
    }

    fun nextAmmoType(current: MochiAmmoType): MochiAmmoType = current.next()

    fun canTriggerMouthStuffCrit(ammoType: MochiAmmoType): Boolean =
        ammoType != MochiAmmoType.ZUNDA

    /**
     * 優先弾種と所持数から実際に発射するお餅弾を決定する（3弾種対応）。
     */
    fun selectMochiAmmo(
        isCreative: Boolean,
        preferred: MochiAmmoType,
        freshCount: Int,
        roastedCount: Int,
        zundaCount: Int
    ): MochiAmmoSelection {
        if (isCreative) {
            return MochiAmmoSelection(
                check = AmmoCheckResult.FIRE_NO_CONSUME,
                ammoType = preferred
            )
        }
        fun countOf(type: MochiAmmoType): Int = when (type) {
            MochiAmmoType.FRESH -> freshCount
            MochiAmmoType.ROASTED -> roastedCount
            MochiAmmoType.ZUNDA -> zundaCount
        }
        val order = listOf(preferred, preferred.next(), preferred.next().next())
        val chosen = order.firstOrNull { countOf(it) > 0 }
        return if (chosen != null) {
            MochiAmmoSelection(AmmoCheckResult.FIRE_CONSUME_ONE, chosen)
        } else {
            MochiAmmoSelection(AmmoCheckResult.OUT_OF_AMMO, null)
        }
    }

    /**
     * 優先弾種と所持数から実際に発射するお餅弾を決定する（互換2弾種版）。
     */
    fun selectMochiAmmo(
        isCreative: Boolean,
        preferRoasted: Boolean,
        roastedCount: Int,
        freshCount: Int
    ): MochiAmmoSelection = selectMochiAmmo(
        isCreative = isCreative,
        preferred = if (preferRoasted) MochiAmmoType.ROASTED else MochiAmmoType.FRESH,
        freshCount = freshCount,
        roastedCount = roastedCount,
        zundaCount = 0
    )

    internal fun allowsMouthHeightFallback(type: EnemyType, hasMouthBone: Boolean): Boolean =
        type != EnemyType.WINTER_BEAR || !hasMouthBone

    /**
     * 餅詰まりクリティカル（プレイヤー手動射撃・MOUTH_OPEN中・正面・頭部付近）を判定する。
     */
    fun isMouthStuffCritHit(
        isMouthOpen: Boolean,
        shooterType: MochiShooterType,
        hitY: Double,
        entityY: Double,
        entityHeight: Double,
        entityLookX: Double,
        entityLookZ: Double,
        projectileVelX: Double,
        projectileVelZ: Double,
        ammoType: MochiAmmoType = MochiAmmoType.FRESH
    ): Boolean {
        if (!canTriggerMouthStuffCrit(ammoType)) return false
        if (!isMouthOpen) return false
        if (shooterType != MochiShooterType.PLAYER) return false
        if (!hitY.isFinite() || !entityY.isFinite() || !entityHeight.isFinite() || entityHeight <= 0.0) return false
        if (!entityLookX.isFinite() || !entityLookZ.isFinite() || !projectileVelX.isFinite() || !projectileVelZ.isFinite()) {
            return false
        }
        if (hitY < entityY + entityHeight * CombatBalance.HEAD_HIT_HEIGHT_RATIO) return false

        val lookLen = sqrt(entityLookX * entityLookX + entityLookZ * entityLookZ)
        val velLen = sqrt(projectileVelX * projectileVelX + projectileVelZ * projectileVelZ)
        if (!lookLen.isFinite() || !velLen.isFinite() || lookLen < 1.0e-6 || velLen < 1.0e-6) {
            return false
        }

        val lx = entityLookX / lookLen
        val lz = entityLookZ / lookLen
        val vx = projectileVelX / velLen
        val vz = projectileVelZ / velLen
        // 弾の飛来方向が敵の視線と逆向き（正面から飛び込む）であれば内積は負、符号反転して判定する。
        val frontalDot = -(lx * vx + lz * vz)
        return frontalDot >= CombatBalance.FRONT_HIT_DOT_THRESHOLD
    }

    /**
     * BetterModel の口元ボーンワールド座標を使った餅詰まりクリティカル判定。
     * 弾道線分 `(impact - vel) .. (impact + vel)` と口ボーン座標の最短距離が `hitRadius` 以下、
     * かつ正面から飛来している場合に true を返す。
     */
    fun isMouthStuffCritHitAtBone(
        isMouthOpen: Boolean,
        shooterType: MochiShooterType,
        boneX: Double,
        boneY: Double,
        boneZ: Double,
        hitRadius: Double,
        impactX: Double,
        impactY: Double,
        impactZ: Double,
        entityLookX: Double,
        entityLookZ: Double,
        projectileVelX: Double,
        projectileVelY: Double,
        projectileVelZ: Double,
        ammoType: MochiAmmoType = MochiAmmoType.FRESH
    ): Boolean {
        if (!canTriggerMouthStuffCrit(ammoType)) return false
        if (!isMouthOpen) return false
        if (shooterType != MochiShooterType.PLAYER) return false
        if (!boneX.isFinite() || !boneY.isFinite() || !boneZ.isFinite()) return false
        if (!hitRadius.isFinite() || hitRadius <= 0.0) return false
        if (!impactX.isFinite() || !impactY.isFinite() || !impactZ.isFinite()) return false
        if (!entityLookX.isFinite() || !entityLookZ.isFinite()) return false
        if (!projectileVelX.isFinite() || !projectileVelY.isFinite() || !projectileVelZ.isFinite()) return false

        val lookLen = sqrt(entityLookX * entityLookX + entityLookZ * entityLookZ)
        val velHorizLen = sqrt(projectileVelX * projectileVelX + projectileVelZ * projectileVelZ)
        if (!lookLen.isFinite() || !velHorizLen.isFinite() || lookLen < 1.0e-6 || velHorizLen < 1.0e-6) {
            return false
        }
        val frontalDot = -((entityLookX / lookLen) * (projectileVelX / velHorizLen) +
            (entityLookZ / lookLen) * (projectileVelZ / velHorizLen))
        if (frontalDot < CombatBalance.FRONT_HIT_DOT_THRESHOLD) return false

        // 線分 A = impact - 2.5*vel, B = impact + 1.5*vel と点 P = bone の最短距離
        // （雪鬼のように口ボーンがベースエンティティの当たり判定より前方に突き出ているケースも確実に捕捉）
        val ax = impactX - projectileVelX * 2.5
        val ay = impactY - projectileVelY * 2.5
        val az = impactZ - projectileVelZ * 2.5
        val abx = projectileVelX * 4.0
        val aby = projectileVelY * 4.0
        val abz = projectileVelZ * 4.0
        val abLenSq = abx * abx + aby * aby + abz * abz
        val t = if (abLenSq < 1.0e-8) {
            0.5
        } else {
            (((boneX - ax) * abx + (boneY - ay) * aby + (boneZ - az) * abz) / abLenSq).coerceIn(0.0, 1.0)
        }
        val cx = ax + abx * t
        val cy = ay + aby * t
        val cz = az + abz * t
        val dx = boneX - cx
        val dy = boneY - cy
        val dz = boneZ - cz
        return (dx * dx + dy * dy + dz * dz) <= hitRadius * hitRadius
    }

    fun computeStageSpawnPlan(
        stage: SeasonStage,
        playerCount: Int,
        elapsedSeconds: Int,
        raidGraceSeconds: Int,
        scaling: PlayerScalingConfig
    ): StageSpawnPlan {
        val safeElapsed = elapsedSeconds.coerceAtLeast(0)
        return when (stage) {
            SeasonStage.SHIWASU -> StageSpawnPlan(
                maxConcurrentBandits = scaling.scaleEnemyCount(5, playerCount),
                maxConcurrentMinions = 0,
                waveBanditCount = scaling.scaleEnemyCount(3, playerCount),
                waveMinionCount = 0,
                waveIntervalTicks = 90L,
                escalationTier = 0
            )
            SeasonStage.SHOGATSU -> {
                val inGrace = safeElapsed < raidGraceSeconds.coerceAtLeast(0)
                val baseMax = if (inGrace) 6 else 8
                val baseWave = if (inGrace) 3 else 4
                val interval = if (inGrace) {
                    (220L - scaling.extraPlayers(playerCount) * 20L).coerceAtLeast(130L)
                } else {
                    (180L - scaling.extraPlayers(playerCount) * 15L).coerceAtLeast(110L)
                }
                StageSpawnPlan(
                    maxConcurrentBandits = scaling.scaleEnemyCount(baseMax, playerCount),
                    maxConcurrentMinions = 0,
                    waveBanditCount = scaling.scaleEnemyCount(baseWave, playerCount),
                    waveMinionCount = 0,
                    waveIntervalTicks = interval,
                    escalationTier = if (inGrace) 0 else 1
                )
            }
            SeasonStage.SETSUBUN -> {
                val tier = (safeElapsed / 35).coerceIn(0, 4)
                val interval = (210L - tier * 25L).coerceAtLeast(110L)
                StageSpawnPlan(
                    maxConcurrentBandits = scaling.scaleEnemyCount(6 + tier, playerCount),
                    maxConcurrentMinions = scaling.scaleEnemyCount(5 + tier, playerCount),
                    waveBanditCount = scaling.scaleEnemyCount(3 + (tier / 2), playerCount),
                    waveMinionCount = scaling.scaleEnemyCount(2 + (tier / 2), playerCount),
                    waveIntervalTicks = interval,
                    escalationTier = tier
                )
            }
            SeasonStage.RISSHUN -> StageSpawnPlan(
                maxConcurrentBandits = 0,
                maxConcurrentMinions = 0,
                waveBanditCount = 0,
                waveMinionCount = 0,
                waveIntervalTicks = 0L,
                escalationTier = 0
            )
        }
    }
}
