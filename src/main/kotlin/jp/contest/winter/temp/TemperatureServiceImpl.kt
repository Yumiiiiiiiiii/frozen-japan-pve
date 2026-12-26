package jp.contest.winter.temp

import jp.contest.winter.core.springDisplay
import org.bukkit.entity.ItemDisplay
import jp.contest.winter.display.PropModels
import jp.contest.winter.combat.TwoHandedLogic
import jp.contest.winter.core.SessionStatsTracker
import jp.contest.winter.api.BaseDefenseService
import jp.contest.winter.api.ColdDiagnosisSnapshot
import jp.contest.winter.api.DangerLevel
import jp.contest.winter.api.FrozenStateSnapshot
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.HudService
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.SkillService
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.ThawSource
import jp.contest.winter.api.ToastPriority
import jp.contest.winter.world.BaseDefenseServiceImpl
import jp.contest.winter.world.MapStageServiceImpl
import jp.contest.winter.world.CaveArea
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.Interaction
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDismountEvent
import org.bukkit.event.player.PlayerGameModeChangeEvent
import org.bukkit.event.player.PlayerInputEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerItemConsumeEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID
import kotlin.math.roundToInt

/**
 * 気温・耐寒力・体温低下3段階予兆・氷漬けダウン＆解凍レスキュー管理サービス。
 */
