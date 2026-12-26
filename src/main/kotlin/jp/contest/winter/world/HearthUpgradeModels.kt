package jp.contest.winter.world

import jp.contest.winter.api.ItemId
import jp.contest.winter.api.ItemCategory
import jp.contest.winter.api.TimePreset
import org.bukkit.Material
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 大囲炉裏強化コストの素材カテゴリ。
 */
enum class HearthCostCategory(
    val key: String,
    val displayName: String
) {
    FIREWOOD("firewood", "薪"),
    SCRAP("scrap", "スクラップ"),
    DROP_RESOURCE("drop_resource", "討伐・探索素材"),
    WARM_FOOD("warm_food", "温かい料理"),
    ROASTED_MOCHI_OR_FOOD("roasted_mochi_or_food", "焼き餅・温料理");

    fun matchesItem(itemId: ItemId?, material: Material?, isYaminabe: Boolean = false): Boolean = when (this) {
        FIREWOOD -> itemId == ItemId.FIREWOOD ||
            (itemId == null && material != null && (material.name.endsWith("_LOG") || material.name.endsWith("_WOOD")))
        SCRAP -> itemId == ItemId.SCRAP ||
            (itemId == null && (material == Material.IRON_NUGGET || material == Material.IRON_INGOT))
        DROP_RESOURCE -> itemId == ItemId.SNOW_VEGETABLE ||
            itemId == ItemId.RIVER_FISH || itemId == ItemId.RICE ||
            itemId == ItemId.WILD_MUSHROOM || itemId == ItemId.BEAR_MEAT ||
            itemId == ItemId.FRESH_MOCHI ||
            itemId == ItemId.REPAIR_KIT
        WARM_FOOD -> isYaminabe || isWarmFoodItem(itemId)
        ROASTED_MOCHI_OR_FOOD -> itemId == ItemId.ROASTED_MOCHI || isYaminabe || isWarmFoodItem(itemId)
    }

    companion object {
        private val byKey: Map<String, HearthCostCategory> = entries.associateBy { it.key.lowercase() }

        fun fromKey(raw: String?): HearthCostCategory? = raw?.trim()?.lowercase()?.let(byKey::get)

        fun isWarmFoodItem(itemId: ItemId?): Boolean = itemId?.category == ItemCategory.FOOD

        /**
         * 次レベルに必要なカテゴリ群から、手持ちアイテムに一致するカテゴリを解決する。
         * 残数があるカテゴリを最優先し、該当カテゴリが既に満了済みの場合も一致カテゴリを返す。
         */
        fun resolveMatchingCategory(
            itemId: ItemId?,
            material: Material?,
            isYaminabe: Boolean,
            neededCosts: Map<HearthCostCategory, Int>,
            delivered: Map<HearthCostCategory, Int>
        ): HearthCostCategory? {
            if (neededCosts.isEmpty()) return null
            val matches = entries.filter { it in neededCosts && it.matchesItem(itemId, material, isYaminabe) }
            if (matches.isEmpty()) return null
            return matches.firstOrNull { cat ->
                val req = neededCosts[cat] ?: 0
                val done = delivered[cat] ?: 0
                done < req
            } ?: matches.first()
        }
    }
}

/**
 * 強化コストの人数・プリセット係数スケーリング設定。
 */
data class HearthScalingSpec(
    val playerCountStep: Double = 0.25,
    val presetMultipliers: Map<TimePreset, Double> = DEFAULT_PRESET_MULTIPLIERS
) {
    fun multiplierFor(preset: TimePreset): Double =
        (presetMultipliers[preset] ?: DEFAULT_PRESET_MULTIPLIERS[preset] ?: 1.0).coerceAtLeast(0.05)

    fun computeRequired(base: Int, preset: TimePreset, playerCount: Int): Int {
        if (base <= 0) return 0
        val extraPlayers = (playerCount.coerceAtLeast(1) - 1)
        val scaled = base.toDouble() * multiplierFor(preset) * (1.0 + playerCountStep.coerceAtLeast(0.0) * extraPlayers)
        return max(1, ceil(scaled).toInt())
    }

    companion object {
        val DEFAULT_PRESET_MULTIPLIERS: Map<TimePreset, Double> = mapOf(
            TimePreset.QUICK to 0.6,
            TimePreset.STANDARD to 1.0,
            TimePreset.LONG to 1.3,
            TimePreset.CUSTOM to 1.0
        )
    }
}

