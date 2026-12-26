package jp.contest.winter.skill

import jp.contest.winter.core.SessionDrops
import jp.contest.winter.api.SessionService
import org.bukkit.block.Crafter
import org.bukkit.entity.Animals
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Dolphin
import org.bukkit.entity.ItemFrame
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockCookEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.block.CrafterCraftEvent
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.CraftItemEvent
import org.bukkit.event.inventory.FurnaceSmeltEvent
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.InventoryPickupItemEvent
import org.bukkit.event.inventory.InventoryMoveItemEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.inventory.PrepareItemCraftEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerInteractAtEntityEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack

/** バニラの設備や動物が素材の PDC を無視して処理する経路を止める。 */
internal class VanillaItemGuard(private val session: SessionService) : Listener {
    private val processors = setOf(
        InventoryType.FURNACE, InventoryType.BLAST_FURNACE, InventoryType.SMOKER, InventoryType.BREWING,
        InventoryType.MERCHANT, InventoryType.ANVIL, InventoryType.SMITHING, InventoryType.GRINDSTONE,
        InventoryType.STONECUTTER, InventoryType.CARTOGRAPHY, InventoryType.LOOM, InventoryType.ENCHANTING,
        InventoryType.CRAFTER
    )

    private fun isProtected(stack: ItemStack?) =
        NabeIngredients.protectsVanillaUse(ItemFactory.identifyItem(stack)) || ItemFactory.isYaminabe(stack)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlace(event: BlockPlaceEvent) {
        if (isProtected(event.itemInHand)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onEntityUse(event: PlayerInteractEntityEvent) {
        val target = event.rightClicked
        if (target !is Animals && target !is Dolphin && target !is ArmorStand && target !is ItemFrame) return
        val inventory = event.player.inventory
        val held = if (event.hand == EquipmentSlot.HAND) inventory.itemInMainHand else inventory.itemInOffHand
        if (isProtected(held)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onEntityUseAt(event: PlayerInteractAtEntityEvent) = onEntityUse(event)

    @EventHandler
    fun onPrepareCraft(event: PrepareItemCraftEvent) {
        if (event.inventory.matrix.any(::isProtected)) event.inventory.result = null
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onCraft(event: CraftItemEvent) {
        if (event.inventory.matrix.any(::isProtected)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onCrafterCraft(event: CrafterCraftEvent) {
        val crafter = event.block.state as? Crafter ?: return
        if (crafter.inventory.contents.any(::isProtected)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onClick(event: InventoryClickEvent) {
        val top = event.view.topInventory
        if (top.type !in processors) return
        if (event.clickedInventory != top) {
            if (event.action == InventoryAction.MOVE_TO_OTHER_INVENTORY && isProtected(event.currentItem)) {
                event.isCancelled = true
            }
            return
        }
        val incoming = when (event.click) {
            ClickType.NUMBER_KEY -> event.view.bottomInventory.getItem(event.hotbarButton)
            ClickType.SWAP_OFFHAND -> event.whoClicked.equipment?.itemInOffHand
            else -> event.cursor
        }
        if (isProtected(incoming)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onDrag(event: InventoryDragEvent) {
        val top = event.view.topInventory
        if (top.type in processors && event.rawSlots.any { it < top.size } &&
            isProtected(event.oldCursor)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onMove(event: InventoryMoveItemEvent) {
        if (event.destination.type in processors && isProtected(event.item)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onCook(event: BlockCookEvent) {
        if (isProtected(event.source)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onSmelt(event: FurnaceSmeltEvent) = onCook(event)

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onDrop(event: PlayerDropItemEvent) {
        if (isProtected(event.itemDrop.itemStack)) SessionDrops.tagOverflow(event.itemDrop, session.sessionId)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onHopperPickup(event: InventoryPickupItemEvent) {
        if (isProtected(event.item.itemStack)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onMobPickup(event: EntityPickupItemEvent) {
        if (event.entity !is Player && isProtected(event.item.itemStack)) event.isCancelled = true
    }
}
