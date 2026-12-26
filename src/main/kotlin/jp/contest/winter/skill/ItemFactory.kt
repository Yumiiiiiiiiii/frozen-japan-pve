package jp.contest.winter.skill

import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.Consumable
import io.papermc.paper.datacomponent.item.DyedItemColor
import io.papermc.paper.datacomponent.item.FoodProperties
import io.papermc.paper.datacomponent.item.ItemAttributeModifiers
import io.papermc.paper.datacomponent.item.ItemLore
import io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.PdcKeys
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.inventory.EquipmentSlotGroup
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType

/**
 * Paper DataComponentTypes + PDC を用いたカスタムアイテム生成・識別ファクトリ。
 * 旧 ItemMeta 多用を避け、DataComponentTypes で表示名・Lore・飲食効果・装備色を設定する。
 */
object ItemFactory {

    private val mm = MiniMessage.miniMessage()

    const val STARTER_BLADE_ATTACK_DAMAGE: Double = 5.5
    const val STARTER_BLADE_ATTACK_SPEED: Double = 1.7
    const val T1_COAT_COLOR_RGB: Int = 0x2B4C7E
    const val T2_COAT_COLOR_RGB: Int = 0x2899B8

    val STARTER_STONE_TOOLS: List<Material> = listOf(
        Material.STONE_AXE,
        Material.STONE_PICKAXE,
        Material.STONE_SHOVEL
    )

    val KEY_QUALITY_TIER: NamespacedKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_quality_tier")
    val KEY_YAMINABE: NamespacedKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_yaminabe")
    val KEY_STARTER_TOOL: NamespacedKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_starter_tool")
    val KEY_COAT_TIER: NamespacedKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_coat_tier")
    val KEY_COAT_SLOT: NamespacedKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_coat_slot")

