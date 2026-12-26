package jp.contest.winter.ui.dialog

import jp.contest.winter.core.springDisplay
import jp.contest.winter.combat.WeaponAim
import org.bukkit.inventory.ItemStack
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BaseDefenseService
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.StationType
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.WinterService
import jp.contest.winter.skill.ItemFactory
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.ui.hud.UiGlyphs
import jp.contest.winter.ui.hud.HudLayout
import jp.contest.winter.world.BaseDefenseServiceImpl
import jp.contest.winter.world.DeliveryOutcome
import jp.contest.winter.world.HearthCostCategory
import jp.contest.winter.world.HearthWeaponGuard
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.entity.Interaction
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerToggleSneakEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import kotlin.math.roundToInt

/**
 * 大囲炉裏・拠点管理盤・ゲート温度計の Interaction + 頭上 TextDisplay および
 * 氷漬けスニーク（SOS）の Dialog 起動導線を管理するコントローラ。
 */
class DialogStationController(
    private val plugin: JavaPlugin,
    private val configProvider: () -> GameConfig,
    private val dashboardAnchorProvider: () -> AnchorPoint?,
    private val sessionProvider: () -> SessionService,
    private val baseDefenseProvider: () -> BaseDefenseService,
    private val mapStageService: MapStageService,
    private val temperatureService: TemperatureService,
    private val skillService: SkillServiceImpl,
    private val dialogService: DialogService
) : WinterService, Listener {

    companion object {
        /** このキーを持つ大囲炉裏の当たり判定は、拠点の画面を開くだけ。 */
        internal val DASHBOARD_ONLY_KEY = NamespacedKey(PdcKeys.NAMESPACE, "winter_dashboard_only")

        /** 大囲炉裏自身の当たり判定の印。手前の別の設備を探すときは無視する。 */
        internal val HEARTH_HITBOX_KEY = NamespacedKey(PdcKeys.NAMESPACE, "winter_hearth_hitbox")
    }

    private val config: GameConfig get() = configProvider()
    private val mm = MiniMessage.miniMessage()
    private val setupWandKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_setup_wand")
    private val lobbyItemKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_lobby_menu_item")

    private val spawnedEntities = mutableListOf<Entity>()
    private val spawnedEntityIds = mutableListOf<UUID>()

    private data class ThermometerLabel(
        val id: String,
        val location: Location,
        var ref: TextDisplay?,
        val entityId: UUID,
        var lastKey: String = ""
    )

    private val thermometerLabels = mutableListOf<ThermometerLabel>()
    private val lastSosOpenMillis = mutableMapOf<UUID, Long>()
    private val lastHearthInteractMillis = mutableMapOf<UUID, Long>()
    private var updateTask: BukkitTask? = null

    override fun onEnable() {
        mapStageService.registerBlackoutHook(
            id = "winter_dialog_stations",
            priority = 55
        ) { _, to, targetWorld ->
            if (to == jp.contest.winter.api.SeasonStage.RISSHUN) return@registerBlackoutHook
            spawnAll(targetWorld, sessionProvider().sessionId)
        }
        updateTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { updateDisplaysIfDirty() },
            10L,
            10L
        )
    }

    override fun onDisable() {
        updateTask?.cancel()
        updateTask = null
        mapStageService.unregisterBlackoutHook("winter_dialog_stations")
        despawnAll()
    }

    fun spawnAll(world: World, sessionId: String) {
        despawnAll()

        // 1. 大囲炉裏は戦闘の邪魔になるため InteractionEntity を配置しない（HearthVisualService + PlayerInteractEvent で管理）
        // 2. 専用の拠点管理盤（設置されている場合）
        val dashAnchor = dashboardAnchorProvider()
        if (dashAnchor != null) {
            val dashLoc = dashAnchor.toLocation(world)
            dashLoc.chunk.load(true)
            val dashEntity = world.spawn(dashLoc, Interaction::class.java) { entity ->
                entity.interactionWidth = 1.4f
                entity.interactionHeight = 1.8f
                entity.isResponsive = true
                entity.isPersistent = false
                entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
                entity.persistentDataContainer.set(PdcKeys.STATION_TYPE, PersistentDataType.STRING, StationType.HEARTH.name)
                entity.persistentDataContainer.set(PdcKeys.STATION_ID, PersistentDataType.STRING, "base_dashboard")
                entity.persistentDataContainer.set(DASHBOARD_ONLY_KEY, PersistentDataType.BYTE, 1.toByte())
            }
            track(dashEntity)

            val dashComp = Component.empty()
                .append(UiGlyphs.glyph(UiGlyphs.ICON_SHIELD))
                .append(mm.deserialize(if (sessionProvider().springDisplay) " <aqua><bold>拠点管理盤</bold></aqua>"
                    else " <aqua><bold>拠点管理・技術クラフト</bold></aqua>\n<yellow>右クリックで管理画面を開く</yellow>"))
            val dashTd = world.spawn(dashLoc.clone().add(0.0, 2.05, 0.0), TextDisplay::class.java) { td ->
                td.text(dashComp)
                td.backgroundColor = Color.fromARGB(0, 0, 0, 0)
                td.billboard = Display.Billboard.VERTICAL
                td.viewRange = 1.25f
                td.isShadowed = true
                td.isPersistent = false
                td.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            }
            track(dashTd)
        }

        // 3. ゲート温度計（耐寒診断 Interaction + 気温表示 TextDisplay）
        val stage = sessionProvider().currentStage
        for (anchor in config.mapAnchors.gateThermometers) {
            val loc = anchor.point.toLocation(world)
            loc.chunk.load(true)
            val entity = world.spawn(loc, Interaction::class.java) { interaction ->
                interaction.interactionWidth = 1.2f
                interaction.interactionHeight = 2.0f
                interaction.isResponsive = true
                interaction.isPersistent = false
                interaction.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
                interaction.persistentDataContainer.set(
                    PdcKeys.STATION_TYPE,
                    PersistentDataType.STRING,
                    StationType.GATE_THERMOMETER.name
                )
                interaction.persistentDataContainer.set(PdcKeys.STATION_ID, PersistentDataType.STRING, anchor.id)
            }
            track(entity)

            val tempC = temperatureService.getAmbientTemperature(loc, stage).roundToInt()
            val (thermoComp, thermoKey) = buildThermometerComponent(tempC)
            val thermoTd = world.spawn(loc.clone().add(0.0, 2.15, 0.0), TextDisplay::class.java) { td ->
                td.text(thermoComp)
                td.backgroundColor = Color.fromARGB(0, 0, 0, 0)
                td.billboard = Display.Billboard.VERTICAL
                td.viewRange = 1.25f
                td.isShadowed = true
                td.isPersistent = false
                td.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            }
            track(thermoTd)
            thermometerLabels.add(
                ThermometerLabel(
                    id = anchor.id,
                    location = loc,
                    ref = thermoTd,
                    entityId = thermoTd.uniqueId,
                    lastKey = thermoKey
                )
            )
        }
    }

    fun updateDisplaysIfDirty() {
        if (thermometerLabels.isNotEmpty()) {
            val stage = sessionProvider().currentStage
            for (label in thermometerLabels) {
                val td = label.ref?.takeIf { it.isValid }
                    ?: (Bukkit.getEntity(label.entityId) as? TextDisplay)
                    ?: continue
                label.ref = td
                val tempC = temperatureService.getAmbientTemperature(label.location, stage).roundToInt()
                val (comp, key) = buildThermometerComponent(tempC)
                if (key != label.lastKey) {
                    label.lastKey = key
                    td.text(comp)
                }
            }
        }
    }

    private fun buildThermometerComponent(tempC: Int): Pair<Component, String> {
        val tempColor = when {
            tempC >= 5 -> "<gold>"
            tempC >= 0 -> "<green>"
            tempC >= -12 -> "<aqua>"
            else -> "<blue>"
        }
        val closeColor = tempColor.replace("<", "</")
        val comp = Component.empty()
            .append(UiGlyphs.glyph(UiGlyphs.ICON_THERMOMETER))
            .append(mm.deserialize(" <aqua><bold>【ゲート温度計】</bold></aqua> ${tempColor}${tempC}℃${closeColor}\n").font(HudLayout.textFont))
            .append(if (sessionProvider().springDisplay) Component.empty() else mm.deserialize("<gray>右クリックで耐寒診断</gray>"))
        return comp to "temp:$tempC"
    }

    private fun track(entity: Entity) {
        spawnedEntities.add(entity)
        spawnedEntityIds.add(entity.uniqueId)
    }

    fun despawnAll() {
        spawnedEntities.forEach { it.remove() }
        spawnedEntities.clear()
        spawnedEntityIds.forEach { Bukkit.getEntity(it)?.remove() }
        spawnedEntityIds.clear()
        thermometerLabels.clear()
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onHearthRegionInteract(event: PlayerInteractEvent) {
        if (sessionProvider().springDisplay) return
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_BLOCK && event.action != Action.RIGHT_CLICK_AIR) return

        val player = event.player
        val baseDefense = baseDefenseProvider() as? BaseDefenseServiceImpl ?: return
        val mainHand = player.inventory.itemInMainHand
        val offHand = player.inventory.itemInOffHand
        val extraIgnored = baseDefense.hearthUpgradeConfig.ignoreRightClickItems

        // 武器・戦闘アイテム・右クリック発動ツール所持時は完全無視（イベントもキャンセルしない）
        val mainSpecial = mainHand.persistentDataContainer.has(setupWandKey, PersistentDataType.BYTE) ||
            mainHand.persistentDataContainer.has(lobbyItemKey, PersistentDataType.BYTE)
        val mainCustomId = skillService.identifyItem(mainHand)
        if (HearthWeaponGuard.shouldIgnoreRightClick(mainCustomId, mainHand.type, mainSpecial, extraIgnored)) {
            return
        }
        if (skillService.identifyItem(offHand) == ItemId.HAND_WARMER &&
            mainCustomId != ItemId.BINCHOTAN && mainCustomId != ItemId.YUNOHANA) return
        if (mainHand.type.isAir) {
            val offSpecial = offHand.persistentDataContainer.has(setupWandKey, PersistentDataType.BYTE) ||
                offHand.persistentDataContainer.has(lobbyItemKey, PersistentDataType.BYTE)
            val offCustomId = skillService.identifyItem(offHand)
            if (HearthWeaponGuard.shouldIgnoreRightClick(offCustomId, offHand.type, offSpecial, extraIgnored)) {
                return
            }
        }

        val activeWorld = mapStageService.getWorld(sessionProvider().currentStage)
        if (activeWorld != null && player.world != activeWorld) return

        val region = baseDefense.hearthRegion
        val hit = if (event.action == Action.RIGHT_CLICK_BLOCK) {
            val block = event.clickedBlock ?: return
            if (region.containsBlock(block.x, block.y, block.z)) {
                true
            } else {
                // DisplayEntity 化で領域内が AIR になっている場合、奥の床ブロック越しの視線レイ通過もヒット扱いとする
                val eye = player.eyeLocation
                val dir = eye.direction
                val maxDist = (block.location.add(0.5, 0.5, 0.5).distance(eye) + 0.87).coerceAtMost(5.0)
                val dist = region.rayIntersectionDistance(eye, dir, maxDist)
                dist != null && player.world.rayTraceEntities(eye, dir, dist) { isOtherStation(it) } == null
            }
        } else {
            val eye = player.eyeLocation
            val dir = eye.direction
            val dist = region.rayIntersectionDistance(eye, dir, 4.5) ?: return
            // 大囲炉裏より手前に他ステーション等の Interaction があればそちらを優先
            val closerInteraction = player.world.rayTraceEntities(eye, dir, dist) { isOtherStation(it) }
            closerInteraction == null
        }
        if (!hit) return

        val now = System.currentTimeMillis()
        val last = lastHearthInteractMillis[player.uniqueId] ?: 0L
        if (now - last < 150L) {
            event.isCancelled = true
            return
        }
        lastHearthInteractMillis[player.uniqueId] = now
        event.isCancelled = true

        if (temperatureService.isFrozen(player.uniqueId)) {
            openSosRateLimited(player)
            return
        }

        val session = sessionProvider()
        if (session.phase == GamePhase.LOBBY) {
            dialogService.openLobby(player)
            return
        }
        if ((session.phase == GamePhase.CLEAR || session.phase == GamePhase.FAILED) && !session.springDisplay) {
            dialogService.openLatestResult(player)
            return
        }
        if (session.phase == GamePhase.ACTIVE && player.uniqueId in session.getParticipants()) {
            when (mainCustomId) {
                ItemId.BINCHOTAN -> {
                    val delivery = baseDefense.deliverBinchotan(player, 1)
                    if (delivery.consumed > 0) {
                        mainHand.amount -= delivery.consumed
                        player.inventory.setItemInMainHand(mainHand.takeIf { it.amount > 0 })
                        val detail = delivery.newLevel?.let { " 大囲炉裏 Lv.$it に強化！" } ?: ""
                        player.sendActionBar(Component.text("備長炭を納品（薪 +${delivery.firewood}）$detail"))
                    } else {
                        player.sendActionBar(Component.text("大囲炉裏のHPと必要な薪は満たされています"))
                    }
                    return
                }
                ItemId.YUNOHANA -> {
                    mainHand.amount -= 1
                    player.inventory.setItemInMainHand(mainHand.takeIf { it.amount > 0 })
                    baseDefense.infuseYunohana(player.world, session.getParticipants()) { id, amount ->
                        temperatureService.setBodyTemperature(id, temperatureService.getBodyTemperature(id) + amount)
                    }
                    player.sendActionBar(Component.text("湯の花投入！ 大囲炉裏と近くの味方が回復"))
                    return
                }
                else -> Unit
            }
        }
        if (session.phase == GamePhase.ACTIVE &&
            baseDefense.currentHearthLevel < baseDefense.hearthUpgradeConfig.maxLevel &&
            !mainHand.type.isAir
        ) {
            val required = baseDefense.getRequiredCostsForNextLevel()
            val isYaminabe = ItemFactory.isYaminabe(mainHand)
            val category = HearthCostCategory.resolveMatchingCategory(
                itemId = mainCustomId,
                material = mainHand.type,
                isYaminabe = isYaminabe,
                neededCosts = required,
                delivered = baseDefense.hearthUpgradeTracker.getDeliveredSnapshot()
            )
            if (category != null) {
                when (val outcome = baseDefense.deliverUpgradeMaterial(category, mainHand.amount)) {
                    is DeliveryOutcome.Delivered -> {
                        if (outcome.remainedInHand <= 0) {
                            player.inventory.setItemInMainHand(null)
                        } else {
                            mainHand.amount = outcome.remainedInHand
                        }
                        val fxLoc = region.center().toLocation(player.world)
                        player.world.spawnParticle(Particle.FLAME, fxLoc, 10, 0.4, 0.3, 0.4, 0.03)
                        player.playSound(fxLoc, Sound.ITEM_FIRECHARGE_USE, 0.8f, 1.15f)
                        val remainText = baseDefense.getRequiredCostsForNextLevel().entries.joinToString(", ") { (c, r) ->
                            "${c.displayName}${baseDefense.hearthUpgradeTracker.getDelivered(c)}/$r"
                        }
                        player.sendActionBar(
                            mm.deserialize("<green>${category.displayName} +${outcome.consumed} 納品！</green> <gray>($remainText)</gray>")
                        )
                        return
                    }
                    is DeliveryOutcome.LeveledUp -> {
                        if (outcome.remainedInHand <= 0) {
                            player.inventory.setItemInMainHand(null)
                        } else {
                            mainHand.amount = outcome.remainedInHand
                        }
                        player.sendActionBar(
                            mm.deserialize("<gold><bold>大囲炉裏 Lv.${outcome.newLevel}「${baseDefense.currentLevelSpec.displayName}」に強化！</bold></gold>")
                        )
                        return
                    }
                    is DeliveryOutcome.CategoryAlreadyFull -> {
                        player.sendActionBar(mm.deserialize("<yellow>${category.displayName} は既に納品完了しています</yellow>"))
                    }
                    else -> Unit
                }
            }
        }

        dialogService.openBaseDashboard(player)
    }

    @EventHandler(priority = EventPriority.NORMAL)
    fun onStationInteract(event: PlayerInteractEntityEvent) {
        if (sessionProvider().springDisplay) return
        if (event.hand != EquipmentSlot.HAND) return
        val entity = event.rightClicked as? Interaction ?: return
        val typeRaw = entity.persistentDataContainer.get(PdcKeys.STATION_TYPE, PersistentDataType.STRING) ?: return
        val player = event.player

        if (temperatureService.isFrozen(player.uniqueId)) {
            openSosRateLimited(player)
            return
        }

        // 武器を持っている間は画面を開かない（射撃は武器側が行う）
        if (WeaponAim.yieldsToWeapon(typeRaw) && isRangedWeapon(player.inventory.itemInMainHand)) return

        when (typeRaw) {
            StationType.HEARTH.name -> {
                val isDashboardOnly = entity.persistentDataContainer.get(DASHBOARD_ONLY_KEY, PersistentDataType.BYTE) == 1.toByte()
                if (isDashboardOnly) {
                    event.isCancelled = true
                    val session = sessionProvider()
                    if (session.phase == GamePhase.LOBBY) {
                        dialogService.openLobby(player)
                    } else if ((session.phase == GamePhase.CLEAR || session.phase == GamePhase.FAILED) && !session.springDisplay) {
                        dialogService.openLatestResult(player)
                    } else {
                        dialogService.openBaseDashboard(player)
                    }
                }
            }
            StationType.GATE_THERMOMETER.name -> {
                event.isCancelled = true
                dialogService.openColdDiagnosis(player)
            }
        }
    }

    private fun isOtherStation(entity: Entity): Boolean =
        entity is Interaction && !entity.persistentDataContainer.has(HEARTH_HITBOX_KEY, PersistentDataType.BYTE)

    private fun isRangedWeapon(item: ItemStack): Boolean =
        skillService.identifyItem(item).let { it == ItemId.MOCHI_LAUNCHER || it == ItemId.BEAN_MACHINE_GUN }

    @EventHandler
    fun onFrozenSneak(event: PlayerToggleSneakEvent) {
        if (!event.isSneaking) return
        val player = event.player
        if (!temperatureService.isFrozen(player.uniqueId)) return
        openSosRateLimited(player)
    }

    private fun openSosRateLimited(player: Player) {
        val now = System.currentTimeMillis()
        val last = lastSosOpenMillis[player.uniqueId] ?: 0L
        if (now - last < 800L) return
        lastSosOpenMillis[player.uniqueId] = now
        dialogService.openFrozenSos(player)
    }
}
