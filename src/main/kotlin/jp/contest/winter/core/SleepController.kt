package jp.contest.winter.core

import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.StationType
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.ui.hud.UiGlyphs
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.entity.Interaction
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.entity.EntityDismountEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerToggleSneakEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.persistence.PersistentDataType
import java.util.UUID

/**
 * 疑似就寝システム。
 * バニラベッドの制約（敵が近いと寝られない・朝スキップ）を回避するため、
 * 布団座標の InteractionEntity およびバニラベッド右クリック奪取で就寝状態を管理する。
 */
class SleepController(
    private val configProvider: () -> GameConfig,
    private val sessionService: SessionService,
    private val temperatureService: TemperatureService
) : Listener {

    private val config: GameConfig get() = configProvider()

    private val mm = MiniMessage.miniMessage()
    private val futonInteractionIds = mutableListOf<UUID>()
    private val futonTextDisplays = mutableListOf<Pair<UUID, TextDisplay>>()
    private var lastFutonKey: String = ""
    private val seatEntities = mutableMapOf<UUID, UUID>() // playerId -> seatEntityId

    fun spawnFutonInteractions(world: World, sessionId: String) {
        despawnFutonInteractions()
        val (initialComp, key) = buildFutonComponent()
        lastFutonKey = key
        for (futon in config.mapAnchors.futons) {
            val loc = futon.point.toLocation(world)
            loc.chunk.load(true)
            val entity = world.spawn(loc, Interaction::class.java) { interaction ->
                interaction.interactionWidth = 1.3f
                interaction.interactionHeight = 0.6f
                interaction.isResponsive = true
                interaction.isPersistent = false
                interaction.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
                interaction.persistentDataContainer.set(
                    PdcKeys.STATION_TYPE,
                    PersistentDataType.STRING,
                    StationType.FUTON.name
                )
                interaction.persistentDataContainer.set(PdcKeys.STATION_ID, PersistentDataType.STRING, futon.id)
            }
            futonInteractionIds.add(entity.uniqueId)

            val td = world.spawn(loc.clone().add(0.0, 1.2, 0.0), TextDisplay::class.java) { display ->
                display.text(initialComp)
                display.backgroundColor = Color.fromARGB(0, 0, 0, 0)
                display.billboard = Display.Billboard.VERTICAL
                display.viewRange = 0.95f
                display.isShadowed = true
                display.isPersistent = false
                display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            }
            futonTextDisplays.add(td.uniqueId to td)
        }
    }

    fun updateFutonDisplaysIfDirty() {
        if (futonTextDisplays.isEmpty()) return
        val (comp, key) = buildFutonComponent()
        if (key == lastFutonKey) return
        lastFutonKey = key
        for ((id, ref) in futonTextDisplays) {
            val td = ref.takeIf { it.isValid } ?: (Bukkit.getEntity(id) as? TextDisplay) ?: continue
            td.text(comp)
        }
    }

    private fun buildFutonComponent(): Pair<Component, String> {
        val sleep = sessionService.getSleepStatus()
        val canSleep = sessionService.currentStage.hasTimeLimit
        val key = "${sleep.sleepingCount}/${sleep.requiredCount}|$canSleep|${sessionService.phase}"
        val subLine = when {
            sessionService.springDisplay -> "<gold>春の朝を迎えました</gold>"
            sessionService.phase != GamePhase.ACTIVE -> "<gray>試合中に右クリックで就寝</gray>"
            canSleep -> "<yellow>右クリックで就寝</yellow>"
            else -> "<dark_gray>この節は就寝不可</dark_gray>"
        }
        val comp = Component.empty()
            .append(UiGlyphs.glyph(UiGlyphs.ICON_FUTON))
            .append(mm.deserialize(" <light_purple><bold>【布団】</bold></light_purple> <white>(${sleep.sleepingCount}/${sleep.requiredCount})</white>\n"))
            .append(mm.deserialize(subLine))
        return comp to key
    }

    fun despawnFutonInteractions() {
        for (id in futonInteractionIds) {
            Bukkit.getEntity(id)?.remove()
        }
        futonInteractionIds.clear()
        for ((id, ref) in futonTextDisplays) {
            ref.remove()
            Bukkit.getEntity(id)?.remove()
        }
        futonTextDisplays.clear()
        lastFutonKey = ""
    }

    fun toggleSleep(player: Player, anchorLocation: Location? = null): Boolean {
        return if (sessionService.isSleeping(player.uniqueId)) {
            wakePlayer(player.uniqueId, notify = true)
            false
        } else {
            tryEnterSleep(player, anchorLocation)
        }
    }

    fun tryEnterSleep(player: Player, anchorLocation: Location? = null): Boolean {
        if (sessionService.phase != GamePhase.ACTIVE) {
            player.sendMessage(mm.deserialize("<gray>現在セッションは進行中ではありません。</gray>"))
            return false
        }
        if (!sessionService.currentStage.hasTimeLimit) {
            player.sendMessage(mm.deserialize("<red>この節では就寝による進行スキップはできません。</red>"))
            return false
        }
        if (temperatureService.isFrozen(player.uniqueId)) {
            player.sendMessage(mm.deserialize("<aqua>氷漬け中のため就寝できません。</aqua>"))
            return false
        }
        if (player.isInsideVehicle) {
            player.sendMessage(mm.deserialize("<yellow>乗り物に乗ったままでは就寝できません。降りてから操作してください。</yellow>"))
            return false
        }

        if (sessionService.isSleeping(player.uniqueId)) {
            return true
        }

        val seatLoc = (anchorLocation ?: player.location).clone()
        val world = seatLoc.world ?: return false
        val seat: Entity = world.spawn(seatLoc, TextDisplay::class.java) { display ->
            display.viewRange = 0.0f
            display.isPersistent = false
            display.persistentDataContainer.set(
                PdcKeys.SESSION_ID,
                PersistentDataType.STRING,
                sessionService.sessionId
            )
        }
        seatEntities[player.uniqueId] = seat.uniqueId
        seat.addPassenger(player)
        sessionService.setSleeping(player.uniqueId, true)
        updateFutonDisplaysIfDirty()

        val status = sessionService.getSleepStatus()
        player.playSound(player.location, Sound.BLOCK_WOOD_PLACE, 0.6f, 0.85f)
        player.sendMessage(
            mm.deserialize(
                "<aqua>布団に入りました（スニークで起床）</aqua> " +
                    "<gray>[${status.sleepingCount}/${status.requiredCount}]</gray>"
            )
        )
        return true
    }

    fun wakePlayer(playerId: UUID, notify: Boolean = false) {
        val wasSleeping = sessionService.isSleeping(playerId)
        sessionService.setSleeping(playerId, false)
        updateFutonDisplaysIfDirty()

        val seatId = seatEntities.remove(playerId)
        if (seatId != null) {
            val seat = Bukkit.getEntity(seatId)
            seat?.eject()
            seat?.remove()
        }

        if (wasSleeping && notify) {
            Bukkit.getPlayer(playerId)?.sendMessage(mm.deserialize("<gray>起床しました。</gray>"))
        }
    }

    fun wakeAll() {
        val sleepingIds = (seatEntities.keys + sessionService.getParticipants().filter { sessionService.isSleeping(it) }).toSet()
        for (id in sleepingIds) {
            wakePlayer(id, notify = false)
        }
        seatEntities.values.forEach { Bukkit.getEntity(it)?.remove() }
        seatEntities.clear()
    }

    @EventHandler
    fun onFutonInteract(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val entity = event.rightClicked
        if (entity !is Interaction) return
        val type = entity.persistentDataContainer.get(PdcKeys.STATION_TYPE, PersistentDataType.STRING)
        if (type != StationType.FUTON.name) return
        toggleSleep(event.player, entity.location)
    }

    @EventHandler
    fun onVanillaBedInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_BLOCK) return
        val clicked = event.clickedBlock ?: return
        if (!Tag.BEDS.isTagged(clicked.type)) return
        if (sessionService.phase != GamePhase.ACTIVE) return

        event.isCancelled = true
        toggleSleep(event.player, clicked.location.add(0.5, 0.56, 0.5))
    }

    @EventHandler
    fun onSneakWake(event: PlayerToggleSneakEvent) {
        if (!event.isSneaking) return
        if (!sessionService.isSleeping(event.player.uniqueId)) return
        wakePlayer(event.player.uniqueId, notify = true)
    }

    @EventHandler
    fun onSeatDismount(event: EntityDismountEvent) {
        val player = event.entity as? Player ?: return
        val seatId = seatEntities[player.uniqueId] ?: return
        if (event.dismounted.uniqueId == seatId) {
            wakePlayer(player.uniqueId, notify = false)
        }
    }

    @EventHandler
    fun onPlayerMoveWhileSleeping(event: PlayerMoveEvent) {
        if (!sessionService.isSleeping(event.player.uniqueId)) return
        val from = event.from
        val to = event.to
        if (from.x != to.x || from.y != to.y || from.z != to.z) {
            event.setTo(from)
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        wakePlayer(event.player.uniqueId, notify = false)
    }
}