/**
 * 大囲炉裏 1レベル分の恩恵・コスト定義。
 */
data class HearthLevelSpec(
    val level: Int,
    val displayName: String,
    val maxHp: Double,
    val healOnUpgrade: Double = 0.0,
    val passiveRegenPerSec: Double = 0.0,
    val passiveRegenCombatDelaySec: Int = 10,
    val heatRadiusBonus: Double = 0.0,
    val heatRadiusResistBonus: Double = 0.0,
    val townWideResistBonus: Double = 0.0,
    val townWideColdImmunity: Boolean = false,
    val townWideMinEffectiveTemp: Double = 15.0,
    val autoRepairSpeedMultiplier: Double = 1.0,
    val thawSpeedMultiplier: Double = 1.0,
    val allyWarmthDecayMultiplier: Double = 1.0,
    val upgradeBlessingDurationSec: Int = 0,
    val upgradeBlessingResistBonus: Double = 0.0,
    val cost: Map<HearthCostCategory, Int> = emptyMap()
)

/**
 * 大囲炉裏の表示設定（DisplayEntity 空間確保・頭上 TextDisplay 高さ基準）。
 */
data class HearthVisualConfig(
    val clearRegionBlocksForDisplay: Boolean = true,
    val textHeightOffset: Double = 2.05
)

/**
 * `hearth-upgrades.yml` の読み込み結果（純粋データ＆検証）。
 */
