package jp.contest.winter.skill

import jp.contest.winter.core.SessionDrops
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.ItemCategory
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SessionService
import jp.contest.winter.temp.TemperatureServiceImpl
import jp.contest.winter.world.BaseDefenseServiceImpl
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Sound
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.EntityPotionEffectEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemConsumeEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import java.util.UUID

/**
 * カスタム料理の飲食効果と、福袋・防寒着・生の食材の使用操作を処理するリスナー。
 */
class ItemUseListener(
    private val skillService: SkillServiceImpl,
    private val temperatureService: TemperatureServiceImpl,
    private val baseDefenseService: BaseDefenseServiceImpl,
    private val sessionService: SessionService,
    private val inStageWorld: (Player) -> Boolean,
    private val isDownedProvider: (UUID) -> Boolean = { false }
) : Listener {

    private val mm = MiniMessage.miniMessage()
    private val quitSessionKey = NamespacedKey(PdcKeys.NAMESPACE, "item_quit_session")
    private val foodPotions = mutableMapOf<UUID, MutableSet<PotionEffectType>>()
    private var applyingFoodPotion = false

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun validateConsumption(event: PlayerItemConsumeEvent) {
        val item = ItemFactory.identifyItem(event.item)
        if (NabeIngredients.isProtectedRaw(item) ||
            ((item?.category == ItemCategory.FOOD || ItemFactory.isYaminabe(event.item)) &&
                (!canUse(event.player) || !skillService.isCurrentSessionItem(event.item)))) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onConsume(event: PlayerItemConsumeEvent) {
        val player = event.player
        val item = event.item
        val qualityTier = ItemFactory.getQualityTier(item)
        val durationMultiplier = 1.0 + (qualityTier - 1) * 0.25

        if (ItemFactory.isYaminabe(item)) {
            temperatureService.healBodyTemperature(player.uniqueId, 15.0)
            temperatureService.addWarmthBuff(player.uniqueId, 4.0, (60 * durationMultiplier).toInt(), null)
            player.sendActionBar(mm.deserialize("<dark_purple>温かい闇鍋で少し温まった！</dark_purple> <aqua>(耐寒 +4℃)</aqua>"))
            return
        }

        val itemId = skillService.identifyItem(item) ?: return
        FoodEffects[itemId]?.let { effect ->
            applyDish(player, itemId, effect, qualityTier)
            return
        }
        when (itemId) {
            ItemId.ROASTED_SWEET_POTATO -> {
                temperatureService.healBodyTemperature(player.uniqueId, 15.0)
                healPlayer(player, FoodEffects.scaledHealing(2.0, qualityTier))
                player.sendActionBar(mm.deserialize("<gold>焼き芋でホクホク温まった！</gold> <aqua>(体温 +15)</aqua>"))
            }
            ItemId.TONJIRU -> {
                temperatureService.healBodyTemperature(player.uniqueId, 30.0)
                temperatureService.addWarmthBuff(player.uniqueId, 10.0, (120 * durationMultiplier).toInt(), itemId)
                temperatureService.cureSneeze(player)
                player.sendActionBar(mm.deserialize("<yellow>豚汁で芯から温まった！</yellow> <aqua>(耐寒 +10℃)</aqua>"))
            }
            ItemId.ODEN -> {
                temperatureService.healBodyTemperature(player.uniqueId, 45.0)
                healPlayer(player, FoodEffects.scaledHealing(6.0, qualityTier))
                temperatureService.addWarmthBuff(player.uniqueId, 12.0, (150 * durationMultiplier).toInt(), itemId)
                temperatureService.cureSneeze(player)
                player.sendActionBar(mm.deserialize("<gold>おでんで体力と体温が回復！</gold> <aqua>(耐寒 +12℃)</aqua>"))
            }
            ItemId.AMAZAKE -> {
                temperatureService.healBodyTemperature(player.uniqueId, 25.0)
                temperatureService.addWarmthBuff(player.uniqueId, 6.0, (90 * durationMultiplier).toInt(), itemId)
                temperatureService.cureSneeze(player)
                applyFoodPotion(player, PotionEffectType.SPEED, (300 * durationMultiplier).toInt())
                player.sendActionBar(mm.deserialize("<light_purple>甘酒でスッキリ！</light_purple> <green>(くしゃみ解除＆速度UP)</green>"))
            }
            ItemId.SUPREME_NABE -> {
                temperatureService.setBodyTemperature(player.uniqueId, 100.0)
                healPlayer(player, FoodEffects.scaledHealing(10.0, qualityTier))
                temperatureService.addWarmthBuff(player.uniqueId, 18.0, (240 * durationMultiplier).toInt(), itemId)
                temperatureService.cureSneeze(player)
                player.sendActionBar(mm.deserialize("<gold><bold>極上鍋で体温全快！</bold></gold> <aqua>(耐寒 +18℃)</aqua>"))
            }
            else -> Unit
        }
    }

    private fun applyDish(eater: Player, item: ItemId, effect: FoodEffect, qualityTier: Int) {
        val id = eater.uniqueId
        val duration = effect.duration(effect.warmthSeconds, qualityTier)
        val warmth = "<aqua>体温 +${effect.bodyTemperature} / 耐寒 +${effect.resistance}℃</aqua>"
        fun warm(player: Player) {
            temperatureService.healBodyTemperature(player.uniqueId, effect.bodyTemperature.toDouble())
            temperatureService.addWarmthBuff(player.uniqueId, effect.resistance.toDouble(), duration, item)
        }

        warm(eater)
        if (effect.healing > 0.0) healPlayer(eater, effect.scaledHealing(qualityTier))
        effect.potion?.let { potion ->
            val type = when (potion) {
                DishPotion.REGENERATION -> PotionEffectType.REGENERATION
                DishPotion.HASTE -> PotionEffectType.HASTE
                DishPotion.NIGHT_VISION -> PotionEffectType.NIGHT_VISION
                DishPotion.ABSORPTION -> PotionEffectType.ABSORPTION
                DishPotion.STRENGTH -> PotionEffectType.STRENGTH
            }
            applyFoodPotion(eater, type, effect.duration(effect.potionSeconds * 20, qualityTier))
        }
        eater.sendActionBar(mm.deserialize("<gold>${item.displayName}で温まった！</gold> $warmth"))
        if (!effect.shareNearby) return

        val origin = eater.location
        val participants = sessionService.getParticipants()
        for (ally in eater.world.players) {
            val allyId = ally.uniqueId
            if (allyId == id || allyId !in participants ||
                ally.gameMode == GameMode.SPECTATOR || ally.gameMode == GameMode.CREATIVE) continue
            if (!FoodEffects.receivesSharedWarmth(
                    ally.location.distanceSquared(origin), !ally.isDead,
                    temperatureService.isFrozen(allyId), isDownedProvider(allyId)
                )
            ) continue
            warm(ally)
            ally.sendActionBar(mm.deserialize("<gold>仲間と寄せ鍋を分け合って温まった！</gold> $warmth"))
        }
    }

    private fun applyFoodPotion(player: Player, type: PotionEffectType, duration: Int) {
        val current = player.getPotionEffect(type)
        if (current != null && (current.amplifier > 0 || current.duration < 0 || current.duration >= duration)) return
        applyingFoodPotion = true
        try {
            if (player.addPotionEffect(PotionEffect(type, duration, 0, false, true, true))) {
                foodPotions.getOrPut(player.uniqueId) { mutableSetOf() }.add(type)
            }
        } finally {
            applyingFoodPotion = false
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPotionChanged(event: EntityPotionEffectEvent) {
        if (applyingFoodPotion || !event.isOverride && event.newEffect != null) return
        val owned = foodPotions[event.entity.uniqueId] ?: return
        owned.remove(event.modifiedType)
        if (owned.isEmpty()) foodPotions.remove(event.entity.uniqueId)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val player = event.player
        clearFoodPotions(player)
        if (player.uniqueId in sessionService.getParticipants()) {
            player.persistentDataContainer.set(quitSessionKey, PersistentDataType.STRING, sessionService.sessionId)
        }
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val data = event.player.persistentDataContainer
        val previous = data.get(quitSessionKey, PersistentDataType.STRING) ?: return
        data.remove(quitSessionKey)
        if (previous != sessionService.sessionId) skillService.removeSessionItems(event.player)
    }

    @EventHandler
    fun onChangeWorld(event: PlayerChangedWorldEvent) {
        if (sessionService.phase != GamePhase.TRANSITIONING && !inStageWorld(event.player)) clearFoodPotions(event.player)
    }

    internal fun clearFoodPotions(player: Player) {
        foodPotions.remove(player.uniqueId)?.forEach(player::removePotionEffect)
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onUseNewItem(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        val hand = event.hand ?: return
        val held = event.item ?: return
        val item = ItemFactory.identifyItem(held)
        // カイロは気温サービスが両手の重複と行動不能を確認し、バニラの使用も取り消す。
        if (item == ItemId.HAND_WARMER) return
        if (item != ItemId.FUKUBUKURO) {
            if (NabeIngredients.protectsVanillaUse(item)) {
                if (item?.category != ItemCategory.FOOD) event.setUseItemInHand(Event.Result.DENY)
                when (event.clickedBlock?.type) {
                    Material.COMPOSTER, Material.FLOWER_POT, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
                    Material.CAULDRON, Material.WATER_CAULDRON, Material.LAVA_CAULDRON,
                    Material.POWDER_SNOW_CAULDRON -> event.isCancelled = true
                    else -> Unit
                }
            }
            return
        }
        val player = event.player
        val inventory = player.inventory
        event.setUseInteractedBlock(Event.Result.DENY)
        val allowedByBlock = event.action != Action.RIGHT_CLICK_BLOCK || event.useItemInHand() != Event.Result.DENY
        event.setUseItemInHand(Event.Result.DENY)
        if (hand == EquipmentSlot.OFF_HAND && ItemFactory.identifyItem(inventory.itemInMainHand) == item) return
        if (!allowedByBlock) return

        val cooldownItem = ItemId.FUKUBUKURO.baseMaterial
        if (!canUse(player) || !skillService.isCurrentSessionItem(held) || player.hasCooldown(cooldownItem)) return
        val current = if (hand == EquipmentSlot.HAND) inventory.itemInMainHand else inventory.itemInOffHand
        if (!current.isSimilar(held)) return
        // 両手の操作が届いた場合も一度のクリックで開けるのは1個だけ。
        player.setCooldown(cooldownItem, 2)
        val remaining = current.takeIf { it.amount > 1 }?.clone()?.apply { amount -= 1 }
        if (hand == EquipmentSlot.HAND) inventory.setItemInMainHand(remaining)
        else inventory.setItemInOffHand(remaining)

        val rewards = FukubukuroLoot.open()
        val stacks = rewards.map { skillService.createItem(it.item, it.amount) }
        inventory.addItem(*stacks.toTypedArray()).values.forEach {
            SessionDrops.drop(player.world, player.location, it, sessionService.sessionId)
        }
        val names = rewards.joinToString("、") { "${it.item.displayName} ×${it.amount}" }
        player.playSound(player.location, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.2f)
        player.sendMessage(mm.deserialize("<gold>福袋を開けた！</gold> <white>$names</white>"))
    }

    private fun isIncapacitated(player: Player): Boolean =
        player.isDead || player.gameMode == GameMode.SPECTATOR ||
            temperatureService.isFrozen(player.uniqueId) || isDownedProvider(player.uniqueId)

    internal fun canUse(player: Player): Boolean =
        sessionService.phase == GamePhase.ACTIVE && player.gameMode != GameMode.CREATIVE &&
            inStageWorld(player) && player.uniqueId in sessionService.getParticipants() && !isIncapacitated(player)

    @EventHandler(priority = EventPriority.HIGH)
    fun onUseWinterCoat(event: PlayerInteractEvent) {
        val hand = event.hand ?: return
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) return
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        val held = event.item ?: return
        val itemId = skillService.identifyItem(held) ?: return
        if (!WinterCoatLogic.isMainCoatItem(itemId)) return

        event.isCancelled = true
        val player = event.player
        if (temperatureService.isFrozen(player.uniqueId) || isDownedProvider(player.uniqueId)) {
            player.sendActionBar(mm.deserialize("<red>行動不能中は装備を変更できません</red>"))
            return
        }

        val targetTier = WinterCoatLogic.coatTierOf(itemId) ?: return
        val inv = player.inventory
        val currentStacks = mapOf(
            ArmorSlotKind.HEAD to inv.helmet,
            ArmorSlotKind.CHEST to inv.chestplate,
            ArmorSlotKind.LEGS to inv.leggings,
            ArmorSlotKind.FEET to inv.boots
        )
        val currentIds = currentStacks.mapValues { (_, stack) -> skillService.identifyItem(stack) }
        val plan = WinterCoatLogic.planFullEquip(targetTier, currentIds)
        if (plan.alreadyEquipped) {
            player.sendActionBar(mm.deserialize("<yellow>すでに全身「${itemId.displayName}」を装着しています</yellow>"))
            return
        }

        // 手持ちの防寒着を1個消費
        if (held.amount <= 1) {
            if (hand == EquipmentSlot.HAND) inv.setItemInMainHand(null) else inv.setItemInOffHand(null)
        } else {
            held.amount -= 1
        }

        // インベントリ内に残っている付随サブパーツを整理（増殖防止）
        skillService.cleanupCompanionCoatSubParts(player, 1)
        skillService.cleanupCompanionCoatSubParts(player, 2)

        // 既存スロットの非サブパーツ（バニラ防具や旧代表防寒着）を安全に退避
        val toReturn = mutableListOf<ItemStack>()
        for (slot in plan.slotsToReturn) {
            val existing = currentStacks[slot] ?: continue
            if (!existing.type.isAir) toReturn.add(existing.clone())
        }

        // 全身4部位を装着
        inv.setHelmet(skillService.createItem(plan.piecesToEquip.getValue(ArmorSlotKind.HEAD), 1))
        inv.setChestplate(skillService.createItem(plan.piecesToEquip.getValue(ArmorSlotKind.CHEST), 1))
        inv.setLeggings(skillService.createItem(plan.piecesToEquip.getValue(ArmorSlotKind.LEGS), 1))
        inv.setBoots(skillService.createItem(plan.piecesToEquip.getValue(ArmorSlotKind.FEET), 1))

        if (toReturn.isNotEmpty()) {
            val leftovers = inv.addItem(*toReturn.toTypedArray())
            leftovers.values.forEach { player.world.dropItemNaturally(player.location, it) }
        }

        val bonus = WinterCoatLogic.totalBonusC(targetTier).toInt()
        val equipSound = if (targetTier >= 2) Sound.ITEM_ARMOR_EQUIP_CHAIN else Sound.ITEM_ARMOR_EQUIP_LEATHER
        player.playSound(player.location, equipSound, 1.0f, 1.05f)
        player.sendActionBar(
            mm.deserialize("<aqua><bold>${itemId.displayName}</bold></aqua> <green>を全身に装着しました！</green> <aqua>(耐寒 +${bonus}℃)</aqua>")
        )
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onHearthFirewoodInteract(event: PlayerInteractEntityEvent) {
        // 大囲炉裏は InteractionEntity を廃止し DialogStationController の PlayerInteractEvent（分割納品）へ一本化
        return
    }

    private fun healPlayer(player: Player, amount: Double) {
        val maxHp = player.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0
        player.health = (player.health + amount).coerceAtMost(maxHp)
    }
}