    fun createItem(itemId: ItemId, amount: Int = 1, qualityTier: Int = 1): ItemStack {
        val safeTier = qualityTier.coerceIn(1, 3)
        val stack = ItemStack.of(itemId.baseMaterial)
        stack.amount = amount.coerceIn(1, 64)

        val qualityPrefix = when (safeTier) {
            3 -> "<gold>極上・</gold>"
            2 -> "<yellow>特製・</yellow>"
            else -> ""
        }
        val nameColor = when (itemId) {
            ItemId.BINCHOTAN -> "<gray>"
            ItemId.YUNOHANA -> "<yellow>"
            ItemId.HAND_WARMER -> "<gold>"
            ItemId.FIREWOOD -> "<gold>"
            ItemId.SCRAP -> "<gray>"
            ItemId.SNOW_VEGETABLE -> "<green>"
            ItemId.ROASTED_SWEET_POTATO -> "<gold>"
            ItemId.TONJIRU -> "<yellow>"
            ItemId.ODEN -> "<gold>"
            ItemId.AMAZAKE -> "<light_purple>"
            ItemId.SUPREME_NABE -> "<red><bold>"
            ItemId.FRESH_MOCHI -> "<white>"
            ItemId.ROASTED_MOCHI -> "<gold><bold>"
            ItemId.ZUNDA_MOCHI -> "<green><bold>"
            ItemId.ROASTED_BEANS -> "<yellow>"
            ItemId.MOCHI_LAUNCHER -> "<aqua><bold>"
            ItemId.BEAN_MACHINE_GUN -> "<gold><bold>"
            ItemId.WINTER_COAT_T1,
            ItemId.WINTER_COAT_T1_HEAD,
            ItemId.WINTER_COAT_T1_LEGS,
            ItemId.WINTER_COAT_T1_FEET -> "<aqua>"
            ItemId.WINTER_COAT_T2,
            ItemId.WINTER_COAT_T2_HEAD,
            ItemId.WINTER_COAT_T2_LEGS,
            ItemId.WINTER_COAT_T2_FEET -> "<blue><bold>"
            ItemId.REPAIR_KIT -> "<green>"
            ItemId.KOTATSU_TRAP -> "<red><bold>"
            ItemId.KARAKURI_SNOWMAN_KIT -> "<aqua><bold>"
            ItemId.RESCUE_DOG_WHISTLE -> "<gold><bold>"
            ItemId.SNOW_VEHICLE -> "<aqua><bold>"
            ItemId.STARTER_WINTER_BLADE -> "<aqua><bold>"
            ItemId.RIVER_FISH -> "<aqua>"
            ItemId.RICE -> "<white>"
            ItemId.WILD_MUSHROOM -> "<green>"
            ItemId.BEAR_MEAT -> "<red>"
            ItemId.OLD_COIN -> "<gold>"
            ItemId.NANAKUSA_GAYU, ItemId.YAMA_ONIGIRI -> "<green>"
            ItemId.GRILLED_FISH, ItemId.KINOKO_JIRU -> "<yellow>"
            ItemId.OZONI, ItemId.ISHIKARI_NABE, ItemId.KUMA_KUSHI -> "<gold>"
            ItemId.KUMA_NABE -> "<red>"
            ItemId.YOSENABE -> "<gold><bold>"
            ItemId.OMAMORI -> "<light_purple><bold>"
            ItemId.FUKUBUKURO -> "<red><bold>"
        }

        val closeTag = if (nameColor.contains("<bold>")) "</bold></${nameColor.substringAfter('<').substringBefore('>')}>" else "</${nameColor.substringAfter('<').substringBefore('>')}>"
        stack.setData(
            DataComponentTypes.CUSTOM_NAME,
            mm.deserialize("<!italic>$qualityPrefix$nameColor${itemId.displayName}$closeTag")
        )

        val loreLines = buildLore(itemId, safeTier).map { mm.deserialize("<!italic>$it") }
        stack.setData(DataComponentTypes.LORE, ItemLore.lore(loreLines))

        ItemLooks.apply(stack, itemId.key)

        if (itemId.category == jp.contest.winter.api.ItemCategory.FOOD) {
            stack.unsetData(DataComponentTypes.USE_REMAINDER)
        }
        FoodEffects[itemId]?.let { effect ->
            stack.setData(
                DataComponentTypes.FOOD,
                FoodProperties.food().nutrition(effect.nutrition).saturation(0.8f).canAlwaysEat(true).build()
            )
            stack.setData(
                DataComponentTypes.CONSUMABLE,
                Consumable.consumable().consumeSeconds(effect.consumeSeconds)
                    .animation(if (itemId == ItemId.KINOKO_JIRU) ItemUseAnimation.DRINK else ItemUseAnimation.EAT)
                    .build()
            )
        }

        when (itemId) {
            ItemId.RIVER_FISH, ItemId.BEAR_MEAT -> {
                stack.unsetData(DataComponentTypes.FOOD)
                stack.unsetData(DataComponentTypes.CONSUMABLE)
            }
            ItemId.ROASTED_SWEET_POTATO -> {
                stack.setData(
                    DataComponentTypes.FOOD,
                    FoodProperties.food().nutrition(5).saturation(0.6f).canAlwaysEat(true).build()
                )
                stack.setData(
                    DataComponentTypes.CONSUMABLE,
                    Consumable.consumable().consumeSeconds(1.2f).animation(ItemUseAnimation.EAT).build()
                )
            }
            ItemId.TONJIRU -> {
                stack.setData(
                    DataComponentTypes.FOOD,
                    FoodProperties.food().nutrition(7).saturation(0.8f).canAlwaysEat(true).build()
                )
                stack.setData(
                    DataComponentTypes.CONSUMABLE,
                    Consumable.consumable().consumeSeconds(1.5f).animation(ItemUseAnimation.DRINK).build()
                )
            }
            ItemId.ODEN -> {
                stack.setData(
                    DataComponentTypes.FOOD,
                    FoodProperties.food().nutrition(8).saturation(0.9f).canAlwaysEat(true).build()
                )
                stack.setData(
                    DataComponentTypes.CONSUMABLE,
                    Consumable.consumable().consumeSeconds(1.5f).animation(ItemUseAnimation.EAT).build()
                )
            }
            ItemId.AMAZAKE -> {
                stack.setData(
                    DataComponentTypes.FOOD,
                    FoodProperties.food().nutrition(4).saturation(0.5f).canAlwaysEat(true).build()
                )
                stack.setData(
                    DataComponentTypes.CONSUMABLE,
                    Consumable.consumable().consumeSeconds(1.0f).animation(ItemUseAnimation.DRINK).build()
                )
            }
            ItemId.SUPREME_NABE -> {
                stack.setData(
                    DataComponentTypes.FOOD,
                    FoodProperties.food().nutrition(12).saturation(1.2f).canAlwaysEat(true).build()
                )
                stack.setData(
                    DataComponentTypes.CONSUMABLE,
                    Consumable.consumable().consumeSeconds(1.6f).animation(ItemUseAnimation.EAT).build()
                )
            }
            ItemId.STARTER_WINTER_BLADE -> {
                stack.setData(DataComponentTypes.UNBREAKABLE)
                val modifiers = ItemAttributeModifiers.itemAttributes()
                    .addModifier(
                        Attribute.ATTACK_DAMAGE,
                        AttributeModifier(
                            NamespacedKey(PdcKeys.NAMESPACE, "starter_blade_damage"),
                            STARTER_BLADE_ATTACK_DAMAGE - 1.0,
                            AttributeModifier.Operation.ADD_NUMBER,
                            EquipmentSlotGroup.MAINHAND
                        )
                    )
                    .addModifier(
                        Attribute.ATTACK_SPEED,
                        AttributeModifier(
                            NamespacedKey(PdcKeys.NAMESPACE, "starter_blade_speed"),
                            STARTER_BLADE_ATTACK_SPEED - 4.0,
                            AttributeModifier.Operation.ADD_NUMBER,
                            EquipmentSlotGroup.MAINHAND
                        )
                    )
                    .build()
                stack.setData(DataComponentTypes.ATTRIBUTE_MODIFIERS, modifiers)
            }
            ItemId.WINTER_COAT_T1,
            ItemId.WINTER_COAT_T1_HEAD,
            ItemId.WINTER_COAT_T1_LEGS,
            ItemId.WINTER_COAT_T1_FEET -> {
                stack.setData(DataComponentTypes.DYED_COLOR, DyedItemColor.dyedItemColor(Color.fromRGB(T1_COAT_COLOR_RGB)))
                stack.setData(DataComponentTypes.UNBREAKABLE)
                ItemLooks.applyWornAsset(stack, "coat_t1")
            }
            ItemId.WINTER_COAT_T2 -> {
                stack.setData(DataComponentTypes.UNBREAKABLE)
                ItemLooks.applyWornAsset(stack, "coat_t2")
            }
            ItemId.WINTER_COAT_T2_HEAD,
            ItemId.WINTER_COAT_T2_LEGS,
            ItemId.WINTER_COAT_T2_FEET -> {
                stack.setData(DataComponentTypes.DYED_COLOR, DyedItemColor.dyedItemColor(Color.fromRGB(T2_COAT_COLOR_RGB)))
                stack.setData(DataComponentTypes.UNBREAKABLE)
                ItemLooks.applyWornAsset(stack, "coat_t2")
            }
            ItemId.MOCHI_LAUNCHER, ItemId.BEAN_MACHINE_GUN -> {
                stack.setData(DataComponentTypes.UNBREAKABLE)
            }
            ItemId.SNOW_VEHICLE -> {
                stack.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true)
            }
            else -> Unit
        }