data class HearthUpgradeConfig(
    val scaling: HearthScalingSpec,
    val ignoreRightClickItems: Set<String>,
    val levels: Map<Int, HearthLevelSpec>,
    val visual: HearthVisualConfig = HearthVisualConfig()
) {
    val maxLevel: Int get() = levels.keys.maxOrNull() ?: 4

    fun levelSpec(level: Int): HearthLevelSpec {
        val clamped = level.coerceIn(1, maxLevel)
        return levels[clamped] ?: DEFAULT_LEVELS[clamped] ?: DEFAULT_LEVELS.getValue(1)
    }

    fun computeScaledCostsForNextLevel(
        currentLevel: Int,
        preset: TimePreset,
        playerCount: Int
    ): Map<HearthCostCategory, Int> {
        val next = currentLevel + 1
        if (next > maxLevel) return emptyMap()
        val nextSpec = levelSpec(next)
        val result = linkedMapOf<HearthCostCategory, Int>()
        for ((cat, base) in nextSpec.cost) {
            val req = scaling.computeRequired(base, preset, playerCount)
            if (req > 0) result[cat] = req
        }
        return result
    }

    companion object {
        const val RESOURCE_PATH = "hearth-upgrades.yml"

        val DEFAULT_LEVELS: Map<Int, HearthLevelSpec> = linkedMapOf(
            1 to HearthLevelSpec(
                level = 1,
                displayName = "素朴な囲炉裏",
                maxHp = 1000.0
            ),
            2 to HearthLevelSpec(
                level = 2,
                displayName = "堅牢な囲炉裏",
                maxHp = 1350.0,
                healOnUpgrade = 250.0,
                heatRadiusBonus = 3.0,
                heatRadiusResistBonus = 2.0,
                townWideResistBonus = 1.5,
                autoRepairSpeedMultiplier = 1.2,
                cost = linkedMapOf(
                    HearthCostCategory.FIREWOOD to 8,
                    HearthCostCategory.SCRAP to 4
                )
            ),
            3 to HearthLevelSpec(
                level = 3,
                displayName = "賑わいの大囲炉裏",
                maxHp = 1750.0,
                healOnUpgrade = 350.0,
                heatRadiusBonus = 6.0,
                heatRadiusResistBonus = 4.0,
                townWideResistBonus = 4.0,
                autoRepairSpeedMultiplier = 1.35,
                thawSpeedMultiplier = 1.5,
                allyWarmthDecayMultiplier = 0.8,
                cost = linkedMapOf(
                    HearthCostCategory.FIREWOOD to 12,
                    HearthCostCategory.SCRAP to 10,
                    HearthCostCategory.DROP_RESOURCE to 4,
                    HearthCostCategory.WARM_FOOD to 2
                )
            ),
            4 to HearthLevelSpec(
                level = 4,
                displayName = "不滅の御神火",
                maxHp = 2250.0,
                healOnUpgrade = 500.0,
                passiveRegenPerSec = 3.0,
                passiveRegenCombatDelaySec = 10,
                heatRadiusBonus = 10.0,
                heatRadiusResistBonus = 6.0,
                townWideResistBonus = 6.0,
                townWideColdImmunity = true,
                townWideMinEffectiveTemp = 15.0,
                autoRepairSpeedMultiplier = 1.5,
                thawSpeedMultiplier = 2.0,
                allyWarmthDecayMultiplier = 0.6,
                upgradeBlessingDurationSec = 60,
                upgradeBlessingResistBonus = 5.0,
                cost = linkedMapOf(
                    HearthCostCategory.FIREWOOD to 16,
                    HearthCostCategory.SCRAP to 14,
                    HearthCostCategory.DROP_RESOURCE to 8,
                    HearthCostCategory.ROASTED_MOCHI_OR_FOOD to 3
                )
            )
        )

        fun default(): HearthUpgradeConfig = HearthUpgradeConfig(
            scaling = HearthScalingSpec(),
            ignoreRightClickItems = emptySet(),
            levels = DEFAULT_LEVELS
        )

        fun load(plugin: JavaPlugin): HearthUpgradeConfig {
            val targetFile = File(plugin.dataFolder, RESOURCE_PATH)
            if (!targetFile.exists()) {
                targetFile.parentFile?.mkdirs()
                if (plugin.getResource(RESOURCE_PATH) != null) {
                    plugin.saveResource(RESOURCE_PATH, false)
                }
            }
            val yaml = if (targetFile.exists()) {
                YamlConfiguration.loadConfiguration(targetFile)
            } else {
                val stream = plugin.getResource(RESOURCE_PATH)
                if (stream != null) {
                    InputStreamReader(stream, StandardCharsets.UTF_8).use { YamlConfiguration.loadConfiguration(it) }
                } else {
                    YamlConfiguration()
                }
            }
            return parse(yaml)
        }

        fun parse(section: ConfigurationSection): HearthUpgradeConfig {
            val scalingSec = section.getConfigurationSection("scaling")
            val step = (scalingSec?.getDouble("player-count-step", 0.25) ?: 0.25)
                .takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.25
            val presetSec = scalingSec?.getConfigurationSection("preset-multipliers")
            val presetMults = TimePreset.entries.associateWith { preset ->
                val fallback = HearthScalingSpec.DEFAULT_PRESET_MULTIPLIERS[preset] ?: 1.0
                val raw = presetSec?.getDouble(preset.name.lowercase(), presetSec.getDouble(preset.name, fallback)) ?: fallback
                if (raw.isFinite()) raw.coerceAtLeast(0.05) else fallback
            }

            val ignoreList = section.getStringList("interaction.ignore-right-click-items")
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
                .toSet()

            val visualSec = section.getConfigurationSection("visual")
            val clearForDisplay = visualSec?.getBoolean("clear-region-blocks-for-display", true) ?: true
            val textOffset = finiteOr(visualSec?.getDouble("text-height-offset", 2.05) ?: 2.05, 2.05)
                .coerceIn(1.2, 4.5)
            val visualConfig = HearthVisualConfig(
                clearRegionBlocksForDisplay = clearForDisplay,
                textHeightOffset = textOffset
            )

            val levelsSec = section.getConfigurationSection("levels")
            val levels = linkedMapOf<Int, HearthLevelSpec>()
            for (lv in 1..4) {
                val fb = DEFAULT_LEVELS.getValue(lv)
                val sub = levelsSec?.getConfigurationSection(lv.toString())
                if (sub == null) {
                    levels[lv] = fb
                    continue
                }
                val costMap = linkedMapOf<HearthCostCategory, Int>()
                val costSec = sub.getConfigurationSection("cost")
                if (costSec != null) {
                    for (rawKey in costSec.getKeys(false)) {
                        val cat = HearthCostCategory.fromKey(rawKey) ?: continue
                        val amount = costSec.getInt(rawKey, 0)
                        if (amount > 0) costMap[cat] = amount
                    }
                } else if (lv > 1) {
                    costMap.putAll(fb.cost)
                }

                levels[lv] = HearthLevelSpec(
                    level = lv,
                    displayName = sub.getString("display-name")?.takeIf { it.isNotBlank() } ?: fb.displayName,
                    maxHp = finiteOr(sub.getDouble("max-hp", fb.maxHp), fb.maxHp).coerceAtLeast(1.0),
                    healOnUpgrade = finiteOr(sub.getDouble("heal-on-upgrade", fb.healOnUpgrade), fb.healOnUpgrade).coerceAtLeast(0.0),
                    passiveRegenPerSec = finiteOr(sub.getDouble("passive-regen-per-sec", fb.passiveRegenPerSec), fb.passiveRegenPerSec).coerceAtLeast(0.0),
                    passiveRegenCombatDelaySec = sub.getInt("passive-regen-combat-delay-sec", fb.passiveRegenCombatDelaySec).coerceAtLeast(0),
                    heatRadiusBonus = finiteOr(sub.getDouble("heat-radius-bonus", fb.heatRadiusBonus), fb.heatRadiusBonus).coerceAtLeast(0.0),
                    heatRadiusResistBonus = finiteOr(sub.getDouble("heat-radius-resist-bonus", fb.heatRadiusResistBonus), fb.heatRadiusResistBonus).coerceAtLeast(0.0),
                    townWideResistBonus = finiteOr(sub.getDouble("town-wide-resist-bonus", fb.townWideResistBonus), fb.townWideResistBonus).coerceAtLeast(0.0),
                    townWideColdImmunity = sub.getBoolean("town-wide-cold-immunity", fb.townWideColdImmunity),
                    townWideMinEffectiveTemp = finiteOr(sub.getDouble("town-wide-min-effective-temp", fb.townWideMinEffectiveTemp), fb.townWideMinEffectiveTemp),
                    autoRepairSpeedMultiplier = finiteOr(sub.getDouble("auto-repair-speed-multiplier", fb.autoRepairSpeedMultiplier), fb.autoRepairSpeedMultiplier).coerceAtLeast(0.1),
                    thawSpeedMultiplier = finiteOr(sub.getDouble("thaw-speed-multiplier", fb.thawSpeedMultiplier), fb.thawSpeedMultiplier).coerceAtLeast(0.1),
                    allyWarmthDecayMultiplier = finiteOr(sub.getDouble("ally-warmth-decay-multiplier", fb.allyWarmthDecayMultiplier), fb.allyWarmthDecayMultiplier).coerceAtLeast(0.0),
                    upgradeBlessingDurationSec = sub.getInt("upgrade-blessing-duration-sec", fb.upgradeBlessingDurationSec).coerceAtLeast(0),
                    upgradeBlessingResistBonus = finiteOr(sub.getDouble("upgrade-blessing-resist-bonus", fb.upgradeBlessingResistBonus), fb.upgradeBlessingResistBonus).coerceAtLeast(0.0),
                    cost = costMap
                )
            }

            return HearthUpgradeConfig(
                scaling = HearthScalingSpec(
                    playerCountStep = step,
                    presetMultipliers = presetMults
                ),
                ignoreRightClickItems = ignoreList,
                levels = levels,
                visual = visualConfig
            )
        }

        private fun finiteOr(value: Double, fallback: Double): Double =
            if (value.isFinite()) value else fallback
    }
}

