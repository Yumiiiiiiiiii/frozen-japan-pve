package jp.contest.winter.skill

import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent
import jp.contest.winter.core.SessionDrops
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.ItemCategory
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SessionService
import jp.contest.winter.temp.TemperatureServiceImpl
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
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemConsumeEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import java.util.UUID

/**
 * カスタム料理の飲食効果と、福袋・防寒着・生の食材の使用操作を処理するリスナー。
 */
class ItemUseListener(
    private val plugin: JavaPlugin,
    private val skillService: SkillServiceImpl,
    private val temperatureService: TemperatureServiceImpl,
    private val sessionService: SessionService,
    private val inStageWorld: (Player) -> Boolean,
    private val isDownedProvider: (UUID) -> Boolean = { false }
) : Listener {

    private val mm = MiniMessage.miniMessage()
    private val quitSessionKey = NamespacedKey(PdcKeys.NAMESPACE, "item_quit_session")
    private val foodPotions = mutableMapOf<UUID, MutableSet<PotionEffectType>>()
    private var applyingFoodPotion = false
    private val coatEquipGuard = WinterCoatEquipGuard()
    private val pendingManualCoats = mutableMapOf<UUID, ItemStack>()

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
        pendingManualCoats.remove(player.uniqueId)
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
        equipFullWinterCoatSet(event.player, held, itemId, hand)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onCoatInventoryClick(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        if (event.view.type != InventoryType.CRAFTING && event.view.type != InventoryType.CREATIVE) return
        val incoming = when {
            event.action == InventoryAction.MOVE_TO_OTHER_INVENTORY &&
                event.clickedInventory == player.inventory && player.inventory.getItem(EquipmentSlot.CHEST).type.isAir ->
                event.currentItem
            event.slotType != InventoryType.SlotType.ARMOR || event.slot != CHEST_INVENTORY_SLOT -> return
            event.action == InventoryAction.HOTBAR_SWAP && event.click == ClickType.NUMBER_KEY ->
                player.inventory.getItem(event.hotbarButton)
            event.action == InventoryAction.HOTBAR_SWAP && event.click == ClickType.SWAP_OFFHAND ->
                player.inventory.itemInOffHand
            event.action in cursorEquipActions -> event.cursor
            else -> return
        }
        queueManualCoat(player, incoming)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onCoatInventoryDrag(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        val incoming = event.newItems.entries.firstOrNull { (rawSlot, _) ->
            event.view.getSlotType(rawSlot) == InventoryType.SlotType.ARMOR &&
                event.view.convertSlot(rawSlot) == CHEST_INVENTORY_SLOT
        }?.value
        queueManualCoat(player, incoming)
    }

    @EventHandler
    fun onArmorChanged(event: PlayerArmorChangeEvent) {
        val player = event.player
        if (event.slot != EquipmentSlot.CHEST || coatEquipGuard.isEquipping(player.uniqueId)) return
        val expected = pendingManualCoats[player.uniqueId] ?: return
        if (event.newItem.isSimilar(expected)) applyManualCoat(player, expected)
    }

    private fun queueManualCoat(player: Player, incoming: ItemStack?) {
        if (incoming == null || !WinterCoatLogic.isMainCoatItem(skillService.identifyItem(incoming))) return
        val expected = incoming.clone()
        pendingManualCoats[player.uniqueId] = expected
        // 同じ種類・状態の胴を交換すると装備変更通知が来ない場合もある。
        plugin.server.scheduler.runTask(plugin, Runnable { applyManualCoat(player, expected) })
    }

    private fun applyManualCoat(player: Player, expected: ItemStack) {
        val id = player.uniqueId
        if (pendingManualCoats[id] !== expected) return
        pendingManualCoats.remove(id)
        if (!player.isOnline || player.isDead) return
        val itemId = skillService.identifyItem(expected) ?: return
        equipFullWinterCoatSet(player, expected, itemId, EquipmentSlot.CHEST)
    }

    private fun equipFullWinterCoatSet(player: Player, coatItem: ItemStack, itemId: ItemId, source: EquipmentSlot) {
        val tier = WinterCoatLogic.coatTierOf(itemId) ?: return
        val inv = player.inventory
        val sourceItem = inv.getItem(source)
        if (!sourceItem.isSimilar(coatItem) || skillService.identifyItem(sourceItem) != itemId) return
        if (temperatureService.isFrozen(player.uniqueId) || isDownedProvider(player.uniqueId)) {
            player.sendActionBar(mm.deserialize("<red>行動不能中は防寒着を装備できません</red>"))
            return
        }

        coatEquipGuard.equip(player.uniqueId) {
            val currentStacks = coatSlots.mapNotNull { (kind, slot) ->
                inv.getItem(slot).takeUnless { it.type.isAir }?.let { kind to it }
            }.toMap()
            val chestAlreadyPlaced = source == EquipmentSlot.CHEST
            val plan = WinterCoatLogic.planFullEquip(tier, currentStacks.mapValues { skillService.identifyItem(it.value) }, chestAlreadyPlaced)
            if (plan.alreadyEquipped) {
                if (!chestAlreadyPlaced) {
                    player.sendActionBar(mm.deserialize("<yellow>すでに全身「${itemId.displayName}」を装備しています</yellow>"))
                }
                return@equip
            }

            val displaced = plan.slotsToReturn.map { currentStacks.getValue(it).clone() }
            val chest = sourceItem.clone().apply { amount = 1 }
            if (!chestAlreadyPlaced) {
                val remaining = sourceItem.clone().apply { amount -= 1 }
                inv.setItem(source, remaining.takeIf { it.amount > 0 })
            }
            skillService.cleanupCompanionCoatSubParts(player, 1)
            skillService.cleanupCompanionCoatSubParts(player, 2)
            if (WinterCoatLogic.isCompanionSubPart(ItemFactory.identifyItem(player.itemOnCursor))) {
                player.setItemOnCursor(null)
            }

            if (!chestAlreadyPlaced) inv.setItem(EquipmentSlot.CHEST, chest)
            for ((kind, slot) in coatSlots) {
                if (slot == EquipmentSlot.CHEST) continue
                inv.setItem(slot, skillService.createItem(plan.piecesToEquip.getValue(kind), 1))
            }
            if (displaced.isNotEmpty()) {
                inv.addItem(*displaced.toTypedArray()).values.forEach {
                    player.world.dropItemNaturally(player.location, it)
                }
            }

            val bonus = WinterCoatLogic.totalBonusC(tier).toInt()
            val equipSound = if (tier >= 2) Sound.ITEM_ARMOR_EQUIP_CHAIN else Sound.ITEM_ARMOR_EQUIP_LEATHER
            player.playSound(player.location, equipSound, 1.0f, 1.05f)
            player.sendActionBar(mm.deserialize(
                "<aqua><bold>${itemId.displayName}</bold></aqua> <green>を全身に装備しました。</green> <aqua>(耐寒+${bonus}℃)</aqua>"
            ))
        }
    }

    private companion object {
        const val CHEST_INVENTORY_SLOT = 38
        val cursorEquipActions = setOf(
            InventoryAction.PLACE_ALL, InventoryAction.PLACE_ONE, InventoryAction.PLACE_SOME, InventoryAction.SWAP_WITH_CURSOR
        )
        val coatSlots = mapOf(
            ArmorSlotKind.HEAD to EquipmentSlot.HEAD,
            ArmorSlotKind.CHEST to EquipmentSlot.CHEST,
            ArmorSlotKind.LEGS to EquipmentSlot.LEGS,
            ArmorSlotKind.FEET to EquipmentSlot.FEET
        )
    }

    private fun healPlayer(player: Player, amount: Double) {
        val maxHp = player.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0
        player.health = (player.health + amount).coerceAtMost(maxHp)
    }
}
