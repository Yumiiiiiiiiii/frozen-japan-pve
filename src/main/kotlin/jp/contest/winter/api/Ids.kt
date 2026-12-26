package jp.contest.winter.api

import org.bukkit.Material
import org.bukkit.NamespacedKey

/**
 * 4ワールド構成の季節進行ステージ。
 * 第1〜3節は常に夜、立春のみ明るい朝。
 */
enum class SeasonStage(
    val worldName: String,
    val displayName: String,
    val isNight: Boolean,
    val hasTimeLimit: Boolean
) {
    SHIWASU("world_shiwasu", "第1節・師走", isNight = true, hasTimeLimit = true),
    SHOGATSU("world_shogatsu", "第2節・正月", isNight = true, hasTimeLimit = true),
    SETSUBUN("world_setsubun", "第3節・節分", isNight = true, hasTimeLimit = false),
    RISSHUN("world_risshun", "立春", isNight = false, hasTimeLimit = false);

    fun nextStage(): SeasonStage? = when (this) {
        SHIWASU -> SHOGATSU
        SHOGATSU -> SETSUBUN
        SETSUBUN -> RISSHUN
        RISSHUN -> null
    }
}

/**
 * ゲームセッションの進行フェーズ。
 */
enum class GamePhase {
    LOBBY,
    ACTIVE,
    TRANSITIONING,
    CLEAR,
    FAILED
}

/**
 * マップ内のエリア区分（気温補正・敵棲み分けに使用）。
 */
enum class ZoneId(val displayName: String) {
    MOUNTAIN("裏山"),
    BASE_TOWN("拠点町"),
    BRIDGE_RIVER("橋・川辺"),
    CITY("市街地"),
    CAVE("極寒の採掘洞窟")
}

/**
 * プレイヤーの成長スキル区分。
 */
enum class SkillId(val displayName: String) {
    COOKING("料理"),
    TECH("技術")
}

/**
 * 敵種別。冬熊は山側の縄張りだけを守り、襲撃には参加しない。
 */
enum class EnemyType(
    val displayName: String,
    val isBoss: Boolean
) {
    BANDIT("野盗", isBoss = false),
    SNOW_ONI("雪鬼", isBoss = true),
    ONI_MINION("雪鬼の子分", isBoss = false),
    WINTER_BEAR("冬熊", isBoss = false)
}

/**
 * アイテムの大分類。
 */
enum class ItemCategory {
    MATERIAL,
    FOOD,
    AMMO,
    WEAPON,
    ARMOR,
    TOOL
}

/**
 * MVP必須のカスタムアイテムID定義。
 * 実体生成は SkillService#createItem 経由で DataComponentTypes + PDC を付与する。
 */
