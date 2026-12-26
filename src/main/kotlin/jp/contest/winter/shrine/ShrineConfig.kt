package jp.contest.winter.shrine

import jp.contest.winter.api.ItemId
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import org.bukkit.Material
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.InvalidConfigurationException
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.java.JavaPlugin
import java.io.IOException
import kotlin.math.ceil

internal sealed interface ShrineItem {
    data class Custom(val id: ItemId) : ShrineItem
    data class Vanilla(val material: Material) : ShrineItem

    fun matches(material: Material, customId: ItemId?, hasItemTag: Boolean): Boolean = when (this) {
        is Custom -> id == customId
        is Vanilla -> !hasItemTag && customId == null && this.material == material
    }

    companion object {
        fun parse(value: Any?, vanillaItem: (String) -> Material?): ShrineItem? {
            val key = value as? String ?: return null
            if (VANILLA_KEY.matches(key)) return vanillaItem(key)?.let(::Vanilla)
            return ItemId.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }?.let(::Custom)
        }

        private val VANILLA_KEY = Regex("minecraft:[a-z0-9_]+")
    }
}

internal data class ShrineOffering(val item: ShrineItem, val amount: Int, val luck: Double)
internal data class ShrineFortune(
    val id: String,
    val name: String,
    val colour: TextColor,
    val baseWeight: Double,
    val luckFactor: Double,
    val prizes: List<Weighted<ShrineReward>>
)

internal data class ShrineConfig(
    val offerings: List<ShrineOffering>,
    val fortunes: List<ShrineFortune>,
    val spinTicks: Long,
    val cooldownTicks: Long
)