/**
 * チーム共有の分割納品結果。
 */
sealed interface DeliveryOutcome {
    data object AlreadyMaxLevel : DeliveryOutcome
    data object NotRequired : DeliveryOutcome
    data class CategoryAlreadyFull(val category: HearthCostCategory) : DeliveryOutcome
    data class Delivered(
        val category: HearthCostCategory,
        val consumed: Int,
        val remainedInHand: Int,
        val newDelivered: Int,
        val required: Int
    ) : DeliveryOutcome

    data class LeveledUp(
        val newLevel: Int,
        val category: HearthCostCategory,
        val consumed: Int,
        val remainedInHand: Int
    ) : DeliveryOutcome
}

/**
 * チーム共有の大囲炉裏レベル・分割納品進捗トラッカー（純粋状態モデル）。
 */
class HearthUpgradeTracker(val maxLevel: Int = 4) {
    var currentLevel: Int = 1
        private set

    private val deliveredMap = linkedMapOf<HearthCostCategory, Int>()

    fun getDelivered(category: HearthCostCategory): Int = deliveredMap[category] ?: 0

    fun getDeliveredSnapshot(): Map<HearthCostCategory, Int> = deliveredMap.toMap()

    fun reset() {
        currentLevel = 1
        deliveredMap.clear()
    }

    fun setLevel(level: Int) {
        currentLevel = level.coerceIn(1, maxLevel)
        deliveredMap.clear()
    }

