package jp.contest.winter.temp

import org.joml.Vector3f
import jp.contest.winter.display.PropModels
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.HudService
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.ToastPriority
import jp.contest.winter.api.WinterService
import jp.contest.winter.core.SessionStatsTracker
import jp.contest.winter.world.BaseDefenseServiceImpl
import jp.contest.winter.world.MapStageServiceImpl
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.entity.Interaction
import org.bukkit.entity.Player
import org.bukkit.entity.Pose
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDismountEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerBucketEmptyEvent
import org.bukkit.event.player.PlayerBucketFillEvent
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerGameModeChangeEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerItemConsumeEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * HP 0 時のダウン状態（DOWNED）演出・仲間/救助犬レスキュー・ソロ/全員ダウン救急搬送管理サービス。
 * - バニラの死亡画面・アイテムドロップ・リスポーンを廃止し、所持品を完全保持して復活させる。
 * - 周期処理は単一の 10tick 共有スケジューラへ集約する。
 */
class PlayerDownedService(
    private val plugin: JavaPlugin,
    private val configProvider: () -> GameConfig,
    private val sessionService: SessionService,
    private val mapStageService: MapStageService,
    private val baseDefenseService: BaseDefenseServiceImpl,
    private val temperatureService: TemperatureService,
    private val hudService: HudService
) : WinterService, Listener {

    private data class DownedEntityGroup(
        val seatId: UUID,
        val interactionId: UUID,
        val textDisplayId: UUID,
        val markId: UUID?,
        var lastRenderedText: String = ""
    )

    private val mm = MiniMessage.miniMessage()
    private val downedTargetKey = NamespacedKey(PdcKeys.NAMESPACE, "downed_target_uuid")
    private val pinchDust = Particle.DustOptions(Color.fromRGB(0xE63946), 1.25f)

    private val downedStates = linkedMapOf<UUID, DownedState>()
    private val downedEntities = mutableMapOf<UUID, DownedEntityGroup>()
    private val reviveInvulnerableUntilTick = mutableMapOf<UUID, Long>()
    private var settings = DownedRuntimeSettings()
    private var tickTask: BukkitTask? = null

    internal var stats: SessionStatsTracker? = null
    internal var preventColdDowning: (Player) -> Boolean = { false }
    var onBeforeEnterDowned: ((Player) -> Unit)? = null
    var onEmergencyTimePenalty: ((Int) -> Unit)? = null

    override fun onEnable() {
        settings = DownedRuntimeSettings.load(plugin)
        (mapStageService as? MapStageServiceImpl)?.registerPreTeleportHook(PRE_TELEPORT_HOOK_ID) {
            despawnAllVisuals()
        }
        mapStageService.registerBlackoutHook(
            id = BLACKOUT_HOOK_ID,
            priority = 45
        ) { _, to, targetWorld ->
            handleWorldBlackout(to, targetWorld)
        }
        startScheduler()
    }

    override fun onDisable() {
        stopScheduler()
        (mapStageService as? MapStageServiceImpl)?.unregisterPreTeleportHook(PRE_TELEPORT_HOOK_ID)
        mapStageService.unregisterBlackoutHook(BLACKOUT_HOOK_ID)
        resetAll()
    }

    private fun startScheduler() {
        stopScheduler()
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tickLoop() }, 10L, 10L)
    }

    private fun stopScheduler() {
        tickTask?.cancel()
        tickTask = null
    }

    fun isDowned(playerId: UUID): Boolean = playerId in downedStates

    fun getDownedPlayerIds(): Set<UUID> = downedStates.keys.toSet()

    fun isReviveInvulnerable(playerId: UUID): Boolean {
        val until = reviveInvulnerableUntilTick[playerId] ?: return false
        val now = Bukkit.getCurrentTick().toLong()
        if (now >= until) {
            reviveInvulnerableUntilTick.remove(playerId)
            return false
        }
        return true
    }

    fun getHudSnapshot(playerId: UUID): DownedHudSnapshot? {
        val state = downedStates[playerId] ?: return null
        val capable = countCapableResponders()
        val remainSec = if (capable == 0) {
            val remTicks = (settings.emergencyCountdownTicks - state.emergencyElapsedTicks).coerceAtLeast(0L)
            ceil(remTicks / 20.0).toInt()
        } else {
            null
        }
        return DownedHudSnapshot(
            isDowned = true,
            reviveProgressPercent = state.reviveProgress.roundToInt().coerceIn(0, 100),
            emergencyCountdownSecondsRemaining = remainSec
        )
    }

    fun resetAll() {
        val ids = downedStates.keys.toList()
        for (id in ids) {
            downedStates.remove(id)
            despawnVisuals(id)
            Bukkit.getPlayer(id)?.let { player ->
                player.setPose(Pose.STANDING, false)
                player.noDamageTicks = 0
            }
        }
        downedEntities.clear()
        reviveInvulnerableUntilTick.clear()
    }

    fun enterDowned(player: Player) {
        val id = player.uniqueId
        if (isDowned(id)) return
        if (TemperatureLogic.isColdExemptGameMode(player.gameMode)) return

        // 氷漬け・就寝・乗車を先に安全解除して表示や座席の競合を防ぐ
        if (temperatureService.isFrozen(id)) {
            temperatureService.contributeThaw(id, 100.0, jp.contest.winter.api.ThawSource.ADMIN_FORCE, null)
        }
        onBeforeEnterDowned?.invoke(player)
        if (player.isInsideVehicle) {
            player.leaveVehicle()
        }

        val state = DownedState()
        downedStates[id] = state
        reviveInvulnerableUntilTick.remove(id)

        player.health = DownedBalance.DOWNED_FIXED_HP
        player.fireTicks = 0
        player.removePotionEffect(PotionEffectType.POISON)
        player.removePotionEffect(PotionEffectType.WITHER)
        player.setPose(Pose.SWIMMING, true)

        spawnVisuals(player, state)

        val loc = player.location
        player.world.playSound(loc, Sound.ENTITY_PLAYER_BIG_FALL, 1.0f, 0.7f)
        player.world.playSound(loc, Sound.ENTITY_WARDEN_HEARTBEAT, 0.9f, 0.85f)
        player.world.spawnParticle(Particle.DUST, loc.clone().add(0.0, 0.5, 0.0), 18, 0.45, 0.3, 0.45, 0.0, pinchDust)

        hudService.pushToast(
            mm.deserialize("<red><bold>⚠ ${player.name} がダウン！救助へ向かおう！</bold></red>"),
            ToastPriority.CRITICAL,
            90L
        )
        for (other in Bukkit.getOnlinePlayers()) {
            if (other.uniqueId == id) continue
            val posText = if (other.world == player.world) {
                val (dir, dist) = DownedLogic.formatDirectionAndDistance(
                    other.location.x,
                    other.location.z,
                    loc.x,
                    loc.z
                )
                "<yellow>${dir} ${dist}m</yellow>"
            } else {
                "<gray>別エリア</gray>"
            }
            other.sendMessage(
                mm.deserialize("<red><bold>[SOS]</bold></red> <white>${player.name}</white> がダウン！（$posText）右クリック/スニークで救助！")
            )
        }
        hudService.tickUpdate()
    }

    fun contributeRevive(
        targetId: UUID,
        amount: Double,
        source: ReviveSource,
        helper: Player? = null,
        contributorId: UUID? = helper?.uniqueId
    ): Boolean {
        val state = downedStates[targetId] ?: return false
        val targetPlayer = Bukkit.getPlayer(targetId)
        val instant = source == ReviveSource.EMERGENCY_TRANSPORT ||
            source == ReviveSource.STAGE_TRANSITION ||
            source == ReviveSource.ADMIN_FORCE
        val completed = if (instant) {
            state.reviveProgress = 100.0
            true
        } else {
            DownedLogic.advanceReviveProgress(state, amount, contributorId)
        }

        if (completed) {
            revivePlayer(targetId, source, helper, contributorId)
            return true
        }

        if (targetPlayer != null) {
            val pct = state.reviveProgress.roundToInt().coerceIn(0, 100)
            val pitch = (0.85f + (pct / 100.0f) * 0.7f).coerceIn(0.8f, 1.6f)
            val fxLoc = targetPlayer.location.clone().add(0.0, 0.7, 0.0)
            targetPlayer.world.spawnParticle(Particle.HEART, fxLoc, 2, 0.3, 0.25, 0.3, 0.02)
            targetPlayer.world.playSound(fxLoc, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, pitch)
            helper?.sendActionBar(mm.deserialize("<green>仲間を救助中... <yellow>${pct}%</yellow></green>"))
            updateOverheadTextIfDirty(targetId, state, countCapableResponders())
        }
        return false
    }

    fun contributeDogRevive(targetId: UUID, amount: Double, summonerId: UUID?): Boolean =
        contributeRevive(targetId, amount, ReviveSource.ALLY_DOG, helper = null, contributorId = summonerId)

    private fun revivePlayer(
        targetId: UUID,
        source: ReviveSource,
        helper: Player?,
        contributorId: UUID?
    ) {
        downedStates.remove(targetId)
        despawnVisuals(targetId)

        when (source) {
            ReviveSource.ALLY_INTERACT, ReviveSource.ALLY_SNEAK, ReviveSource.ALLY_DOG ->
                stats?.rescue(targetId, contributorId)
            else -> Unit
        }

        reviveInvulnerableUntilTick[targetId] =
            Bukkit.getCurrentTick().toLong() + DownedBalance.POST_REVIVE_INVULNERABLE_TICKS

        val player = Bukkit.getPlayer(targetId) ?: return
        val maxHp = player.getAttribute(Attribute.MAX_HEALTH)?.value ?: 20.0
        player.setPose(Pose.STANDING, false)
        player.health = DownedLogic.computeRevivedHealth(maxHp, source)
        player.fireTicks = 0
        player.noDamageTicks = DownedBalance.POST_REVIVE_INVULNERABLE_TICKS.toInt()

        val fxLoc = player.location.clone().add(0.0, 1.0, 0.0)
        player.world.spawnParticle(Particle.HEART, fxLoc, 8, 0.45, 0.4, 0.45, 0.05)
        player.world.spawnParticle(Particle.TOTEM_OF_UNDYING, fxLoc, 16, 0.4, 0.5, 0.4, 0.08)
        player.world.playSound(fxLoc, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1.25f)
        player.world.playSound(fxLoc, Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.3f)

        val message = when (source) {
            ReviveSource.ALLY_INTERACT, ReviveSource.ALLY_SNEAK -> {
                val helperName = helper?.name ?: "仲間"
                "<green><bold>${player.name}</bold> が <yellow>$helperName</yellow> の救助で復活した！</green>"
            }
            ReviveSource.ALLY_DOG ->
                "<green><bold>${player.name}</bold> が <gold>町内会の救助犬</gold> に助けられて復活した！</green>"
            ReviveSource.EMERGENCY_TRANSPORT ->
                "<yellow><bold>[町内会の救急搬送]</bold> ${player.name} が大囲炉裏前へ搬送・復帰しました！</yellow>"
            else -> "<green>${player.name} が復活しました！</green>"
        }
        hudService.pushToast(mm.deserialize(message), ToastPriority.EVENT, 70L)
        Bukkit.getOnlinePlayers().forEach { it.sendMessage(mm.deserialize(message)) }
        hudService.tickUpdate()
    }

    private fun triggerEmergencyTransport(player: Player) {
        val targetWorld = mapStageService.getWorld(sessionService.currentStage) ?: player.world
        val safeLoc = baseDefenseService.hearthRegion.safeRespawnPoint().toLocation(targetWorld)
        revivePlayer(player.uniqueId, ReviveSource.EMERGENCY_TRANSPORT, helper = null, contributorId = null)
        player.teleport(safeLoc)

        if (settings.emergencyHearthHpPenalty > 0.0 && baseDefenseService.hearthHp > 1.0) {
            val clampedPenalty = settings.emergencyHearthHpPenalty.coerceAtMost(baseDefenseService.hearthHp - 1.0)
            if (clampedPenalty > 0.0) {
                baseDefenseService.damageHearth(clampedPenalty, "emergency_transport")
            }
        }
        if (settings.emergencyTimePenaltySeconds > 0) {
            onEmergencyTimePenalty?.invoke(settings.emergencyTimePenaltySeconds)
        }
    }

    fun tryRescueNear(helper: Player, location: Location, isRightClick: Boolean, radius: Double = 2.0): Boolean {
        if (!isRightClick || downedStates.isEmpty()) return false
        if (isDowned(helper.uniqueId) || temperatureService.isFrozen(helper.uniqueId)) return false
        val world = location.world ?: return false
        val radiusSq = radius * radius
        val target = downedStates.keys
            .asSequence()
            .filter { it != helper.uniqueId }
            .mapNotNull { Bukkit.getPlayer(it) }
            .filter { it.world == world && it.location.distanceSquared(location) <= radiusSq }
            .minByOrNull { it.location.distanceSquared(location) }
            ?: return false
        handleRightClickRevive(helper, target.uniqueId)
        return true
    }

    private fun handleRightClickRevive(helper: Player, targetId: UUID) {
        if (helper.uniqueId == targetId) return
        if (isDowned(helper.uniqueId) || temperatureService.isFrozen(helper.uniqueId)) return
        val state = downedStates[targetId] ?: return
        val now = System.currentTimeMillis()
        if (now - state.lastInteractMillis < DownedBalance.INTERACT_COOLDOWN_MILLIS) return
        state.lastInteractMillis = now
        contributeRevive(targetId, DownedBalance.INTERACT_REVIVE_AMOUNT, ReviveSource.ALLY_INTERACT, helper)
    }

    private fun countCapableResponders(): Int {
        val participants = sessionService.getParticipants()
        val onlineList = if (participants.isEmpty()) {
            Bukkit.getOnlinePlayers().toList()
        } else {
            Bukkit.getOnlinePlayers().filter { it.uniqueId in participants }
        }
        return onlineList.count { p ->
            !p.isDead &&
                p.gameMode != GameMode.SPECTATOR &&
                !isDowned(p.uniqueId) &&
                !temperatureService.isFrozen(p.uniqueId)
        }
    }

    private fun tickLoop() {
        if (downedStates.isEmpty()) return
        val capableCount = countCapableResponders()
        val radiusSq = DownedBalance.REVIVE_SNEAK_RADIUS * DownedBalance.REVIVE_SNEAK_RADIUS

        for (id in downedStates.keys.toList()) {
            val state = downedStates[id] ?: continue
            val player = Bukkit.getPlayer(id) ?: continue

            if (TemperatureLogic.isColdExemptGameMode(player.gameMode)) {
                revivePlayer(id, ReviveSource.ADMIN_FORCE, helper = null, contributorId = null)
                continue
            }

            if (player.health > DownedBalance.DOWNED_FIXED_HP) {
                player.health = DownedBalance.DOWNED_FIXED_HP
            }
            if (player.fireTicks > 0) player.fireTicks = 0
            player.world.spawnParticle(
                Particle.DUST,
                player.location.clone().add(0.0, 0.35, 0.0),
                4,
                0.35,
                0.15,
                0.35,
                0.0,
                pinchDust
            )

            // 近接スニーク救助の検出
            val sneakingHelper = player.world.players
                .asSequence()
                .filter { other ->
                    other.uniqueId != id &&
                        !other.isDead &&
                        other.isSneaking &&
                        other.gameMode != GameMode.SPECTATOR &&
                        !isDowned(other.uniqueId) &&
                        !temperatureService.isFrozen(other.uniqueId) &&
                        other.location.distanceSquared(player.location) <= radiusSq
                }
                .minByOrNull { it.location.distanceSquared(player.location) }

            if (sneakingHelper != null) {
                val revived = contributeRevive(
                    targetId = id,
                    amount = DownedBalance.SNEAK_REVIVE_PER_10TICKS,
                    source = ReviveSource.ALLY_SNEAK,
                    helper = sneakingHelper
                )
                if (revived) continue
            }

            // ソロ／全員行動不能時の救急搬送カウント
            if (DownedLogic.tickEmergencyCountdown(state, capableCount, 10L, settings.emergencyCountdownTicks)) {
                triggerEmergencyTransport(player)
                continue
            }

            updateOverheadTextIfDirty(id, state, capableCount)
        }
    }

    private fun handleWorldBlackout(targetStage: SeasonStage, targetWorld: World) {
        val ids = downedStates.keys.toList()
        if (ids.isEmpty()) return
        for (id in ids) {
            despawnVisuals(id)
            val player = Bukkit.getPlayer(id)
            if (targetStage == SeasonStage.RISSHUN || player == null) {
                revivePlayer(id, ReviveSource.STAGE_TRANSITION, helper = null, contributorId = null)
            } else {
                revivePlayer(id, ReviveSource.EMERGENCY_TRANSPORT, helper = null, contributorId = null)
                val safeLoc = baseDefenseService.hearthRegion.safeRespawnPoint().toLocation(targetWorld)
                player.teleport(safeLoc)
            }
        }
    }

    private fun spawnVisuals(player: Player, state: DownedState) {
        despawnVisuals(player.uniqueId)
        val loc = player.location
        val world = loc.world ?: return
        val sessionId = sessionService.sessionId

        val seat = world.spawn(loc, TextDisplay::class.java) { display ->
            display.viewRange = 0.0f
            display.isPersistent = false
            display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        }
        seat.addPassenger(player)

        val interaction = world.spawn(loc, Interaction::class.java) { entity ->
            entity.interactionWidth = 1.5f
            entity.interactionHeight = 1.6f
            entity.isResponsive = true
            entity.isPersistent = false
            entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            entity.persistentDataContainer.set(downedTargetKey, PersistentDataType.STRING, player.uniqueId.toString())
        }

        val initialText = buildOverheadMiniMessage(state, countCapableResponders())
        val textDisplay = world.spawn(loc.clone().add(0.0, 1.85, 0.0), TextDisplay::class.java) { display ->
            display.text(mm.deserialize(initialText))
            display.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            display.billboard = Display.Billboard.VERTICAL
            display.viewRange = 1.5f
            display.isShadowed = true
            display.isPersistent = false
            display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        }

        // 倒れている場所が遠くからでも分かる赤十字の札（凍結の氷とは別の見た目）
        val mark = if (PropModels.enabled) {
            PropModels.spawn(
                loc, "downed_mark", sessionId,
                PropModels.transform(Vector3f(0f, 1.1f, 0f), scale = Vector3f(0.45f, 0.45f, 0.45f))
            ) { it.billboard = Display.Billboard.VERTICAL }
        } else null

        downedEntities[player.uniqueId] = DownedEntityGroup(
            seatId = seat.uniqueId,
            interactionId = interaction.uniqueId,
            textDisplayId = textDisplay.uniqueId,
            markId = mark?.uniqueId,
            lastRenderedText = initialText
        )
    }

    private fun buildOverheadMiniMessage(state: DownedState, capableResponderCount: Int): String {
        val pct = state.reviveProgress.roundToInt().coerceIn(0, 100)
        val bar = DownedLogic.buildProgressBar(pct)
        val suffix = if (capableResponderCount == 0) {
            val remSec = ceil((settings.emergencyCountdownTicks - state.emergencyElapsedTicks).coerceAtLeast(0L) / 20.0).toInt()
            "<gold>(救急搬送まで ${remSec}秒)</gold>"
        } else {
            "<gray>(右クリック/スニークで救助)</gray>"
        }
        return "<red><bold>⚠ ダウン中！仲間を待っています...</bold></red>\n$bar <yellow>${pct}%</yellow> $suffix"
    }

    private fun updateOverheadTextIfDirty(playerId: UUID, state: DownedState, capableResponderCount: Int) {
        val group = downedEntities[playerId] ?: return
        val nextText = buildOverheadMiniMessage(state, capableResponderCount)
        if (nextText == group.lastRenderedText) return
        group.lastRenderedText = nextText
        val td = Bukkit.getEntity(group.textDisplayId) as? TextDisplay ?: return
        td.text(mm.deserialize(nextText))
    }

    private fun despawnVisuals(playerId: UUID) {
        val group = downedEntities.remove(playerId) ?: return
        val seat = Bukkit.getEntity(group.seatId)
        seat?.eject()
        seat?.remove()
        Bukkit.getEntity(group.interactionId)?.remove()
        Bukkit.getEntity(group.textDisplayId)?.remove()
        group.markId?.let { Bukkit.getEntity(it)?.remove() }
    }

    private fun despawnAllVisuals() {
        downedEntities.keys.toList().forEach(::despawnVisuals)
        downedEntities.clear()
    }

    private fun resolveDownedTargetId(entity: Entity): UUID? {
        if (entity is Player && isDowned(entity.uniqueId)) return entity.uniqueId
        val raw = entity.persistentDataContainer.get(downedTargetKey, PersistentDataType.STRING) ?: return null
        return runCatching { UUID.fromString(raw) }.getOrNull()
    }

    // ---- 致死ダメージ捕捉・死亡安全網 ----

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onEntityDamage(event: EntityDamageEvent) {
        val player = event.entity as? Player ?: return
        val id = player.uniqueId
        val phase = sessionService.phase
        val participants = sessionService.getParticipants()
        val isParticipant = participants.isEmpty() || id in participants

        if (phase == GamePhase.TRANSITIONING && isParticipant) {
            event.isCancelled = true
            return
        }

        val decision = DownedLogic.shouldInterceptLethalDamage(
            isSessionActive = phase == GamePhase.ACTIVE,
            isParticipant = isParticipant,
            gameMode = player.gameMode,
            isAlreadyDowned = isDowned(id),
            isInvulnerable = isReviveInvulnerable(id),
            currentHealth = player.health,
            finalDamage = event.finalDamage
        )
        when (decision) {
            DamageInterceptDecision.CANCEL_ALREADY_DOWNED,
            DamageInterceptDecision.CANCEL_INVULNERABLE -> {
                event.isCancelled = true
            }
            DamageInterceptDecision.ENTER_DOWNED -> {
                event.isCancelled = true
                if (event.cause == EntityDamageEvent.DamageCause.FREEZE && preventColdDowning(player)) return
                if (event.cause == EntityDamageEvent.DamageCause.VOID) {
                    val targetWorld = mapStageService.getWorld(sessionService.currentStage) ?: player.world
                    player.teleport(baseDefenseService.hearthRegion.safeRespawnPoint().toLocation(targetWorld))
                }
                enterDowned(player)
            }
            DamageInterceptDecision.ALLOW_NORMAL -> Unit
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onPlayerDeathSafetyNet(event: PlayerDeathEvent) {
        val player = event.player
        val participants = sessionService.getParticipants()
        val isActiveParticipant = sessionService.phase == GamePhase.ACTIVE &&
            (participants.isEmpty() || player.uniqueId in participants)
        if (!isActiveParticipant) return

        event.isCancelled = true
        event.reviveHealth = DownedBalance.DOWNED_FIXED_HP
        event.setShouldPlayDeathSound(false)
        event.keepInventory = true
        event.keepLevel = true
        event.drops.clear()
        event.deathMessage(null)
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (player.isOnline) enterDowned(player)
        })
    }

    // ---- 救助操作 ----

    @EventHandler(priority = EventPriority.HIGH)
    fun onInteractEntity(event: PlayerInteractEntityEvent) {
        val actor = event.player
        if (isDowned(actor.uniqueId)) {
            event.isCancelled = true
            return
        }
        if (event.hand != EquipmentSlot.HAND) return
        val targetId = resolveDownedTargetId(event.rightClicked) ?: return
        event.isCancelled = true
        handleRightClickRevive(actor, targetId)
    }

    // ---- ダウン中の行動制限 ----

    @EventHandler
    fun onMoveWhileDowned(event: PlayerMoveEvent) {
        if (!isDowned(event.player.uniqueId)) return
        val from = event.from
        val to = event.to
        if (from.x != to.x || from.y != to.y || from.z != to.z) {
            event.setTo(from)
        }
    }

    @EventHandler
    fun onSeatDismount(event: EntityDismountEvent) {
        val player = event.entity as? Player ?: return
        val group = downedEntities[player.uniqueId] ?: return
        if (event.dismounted.uniqueId == group.seatId) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onAttackWhileDowned(event: PrePlayerAttackEntityEvent) {
        if (isDowned(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onDamageByDowned(event: EntityDamageByEntityEvent) {
        val attacker = event.damager as? Player ?: return
        if (isDowned(attacker.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onInteractWhileDowned(event: PlayerInteractEvent) {
        if (isDowned(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onConsumeWhileDowned(event: PlayerItemConsumeEvent) {
        if (isDowned(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onDropWhileDowned(event: PlayerDropItemEvent) {
        if (isDowned(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBreakWhileDowned(event: BlockBreakEvent) {
        if (isDowned(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlaceWhileDowned(event: BlockPlaceEvent) {
        if (isDowned(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBucketEmptyWhileDowned(event: PlayerBucketEmptyEvent) {
        if (isDowned(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBucketFillWhileDowned(event: PlayerBucketFillEvent) {
        if (isDowned(event.player.uniqueId)) event.isCancelled = true
    }

    @EventHandler
    fun onGameModeChange(event: PlayerGameModeChangeEvent) {
        if (!TemperatureLogic.isColdExemptGameMode(event.newGameMode)) return
        if (isDowned(event.player.uniqueId)) {
            revivePlayer(event.player.uniqueId, ReviveSource.ADMIN_FORCE, helper = null, contributorId = null)
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        despawnVisuals(event.player.uniqueId)
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val playerId = event.player.uniqueId
        if (!isDowned(playerId)) return
        val phase = sessionService.phase
        if (phase != GamePhase.ACTIVE && phase != GamePhase.TRANSITIONING) {
            revivePlayer(playerId, ReviveSource.ADMIN_FORCE, helper = null, contributorId = null)
            return
        }
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            val player = Bukkit.getPlayer(playerId) ?: return@Runnable
            val state = downedStates[playerId] ?: return@Runnable
            if (downedEntities.containsKey(playerId)) return@Runnable
            player.setPose(Pose.SWIMMING, true)
            spawnVisuals(player, state)
        }, 2L)
    }

    private companion object {
        const val PRE_TELEPORT_HOOK_ID = "winter_downed_pre_tp"
        const val BLACKOUT_HOOK_ID = "winter_downed_sync"
    }
}