class TemperatureServiceImpl(
    private val plugin: JavaPlugin,
    private val configProvider: () -> GameConfig,
    private val sessionService: SessionService,
    private val mapStageService: MapStageService,
    private val baseDefenseService: BaseDefenseService,
    private val skillService: SkillService,
    private val hudService: HudService
) : TemperatureService, Listener {

    private val config: GameConfig get() = configProvider()

    private data class FrozenEntityGroup(
        val seatId: UUID,
        val iceBlockId: UUID,
        val interactionId: UUID,
        val sosTextId: UUID,
        var lastRenderedText: String = ""
    )

    private val mm = MiniMessage.miniMessage()
    internal var stats: SessionStatsTracker? = null
    private val frozenTargetKey = NamespacedKey(PdcKeys.NAMESPACE, "frozen_target_uuid")

    private val bodyTemperatures = mutableMapOf<UUID, Double>()
    private val lastBodyTempDeltas = mutableMapOf<UUID, Double>()
    private val handWarmers = HandWarmerEffects()
    internal var caveAreas: (java.util.UUID) -> List<CaveArea> = { emptyList() }

    internal var baseHearth: (() -> jp.contest.winter.world.HearthRegion)? = null
    private fun hearthDistance(location: Location, impl: BaseDefenseServiceImpl): Double {
        val local = baseLocation(location) ?: return Double.POSITIVE_INFINITY
        return baseHearth?.invoke()?.distanceToSurface(local) ?: impl.hearthRegion.distanceToSurface(location)
    }

    internal var baseLocation: (Location) -> Location? = { it }
    internal var stagePoint: (jp.contest.winter.api.AnchorPoint) -> jp.contest.winter.api.AnchorPoint = { it }
    internal fun caveClimateAt(location: Location) = baseLocation(location)?.let { local ->
        location.world?.uid?.let { id -> caveAreas(id).firstNotNullOfOrNull { it.climateAt(local) } }
    }
    internal fun handWarmerSeconds(playerId: UUID) = handWarmers.secondsRemaining(playerId, Bukkit.getCurrentTick())
    internal fun clearHandWarmers() = handWarmers.clear()

    private val warmthBuffs = mutableMapOf<UUID, FoodWarmth>()
    private val hearthBlessings = mutableMapOf<UUID, WarmthBuff>()
    private val sneezeDebuffs = mutableMapOf<UUID, SneezeDebuff>()
    private val frozenStates = mutableMapOf<UUID, FrozenState>()
    private val frozenEntities = mutableMapOf<UUID, FrozenEntityGroup>()
    private val warningToastSent = mutableSetOf<UUID>()

    private var debugTempOverride: Double? = null
    var extraHeatProvider: ((Location) -> Double)? = null
    var extraPlayerResistanceProvider: ((Player) -> Double)? = null
    var downedCheckProvider: (UUID) -> Boolean = { false }
    private var tickTask: BukkitTask? = null
    private var tickCounter: Long = 0L

    override fun onEnable() {
        // ワールド間テレポート前に氷漬けシートへの騎乗を解除する（降車キャンセルで teleport が失敗するのを防ぐ）。
        // frozenStates は保持したままなので、続く blackoutHook で新ワールド側の解凍／レスキューを行う。
        (mapStageService as? MapStageServiceImpl)?.registerPreTeleportHook(PRE_TELEPORT_HOOK_ID) {
            despawnAllFrozenEntities()
        }
        mapStageService.registerBlackoutHook(
            id = "winter_temp_sync",
            priority = 50
        ) { _, to, targetWorld ->
            handleWorldBlackout(to, targetWorld)
        }
        startTickScheduler()
    }

    override fun onDisable() {
        stopTickScheduler()
        clearHandWarmers()
        (mapStageService as? MapStageServiceImpl)?.unregisterPreTeleportHook(PRE_TELEPORT_HOOK_ID)
        mapStageService.unregisterBlackoutHook("winter_temp_sync")
        despawnAllFrozenEntities()
    }

    private fun startTickScheduler() {
        stopTickScheduler()
        tickTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { tickLoop() },
            10L,
            10L
        )
    }

    private fun stopTickScheduler() {
        tickTask?.cancel()
        tickTask = null
    }

    fun setDebugTempOverride(value: Double?) {
        debugTempOverride = value
    }

    fun getDebugTempOverride(): Double? = debugTempOverride

    fun getEffectiveTemp(location: Location): Double =
        getAmbientTemperature(location, sessionService.currentStage)

    override fun getAmbientTemperature(location: Location, stage: SeasonStage): Double {
        if (debugTempOverride != null) return debugTempOverride!!
        val zone = mapStageService.resolveZone(location)
        val impl = baseDefenseService as? BaseDefenseServiceImpl
        val distance = if (impl != null) {
            hearthDistance(location, impl)
        } else {
            val hearthLoc = config.mapAnchors.hearth
            val dx = location.x - hearthLoc.x
            val dy = location.y - hearthLoc.y
            val dz = location.z - hearthLoc.z
            kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        }
        val maxHp = baseDefenseService.hearthMaxHp
        val hpRatio = if (maxHp > 0.0) baseDefenseService.hearthHp / maxHp else 0.0
        val spec = impl?.currentLevelSpec
        val extraRadius = spec?.heatRadiusBonus ?: 0.0
        val radiusResist = spec?.heatRadiusResistBonus ?: 0.0
        val ambientBase = caveClimateAt(location)?.ambientC
            ?: TemperatureLogic.calculateAmbientWithoutHearth(zone, stage, config.presets)
        val hearthBonus = TemperatureLogic.calculateHearthHeatBonus(distance, hpRatio, extraRadius, radiusResist)
        val extraHeat = extraHeatProvider?.invoke(location) ?: 0.0
        val townBonus = if (hpRatio > 0.0 && zone == jp.contest.winter.api.ZoneId.BASE_TOWN) {
            spec?.townWideResistBonus ?: 0.0
        } else {
            0.0
        }
        return ambientBase + hearthBonus + townBonus + extraHeat
    }

    fun isTownWideColdImmunityActive(location: Location): Boolean {
        if (debugTempOverride != null) return false
        val impl = baseDefenseService as? BaseDefenseServiceImpl ?: return false
        if (baseDefenseService.hearthHp <= 0.0) return false
        if (mapStageService.resolveZone(location) != jp.contest.winter.api.ZoneId.BASE_TOWN) return false
        return impl.currentLevelSpec.townWideColdImmunity
    }

    fun grantHearthBlessingToAll(bonusResistanceC: Double, durationSeconds: Int) {
        if (durationSeconds <= 0 || bonusResistanceC <= 0.0) return
        val ticks = durationSeconds.toLong() * 20L
        for (player in Bukkit.getOnlinePlayers()) {
            hearthBlessings[player.uniqueId] = WarmthBuff(
                bonusResistanceC = bonusResistanceC,
                remainingTicks = ticks,
                sourceItem = null
            )
        }
    }

    fun getPlayerResistance(player: Player): ColdResistanceBreakdown {
        val armorBonus = ColdItemValues.calculateEquippedArmorResistance(
            player.inventory.armorContents.map { item -> skillService.identifyItem(item) }
        )

        val buff = getWarmthBuff(player.uniqueId)
        val buffBonus = buff?.bonusResistanceC ?: 0.0
        val buffRemainingSeconds = buff?.let { ((it.remainingTicks + 19L) / 20L).toInt() } ?: 0

        val offhandItem = player.inventory.itemInOffHand
        // 両手持ちの武器を構えている間は、オフハンドの道具の効果も受けない
        val offhandBonus = if (TwoHandedLogic.isTwoHanded(skillService.identifyItem(player.inventory.itemInMainHand))) {
            0.0
        } else {
            ColdItemValues.offhandResistance(skillService.identifyItem(offhandItem))
        }

        val radiusSq = TemperatureLogic.HUDDLE_RADIUS * TemperatureLogic.HUDDLE_RADIUS
        val nearbyUnfrozenCount = player.world.players.count { other ->
            other.uniqueId != player.uniqueId &&
                !isFrozen(other.uniqueId) &&
                other.location.distanceSquared(player.location) <= radiusSq
        }

        val vehicleBonus = extraPlayerResistanceProvider?.invoke(player) ?: 0.0
        val blessingBonus = hearthBlessings[player.uniqueId]?.bonusResistanceC ?: 0.0

        return TemperatureLogic.calculateResistanceBreakdown(
            armorBonusC = armorBonus,
            foodBuffBonusC = buffBonus,
            foodBuffRemainingSeconds = buffRemainingSeconds,
            offhandBonusC = offhandBonus,
            nearbyUnfrozenCount = nearbyUnfrozenCount,
            vehicleBonusC = vehicleBonus,
            blessingBonusC = blessingBonus
        ).copy(handWarmerBonusC = handWarmers.bonus(player.uniqueId, Bukkit.getCurrentTick()))
    }

    override fun getColdResistance(player: Player): Double =
        getPlayerResistance(player).totalResistanceC

    override fun getEffectiveTemperature(player: Player): Double {
        val raw = getEffectiveTemp(player.location) + getColdResistance(player)
        if (isTownWideColdImmunityActive(player.location)) {
            val minTemp = (baseDefenseService as? BaseDefenseServiceImpl)?.currentLevelSpec?.townWideMinEffectiveTemp ?: 15.0
            return maxOf(raw, minTemp)
        }
        return raw
    }

    private fun isColdExemptPlayer(playerId: UUID): Boolean =
        TemperatureLogic.isColdExemptGameMode(Bukkit.getPlayer(playerId)?.gameMode)

    override fun getBodyTemperature(playerId: UUID): Double {
        if (isColdExemptPlayer(playerId)) return 100.0
        return bodyTemperatures[playerId] ?: 100.0
    }

    override fun setBodyTemperature(playerId: UUID, value: Double) = setBodyTemperature(playerId, value, allowOmamori = true)

    internal fun setDebugBodyTemperature(playerId: UUID, value: Double) = setBodyTemperature(playerId, value, allowOmamori = false)

    private fun setBodyTemperature(playerId: UUID, value: Double, allowOmamori: Boolean) {
        if (isColdExemptPlayer(playerId)) {
            bodyTemperatures[playerId] = 100.0
            lastBodyTempDeltas[playerId] = 0.0
            warningToastSent.remove(playerId)
            sneezeDebuffs.remove(playerId)
            Bukkit.getPlayer(playerId)?.let { it.freezeTicks = 0 }
            return
        }
        val clamped = value.coerceIn(0.0, 100.0)
        val previous = bodyTemperatures[playerId] ?: 100.0
        bodyTemperatures[playerId] = clamped
        if (clamped >= 35.0) {
            warningToastSent.remove(playerId)
        }
        val player = Bukkit.getPlayer(playerId)
        if (player != null) {
            if (clamped <= 0.0 && !isFrozen(playerId)) {
                freezePlayer(player, allowOmamori)
            } else if (previous >= 30.0 && clamped < 30.0 && !isFrozen(playerId)) {
                triggerLowTempWarningToast(player)
            }
        }
    }

    override fun addWarmthBuff(playerId: UUID, bonusResistanceC: Double, durationSeconds: Int, sourceItem: ItemId?) {
        warmthBuffs.getOrPut(playerId, ::FoodWarmth)
            .add(Bukkit.getCurrentTick().toLong(), bonusResistanceC, durationSeconds, sourceItem)
    }

    fun getWarmthBuff(playerId: UUID): WarmthBuff? {
        val buffs = warmthBuffs[playerId] ?: return null
        return buffs.strongest(Bukkit.getCurrentTick().toLong()) ?: run {
            warmthBuffs.remove(playerId)
            null
        }
    }

    fun hasSneezeDebuff(playerId: UUID): Boolean = playerId in sneezeDebuffs

    fun healBodyTemperature(playerId: UUID, delta: Double) {
        if (delta <= 0.0) return
        setBodyTemperature(playerId, getBodyTemperature(playerId) + delta)
    }

    fun cureSneeze(player: Player): Boolean {
        val removed = sneezeDebuffs.remove(player.uniqueId) != null
        if (removed) {
            player.sendMessage(mm.deserialize("<green>温かい飲み物でくしゃみが治った！</green>"))
        }
        return removed
    }

    fun isCoolingDown(playerId: UUID): Boolean = (lastBodyTempDeltas[playerId] ?: 0.0) < 0.0

    override fun getDangerLevel(playerId: UUID): DangerLevel =
        TemperatureLogic.computeDangerLevel(getBodyTemperature(playerId), isFrozen(playerId))

    override fun diagnose(player: Player): ColdDiagnosisSnapshot {
        val stage = sessionService.currentStage
        val zone = mapStageService.resolveZone(player.location)
        val ambientNoHearth = debugTempOverride ?: caveClimateAt(player.location)?.ambientC
            ?: TemperatureLogic.calculateAmbientWithoutHearth(
            zone = zone,
            stage = stage,
            presets = config.presets
        )
        val impl = baseDefenseService as? BaseDefenseServiceImpl
        val distance = if (impl != null) {
            hearthDistance(player.location, impl)
        } else {
            val hearthLoc = config.mapAnchors.hearth
            val dx = player.location.x - hearthLoc.x
            val dy = player.location.y - hearthLoc.y
            val dz = player.location.z - hearthLoc.z
            kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
        }
        val maxHp = baseDefenseService.hearthMaxHp
        val hpRatio = if (maxHp > 0.0) baseDefenseService.hearthHp / maxHp else 0.0
        val spec = impl?.currentLevelSpec
        val extraRadius = spec?.heatRadiusBonus ?: 0.0
        val radiusResist = spec?.heatRadiusResistBonus ?: 0.0
        val townBonus = if (debugTempOverride == null && hpRatio > 0.0 && zone == jp.contest.winter.api.ZoneId.BASE_TOWN) {
            spec?.townWideResistBonus ?: 0.0
        } else {
            0.0
        }
        val hearthBonus = if (debugTempOverride != null) {
            0.0
        } else {
            TemperatureLogic.calculateHearthHeatBonus(distance, hpRatio, extraRadius, radiusResist) +
                townBonus +
                (extraHeatProvider?.invoke(player.location) ?: 0.0)
        }
        val resistance = getPlayerResistance(player)
        val effective = TemperatureLogic.calculateEffectiveTempWithHearth(
            zone = zone,
            ambientWithHearthC = ambientNoHearth + hearthBonus,
            totalResistanceC = resistance.totalResistanceC,
            hearthAlive = hpRatio > 0.0,
            townWideResistBonus = 0.0, // already included in hearthBonus above
            townWideColdImmunity = spec?.townWideColdImmunity == true,
            townWideMinEffectiveTemp = spec?.townWideMinEffectiveTemp ?: 15.0,
            debugOverride = debugTempOverride
        )

        return ColdDiagnosisSnapshot(
            ambientTempC = ambientNoHearth,
            baseResistanceC = resistance.baseResistanceC + resistance.offhandBonusC + resistance.huddleBonusC + resistance.vehicleBonusC + resistance.blessingBonusC + resistance.handWarmerBonusC,
            armorBonusC = resistance.armorBonusC,
            foodBuffBonusC = resistance.foodBuffBonusC,
            hearthProximityBonusC = hearthBonus,
            effectiveTempC = effective,
            bodyTemp = getBodyTemperature(player.uniqueId),
            dangerLevel = getDangerLevel(player.uniqueId)
        )
    }

    override fun isFrozen(playerId: UUID): Boolean = playerId in frozenStates

    override fun getFrozenSnapshot(player: Player): FrozenStateSnapshot {
        val state = frozenStates[player.uniqueId]
        val frozen = state != null
        val nearestAllyDist = if (frozen) {
            player.world.players
                .filter { it.uniqueId != player.uniqueId && !isFrozen(it.uniqueId) }
                .minOfOrNull { it.location.distance(player.location) }
        } else {
            null
        }
        val remainingRescueTicks = if (state != null) {
            val req = currentRequiredRescueTicks()
            (req - state.frozenElapsedTicks).coerceAtLeast(0L)
        } else {
            0L
        }
        return FrozenStateSnapshot(
            playerId = player.uniqueId,
            isFrozen = frozen,
            thawProgress = if (state != null) (state.thawProgress / 100.0).coerceIn(0.0, 1.0) else 1.0,
            sosMessageIndex = state?.sosMessageIndex ?: 0,
            nearestAllyDistance = nearestAllyDist,
            townRescueAvailable = frozen,
            townRescueCooldownSeconds = ((remainingRescueTicks + 19L) / 20L).toInt()
        )
    }

    fun getThawProgressPercent(playerId: UUID): Double =
        frozenStates[playerId]?.thawProgress?.coerceIn(0.0, 100.0) ?: 100.0

    override fun freezePlayer(player: Player) = freezePlayer(player, allowOmamori = false)

    internal fun preventColdDowning(player: Player): Boolean {
        val allowOmamori = OmamoriProtection.canPreventColdDowning(isFrozen(player.uniqueId), debugTempOverride != null)
        return trySpendOmamori(player, allowOmamori)
    }

    private fun freezePlayer(player: Player, allowOmamori: Boolean) {
        if (TemperatureLogic.isColdExemptGameMode(player.gameMode)) return
        if (downedCheckProvider(player.uniqueId)) return
        if (isFrozen(player.uniqueId)) return
        if (trySpendOmamori(player, allowOmamori)) return

        val state = FrozenState()
        frozenStates[player.uniqueId] = state
        bodyTemperatures[player.uniqueId] = 0.0
        player.freezeTicks = 180

        spawnFrozenVisuals(player, state)

        player.world.playSound(player.location, Sound.BLOCK_GLASS_PLACE, 1.0f, 0.7f)
        player.world.playSound(player.location, Sound.ENTITY_PLAYER_HURT_FREEZE, 1.0f, 0.9f)

        hudService.pushToast(
            mm.deserialize("<aqua><bold>${player.name}</bold></aqua> <white>が氷漬けになった！急いで助けよう！</white>"),
            ToastPriority.CRITICAL,
            80L
        )
    }

    private fun trySpendOmamori(player: Player, allowOmamori: Boolean): Boolean {
        if (!allowOmamori || sessionService.phase != GamePhase.ACTIVE ||
            player.uniqueId !in sessionService.getParticipants() || downedCheckProvider(player.uniqueId) ||
            TemperatureLogic.isColdExemptGameMode(player.gameMode) ||
            player.world != mapStageService.getWorld(sessionService.currentStage)) return false
        val inventory = player.inventory
        val contents = inventory.contents.asSequence().map(skillService::identifyItem)
        val slot = OmamoriProtection.slotToSpend(allowOmamori, contents) ?: return false
        val charm = inventory.getItem(slot) ?: return false
        if (charm.amount > 1) {
            charm.amount -= 1
            inventory.setItem(slot, charm)
        } else {
            inventory.setItem(slot, null)
        }

        setBodyTemperature(player.uniqueId, OmamoriProtection.RECOVERY_TEMPERATURE)
        addWarmthBuff(player.uniqueId, OmamoriProtection.RESISTANCE, OmamoriProtection.DURATION_SECONDS, ItemId.OMAMORI)
        player.freezeTicks = 0
        val location = player.location
        player.playSound(location, Sound.ITEM_TOTEM_USE, 0.85f, 1.1f)
        player.world.spawnParticle(Particle.TOTEM_OF_UNDYING, location.add(0.0, 1.0, 0.0), 28, 0.4, 0.55, 0.4, 0.12)
        hudService.pushToast(
            mm.deserialize("<light_purple><bold>${player.name}</bold>はお守りに氷漬けから守られた！</light_purple>"),
            ToastPriority.EVENT,
            65L
        )
        return true
    }

    fun addThawProgress(targetId: UUID, amount: Double, source: ThawSource, helper: Player? = null): Boolean =
        contributeThaw(targetId, amount, source, helper)

    override fun contributeThaw(targetId: UUID, amount: Double, source: ThawSource, helper: Player?): Boolean =
        contributeThaw(targetId, amount, source, helper, helper?.uniqueId)

    internal fun contributeDogThaw(targetId: UUID, amount: Double, summonerId: UUID?): Boolean =
        contributeThaw(targetId, amount, ThawSource.ALLY_DOG, null, summonerId)

    private fun contributeThaw(targetId: UUID, amount: Double, source: ThawSource, helper: Player?, contributor: UUID?): Boolean {
        val state = frozenStates[targetId] ?: return false
        val targetPlayer = Bukkit.getPlayer(targetId)

        val instantThaw = when (source) {
            ThawSource.HOT_FOOD_SHARE,
            ThawSource.ADMIN_FORCE,
            ThawSource.HEARTH_HEAT,
            ThawSource.TOWN_ASSOCIATION_RESCUE -> true
            ThawSource.ALLY_INTERACT,
            ThawSource.ALLY_DOG -> false
        }

        val thawMultiplier = if (targetPlayer != null && !instantThaw) {
            val impl = baseDefenseService as? BaseDefenseServiceImpl
            val inTown = mapStageService.resolveZone(targetPlayer.location) == jp.contest.winter.api.ZoneId.BASE_TOWN
            val inHeat = impl != null &&
                impl.hearthRegion.distanceToSurface(targetPlayer.location) <= (TemperatureLogic.HEARTH_HEAT_RADIUS + impl.hearthRadiusBonus)
            if (inTown || inHeat) impl?.currentLevelSpec?.thawSpeedMultiplier?.coerceAtLeast(1.0) ?: 1.0 else 1.0
        } else {
            1.0
        }

        state.thawProgress = if (instantThaw) {
            100.0
        } else {
            (state.thawProgress + amount.coerceAtLeast(0.0) * thawMultiplier).coerceAtMost(100.0)
        }

        if (state.thawProgress >= 100.0) {
            when (source) {
                ThawSource.HOT_FOOD_SHARE, ThawSource.ALLY_INTERACT, ThawSource.ALLY_DOG ->
                    stats?.rescue(targetId, contributor)
                else -> Unit
            }
            frozenStates.remove(targetId)
            despawnFrozenVisuals(targetId)
            warningToastSent.remove(targetId)

            val restoredTemp = if (source == ThawSource.TOWN_ASSOCIATION_RESCUE) {
                TemperatureLogic.RESCUE_BODY_TEMP
            } else {
                TemperatureLogic.NORMAL_THAW_BODY_TEMP
            }
            bodyTemperatures[targetId] = restoredTemp
            lastBodyTempDeltas[targetId] = 0.0

            if (targetPlayer != null) {
                targetPlayer.freezeTicks = 0
                val center = targetPlayer.location.add(0.0, 1.0, 0.0)
                targetPlayer.world.spawnParticle(
                    Particle.BLOCK,
                    center,
                    24,
                    0.4,
                    0.6,
                    0.4,
                    0.08,
                    Material.PACKED_ICE.createBlockData()
                )
                targetPlayer.world.playSound(center, Sound.BLOCK_GLASS_BREAK, 1.0f, 0.9f)
                if (source == ThawSource.HOT_FOOD_SHARE && helper != null) {
                    targetPlayer.sendMessage(
                        mm.deserialize("<gold>${helper.name}</gold> <green>の温かい料理で解凍されました！</green>")
                    )
                    helper.sendMessage(
                        mm.deserialize("<gold>${targetPlayer.name}</gold> <green>を温かい料理で救出しました！</green>")
                    )
                } else if (source == ThawSource.ALLY_INTERACT && helper != null) {
                    targetPlayer.sendMessage(
                        mm.deserialize("<aqua>${helper.name}</aqua> <green>に氷を割ってもらいました！</green>")
                    )
                } else if (source == ThawSource.ALLY_DOG) {
                    targetPlayer.sendMessage(
                        mm.deserialize("<gold>町内会の救助犬</gold> <green>が駆けつけて氷を溶かしてくれました！ワン！</green>")
                    )
                }
            }
            return true
        }

        if (targetPlayer != null) {
            val center = targetPlayer.location.add(0.0, 1.0, 0.0)
            targetPlayer.world.spawnParticle(Particle.SNOWFLAKE, center, 8, 0.35, 0.45, 0.35, 0.03)
            targetPlayer.world.playSound(center, Sound.BLOCK_GLASS_HIT, 0.9f, 1.15f)
            updateSosTextIfDirty(targetId, state)
        }
        return false
    }

    override fun setSosMessageIndex(playerId: UUID, messageIndex: Int) {
        val state = frozenStates[playerId] ?: return
        state.sosMessageIndex = messageIndex
        updateSosTextIfDirty(playerId, state)
    }

    fun triggerRescue(player: Player): Boolean = requestTownAssociationRescue(player)

    override fun requestTownAssociationRescue(player: Player): Boolean {
        if (!isFrozen(player.uniqueId)) return false
        val targetWorld = mapStageService.getWorld(sessionService.currentStage) ?: player.world
        contributeThaw(player.uniqueId, 100.0, ThawSource.TOWN_ASSOCIATION_RESCUE, null)
        stats?.rescue(player.uniqueId, null)

        val safeLoc = (baseDefenseService as? BaseDefenseServiceImpl)?.hearthRegion?.safeRespawnPoint()
            ?.toLocation(targetWorld)
            ?: Location(targetWorld, config.mapAnchors.hearth.x, config.mapAnchors.hearth.y, config.mapAnchors.hearth.z + 1.8, 180f, 0f)
        player.teleport(safeLoc)

        sneezeDebuffs[player.uniqueId] = SneezeDebuff(
            remainingTicks = TemperatureLogic.SNEEZE_DEBUFF_TICKS,
            ticksUntilNextSneeze = TemperatureLogic.SNEEZE_INTERVAL_TICKS
        )
        player.sendMessage(
            mm.deserialize("<yellow>[町内会レスキュー]</yellow> 大囲炉裏前へ救助されました。<gray>くしゃみが出ている…温かい飲み物で治そう！</gray>")
        )
        player.playSound(player.location, Sound.BLOCK_BELL_USE, 0.7f, 1.25f)
        return true
    }

    override fun resetPlayerState(playerId: UUID) {
        bodyTemperatures.remove(playerId)
        lastBodyTempDeltas.remove(playerId)
        warmthBuffs.remove(playerId)
        handWarmers.remove(playerId)
        hearthBlessings.remove(playerId)
        sneezeDebuffs.remove(playerId)
        frozenStates.remove(playerId)
        warningToastSent.remove(playerId)
        despawnFrozenVisuals(playerId)
        Bukkit.getPlayer(playerId)?.let { it.freezeTicks = 0 }
    }

    internal var activeParticipantsProvider: (() -> List<Player>)? = null
    internal var isSessionPaused: () -> Boolean = { false }

    private fun tickLoop() {
        if (isSessionPaused() || sessionService.springDisplay) return
        tickCounter++
        val activeSession = sessionService.phase == GamePhase.ACTIVE
        val participants = sessionService.getParticipants()
        val now = Bukkit.getCurrentTick()
        handWarmers.expire(now)
        if (activeSession) mapStageService.getWorld(sessionService.currentStage)?.let(::emitGeothermalSteam)

        for (player in Bukkit.getOnlinePlayers()) {
            val id = player.uniqueId
            if (handWarmers.bonus(id, now) > 0.0) {
                player.world.spawnParticle(Particle.FLAME, player.location.add(0.0, 0.9, 0.0),
                    2, 0.25, 0.25, 0.25, 0.002)
            }

            if (TemperatureLogic.isColdExemptGameMode(player.gameMode)) {
                if (id in frozenStates) {
                    contributeThaw(id, 100.0, ThawSource.ADMIN_FORCE, null)
                }
                bodyTemperatures[id] = 100.0
                lastBodyTempDeltas[id] = 0.0
                warningToastSent.remove(id)
                sneezeDebuffs.remove(id)
                if (player.freezeTicks > 0) {
                    player.freezeTicks = 0
                }
                continue
            }

            if (downedCheckProvider(id)) {
                if (id in frozenStates) {
                    contributeThaw(id, 100.0, ThawSource.ADMIN_FORCE, null)
                }
                lastBodyTempDeltas[id] = 0.0
                continue
            }

            // 1. 御神火の加護経過。料理の耐寒は絶対tickで失効する。
            hearthBlessings[id]?.let { buff ->
                buff.remainingTicks -= 10L
                if (buff.remainingTicks <= 0L) {
                    hearthBlessings.remove(id)
                }
            }

            // 2. くしゃみデバフ経過
            sneezeDebuffs[id]?.let { debuff ->
                debuff.remainingTicks -= 10L
                if (debuff.remainingTicks <= 0L) {
                    sneezeDebuffs.remove(id)
                    player.sendActionBar(mm.deserialize("<green>くしゃみが収まった！</green>"))
                } else {
                    player.addPotionEffect(
                        PotionEffect(PotionEffectType.SLOWNESS, 30, 0, false, false, true)
                    )
                    debuff.ticksUntilNextSneeze -= 10L
                    if (debuff.ticksUntilNextSneeze <= 0L) {
                        debuff.ticksUntilNextSneeze = TemperatureLogic.SNEEZE_INTERVAL_TICKS
                        player.world.playSound(player.location, Sound.ENTITY_PANDA_SNEEZE, 0.85f, 1.15f)
                        player.sendMessage(mm.deserialize("<gray>ハクション！温かい飲み物で治そう。</gray>"))
                    }
                }
            }

            // 3. 氷漬け中処理
            val frozenState = frozenStates[id]
            if (frozenState != null) {
                frozenState.frozenElapsedTicks += 10L
                player.freezeTicks = 180
                updateSosTextIfDirty(id, frozenState)

                val reqTicks = currentRequiredRescueTicks()
                if (frozenState.frozenElapsedTicks >= reqTicks) {
                    requestTownAssociationRescue(player)
                }
                continue
            }

            // 4. セッション中（またはデバッグ気温上書き中）の体温更新
            val shouldSimulate = (activeSession && (participants.isEmpty() || id in participants)) ||
                debugTempOverride != null
            if (!shouldSimulate) continue

            val effective = getEffectiveTemperature(player)
            val townImmunity = isTownWideColdImmunityActive(player.location)
            val delta = TemperatureLogic.calculateBodyTempDelta(
                effectiveTempC = effective,
                stage = sessionService.currentStage,
                coldSeverityMultiplier = sessionService.activePresetEntry.coldSeverityMultiplier,
                intervalSeconds = 0.5,
                townWideImmunityActive = townImmunity
            )
            lastBodyTempDeltas[id] = delta

            val previous = getBodyTemperature(id)
            val updated = (previous + delta).coerceIn(0.0, 100.0)
            bodyTemperatures[id] = updated

            // 予兆1: 体温 < 60 かつ低下中 → 白い吐く息
            if (updated < 60.0 && delta < 0.0 && tickCounter % 2L == 0L) {
                val eye = player.eyeLocation
                val breathPos = eye.clone().add(eye.direction.multiply(0.45)).add(0.0, -0.15, 0.0)
                player.world.spawnParticle(Particle.CLOUD, breathPos, 1, 0.05, 0.03, 0.05, 0.008)
            }

            // 予兆2: 体温 < 30 → 霜エフェクト + 軽い移動速度低下 + 初回警告トースト
            if (updated < 30.0) {
                player.freezeTicks = 150
                player.addPotionEffect(
                    PotionEffect(PotionEffectType.SLOWNESS, 30, 0, false, false, true)
                )
                if (warningToastSent.add(id)) {
                    triggerLowTempWarningToast(player)
                }
            } else if (updated >= 35.0) {
                warningToastSent.remove(id)
                if (player.freezeTicks > 0) {
                    player.freezeTicks = (player.freezeTicks - 20).coerceAtLeast(0)
                }
            }

            // 予兆3: 体温 < 15 → 震え・心音SE
            if (updated < 15.0 && tickCounter % 2L == 0L) {
                player.playSound(player.location, Sound.ENTITY_WARDEN_HEARTBEAT, 0.65f, 1.0f)
                player.playSound(player.location, Sound.BLOCK_POWDER_SNOW_STEP, 0.45f, 0.8f)
            }

            // 氷漬け遷移
            if (updated <= 0.0) {
                freezePlayer(player, allowOmamori = debugTempOverride == null)
            }
        }
    }

    private fun triggerLowTempWarningToast(player: Player) {
        hudService.pushToast(
            jp.contest.winter.api.HudToast(
                message = mm.deserialize("<aqua>体温が危険域！大囲炉裏で温まろう！</aqua>"),
                priority = ToastPriority.CRITICAL,
                durationTicks = 60L,
                soundKey = "block.note_block.bass"
            ),
            targetPlayers = listOf(player)
        )
    }

    private fun currentRequiredRescueTicks(): Long {
        val online = activeParticipantsProvider?.invoke() ?: Bukkit.getOnlinePlayers()
        val unableToAct = online.count { it.uniqueId in frozenStates || downedCheckProvider(it.uniqueId) }
        return TemperatureLogic.requiredRescueTicks(online.size, unableToAct)
    }

    internal fun reevaluateFrozenRescues() {
        val required = currentRequiredRescueTicks()
        for (player in activeParticipantsProvider?.invoke().orEmpty()) {
            val state = frozenStates[player.uniqueId] ?: continue
            if (state.frozenElapsedTicks >= required) requestTownAssociationRescue(player)
            else updateSosTextIfDirty(player.uniqueId, state)
        }
    }

    private fun emitGeothermalSteam(world: World) {
        for (cave in caveAreas(world.uid)) {
            if (cave.appliesTo(world.uid) && cave.radius > 0.0) emitGeothermalSteam(world, cave)
        }
    }

    private fun emitGeothermalSteam(world: World, cave: CaveArea) {
        val center = cave.core?.let(stagePoint)?.toLocation(world)?.add(0.0, 0.45, 0.0) ?: return
        if (!world.isChunkLoaded(center.blockX shr 4, center.blockZ shr 4) ||
            world.players.none { it.location.distanceSquared(center) <= 32.0 * 32.0 }) return
        world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, center, 3, 1.4, 0.18, 1.4, 0.004)
        world.spawnParticle(Particle.FLAME, center, 1, 1.2, 0.15, 1.2, 0.002)
    }

    private fun handleWorldBlackout(targetStage: SeasonStage, targetWorld: World) {
        clearHandWarmers()
        if (targetStage != SeasonStage.RISSHUN) emitGeothermalSteam(targetWorld)
        val frozenIds = frozenStates.keys.toList()
        if (frozenIds.isEmpty()) return

        for (id in frozenIds) {
            despawnFrozenVisuals(id)
            val player = Bukkit.getPlayer(id)
            if (targetStage == SeasonStage.RISSHUN) {
                contributeThaw(id, 100.0, ThawSource.HEARTH_HEAT, null)
            } else if (player != null) {
                contributeThaw(id, 100.0, ThawSource.TOWN_ASSOCIATION_RESCUE, null)
                val safeLoc = (baseDefenseService as? BaseDefenseServiceImpl)?.hearthRegion?.safeRespawnPoint()
                    ?.toLocation(targetWorld)
                    ?: Location(targetWorld, config.mapAnchors.hearth.x, config.mapAnchors.hearth.y, config.mapAnchors.hearth.z + 1.8, 180f, 0f)
                player.teleport(safeLoc)
                sneezeDebuffs[id] = SneezeDebuff(
                    remainingTicks = TemperatureLogic.SNEEZE_DEBUFF_TICKS,
                    ticksUntilNextSneeze = TemperatureLogic.SNEEZE_INTERVAL_TICKS
                )
            } else {
                frozenStates.remove(id)
                bodyTemperatures[id] = TemperatureLogic.RESCUE_BODY_TEMP
            }
        }
    }

    private fun spawnFrozenVisuals(player: Player, state: FrozenState) {
        despawnFrozenVisuals(player.uniqueId)
        val loc = player.location
        val world = loc.world ?: return
        val sessionId = sessionService.sessionId

        val seat = world.spawn(loc, TextDisplay::class.java) { display ->
            display.viewRange = 0.0f
            display.isPersistent = false
            display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        }
        seat.addPassenger(player)

        val iceBlock: Display = if (PropModels.enabled) {
            // 中の姿が見える半透明の氷。解凍が半分を超えるとひび割れに差し替える
            PropModels.spawn(loc, "ice_shell", sessionId) { display ->
                display.interpolationDelay = 0
                display.interpolationDuration = 2
            }
        } else world.spawn(loc, BlockDisplay::class.java) { display ->
            display.block = Material.PACKED_ICE.createBlockData()
            display.transformation = baseIceTransformation(0f)
            display.interpolationDelay = 0
            display.interpolationDuration = 2
            display.isPersistent = false
            display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        }

        val interaction = world.spawn(loc, Interaction::class.java) { entity ->
            entity.interactionWidth = 1.4f
            entity.interactionHeight = 2.1f
            entity.isResponsive = true
            entity.isPersistent = false
            entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            entity.persistentDataContainer.set(
                frozenTargetKey,
                PersistentDataType.STRING,
                player.uniqueId.toString()
            )
        }

        val sosTextRaw = buildSosMiniMessage(state)
        val sosText = world.spawn(loc.clone().add(0.0, 2.4, 0.0), TextDisplay::class.java) { display ->
            display.text(mm.deserialize(sosTextRaw))
            display.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            display.billboard = Display.Billboard.VERTICAL
            display.viewRange = 1.2f
            display.isShadowed = true
            display.isPersistent = false
            display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        }

        frozenEntities[player.uniqueId] = FrozenEntityGroup(
            seatId = seat.uniqueId,
            iceBlockId = iceBlock.uniqueId,
            interactionId = interaction.uniqueId,
            sosTextId = sosText.uniqueId,
            lastRenderedText = sosTextRaw
        )
    }

    private fun baseIceTransformation(offsetX: Float): Transformation = Transformation(
        Vector3f(-0.625f + offsetX, 0.0f, -0.625f),
        Quaternionf(),
        Vector3f(1.25f, 2.05f, 1.25f),
        Quaternionf()
    )

    private fun iceTransformation(ice: Display, offsetX: Float): Transformation =
        if (ice is ItemDisplay) PropModels.transform(Vector3f(offsetX, 0f, 0f)) else baseIceTransformation(offsetX)

    private fun buildSosMiniMessage(state: FrozenState): String {
        val pct = state.thawProgress.roundToInt().coerceIn(0, 100)
        val phrase = TemperatureLogic.SOS_MESSAGES[
            state.sosMessageIndex.coerceIn(0, TemperatureLogic.SOS_MESSAGES.lastIndex)
        ]
        return "<aqua><bold>❄ $phrase ❄</bold></aqua>\n<white>解凍: <yellow>${pct}%</yellow> (叩く/汁物で救出)</white>"
    }

    private fun updateSosTextIfDirty(playerId: UUID, state: FrozenState) {
        val group = frozenEntities[playerId] ?: return
        val nextText = buildSosMiniMessage(state)
        if (nextText == group.lastRenderedText) return
        group.lastRenderedText = nextText
        val textDisplay = Bukkit.getEntity(group.sosTextId) as? TextDisplay ?: return
        textDisplay.text(mm.deserialize(nextText))
    }

    private fun despawnFrozenVisuals(playerId: UUID) {
        val group = frozenEntities.remove(playerId) ?: return
        val seat = Bukkit.getEntity(group.seatId)
        seat?.eject()
        seat?.remove()
        Bukkit.getEntity(group.iceBlockId)?.remove()
        Bukkit.getEntity(group.interactionId)?.remove()
        Bukkit.getEntity(group.sosTextId)?.remove()
    }

    private fun despawnAllFrozenEntities() {
        frozenEntities.keys.toList().forEach(::despawnFrozenVisuals)
        frozenEntities.clear()
    }

    private fun handleRescueInteraction(helper: Player, targetId: UUID, isRightClick: Boolean) {
        val id = helper.uniqueId
        if (id == targetId || helper.isDead || helper.gameMode == GameMode.SPECTATOR || isFrozen(id) || downedCheckProvider(id) ||
            sessionService.phase != GamePhase.ACTIVE || id !in sessionService.getParticipants()) return
        if (!isFrozen(targetId)) return

        if (isRightClick) {
            val held = helper.inventory.itemInMainHand
            val itemId = skillService.identifyItem(held)
            if (ColdItemValues.isHotSoupForInstantThaw(itemId)) {
                if (contributeThaw(targetId, 100.0, ThawSource.HOT_FOOD_SHARE, helper)) {
                    val remainder = held.takeIf { it.amount > 1 }?.clone()?.apply { amount -= 1 }
                    helper.inventory.setItemInMainHand(remainder)
                }
                return
            }
        }
        contributeThaw(targetId, TemperatureLogic.HAND_HIT_THAW_AMOUNT, ThawSource.ALLY_INTERACT, helper)
    }

    private fun resolveFrozenTargetId(entity: org.bukkit.entity.Entity): UUID? {
        if (entity is Player && isFrozen(entity.uniqueId)) return entity.uniqueId
        val raw = entity.persistentDataContainer.get(frozenTargetKey, PersistentDataType.STRING) ?: return null
        return runCatching { UUID.fromString(raw) }.getOrNull()
    }

    /**
     * 他の Interaction（軽トラの運転席等）と当たり判定が重なった場合に、
     * クリック地点付近の氷漬けプレイヤーへの救出操作を優先する。
     * @return 救出操作を実行した場合 true
     */
    fun tryRescueNear(helper: Player, location: Location, isRightClick: Boolean, radius: Double = 1.6): Boolean {
        if (frozenStates.isEmpty()) return false
        if (isFrozen(helper.uniqueId)) return false
        val world = location.world ?: return false
        val radiusSq = radius * radius
        val target = frozenStates.keys
            .asSequence()
            .filter { it != helper.uniqueId }
            .mapNotNull { Bukkit.getPlayer(it) }
            .filter { it.world == world && it.location.distanceSquared(location) <= radiusSq }
            .minByOrNull { it.location.distanceSquared(location) }
            ?: return false
        handleRescueInteraction(helper, target.uniqueId, isRightClick)
        return true
    }

    @EventHandler
    fun onPlayerInput(event: PlayerInputEvent) {
        val player = event.player
        val state = frozenStates[player.uniqueId] ?: return
        if (!event.input.isJump) return

        val now = System.currentTimeMillis()
        if (now - state.lastShakeMillis < 700L) return
        state.lastShakeMillis = now

        val group = frozenEntities[player.uniqueId] ?: return
        val iceBlock = Bukkit.getEntity(group.iceBlockId) as? Display
        if (iceBlock != null) {
            iceBlock.interpolationDelay = 0
            iceBlock.interpolationDuration = 2
            iceBlock.transformation = iceTransformation(iceBlock, 0.14f)
            if (iceBlock is ItemDisplay && state.thawProgress >= 50.0) {
                iceBlock.setItemStack(PropModels.item("ice_shell_cracked"))
            }
            Bukkit.getScheduler().runTaskLater(plugin, Runnable {
                val stillIce = Bukkit.getEntity(group.iceBlockId) as? Display ?: return@Runnable
                stillIce.interpolationDelay = 0
                stillIce.interpolationDuration = 2
                stillIce.transformation = iceTransformation(stillIce, 0f)
            }, 2L)
        }
        player.world.playSound(player.location, Sound.BLOCK_GLASS_HIT, 0.9f, 0.7f)
        player.world.spawnParticle(Particle.SNOWFLAKE, player.location.add(0.0, 1.0, 0.0), 6, 0.4, 0.4, 0.4, 0.02)
    }

    @EventHandler
    fun onInteractEntity(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val targetId = resolveFrozenTargetId(event.rightClicked) ?: return
        event.isCancelled = true
        handleRescueInteraction(event.player, targetId, isRightClick = true)
    }

    @EventHandler
    fun onDamageFrozenEntity(event: EntityDamageByEntityEvent) {
        val helper = event.damager as? Player ?: return
        val targetId = resolveFrozenTargetId(event.entity) ?: return
        event.isCancelled = true
        handleRescueInteraction(helper, targetId, isRightClick = false)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onConsumeItem(event: PlayerItemConsumeEvent) {
        val player = event.player
        if (!hasSneezeDebuff(player.uniqueId)) return
        val itemId = skillService.identifyItem(event.item)
        if (ColdItemValues.isSneezeCureItem(itemId)) {
            cureSneeze(player)
        }
    }

    @EventHandler
    fun onSeatDismount(event: EntityDismountEvent) {
        val player = event.entity as? Player ?: return
        val group = frozenEntities[player.uniqueId] ?: return
        if (event.dismounted.uniqueId == group.seatId) {
            event.isCancelled = true
        }
    }

    @EventHandler
    fun onMoveWhileFrozen(event: PlayerMoveEvent) {
        if (!isFrozen(event.player.uniqueId)) return
        val from = event.from
        val to = event.to
        if (from.x != to.x || from.y != to.y || from.z != to.z) {
            event.setTo(from)
        }
    }

    @EventHandler
    fun onGameModeChange(event: PlayerGameModeChangeEvent) {
        if (!TemperatureLogic.isColdExemptGameMode(event.newGameMode)) return
        val player = event.player
        val id = player.uniqueId
        if (id in frozenStates) {
            contributeThaw(id, 100.0, ThawSource.ADMIN_FORCE, null)
        }
        bodyTemperatures[id] = 100.0
        lastBodyTempDeltas[id] = 0.0
        warningToastSent.remove(id)
        sneezeDebuffs.remove(id)
        player.freezeTicks = 0
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onUseHandWarmer(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        val player = event.player
        val hand = event.hand ?: return
        val stack = player.inventory.getItem(hand)
        if (skillService.identifyItem(stack) != ItemId.HAND_WARMER) return

        event.isCancelled = true
        val id = player.uniqueId
        if (sessionService.phase != GamePhase.ACTIVE || id !in sessionService.getParticipants() ||
            player.world != mapStageService.getWorld(sessionService.currentStage) ||
            !HandWarmerEffects.canActivate(player.isDead, player.gameMode == GameMode.SPECTATOR,
                isFrozen(id), downedCheckProvider(id))) return

        val now = Bukkit.getCurrentTick()
        if (handWarmers.activatedThisTick(id, now) ||
            (hand == EquipmentSlot.OFF_HAND &&
                skillService.identifyItem(player.inventory.itemInMainHand) == ItemId.HAND_WARMER)) return

        stack.amount -= 1
        player.inventory.setItem(hand, stack.takeIf { it.amount > 0 })
        handWarmers.refresh(id, now)
        player.playSound(player.location, Sound.ITEM_FIRECHARGE_USE, 0.35f, 1.45f)
    }

    @EventHandler
    fun onHandWarmerWorldChange(event: PlayerChangedWorldEvent) {
        handWarmers.remove(event.player.uniqueId)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) = clearDepartingPlayer(event.player)

    internal fun clearDepartingPlayer(player: Player) {
        val id = player.uniqueId
        handWarmers.remove(id)
        if (frozenStates.remove(id) == null) return
        despawnFrozenVisuals(id)
        bodyTemperatures[id] = TemperatureLogic.NORMAL_THAW_BODY_TEMP
        lastBodyTempDeltas.remove(id)
        warningToastSent.remove(id)
        player.freezeTicks = 0
    }

    private companion object {
        const val PRE_TELEPORT_HOOK_ID = "winter_temp_pre_tp"
    }
}
