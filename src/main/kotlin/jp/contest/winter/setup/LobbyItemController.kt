package jp.contest.winter.setup

import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.ItemLore
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SessionService
import jp.contest.winter.ui.dialog.DialogService
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.NamespacedKey
import jp.contest.winter.skill.ItemLooks
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType

/**
 * ロビー待機中に自動配布し、右クリックで LobbyDialog を開く「ゲーム設定アイテム」コントローラ。
 */
class LobbyItemController(
    private val sessionProvider: () -> SessionService,
    private val dialogService: DialogService
) : Listener {

    private val mm = MiniMessage.miniMessage()
    private val lobbyItemKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_lobby_menu_item")

    fun createLobbyMenuItem(): ItemStack {
        val stack = ItemStack.of(Material.CLOCK)
        stack.setData(
            DataComponentTypes.CUSTOM_NAME,
            mm.deserialize("<!italic><gold><bold>ゲーム設定・出撃メニュー</bold></gold>")
        )
        stack.setData(
            DataComponentTypes.LORE,
            ItemLore.lore(
                listOf(
                    mm.deserialize("<!italic><gray>右クリックで時間プリセット選択・ゲーム開始</gray>"),
                    mm.deserialize("<!italic><gray>コマンド: /winter lobby</gray>")
                )
            )
        )
        ItemLooks.apply(stack, "lobby_menu")
        stack.editPersistentDataContainer { pdc ->
            pdc.set(lobbyItemKey, PersistentDataType.BYTE, 1.toByte())
        }
        return stack
    }

    fun isLobbyMenuItem(stack: ItemStack?): Boolean {
        if (stack == null || stack.type.isAir) return false
        return stack.persistentDataContainer.get(lobbyItemKey, PersistentDataType.BYTE) == 1.toByte()
    }

    fun giveIfMissing(player: Player) {
        if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) return
        val hasItem = player.inventory.contents.any { isLobbyMenuItem(it) }
        if (!hasItem) {
            player.inventory.addItem(createLobbyMenuItem())
        }
    }

    fun giveToAllOnline() {
        Bukkit.getOnlinePlayers().forEach { giveIfMissing(it) }
    }

    fun removeFromAllOnline() {
        Bukkit.getOnlinePlayers().forEach(::removeFrom)
    }

    internal fun removeFrom(player: Player) {
        val inv = player.inventory
        for (slot in 0 until inv.size) {
            if (isLobbyMenuItem(inv.getItem(slot))) {
                inv.setItem(slot, null)
            }
        }
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        if (sessionProvider().phase == GamePhase.LOBBY) {
            giveIfMissing(event.player)
        }
    }

    @EventHandler
    fun onInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        if (!isLobbyMenuItem(event.item)) return
        event.isCancelled = true
        dialogService.openLobby(event.player)
    }
}
