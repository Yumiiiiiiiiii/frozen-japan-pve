package jp.contest.winter.skill

import jp.contest.winter.api.ItemId

internal enum class DishPotion(val displayName: String) {
    REGENERATION("再生能力"),
    HASTE("採掘速度上昇"),
    NIGHT_VISION("暗視"),
    ABSORPTION("衝撃吸収"),
    STRENGTH("攻撃力上昇")
}

internal data class FoodEffect(
    val bodyTemperature: Int,
    val resistance: Int,
    val warmthSeconds: Int,
    val nutrition: Int,
    val healing: Double = 0.0,
    val potion: DishPotion? = null,
    val potionSeconds: Int = 0,
    val curesSneeze: Boolean = false,
    val offhandResistance: Int = 0,
    val consumeSeconds: Float = 1.5f,
    val shareNearby: Boolean = false
) {
    val thawsAlly: Boolean get() = offhandResistance > 0

    fun duration(seconds: Int, qualityTier: Int): Int = (seconds * (1.0 + (qualityTier - 1) * 0.25)).toInt()

    fun scaledHealing(qualityTier: Int): Double = FoodEffects.scaledHealing(healing, qualityTier)

    fun lore(): List<String> = buildList {
        add("<aqua>体温 +$bodyTemperature / 耐寒 +$resistance℃ (${warmthSeconds}秒)</aqua>")
        if (healing > 0 || curesSneeze || potion != null) {
            val extras = listOfNotNull(
                "体力回復".takeIf { healing > 0 },
                "くしゃみ解除".takeIf { curesSneeze },
                potion?.let { "${it.displayName} (${potionSeconds}秒)" }
            )
            add("<green>${extras.joinToString(" / ")}</green>")
        }
        if (shareNearby) add("<yellow>8ブロック以内の行動可能な仲間にも体温回復・耐寒バフ</yellow>")
        if (thawsAlly) {
            add("<gray>オフハンド所持: 耐寒 +$offhandResistance℃</gray>")
            add("<yellow>氷漬けの仲間へ右クリックで即時解凍</yellow>")
        }
        if (consumeSeconds < 1.0f) add("<gray>すばやく食べられる</gray>")
        add("<gray>大鍋で調理</gray>")
    }
}

internal object FoodEffects {
    const val SHARE_RADIUS = 8.0

    private val effects = mapOf(
        ItemId.NANAKUSA_GAYU to FoodEffect(20, 7, 100, 5, healing = 4.0, potion = DishPotion.REGENERATION, potionSeconds = 5),
        ItemId.GRILLED_FISH to FoodEffect(20, 5, 80, 5, potion = DishPotion.HASTE, potionSeconds = 60),
        ItemId.KINOKO_JIRU to FoodEffect(25, 9, 120, 6, potion = DishPotion.NIGHT_VISION, potionSeconds = 120, offhandResistance = 4),
        ItemId.YAMA_ONIGIRI to FoodEffect(10, 4, 60, 4, healing = 2.0, consumeSeconds = 0.7f),
        ItemId.OZONI to FoodEffect(35, 11, 140, 8, potion = DishPotion.ABSORPTION, potionSeconds = 60, offhandResistance = 4),
        ItemId.KUMA_KUSHI to FoodEffect(15, 5, 80, 6, potion = DishPotion.STRENGTH, potionSeconds = 30),
        ItemId.ISHIKARI_NABE to FoodEffect(45, 14, 160, 9, healing = 6.0, curesSneeze = true, offhandResistance = 5),
        ItemId.KUMA_NABE to FoodEffect(50, 15, 180, 10, healing = 8.0, potion = DishPotion.STRENGTH, potionSeconds = 90, curesSneeze = true, offhandResistance = 5),
        ItemId.YOSENABE to FoodEffect(60, 16, 200, 11, offhandResistance = 6, shareNearby = true)
    )

    operator fun get(itemId: ItemId?): FoodEffect? = itemId?.let(effects::get)

    fun scaledHealing(base: Double, qualityTier: Int) = base * qualityTier.coerceIn(1, 3)

    fun receivesSharedWarmth(distanceSquared: Double, alive: Boolean, frozen: Boolean, downed: Boolean): Boolean =
        alive && !frozen && !downed && distanceSquared <= SHARE_RADIUS * SHARE_RADIUS
}