enum class ItemId(
    val key: String,
    val displayName: String,
    val baseMaterial: Material,
    val category: ItemCategory
) {
    FIREWOOD("firewood", "薪", Material.OAK_LOG, ItemCategory.MATERIAL),
    SCRAP("scrap", "スクラップ", Material.IRON_NUGGET, ItemCategory.MATERIAL),
    SNOW_VEGETABLE("snow_vegetable", "雪中野菜", Material.CARROT, ItemCategory.MATERIAL),
    ROASTED_SWEET_POTATO("roasted_sweet_potato", "焼き芋", Material.BAKED_POTATO, ItemCategory.FOOD),
    TONJIRU("tonjiru", "豚汁", Material.MUSHROOM_STEW, ItemCategory.FOOD),
    ODEN("oden", "おでん", Material.RABBIT_STEW, ItemCategory.FOOD),
    AMAZAKE("amazake", "甘酒", Material.HONEY_BOTTLE, ItemCategory.FOOD),
    SUPREME_NABE("supreme_nabe", "極上鍋", Material.BEETROOT_SOUP, ItemCategory.FOOD),
    FRESH_MOCHI("fresh_mochi", "つきたて餅", Material.SNOWBALL, ItemCategory.AMMO),
    ROASTED_MOCHI("roasted_mochi", "焼き餅弾", Material.MAGMA_CREAM, ItemCategory.AMMO),
    ZUNDA_MOCHI("zunda_mochi", "ずんだ餅弾", Material.SLIME_BALL, ItemCategory.AMMO),
    ROASTED_BEANS("roasted_beans", "福豆", Material.GOLD_NUGGET, ItemCategory.AMMO),
    MOCHI_LAUNCHER("mochi_launcher", "お餅ランチャー", Material.WARPED_FUNGUS_ON_A_STICK, ItemCategory.WEAPON),
    BEAN_MACHINE_GUN("bean_machine_gun", "豆まきマシンガン", Material.CARROT_ON_A_STICK, ItemCategory.WEAPON),
    WINTER_COAT_T1("winter_coat_t1", "防寒着 T1", Material.LEATHER_CHESTPLATE, ItemCategory.ARMOR),
    WINTER_COAT_T2("winter_coat_t2", "防寒着 T2", Material.CHAINMAIL_CHESTPLATE, ItemCategory.ARMOR),
    REPAIR_KIT("repair_kit", "応急修復材", Material.IRON_INGOT, ItemCategory.TOOL),
    KOTATSU_TRAP("kotatsu_trap", "魔性のこたつ", Material.RED_CARPET, ItemCategory.TOOL),
    KARAKURI_SNOWMAN_KIT("karakuri_snowman_kit", "カラクリ雪だるまキット", Material.CARVED_PUMPKIN, ItemCategory.TOOL),
    RESCUE_DOG_WHISTLE("rescue_dog_whistle", "町内会の救助犬笛", Material.BONE, ItemCategory.TOOL),
    SNOW_VEHICLE("snow_vehicle", "雪上軽トラ", Material.MINECART, ItemCategory.TOOL),
    STARTER_WINTER_BLADE("starter_winter_blade", "雪国の石鉈", Material.STONE_SWORD, ItemCategory.WEAPON),
    WINTER_COAT_T1_HEAD("winter_coat_t1_head", "防寒頭巾 T1", Material.LEATHER_HELMET, ItemCategory.ARMOR),
    WINTER_COAT_T1_LEGS("winter_coat_t1_legs", "防寒袴 T1", Material.LEATHER_LEGGINGS, ItemCategory.ARMOR),
    WINTER_COAT_T1_FEET("winter_coat_t1_feet", "雪沓 T1", Material.LEATHER_BOOTS, ItemCategory.ARMOR),
    WINTER_COAT_T2_HEAD("winter_coat_t2_head", "厚手防寒フード T2", Material.LEATHER_HELMET, ItemCategory.ARMOR),
    WINTER_COAT_T2_LEGS("winter_coat_t2_legs", "厚手防寒ズボン T2", Material.LEATHER_LEGGINGS, ItemCategory.ARMOR),
    WINTER_COAT_T2_FEET("winter_coat_t2_feet", "厚手防寒ブーツ T2", Material.LEATHER_BOOTS, ItemCategory.ARMOR),
    RIVER_FISH("river_fish", "川魚", Material.COD, ItemCategory.MATERIAL),
    RICE("rice", "米", Material.WHEAT_SEEDS, ItemCategory.MATERIAL),
    WILD_MUSHROOM("wild_mushroom", "山きのこ", Material.BROWN_MUSHROOM, ItemCategory.MATERIAL),
    BEAR_MEAT("bear_meat", "熊肉", Material.BEEF, ItemCategory.MATERIAL),
    OLD_COIN("old_coin", "古銭", Material.GOLD_NUGGET, ItemCategory.MATERIAL),
    NANAKUSA_GAYU("nanakusa_gayu", "七草粥", Material.MUSHROOM_STEW, ItemCategory.FOOD),
    GRILLED_FISH("grilled_fish", "川魚の塩焼き", Material.COOKED_COD, ItemCategory.FOOD),
    KINOKO_JIRU("kinoko_jiru", "きのこ汁", Material.MUSHROOM_STEW, ItemCategory.FOOD),
    YAMA_ONIGIRI("yama_onigiri", "山の幸おにぎり", Material.COOKIE, ItemCategory.FOOD),
    OZONI("ozoni", "お雑煮", Material.RABBIT_STEW, ItemCategory.FOOD),
    ISHIKARI_NABE("ishikari_nabe", "石狩鍋", Material.BEETROOT_SOUP, ItemCategory.FOOD),
    KUMA_KUSHI("kuma_kushi", "熊肉の串焼き", Material.COOKED_BEEF, ItemCategory.FOOD),
    KUMA_NABE("kuma_nabe", "熊鍋", Material.BEETROOT_SOUP, ItemCategory.FOOD),
    YOSENABE("yosenabe", "寄せ鍋", Material.BEETROOT_SOUP, ItemCategory.FOOD),
    OMAMORI("omamori", "お守り", Material.PAPER, ItemCategory.TOOL),
    FUKUBUKURO("fukubukuro", "福袋", Material.BRICK, ItemCategory.TOOL),
    BINCHOTAN("binchotan", "備長炭", Material.CHARCOAL, ItemCategory.MATERIAL),
    YUNOHANA("yunohana", "湯の花", Material.AMETHYST_SHARD, ItemCategory.MATERIAL),
    HAND_WARMER("hand_warmer", "携帯カイロ", Material.PAPER, ItemCategory.TOOL);

    companion object {
        private val byKey: Map<String, ItemId> = entries.associateBy { it.key }

        fun fromKey(key: String?): ItemId? = key?.let(byKey::get)
    }
}