internal class ShrineConfigLoader(
    private val vanillaItem: (String) -> Material? = { key ->
        Material.matchMaterial(key)?.takeIf { !it.isAir && it.isItem }
    }
) {
    private val registry = ShrineRewardRegistry { ShrineItem.parse(it, vanillaItem) }

    fun load(plugin: JavaPlugin): ShrineConfig {
        val file = plugin.dataFolder.resolve(PATH)
        val yaml = YamlConfiguration()
        try {
            if (!file.exists()) plugin.saveResource(PATH, false)
            yaml.load(file)
        } catch (e: InvalidConfigurationException) {
            plugin.logger.warning("$PATH の書式が不正なため標準設定を使います: ${e.message}")
            return parse(YamlConfiguration(), plugin.logger::warning)
        } catch (e: IOException) {
            plugin.logger.warning("$PATH を読み込めないため標準設定を使います: ${e.message}")
            return parse(YamlConfiguration(), plugin.logger::warning)
        }
        return parse(yaml, plugin.logger::warning)
    }

    fun parse(yaml: YamlConfiguration, warn: (String) -> Unit): ShrineConfig {
        val defaults = YamlConfiguration().apply { loadFromString(DEFAULTS) }
        fun warning(path: String, detail: String) = warn("$PATH の $path: $detail")
        (yaml.getKeys(false) - defaults.getKeys(false)).forEach { warning(it, "未知の設定を無視しました") }
        fun rows(path: String): List<*> {
            val source = if (yaml.contains(path)) yaml else defaults
            return source.getList(path) ?: run {
                warning(path, "一覧を指定してください")
                emptyList<Any>()
            }
        }
        fun seconds(path: String, range: ClosedFloatingPointRange<Double>): Double {
            val default = defaults.getDouble(path)
            if (!yaml.contains(path)) return default
            return finiteNumber(yaml.get(path), range) ?: run {
                warning(path, "範囲外の値です。標準値 $default 秒を使います")
                default
            }
        }

        val offered = mutableSetOf<ShrineItem>()
        val offerings = rows("offerings").mapIndexedNotNull { index, entry ->
            val row = entry as? Map<*, *>
            val item = ShrineItem.parse(row?.get("item"), vanillaItem)
            val amount = wholeNumber(row?.get("amount"), 1..64)
            val luck = finiteNumber(row?.get("luck"), 0.0..3.0)
            if (item == null || amount == null || luck == null || !offered.add(item)) {
                warning("offerings[${index + 1}]", "アイテム、個数、運気、または重複のあるお供えを除外しました")
                return@mapIndexedNotNull null
            }
            ShrineOffering(item, amount, luck)
        }

        val configuredPrizes = yaml.getConfigurationSection("prizes")
        val malformedPrizes = yaml.contains("prizes") && configuredPrizes == null
        if (malformedPrizes) warning("prizes", "運勢ごとの景品一覧を指定してください")
        val seen = mutableSetOf<String>()
        val fortunes = rows("fortunes").mapIndexedNotNull { index, entry ->
            val row = entry as? Map<*, *>
            val id = (row?.get("id") as? String)?.takeIf { ID.matches(it) }
            val name = (row?.get("name") as? String)?.trim()?.takeIf {
                it.isNotEmpty() && it.length <= 24 && it.none(Char::isISOControl)
            }
            val colour = (row?.get("colour") as? String)?.let {
                if (it.startsWith("#")) TextColor.fromHexString(it) else NamedTextColor.NAMES.value(it)
            }
            val weight = finiteNumber(row?.get("weight"), WEIGHT_RANGE)
            val factor = finiteNumber(row?.get("luck-factor"), 0.01..10.0)
            val path = "fortunes[${index + 1}]"
            if (id == null || name == null || colour == null || weight == null || factor == null || !seen.add(id)) {
                warning(path, "ID、名称、色、重み、運気倍率、または重複のある運勢を除外しました")
                return@mapIndexedNotNull null
            }
            val prizes = if (malformedPrizes) emptyList() else parsePrizes(configuredPrizes, defaults, id, ::warning)
            if (prizes.isEmpty()) {
                warning(path, "$id に有効な景品がないため除外しました")
                return@mapIndexedNotNull null
            }
            ShrineFortune(id, name, colour, weight, factor, prizes)
        }
        configuredPrizes?.getKeys(false)?.filter { it !in seen }?.forEach {
            warning("prizes.$it", "対応する運勢がないため除外しました")
        }
        return ShrineConfig(
            offerings, fortunes,
            spinTicks = ceil(seconds("spin-seconds", 1.0..30.0) * 10).toLong() * 2,
            cooldownTicks = ceil(seconds("player-cooldown-seconds", 0.0..120.0) * 20).toLong()
        )
    }

    private fun parsePrizes(
        section: ConfigurationSection?,
        defaults: YamlConfiguration,
        id: String,
        warn: (String, String) -> Unit
    ): List<Weighted<ShrineReward>> {
        val path = "prizes.$id"
        val rows = if (section != null && section.contains(id)) section.getList(id) else defaults.getList(path)
        if (rows == null) {
            warn(path, "景品の一覧を指定してください")
            return emptyList()
        }
        return rows.mapIndexedNotNull { index, entry ->
            val row = entry as? Map<*, *>
            val type = row?.get("type") as? String
            val weight = finiteNumber(row?.get("weight"), WEIGHT_RANGE)
            val reward = if (row != null && type != null) registry.parse(type, row) else null
            if (reward == null || weight == null) {
                val label = type ?: "種類なし"
                warn("$path[${index + 1}]", "種類または設定値が不正な景品を除外しました（$label）")
                return@mapIndexedNotNull null
            }
            Weighted(reward, weight)
        }
    }

    private companion object {
        const val PATH = "config/shrine.yml"
        val ID = Regex("[a-z0-9_-]{1,32}")
        val WEIGHT_RANGE = 0.000001..1000000.0

        // 既存サーバーの設定に項目がない場合も、リソースファイルに依存せず補完する。
        val DEFAULTS = """
            spin-seconds: 3.2
            player-cooldown-seconds: 3

            offerings:
              - {item: OLD_COIN, amount: 1, luck: 1.0}
              - {item: SCRAP, amount: 3, luck: 0}
              - {item: FIREWOOD, amount: 4, luck: 0}
              - {item: FRESH_MOCHI, amount: 4, luck: 0.5}
              - {item: "minecraft:gold_ingot", amount: 1, luck: 1.5}
              - {item: KUMA_NABE, amount: 1, luck: 2.5}
              - {item: SUPREME_NABE, amount: 1, luck: 3.0}

            fortunes:
              - {id: daikichi, name: 大吉, colour: gold, weight: 4, luck-factor: 2.35}
              - {id: chukichi, name: 中吉, colour: yellow, weight: 16, luck-factor: 1.55}
              - {id: shokichi, name: 小吉, colour: green, weight: 35, luck-factor: 1.05}
              - {id: suekichi, name: 末吉, colour: aqua, weight: 30, luck-factor: 0.8}
              - {id: kyo, name: 凶, colour: red, weight: 15, luck-factor: 0.65}

            prizes:
              daikichi:
                - {type: item, item: OMAMORI, amount: 1, weight: 24}
                - {type: item, item: FUKUBUKURO, amount: 2, weight: 20}
                - {type: item, item: ZUNDA_MOCHI, amount: 16, weight: 22}
                - {type: item, item: WINTER_COAT_T2, amount: 1, weight: 14}
                - {type: hearth_heal, amount: 30, weight: 20}
              chukichi:
                - {type: item, item: FUKUBUKURO, amount: 1, weight: 20}
                - {type: item, item: OMAMORI, amount: 1, weight: 5}
                - {type: item, item: ROASTED_MOCHI, amount: 8, weight: 30}
                - {type: item, item: SCRAP, amount: 6, weight: 20}
                - {type: team_warmth, bonus-c: 4, seconds: 45, weight: 25}
              shokichi:
                - {type: item, item: RICE, amount: 3, weight: 20}
                - {type: item, item: RIVER_FISH, amount: 2, weight: 20}
                - {type: item, item: WILD_MUSHROOM, amount: 3, weight: 20}
                - {type: item, item: AMAZAKE, amount: 1, weight: 20}
                - {type: item, item: ROASTED_BEANS, amount: 36, weight: 20}
              suekichi:
                - {type: item, item: SNOW_VEGETABLE, amount: 2, weight: 25}
                - {type: item, item: FIREWOOD, amount: 2, weight: 25}
                - {type: item, item: OLD_COIN, amount: 1, weight: 25}
                - {type: skill_exp, skill: cooking, amount: 30, weight: 25}
              kyo:
                - {type: snowfall, loss: 5, weight: 85}
                - {type: bear, weight: 15}
        """.trimIndent()
    }
}

internal fun finiteNumber(value: Any?, range: ClosedFloatingPointRange<Double>): Double? =
    (value as? Number)?.toDouble()?.takeIf { it.isFinite() && it in range }

internal fun wholeNumber(value: Any?, range: IntRange): Int? =
    finiteNumber(value, range.first.toDouble()..range.last.toDouble())
        ?.takeIf { it == it.toInt().toDouble() }?.toInt()