    fun remainingFor(category: HearthCostCategory, requiredCosts: Map<HearthCostCategory, Int>): Int {
        val req = requiredCosts[category] ?: return 0
        return (req - getDelivered(category)).coerceAtLeast(0)
    }

    internal fun completeIfSatisfied(requiredCosts: Map<HearthCostCategory, Int>): Int? {
        if (currentLevel >= maxLevel || requiredCosts.isEmpty() ||
            requiredCosts.any { (category, required) -> getDelivered(category) < required }) return null
        currentLevel++
        deliveredMap.clear()
        return currentLevel
    }

    fun tryDeliver(
        category: HearthCostCategory,
        availableAmount: Int,
        requiredCosts: Map<HearthCostCategory, Int>
    ): DeliveryOutcome {
        if (currentLevel >= maxLevel) return DeliveryOutcome.AlreadyMaxLevel
        val req = requiredCosts[category] ?: return DeliveryOutcome.NotRequired
        val currentDone = getDelivered(category)
        val needed = (req - currentDone).coerceAtLeast(0)
        if (needed == 0) return DeliveryOutcome.CategoryAlreadyFull(category)

        val safeAvailable = availableAmount.coerceAtLeast(0)
        if (safeAvailable == 0) return DeliveryOutcome.NotRequired

        val consumed = min(safeAvailable, needed)
        val remained = safeAvailable - consumed
        val updatedDone = currentDone + consumed
        deliveredMap[category] = updatedDone

        val leveledUp = completeIfSatisfied(requiredCosts)
        return if (leveledUp != null) {
            DeliveryOutcome.LeveledUp(
                newLevel = leveledUp,
                category = category,
                consumed = consumed,
                remainedInHand = remained
            )
        } else {
            DeliveryOutcome.Delivered(
                category = category,
                consumed = consumed,
                remainedInHand = remained,
                newDelivered = updatedDone,
                required = req
            )
        }
    }
}

/**
 * 武器・右クリック発動アイテム所持時の大囲炉裏誤爆防止ガード（純粋ロジック）。
 */
object HearthWeaponGuard {

    private val IGNORED_CUSTOM_ITEMS: Set<ItemId> = setOf(
        ItemId.MOCHI_LAUNCHER,
        ItemId.BEAN_MACHINE_GUN,
        ItemId.STARTER_WINTER_BLADE,
        ItemId.WINTER_COAT_T1,
        ItemId.WINTER_COAT_T2,
        ItemId.KOTATSU_TRAP,
        ItemId.KARAKURI_SNOWMAN_KIT,
        ItemId.RESCUE_DOG_WHISTLE,
        ItemId.SNOW_VEHICLE,
        ItemId.HAND_WARMER
    )

    private val IGNORED_VANILLA_MATERIALS: Set<String> = setOf(
        "BOW",
        "CROSSBOW",
        "TRIDENT",
        "MACE",
        "SHIELD",
        "SNOWBALL",
        "POTION",
        "SPLASH_POTION",
        "LINGERING_POTION"
    )

    fun shouldIgnoreRightClick(
        customItemId: ItemId?,
        material: Material?,
        isSpecialTool: Boolean = false,
        extraIgnoredTokens: Set<String> = emptySet()
    ): Boolean {
        if (isSpecialTool) return true
        if (customItemId != null && customItemId in IGNORED_CUSTOM_ITEMS) return true

        if (material != null) {
            val matName = material.name.uppercase()
            if (matName != "AIR" && !matName.endsWith("_AIR")) {
                if (matName.endsWith("_SWORD") || matName.endsWith("_AXE") || matName in IGNORED_VANILLA_MATERIALS) {
                    return true
                }
            }
        }

        if (extraIgnoredTokens.isNotEmpty()) {
            val customKey = customItemId?.key?.uppercase()
            val customName = customItemId?.name?.uppercase()
            val matName = material?.name?.uppercase()
            for (rawToken in extraIgnoredTokens) {
                val token = rawToken.trim().uppercase()
                if (token.isEmpty()) continue
                if (token.startsWith("*")) {
                    val suffix = token.removePrefix("*")
                    if (suffix.isNotEmpty()) {
                        if (matName?.endsWith(suffix) == true || customKey?.endsWith(suffix) == true || customName?.endsWith(suffix) == true) {
                            return true
                        }
                    }
                } else {
                    if (token == matName || token == customKey || token == customName) {
                        return true
                    }
                }
            }
        }

        return false
    }
}