/**
 * ワールド切替時の画面フェード演出種別。
 */
enum class FadeStyle {
    BLACKOUT,
    WHITEOUT,
    INSTANT
}

/**
 * 体温・寒さ危険度レベル。
 */
enum class DangerLevel {
    SAFE,
    CAUTION,
    WARNING,
    CRITICAL,
    FROZEN
}

/**
 * 氷漬けダウン状態からの解凍要因。
 */
enum class ThawSource {
    HEARTH_HEAT,
    ALLY_INTERACT,
    ALLY_DOG,
    HOT_FOOD_SHARE,
    TOWN_ASSOCIATION_RESCUE,
    ADMIN_FORCE
}

/**
 * BossBar #2 警告トーストキューの優先度。
 */
enum class ToastPriority(val weight: Int) {
    CRITICAL(3),
    EVENT(2),
    INFO(1)
}

/**
 * 拠点に配置する DisplayEntity ベース設置物種別。
 */
enum class StationType(val displayName: String) {
    HEARTH("大囲炉裏"),
    NABE_POT("大鍋"),
    REPAIR_DEPOT("修復資材置き場"),
    GATE_THERMOMETER("ゲート温度計"),
    FUTON("布団")
}

/**
 * プラグイン全体で共通利用する PersistentDataContainer キー定数。
 * すべての生成 DisplayEntity / InteractionEntity / 敵Mob に SESSION_ID を付与すること。
 */
object PdcKeys {
    const val NAMESPACE = "winter"

    const val KEY_SESSION_ID = "winter_session_id"
    const val KEY_ITEM_ID = "winter_item_id"
    const val KEY_STATION_ID = "winter_station_id"
    const val KEY_STATION_TYPE = "winter_station_type"
    const val KEY_ENEMY_TYPE = "winter_enemy_type"
    const val KEY_WEAPON_ID = "winter_weapon_id"
    const val KEY_PROJECTILE_ID = "winter_projectile_id"

    val SESSION_ID: NamespacedKey = NamespacedKey(NAMESPACE, KEY_SESSION_ID)
    val ITEM_ID: NamespacedKey = NamespacedKey(NAMESPACE, KEY_ITEM_ID)
    val STATION_ID: NamespacedKey = NamespacedKey(NAMESPACE, KEY_STATION_ID)
    val STATION_TYPE: NamespacedKey = NamespacedKey(NAMESPACE, KEY_STATION_TYPE)
    val ENEMY_TYPE: NamespacedKey = NamespacedKey(NAMESPACE, KEY_ENEMY_TYPE)
    val WEAPON_ID: NamespacedKey = NamespacedKey(NAMESPACE, KEY_WEAPON_ID)
    val PROJECTILE_ID: NamespacedKey = NamespacedKey(NAMESPACE, KEY_PROJECTILE_ID)
}
