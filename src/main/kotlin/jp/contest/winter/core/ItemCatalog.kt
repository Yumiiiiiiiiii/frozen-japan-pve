package jp.contest.winter.core

import io.papermc.paper.datacomponent.DataComponentTypes
import jp.contest.winter.api.ItemCategory
import jp.contest.winter.api.ItemId
import jp.contest.winter.skill.SkillServiceImpl
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.Plugin

class ItemCatalog(private val plugin: Plugin, private val skills: SkillServiceImpl) : Listener {
    internal data class Entry(
        val key: String,
        val displayName: String,
        val category: ItemCategory,
        val create: (SkillServiceImpl) -> ItemStack
    )

    private class Page(val index: Int, val items: List<Entry>) : InventoryHolder {
        lateinit var contents: Inventory
        override fun getInventory(): Inventory = contents
    }

    fun open(player: Player, index: Int = 0) {
        val items = pages[index]
        val holder = Page(index, items)
        val inv = Bukkit.createInventory(holder, 54, Component.text("ゲームアイテム ${index + 1}/${pages.size}"))
        holder.contents = inv
        items.forEachIndexed { slot, entry -> inv.setItem(slot, entry.create(skills)) }
        if (index > 0) inv.setItem(PREVIOUS, button(Material.ARROW, "前のページ"))
        if (index < pages.lastIndex) inv.setItem(NEXT, button(Material.ARROW, "次のページ"))
        inv.setItem(CLOSE, button(Material.BARRIER, "閉じる"))
        player.openInventory(inv)
    }

    fun closeAll() {
        Bukkit.getOnlinePlayers().forEach { player ->
            if (player.openInventory.topInventory.holder is Page) player.closeInventory()
        }
    }

    @EventHandler
    fun onDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is Page) event.isCancelled = true
    }

    @EventHandler
    fun onClick(event: InventoryClickEvent) {
        val page = event.view.topInventory.holder as? Page ?: return
        event.isCancelled = true
        val player = event.whoClicked as? Player ?: return
        if (!WinterPermissions.hasAdmin(player)) return
        val slot = event.rawSlot
        val entry = page.items.getOrNull(slot)
        if (entry != null) {
            val stack = entry.create(skills)
            val amount = when (event.click) {
                ClickType.LEFT -> 1
                ClickType.SHIFT_LEFT -> stack.maxStackSize
                ClickType.RIGHT -> minOf(16, stack.maxStackSize)
                else -> return
            }
            stack.amount = amount
            val received = amount - player.inventory.addItem(stack).values.sumOf { it.amount }
            player.sendActionBar(Component.text(
                if (received > 0) "${entry.displayName} ×$received を取得しました。" else "インベントリに空きがありません。"
            ))
        } else {
            if (event.click != ClickType.LEFT) return
            val target = when (slot) {
                PREVIOUS -> (page.index - 1).takeIf { it in pages.indices } ?: return
                NEXT -> (page.index + 1).takeIf { it in pages.indices } ?: return
                CLOSE -> null
                else -> return
            }
            // クリック処理中の View 切り替えは次 tick に行う。
            Bukkit.getScheduler().runTask(plugin, Runnable {
                if (!player.isOnline || player.openInventory.topInventory.holder !== page) return@Runnable
                if (target == null) player.closeInventory() else open(player, target)
            })
        }
        player.playSound(player.location, Sound.UI_BUTTON_CLICK, 0.65f, 1.2f)
    }

    private fun button(material: Material, label: String): ItemStack =
        ItemStack.of(material).apply { setData(DataComponentTypes.ITEM_NAME, Component.text(label)) }

    companion object {
        private const val PREVIOUS = 45
        private const val CLOSE = 49
        private const val NEXT = 53
        internal fun <T> paginate(items: List<T>): List<List<T>> = items.chunked(45)
        internal val entries = buildList {
            ItemId.entries.forEach { id ->
                add(Entry(id.key, id.displayName, id.category) { it.createItem(id) })
            }
            add(Entry("yaminabe", "温かい闇鍋", ItemCategory.FOOD) { it.createYaminabe() })
        }.sortedBy { it.category.ordinal }
        internal val pages = paginate(entries)
    }
}