        if (safeTier >= 2 && itemId.category == jp.contest.winter.api.ItemCategory.FOOD) {
            stack.setData(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true)
        }

        stack.editPersistentDataContainer { pdc ->
            pdc.set(PdcKeys.ITEM_ID, PersistentDataType.STRING, itemId.key)
            pdc.set(KEY_QUALITY_TIER, PersistentDataType.INTEGER, safeTier)
            if (itemId == ItemId.MOCHI_LAUNCHER || itemId == ItemId.BEAN_MACHINE_GUN || itemId == ItemId.STARTER_WINTER_BLADE) {
                pdc.set(PdcKeys.WEAPON_ID, PersistentDataType.STRING, itemId.key)
            }
            WinterCoatLogic.coatTierOf(itemId)?.let { tier ->
                pdc.set(KEY_COAT_TIER, PersistentDataType.INTEGER, tier)
            }
            WinterCoatLogic.slotOf(itemId)?.let { slot ->
                pdc.set(KEY_COAT_SLOT, PersistentDataType.STRING, slot.name)
            }
        }
        return stack
    }

    /**
     * 初期配布用のバニラ石ツール（耐久無限＋セッション掃除用 PDC タグ付き）。
     */
    fun createStarterStoneTool(material: Material): ItemStack {
        val stack = ItemStack.of(material)
        stack.setData(DataComponentTypes.UNBREAKABLE)
        stack.editPersistentDataContainer { pdc ->
            pdc.set(KEY_STARTER_TOOL, PersistentDataType.BYTE, 1.toByte())
        }
        return stack
    }

    fun isStarterTool(itemStack: ItemStack?): Boolean {
        if (itemStack == null || itemStack.type.isAir) return false
        return itemStack.persistentDataContainer.get(KEY_STARTER_TOOL, PersistentDataType.BYTE) == 1.toByte()
    }

    /**
     * 未定義の食材組み合わせ時に生成する「温かい闇鍋」フォールバック。
     */
    fun createYaminabe(amount: Int = 1, qualityTier: Int = 1): ItemStack {
        val safeTier = qualityTier.coerceIn(1, 3)
        val stack = ItemStack.of(Material.SUSPICIOUS_STEW)
        stack.amount = amount.coerceIn(1, 64)
        stack.unsetData(DataComponentTypes.USE_REMAINDER)
        ItemLooks.apply(stack, "yaminabe")
        stack.setData(
            DataComponentTypes.CUSTOM_NAME,
            mm.deserialize("<!italic><dark_purple>温かい闇鍋</dark_purple>")
        )
        stack.setData(
            DataComponentTypes.LORE,
            ItemLore.lore(
                listOf(
                    mm.deserialize("<!italic><gray>何が溶けているか分からないが、不思議と温かい…</gray>"),
                    mm.deserialize("<!italic><aqua>体温 +15 / 耐寒 +4℃ (60秒)</aqua>")
                )
            )
        )
        stack.setData(
            DataComponentTypes.FOOD,
            FoodProperties.food().nutrition(4).saturation(0.4f).canAlwaysEat(true).build()
        )
        stack.setData(
            DataComponentTypes.CONSUMABLE,
            Consumable.consumable().consumeSeconds(1.5f).animation(ItemUseAnimation.DRINK).build()
        )
        stack.editPersistentDataContainer { pdc ->
            pdc.set(KEY_YAMINABE, PersistentDataType.BYTE, 1.toByte())
            pdc.set(KEY_QUALITY_TIER, PersistentDataType.INTEGER, safeTier)
        }
        return stack
    }

    fun identifyItem(itemStack: ItemStack?): ItemId? {
        if (itemStack == null || itemStack.type.isAir) return null
        val key = itemStack.persistentDataContainer.get(PdcKeys.ITEM_ID, PersistentDataType.STRING)
        return ItemId.fromKey(key)
    }

    fun isYaminabe(itemStack: ItemStack?): Boolean {
        if (itemStack == null || itemStack.type.isAir) return false
        return itemStack.persistentDataContainer.get(KEY_YAMINABE, PersistentDataType.BYTE) == 1.toByte()
    }

    fun getQualityTier(itemStack: ItemStack?): Int {
        if (itemStack == null || itemStack.type.isAir) return 1
        return (itemStack.persistentDataContainer.get(KEY_QUALITY_TIER, PersistentDataType.INTEGER) ?: 1)
            .coerceIn(1, 3)
    }

    private fun buildLore(itemId: ItemId, qualityTier: Int): List<String> {
        val base = when (itemId) {
            ItemId.BINCHOTAN -> listOf("<gray>大囲炉裏への納品で薪3本分、HP +40</gray>")
            ItemId.YUNOHANA -> listOf("<gray>携帯カイロの素材。大囲炉裏へ投入するとHPと味方の体温を回復</gray>")
            ItemId.HAND_WARMER -> listOf("<gray>右クリックで60秒間、耐寒 +12℃</gray>")
            ItemId.FIREWOOD -> listOf(
                "<gray>大囲炉裏で右クリック: HP・燃料を回復</gray>",
                "<gray>修復資材置き場に納品: +2 ポイント</gray>"
            )
            ItemId.SCRAP -> listOf(
                "<gray>技術クラフトや装備強化の資源</gray>",
                "<gray>修復資材置き場に納品: +2 ポイント</gray>"
            )
            ItemId.SNOW_VEGETABLE -> listOf(
                "<gray>雪の下で育った甘い冬野菜</gray>",
                "<gray>大鍋に入れて料理に使える</gray>"
            )
            ItemId.RIVER_FISH -> listOf("<gray>大鍋の食材。野盗の討伐や福袋で入手</gray>")
            ItemId.RICE -> listOf("<gray>大鍋の食材。野盗の討伐や福袋で入手</gray>")
            ItemId.WILD_MUSHROOM -> listOf("<gray>大鍋の食材。裏山での原木採取や福袋で入手</gray>")
            ItemId.BEAR_MEAT -> listOf("<gray>大鍋の食材。裏山の熊の討伐や福袋で入手</gray>")
            ItemId.OLD_COIN -> listOf("<gold>神社のお賽銭に使える</gold>", "<gray>野盗の討伐や福袋で入手</gray>")
            ItemId.NANAKUSA_GAYU, ItemId.GRILLED_FISH, ItemId.KINOKO_JIRU,
            ItemId.YAMA_ONIGIRI, ItemId.OZONI, ItemId.ISHIKARI_NABE,
            ItemId.KUMA_KUSHI, ItemId.KUMA_NABE, ItemId.YOSENABE -> checkNotNull(FoodEffects[itemId]).lore()
            ItemId.OMAMORI -> listOf(
                "<light_purple>所持中、寒さで氷漬けになるのを一度だけ防ぐ</light_purple>",
                "<aqua>体温が45に回復し、しばらく耐寒が上がる</aqua>",
                "<gray>神社のお賽銭で入手</gray>"
            )
            ItemId.FUKUBUKURO -> listOf(
                "<red>右クリックで開け、食材・料理・弾薬・古銭から景品を3回抽選</red>",
                "<gray>神社のお賽銭で入手</gray>"
            )
            ItemId.ROASTED_SWEET_POTATO -> listOf(
                "<gray>オフハンド所持: 耐寒 +5℃</gray>",
                "<aqua>食すと体温 +15 / 体力小回復</aqua>"
            )
            ItemId.TONJIRU -> listOf(
                "<aqua>耐寒 +10℃ (120秒) / 体温 +30</aqua>",
                "<yellow>氷漬けの仲間へ右クリックで即時解凍</yellow>"
            )
            ItemId.ODEN -> listOf(
                "<aqua>耐寒 +12℃ (150秒) / 体温 +45 / HP回復</aqua>",
                "<yellow>氷漬けの仲間へ右クリックで即時解凍</yellow>"
            )
            ItemId.AMAZAKE -> listOf(
                "<green>くしゃみデバフ即時治癒 / 移動速度UP</green>",
                "<aqua>耐寒 +6℃ (90秒) / 体温 +25</aqua>"
            )
            ItemId.SUPREME_NABE -> listOf(
                "<gold>最高級の温かい鍋料理</gold>",
                "<aqua>耐寒 +18℃ (240秒) / 体温全快 / HP大幅回復</aqua>"
            )
            ItemId.FRESH_MOCHI -> listOf(
                "<gray>お餅ランチャーの弾薬</gray>"
            )
            ItemId.ROASTED_MOCHI -> listOf(
                "<gold>熱々の焼き餅弾（上位弾薬）</gold>",
                "<gray>命中時: 追加ダメージ・野盗から資材1個確定ドロップ・雪鬼に高火力</gray>",
                "<gray>ランチャーでスニーク右クリックすると弾種を切替できます</gray>"
            )
            ItemId.ZUNDA_MOCHI -> listOf(
                "<green>黄緑のずんだ餡が絡んだお餅弾</green>",
                "<gray>着弾地点にずんだエリアを展開（半径3.8m / 7秒）</gray>",
                "<gray>範囲内の敵を強スロウ足止め＋持続ダメージ</gray>",
                "<gray>※餅詰まりクリティカル・大技キャンセルは発動しません</gray>",
                "<gray>ランチャーでスニーク右クリックすると弾種を切替できます</gray>"
            )
            ItemId.ROASTED_BEANS -> listOf(
                "<yellow>豆まきマシンガン専用の煎り大豆</yellow>",
                "<gray>鬼は外！雪鬼・子分に1.5倍ダメージ</gray>"
            )
            ItemId.MOCHI_LAUNCHER -> listOf(
                "<aqua>つきたて餅を射出する防衛兵器</aqua>",
                "<gray>弾薬: つきたて餅 / 焼き餅弾 / ずんだ餅弾 (スニーク右クリックで切替)</gray>"
            )
            ItemId.BEAN_MACHINE_GUN -> listOf(
                "<gold>福豆を高速連射する節分兵器（秒間10発）</gold>",
                "<gray>弾薬: 福豆（右クリック長押しでフルオート連射）</gray>",
                "<yellow>雪鬼・雪鬼の子分に 1.5倍 の鬼特効ダメージ！</yellow>"
            )
            ItemId.WINTER_COAT_T1 -> listOf(
                "<aqua>手に持って右クリック: 全身4部位に一括装着</aqua>",
                "<aqua>全身耐寒 +8℃ (各部位 +2℃)</aqua>",
                "<gray>はんてん・頭巾・雪沓セット</gray>"
            )
            ItemId.WINTER_COAT_T1_HEAD,
            ItemId.WINTER_COAT_T1_LEGS,
            ItemId.WINTER_COAT_T1_FEET -> listOf(
                "<aqua>装備部位耐寒 +2℃ (全身4部位で +8℃)</aqua>",
                "<gray>防寒着 T1 セット装備パーツ</gray>"
            )
            ItemId.WINTER_COAT_T2 -> listOf(
                "<aqua>手に持って右クリック: 全身4部位に一括装着</aqua>",
                "<aqua>全身耐寒 +16℃ (各部位 +4℃)</aqua>",
                "<gray>厚手ダウン全身セット</gray>"
            )
            ItemId.WINTER_COAT_T2_HEAD,
            ItemId.WINTER_COAT_T2_LEGS,
            ItemId.WINTER_COAT_T2_FEET -> listOf(
                "<aqua>装備部位耐寒 +4℃ (全身4部位で +16℃)</aqua>",
                "<gray>防寒着 T2 セット装備パーツ</gray>"
            )
            ItemId.STARTER_WINTER_BLADE -> listOf(
                "<aqua>雪国仕様の頑丈な護身用石鉈（耐久無限）</aqua>",
                "<gray>攻撃力: ${STARTER_BLADE_ATTACK_DAMAGE} / 序盤の野盗撃退に最適</gray>"
            )
            ItemId.REPAIR_KIT -> listOf(
                "<green>修復資材置き場に納品: +5 ポイント</green>"
            )
            ItemId.KOTATSU_TRAP -> listOf(
                "<red>地面を右クリックで設置（チーム上限 3台）</red>",
                "<yellow>野盗・雪鬼の子分を誘引し、最大3体まで寝落ち拘束</yellow>",
                "<aqua>周囲のプレイヤーに微弱な暖気ボーナス (+4℃)</aqua>",
                "<gray>※雪鬼には無効（接触すると一撃で破壊される）</gray>"
            )
            ItemId.KARAKURI_SNOWMAN_KIT -> listOf(
                "<aqua>右クリックで固定お餅砲台を設置（同時上限 2体）</aqua>",
                "<gray>射程15m内の最も拠点に近い敵へ伸びる餅弾を発射</gray>",
                "<yellow>温かい料理・飲み物を右クリックで差し入れて延長可</yellow>",
                "<gray>※自動砲台の餅弾は足止め専用（餅詰まりは発動しません）</gray>"
            )
            ItemId.RESCUE_DOG_WHISTLE -> listOf(
                "<gold>右クリックで町内会の救助犬を召喚（同時上限 1体）</gold>",
                "<gray>氷漬け救助 → ドロップ資材回収 → 索敵吠え(発光)</gray>",
                "<yellow>温かい料理・飲み物を右クリックで差し入れて延長可</yellow>"
            )
            ItemId.SNOW_VEHICLE -> listOf(
                "<aqua>地面を右クリックで雪上軽トラを召喚（同時上限 2台）</aqua>",
                "<gray>運転席右クリックで乗車 / WASD運転・Spaceブレーキ・Sneak降車</gray>",
                "<yellow>乗車中は車内防寒ボーナス (+9℃) ＆ 除雪バンパー突撃判定</yellow>",
                "<green>荷台右クリックで倉庫Dialog（一括積載・取り出し・拠点直接納品）</green>"
            )
        }
        return if (qualityTier > 1 && itemId.category == jp.contest.winter.api.ItemCategory.FOOD) {
            val effect = FoodEffects[itemId]
            val bonus = when {
                effect == null -> "効果時間・回復量UP"
                effect.healing > 0.0 -> "効果時間・体力回復量UP"
                else -> "効果時間UP"
            }
            base + "<gold>★ 品質ランク ${qualityTier}（${bonus}）</gold>"
        } else {
            base
        }
    }
}
