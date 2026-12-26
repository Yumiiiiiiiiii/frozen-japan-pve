package jp.contest.winter.display

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.DisplayFacade
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.StationStateSnapshot
import jp.contest.winter.api.StationType
import jp.contest.winter.api.StationView
import jp.contest.winter.display.bettermodel.ModelBridge
import jp.contest.winter.display.bettermodel.ModelConfig
import jp.contest.winter.display.bettermodel.NoOpModelBridge
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.data.BlockData
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Transformation
import org.bukkit.util.Vector
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * DisplayEntity / InteractionEntity / 頭上 TextDisplay 統合ファサード。
 * 伸びるお餅拘束と飛び道具追従 BlockDisplay の補間を単一の 2tick 共有タスクで駆動する。
 */
class DefaultDisplayFacade(
    private val plugin: JavaPlugin
) : DisplayFacade, Listener {

    companion object {
        const val KEY_COMBAT_DISPLAY_RAW = "winter_combat_display"
        val KEY_COMBAT_DISPLAY: NamespacedKey = NamespacedKey(PdcKeys.NAMESPACE, KEY_COMBAT_DISPLAY_RAW)
    }

    private class RealStationView(
        override val stationId: String,
        override val type: StationType
    ) : StationView {
        var lastAnchor: AnchorPoint? = null
        var lastState: StationStateSnapshot? = null
        private var textDisplayId: UUID? = null
        private var textDisplayRef: TextDisplay? = null

        override fun spawn(world: World, anchor: AnchorPoint, sessionId: String, state: StationStateSnapshot) {
            despawn()
            lastAnchor = anchor
            lastState = state
            val loc = anchor.toLocation(world)
            val textLoc = loc.clone().add(0.0, 2.05, 0.0)
            val comp = buildComponent(state)
            val display = world.spawn(textLoc, TextDisplay::class.java) { td ->
                td.text(comp)
                td.backgroundColor = Color.fromARGB(0, 0, 0, 0)
                td.billboard = Display.Billboard.VERTICAL
                td.viewRange = if (type == StationType.HEARTH) 1.8f else 1.25f
                td.isShadowed = true
                td.isPersistent = false
                td.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            }
            textDisplayId = display.uniqueId
            textDisplayRef = display
        }

        override fun updateStatus(state: StationStateSnapshot) {
            if (state == lastState) return
            lastState = state
            val td = textDisplayRef?.takeIf { it.isValid }
                ?: textDisplayId?.let { Bukkit.getEntity(it) as? TextDisplay }
                ?: return
            textDisplayRef = td
            td.text(buildComponent(state))
        }

        override fun despawn() {
            textDisplayRef?.remove()
            textDisplayId?.let { Bukkit.getEntity(it)?.remove() }
            textDisplayRef = null
            textDisplayId = null
        }

        private fun buildComponent(state: StationStateSnapshot): Component {
            var comp = Component.empty()
                .append(state.title)
                .append(Component.newline())
                .append(state.statusLine)
            if (state.warningBadge != null) {
                comp = comp.append(Component.newline()).append(state.warningBadge)
            }
            return comp
        }
    }

    private data class ActiveMochiTether(
        val targetId: UUID,
        val displayId: UUID,
        val anchor: Location,
        var remainingTicks: Int,
        val isBoss: Boolean,
        val sessionId: String,
        var ticksElapsed: Int = 0
    )

    private data class ProjectileVisual(
        val projectileRef: Entity,
        val displayRef: Display,
        val displayId: UUID,
        val halfScale: Float,
        val trailSnow: Boolean,
        val trailFlame: Boolean = false,
        val trailZunda: Boolean = false,
        var isPassenger: Boolean
    )

    private data class ProjectilePropVisual(
        val projectileRef: Entity,
        val propKey: String,
        val modelId: String,
        val sessionId: String,
        val trailSnow: Boolean,
        val trailFlame: Boolean,
        val trailZunda: Boolean = false
    )

    private data class ZundaZoneVisual(
        val zoneId: Long,
        val sessionId: String,
        val propKeys: List<String>,
        val fallbackDisplayIds: List<UUID>
    )

    private data class EnemyAlertPlate(
        val targetId: UUID,
        val displayId: UUID,
        val sessionId: String,
        val yOffset: Double,
        var remainingTicks: Int = 120,
        var lastX: Double = Double.NaN,
        var lastY: Double = Double.NaN,
        var lastZ: Double = Double.NaN
    )

    private data class MochiCheekVisual(
        val targetId: UUID,
        val leftDisplayId: UUID,
        val rightDisplayId: UUID,
        val sessionId: String,
        var remainingTicks: Int,
        var ticksElapsed: Int = 0
    )

    private val stations = linkedMapOf<String, RealStationView>()
    private val overheadPlates = linkedMapOf<UUID, Component>()
    private val activeMochis = linkedMapOf<UUID, ActiveMochiTether>()
    private val bossLastTetherMillis = mutableMapOf<UUID, Long>()
    private val projectileVisuals = linkedMapOf<UUID, ProjectileVisual>()
    private val projectilePropVisuals = linkedMapOf<UUID, ProjectilePropVisual>()
    private val mochiSplatKeys = linkedMapOf<UUID, Pair<String, String>>() // targetId -> (propKey, sessionId)
    private val zundaZoneVisuals = linkedMapOf<Long, ZundaZoneVisual>()
    private val enemyAlertPlates = linkedMapOf<UUID, EnemyAlertPlate>()

    private class EnemyNameplate(
        val display: TextDisplay,
        var text: Component,
        val height: Double,
        val scale: Float,
        val topY: Double,
        var aligned: Boolean = false
    )

    private val enemyNameplates = linkedMapOf<UUID, EnemyNameplate>()

    fun hasEnemyNameplate(target: Entity): Boolean {
        val plate = enemyNameplates[target.uniqueId] ?: return false
        return plate.display.isValid && plate.display.vehicle == target
    }

    /**
     * 敵の名前と体力の札。敵の乗客にするので、移動に遅れず、壁越しにも見えない。
     * 札があれば文面だけを差し替える。[height] は足元から札の下端までの高さ。
     */
    fun showEnemyNameplate(
        target: LivingEntity,
        text: Component,
        sessionId: String,
        height: Double,
        scale: Float,
        viewRange: Float,
        heightBlocks: Double
    ) {
        if (!target.isValid || target.isDead) return
        val existing = enemyNameplates[target.uniqueId]
        if (existing != null && hasEnemyNameplate(target)) {
            if (existing.text != text) {
                existing.text = text
                existing.display.text(text)
            }
            return
        }
        removeEnemyNameplate(target.uniqueId)
        val display = target.world.spawn(target.location, TextDisplay::class.java) { td ->
            td.text(text)
            td.backgroundColor = Color.fromARGB(0x98, 10, 20, 40)
            td.billboard = Display.Billboard.CENTER
            td.brightness = Display.Brightness(15, 15)
            td.viewRange = viewRange
            td.isShadowed = true
            td.isSeeThrough = false
            td.isPersistent = false
            td.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            td.persistentDataContainer.set(KEY_COMBAT_DISPLAY, PersistentDataType.STRING, "enemy_nameplate")
        }
        if (!target.addPassenger(display)) {
            display.remove()
            return
        }
        display.transformation = Transformation(Vector3f(), Quaternionf(), Vector3f(scale), Quaternionf())
        enemyNameplates[target.uniqueId] = EnemyNameplate(display, text, height, scale, height + heightBlocks * 1.4)
    }

    /**
     * 乗客の取り付け位置は敵の大きさで変わるので、実際の位置との差だけ札を持ち上げる。
     * 位置は乗せた次の tick にサーバーへ反映されるため、そろうまで共有ループから呼ぶ。
     */
    fun alignEnemyNameplate(target: Entity) {
        val plate = enemyNameplates[target.uniqueId] ?: return
        if (plate.aligned || plate.display.vehicle != target) return
        val attached = plate.display.location.y - target.location.y
        if (attached < 0.3) return
        plate.aligned = true
        plate.display.transformation = Transformation(
            Vector3f(0f, (plate.height - attached).toFloat(), 0f), Quaternionf(), Vector3f(plate.scale), Quaternionf()
        )
    }

    fun removeEnemyNameplate(targetId: UUID) {
        enemyNameplates.remove(targetId)?.display?.remove()
    }
    private val mochiCheeks = linkedMapOf<UUID, MochiCheekVisual>()
    private val zundaDustOptions = Particle.DustOptions(Color.fromRGB(0x88E040), 1.1f)

    private var interpTask: BukkitTask? = null
    internal var isEnemyDisplaced: (UUID) -> Boolean = { false }
    var twoTickFollowerHook: (() -> Unit)? = null
    private val extraTwoTickHooks = mutableListOf<() -> Unit>()

    fun addTwoTickHook(hook: () -> Unit) {
        if (hook !in extraTwoTickHooks) {
            extraTwoTickHooks.add(hook)
        }
    }

    fun removeTwoTickHook(hook: () -> Unit) {
        extraTwoTickHooks.remove(hook)
    }
    var defaultSessionIdProvider: (() -> String)? = null
    var modelBridge: ModelBridge = NoOpModelBridge
    var modelConfig: ModelConfig = ModelConfig.EMPTY

    override fun onEnable() {
        startInterpolationTask()
    }

    override fun onDisable() {
        stopInterpolationTask()
        clearCombatDisplays()
        despawnAllStations()
        overheadPlates.clear()
    }

    private fun startInterpolationTask() {
        stopInterpolationTask()
        interpTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { tickTwoTickLoop() },
            2L,
            2L
        )
    }

    private fun stopInterpolationTask() {
        interpTask?.cancel()
        interpTask = null
    }

    override fun spawnOrUpdateStation(
        world: World,
        anchor: AnchorPoint,
        state: StationStateSnapshot
    ): StationView {
        val view = stations.getOrPut(state.stationId) {
            RealStationView(state.stationId, state.type)
        }
        if (view.lastAnchor != anchor) {
            val sid = defaultSessionIdProvider?.invoke() ?: "station"
            view.spawn(world, anchor, sid, state)
        } else {
            view.updateStatus(state)
        }
        return view
    }

    override fun getStation(stationId: String): StationView? = stations[stationId]

    internal fun translateStations(delta: jp.contest.winter.world.StagePlacement) {
        stations.values.forEach { view -> view.lastAnchor = view.lastAnchor?.let(delta::shift) }
    }

    override fun respawnAllStationsInWorld(targetWorld: World, sessionId: String) {
        stations.values.forEach { view ->
            val anchor = view.lastAnchor ?: return@forEach
            val state = view.lastState ?: return@forEach
            view.spawn(targetWorld, anchor, sessionId, state)
        }
    }

    override fun despawnAllStations() {
        stations.values.forEach { it.despawn() }
        stations.clear()
    }

    override fun updateOverheadPlate(targetEntityId: UUID, text: Component) {
        overheadPlates[targetEntityId] = text
    }

    override fun removeOverheadPlate(targetEntityId: UUID) {
        overheadPlates.remove(targetEntityId)
    }

    fun canApplyMochiToBoss(bossId: UUID, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val last = bossLastTetherMillis[bossId] ?: return true
        return (nowMillis - last) >= MochiStretchMath.BOSS_IMMUNITY_MILLIS
    }

    fun recordBossMochiApplied(bossId: UUID, nowMillis: Long = System.currentTimeMillis()) {
        bossLastTetherMillis[bossId] = nowMillis
    }

    fun getActiveStretchingMochiCount(): Int = activeMochis.size

    fun removeStretchingMochi(targetId: UUID) {
        mochiSplatKeys.remove(targetId)?.let { (propKey, _) ->
            modelBridge.removePropModel(propKey)
        }
        val old = activeMochis.remove(targetId) ?: return
        Bukkit.getEntity(old.displayId)?.remove()
    }

    override fun spawnStretchingMochi(origin: Location, targetEntity: Entity, durationTicks: Int, sessionId: String) {
        val world = origin.world ?: return
        if (durationTicks <= 0 || !targetEntity.isValid || targetEntity.isDead) return

        // 同じ敵に既存の餅アンカーがあれば即差し替え（二重表示防止）
        activeMochis.remove(targetEntity.uniqueId)?.let { old ->
            Bukkit.getEntity(old.displayId)?.remove()
        }

        val isBoss = targetEntity.persistentDataContainer.get(PdcKeys.ENEMY_TYPE, PersistentDataType.STRING) ==
            EnemyType.SNOW_ONI.name

        val anchorLoc = Location(world, origin.x, origin.y, origin.z, 0f, 0f)
        val attachOffsetY = (targetEntity.height * 0.45).coerceAtMost(2.4)
        val dx = targetEntity.location.x - anchorLoc.x
        val dy = (targetEntity.location.y + attachOffsetY) - anchorLoc.y
        val dz = targetEntity.location.z - anchorLoc.z
        val initialTf = MochiStretchMath.computeStretchTransform(dx, dy, dz)

        fun prepare(entity: Display) {
            entity.isPersistent = false
            entity.interpolationDelay = 0
            entity.interpolationDuration = 2
            entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            entity.persistentDataContainer.set(KEY_COMBAT_DISPLAY, PersistentDataType.STRING, "mochi_tether")
        }
        val display: Display = if (PropModels.enabled) {
            PropModels.spawn(anchorLoc, "mochi_strand", sessionId, tetherTransform(initialTf)) { prepare(it) }
        } else {
            world.spawn(anchorLoc, BlockDisplay::class.java) { entity ->
                prepare(entity)
                entity.block = Material.WHITE_CONCRETE.createBlockData()
                entity.transformation = tetherTransform(initialTf)
            }
        }

        activeMochis[targetEntity.uniqueId] = ActiveMochiTether(
            targetId = targetEntity.uniqueId,
            displayId = display.uniqueId,
            anchor = anchorLoc,
            remainingTicks = durationTicks,
            isBoss = isBoss,
            sessionId = sessionId,
            ticksElapsed = 0
        )

        // BetterModel が有効ならアンカー地面に足元餅プロップを併用配置
        val splatDef = modelConfig.resolveBoundProp("mochi_tether_splat")
        if (splatDef != null && modelBridge.isModelLoaded(splatDef.modelId)) {
            val splatKey = "mochi_splat:${targetEntity.uniqueId}"
            if (modelBridge.spawnPropModel(splatKey, anchorLoc, splatDef.modelId, targetEntity.location.yaw)) {
                splatDef.animation("land")?.let { modelBridge.playAnimation(splatKey, it, loop = false, forceRestart = true) }
                    ?: splatDef.animation("idle")?.let { modelBridge.playAnimation(splatKey, it, loop = true) }
                mochiSplatKeys[targetEntity.uniqueId] = splatKey to sessionId
            }
        }

        world.playSound(anchorLoc, Sound.ENTITY_SLIME_JUMP, 0.8f, 1.25f)
        world.spawnParticle(Particle.SNOWFLAKE, anchorLoc.clone().add(0.0, 0.25, 0.0), 6, 0.18, 0.15, 0.18, 0.02)
    }

    /**
     * ずんだエリアの地面プロップ（BetterModel `zunda_splat` / 未ロード時は薄い黄緑 BlockDisplay フォールバック）を配置する。
     */
    fun spawnZundaZoneVisual(zoneId: Long, center: Location, radius: Double, sessionId: String) {
        val world = center.world ?: return
        removeZundaZoneVisual(zoneId)

        val propKeys = mutableListOf<String>()
        val fallbackDisplayIds = mutableListOf<UUID>()

        val splatDef = modelConfig.resolveBoundProp("zunda_splat")
        if (splatDef != null && modelBridge.isModelLoaded(splatDef.modelId)) {
            val spreadRadius = (radius * 0.48).coerceIn(1.2, 2.2)
            val offsets = listOf(
                0.0 to 0.0,
                spreadRadius to 0.0,
                -spreadRadius * 0.5 to spreadRadius * 0.866,
                -spreadRadius * 0.5 to -spreadRadius * 0.866
            )
            offsets.forEachIndexed { idx, (ox, oz) ->
                val loc = Location(world, center.x + ox, center.y + 0.03, center.z + oz, (idx * 90f) % 360f, 0f)
                val propKey = "zunda_zone:$zoneId:$idx"
                if (modelBridge.spawnPropModel(propKey, loc, splatDef.modelId, loc.yaw)) {
                    splatDef.animation("land")?.let { modelBridge.playAnimation(propKey, it, loop = false, forceRestart = true) }
                        ?: splatDef.animation("idle")?.let { modelBridge.playAnimation(propKey, it, loop = true) }
                    propKeys.add(propKey)
                }
            }
        }

        // ダメージが入る半径いっぱいに、縁のはっきりした地面の跡を1枚だけ敷いて範囲を示す
        if (PropModels.enabled) {
            val ground = Location(world, center.x, center.y + 0.02, center.z, 0f, 0f)
            val scale = Vector3f(radius.toFloat(), 1f, radius.toFloat())
            val splash = PropModels.spawn(ground, "zunda_zone", sessionId, PropModels.transform(scale = scale)) { entity ->
                entity.persistentDataContainer.set(KEY_COMBAT_DISPLAY, PersistentDataType.STRING, "zunda_zone")
            }
            fallbackDisplayIds.add(splash.uniqueId)
        }

        if (propKeys.isEmpty() && !PropModels.enabled) {
            val loc = Location(world, center.x, center.y + 0.02, center.z, 0f, 0f)
            val display = world.spawn(loc, BlockDisplay::class.java) { entity ->
                entity.block = Material.SLIME_BLOCK.createBlockData()
                entity.isPersistent = false
                entity.transformation = Transformation(
                    Vector3f(-1.8f, 0f, -1.8f),
                    Quaternionf(),
                    Vector3f(3.6f, 0.08f, 3.6f),
                    Quaternionf()
                )
                entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
                entity.persistentDataContainer.set(KEY_COMBAT_DISPLAY, PersistentDataType.STRING, "zunda_zone")
            }
            fallbackDisplayIds.add(display.uniqueId)
        }

        zundaZoneVisuals[zoneId] = ZundaZoneVisual(
            zoneId = zoneId,
            sessionId = sessionId,
            propKeys = propKeys,
            fallbackDisplayIds = fallbackDisplayIds
        )
    }

    /**
     * 伸びる餅の変形。BlockDisplay は角が原点なので計算結果をそのまま使い、中心が原点の
     * 立体モデル（`mochi_strand`）は伸びる方向へ半分ずらして両端をアンカーと敵に合わせる。
     */
    private fun tetherTransform(tf: MochiTransformData): Transformation {
        val translation = if (PropModels.enabled) {
            tf.leftRotation.transform(Vector3f(0f, 0f, tf.scale.z * 0.5f))
        } else {
            tf.translation
        }
        return Transformation(translation, tf.leftRotation, tf.scale, Quaternionf())
    }

    fun removeZundaZoneVisual(zoneId: Long) {
        val vis = zundaZoneVisuals.remove(zoneId) ?: return
        vis.propKeys.forEach { modelBridge.removePropModel(it) }
        vis.fallbackDisplayIds.forEach { Bukkit.getEntity(it)?.remove() }
    }

    /**
     * 飛び道具に追従する BetterModel プロップ（未導入/未登録時は BlockDisplay フォールバック）をアタッチする。
     */
    fun attachProjectileDisplay(
        projectile: Entity,
        blockData: BlockData,
        scale: Float,
        sessionId: String,
        trailSnow: Boolean = true,
        trailFlame: Boolean = false,
        trailZunda: Boolean = false,
        modelBindingKey: String? = null,
        propName: String? = null
    ) {
        if (!projectile.isValid || projectile.isDead) return
        removeProjectileDisplay(projectile.uniqueId)

        if (modelBindingKey != null) {
            val propDef = modelConfig.resolveBoundProp(modelBindingKey)
            if (propDef != null && modelBridge.isModelLoaded(propDef.modelId)) {
                val propKey = "proj:${projectile.uniqueId}"
                if (modelBridge.spawnPropModel(propKey, projectile.location, propDef.modelId, projectile.location.yaw)) {
                    val animName = propDef.animation("spin") ?: propDef.animation("idle")
                    if (animName != null) {
                        modelBridge.playAnimation(propKey, animName, loop = true)
                    }
                    projectilePropVisuals[projectile.uniqueId] = ProjectilePropVisual(
                        projectileRef = projectile,
                        propKey = propKey,
                        modelId = propDef.modelId,
                        sessionId = sessionId,
                        trailSnow = trailSnow,
                        trailFlame = trailFlame,
                        trailZunda = trailZunda
                    )
                    return
                }
            }
        }

        val world = projectile.world
        val half = (scale * 0.5f).coerceAtLeast(0.05f)
        val spawnLoc = Location(world, projectile.location.x, projectile.location.y, projectile.location.z, 0f, 0f)
        fun prepare(entity: Display) {
            entity.isPersistent = false
            entity.interpolationDelay = 0
            entity.interpolationDuration = 2
            entity.teleportDuration = 0
            entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            entity.persistentDataContainer.set(KEY_COMBAT_DISPLAY, PersistentDataType.STRING, "projectile_visual")
        }
        // 専用の立体モデルがある弾は ItemDisplay、無いものは従来のブロック表示
        val display: Display = if (propName != null && PropModels.enabled) {
            PropModels.spawn(spawnLoc, propName, sessionId) { prepare(it) }
        } else {
            world.spawn(spawnLoc, BlockDisplay::class.java) { entity ->
                prepare(entity)
                entity.block = blockData
                entity.transformation = Transformation(
                    Vector3f(-half, -half, -half),
                    Quaternionf(),
                    Vector3f(scale, scale, scale),
                    Quaternionf()
                )
            }
        }
        val mounted = if (projectile.isVisibleByDefault) {
            projectile.addPassenger(display)
        } else {
            false
        }
        if (!mounted) {
            display.teleportDuration = 1
        }
        projectileVisuals[projectile.uniqueId] = ProjectileVisual(
            projectileRef = projectile,
            displayRef = display,
            displayId = display.uniqueId,
            halfScale = half,
            trailSnow = trailSnow,
            trailFlame = trailFlame,
            trailZunda = trailZunda,
            isPassenger = mounted
        )
    }

    fun removeProjectileDisplay(projectileId: UUID) {
        projectilePropVisuals.remove(projectileId)?.let { prop ->
            modelBridge.removePropModel(prop.propKey)
        }
        val visual = projectileVisuals.remove(projectileId) ?: return
        removeProjectileVisual(visual)
    }

    private fun removeProjectileVisual(visual: ProjectileVisual) {
        val proj = visual.projectileRef
        val display = visual.displayRef
        if (proj.isValid && proj.passengers.contains(display)) {
            proj.removePassenger(display)
        }
        display.remove()
        Bukkit.getEntity(visual.displayId)?.let { resolved ->
            if (resolved !== display) {
                resolved.remove()
            }
        }
    }

    @EventHandler
    fun onEntityRemoveFromWorld(event: EntityRemoveFromWorldEvent) {
        val uid = event.entity.uniqueId
        if (projectileVisuals.containsKey(uid) || projectilePropVisuals.containsKey(uid)) {
            removeProjectileDisplay(uid)
        }
        if (modelBridge.hasEntityModel(uid)) {
            modelBridge.detachModel(uid)
        }
        // チャンク状態の更新中は乗客の削除を拒否されるため、次のtickで消す。
        val plate = enemyNameplates.remove(uid) ?: return
        if (plugin.isEnabled) {
            Bukkit.getScheduler().runTask(plugin, Runnable { plate.display.remove() })
        }
    }

    @EventHandler
    fun onPlayerJoinForProps(event: PlayerJoinEvent) {
        val player = event.player
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (player.isOnline) {
                modelBridge.syncPropsForPlayer(player)
            }
        }, 1L)
    }

    @EventHandler
    fun onPlayerChangedWorldForProps(event: PlayerChangedWorldEvent) {
        val player = event.player
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (player.isOnline) {
                modelBridge.syncPropsForPlayer(player)
            }
        }, 1L)
    }

    @EventHandler
    fun onPlayerRespawnForProps(event: PlayerRespawnEvent) {
        val player = event.player
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (player.isOnline) {
                modelBridge.syncPropsForPlayer(player)
            }
        }, 1L)
    }

    /**
     * 敵の頭上に背景透過の開口・大技警告 TextDisplay を表示し、2tick 共有ループで追従・自動消去させる。
     */
    fun showEnemyAlertPlate(
        target: LivingEntity,
        text: Component,
        sessionId: String,
        maxDurationTicks: Int = 120,
        visualHeightHint: Double = target.height
    ) {
        if (!target.isValid || target.isDead) return
        removeEnemyAlertPlate(target.uniqueId)
        val effectiveHeight = maxOf(target.height, visualHeightHint)
        val isHuge = effectiveHeight > 6.0
        // 名前札がある敵は、その上に警告を出して重ならないようにする
        val yOffset = maxOf(
            effectiveHeight + if (isHuge) 1.05 else 0.65,
            (enemyNameplates[target.uniqueId]?.topY ?: 0.0) + 0.15
        )
        val spawnLoc = target.location.clone().add(0.0, yOffset, 0.0)
        val display = target.world.spawn(spawnLoc, TextDisplay::class.java) { td ->
            // 大型の敵の警告は下地の左右に余白を取る
            td.text(if (isHuge) Component.text(" ").append(text).append(Component.text(" ")) else text)
            td.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            td.billboard = Display.Billboard.VERTICAL
            td.viewRange = when {
                isHuge -> 3.2f
                effectiveHeight > 3.0 -> 2.8f
                else -> 1.6f
            }
            if (isHuge) {
                // 大きな名前札と青空に埋もれないよう、大きめの文字に下地を敷く
                td.backgroundColor = Color.fromARGB(0xa8, 10, 20, 40)
                td.transformation = Transformation(Vector3f(), Quaternionf(), Vector3f(3.0f), Quaternionf())
            }
            td.isShadowed = true
            td.isPersistent = false
            td.interpolationDelay = 0
            td.interpolationDuration = 2
            td.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            td.persistentDataContainer.set(KEY_COMBAT_DISPLAY, PersistentDataType.STRING, "enemy_alert_plate")
        }
        enemyAlertPlates[target.uniqueId] = EnemyAlertPlate(
            targetId = target.uniqueId,
            displayId = display.uniqueId,
            sessionId = sessionId,
            yOffset = yOffset,
            remainingTicks = maxDurationTicks.coerceAtLeast(2),
            lastX = spawnLoc.x,
            lastY = spawnLoc.y,
            lastZ = spawnLoc.z
        )
    }

    fun removeEnemyAlertPlate(targetId: UUID) {
        val plate = enemyAlertPlates.remove(targetId) ?: return
        Bukkit.getEntity(plate.displayId)?.remove()
    }

    /**
     * 餅詰まりスタン中の敵の顔両脇に膨らんだ白い頬 BlockDisplay を 2 つアタッチする。
     */
    fun attachMochiCheeks(target: LivingEntity, durationTicks: Int, sessionId: String) {
        if (durationTicks <= 0 || !target.isValid || target.isDead) return
        removeMochiCheeks(target.uniqueId)
        val (leftLoc, rightLoc) = computeCheekLocations(target)
        val size = (target.width * 0.42).toFloat().coerceIn(0.24f, 1.4f)
        val half = size * 0.5f
        val blockData = Material.WHITE_CONCRETE.createBlockData()

        val leftDisplay = target.world.spawn(leftLoc, BlockDisplay::class.java) { entity ->
            entity.block = blockData
            entity.isPersistent = false
            entity.interpolationDelay = 0
            entity.interpolationDuration = 2
            entity.transformation = Transformation(
                Vector3f(-half, -half, -half),
                Quaternionf(),
                Vector3f(size, size, size),
                Quaternionf()
            )
            entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            entity.persistentDataContainer.set(KEY_COMBAT_DISPLAY, PersistentDataType.STRING, "mochi_cheek")
        }
        val rightDisplay = target.world.spawn(rightLoc, BlockDisplay::class.java) { entity ->
            entity.block = blockData
            entity.isPersistent = false
            entity.interpolationDelay = 0
            entity.interpolationDuration = 2
            entity.transformation = Transformation(
                Vector3f(-half, -half, -half),
                Quaternionf(),
                Vector3f(size, size, size),
                Quaternionf()
            )
            entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            entity.persistentDataContainer.set(KEY_COMBAT_DISPLAY, PersistentDataType.STRING, "mochi_cheek")
        }
        mochiCheeks[target.uniqueId] = MochiCheekVisual(
            targetId = target.uniqueId,
            leftDisplayId = leftDisplay.uniqueId,
            rightDisplayId = rightDisplay.uniqueId,
            sessionId = sessionId,
            remainingTicks = durationTicks,
            ticksElapsed = 0
        )
    }

    fun removeMochiCheeks(targetId: UUID) {
        val cheeks = mochiCheeks.remove(targetId) ?: return
        Bukkit.getEntity(cheeks.leftDisplayId)?.remove()
        Bukkit.getEntity(cheeks.rightDisplayId)?.remove()
    }

    private fun computeCheekLocations(target: LivingEntity): Pair<Location, Location> {
        val eye = target.eyeLocation
        val dir = eye.direction
        var fx = dir.x
        var fz = dir.z
        val len = sqrt(fx * fx + fz * fz)
        if (!len.isFinite() || len < 1.0e-4) {
            fx = 0.0
            fz = 1.0
        } else {
            fx /= len
            fz /= len
        }
        val rx = -fz
        val rz = fx
        val forwardOffset = target.width * 0.38
        val sideOffset = target.width * 0.42
        val baseY = eye.y - target.height * 0.12
        val cx = eye.x + fx * forwardOffset
        val cz = eye.z + fz * forwardOffset
        val left = Location(target.world, cx - rx * sideOffset, baseY, cz - rz * sideOffset, 0f, 0f)
        val right = Location(target.world, cx + rx * sideOffset, baseY, cz + rz * sideOffset, 0f, 0f)
        return left to right
    }

    private fun tickTwoTickLoop() {
        updateStretchingMochis()
        updateProjectileVisuals()
        updateEnemyAlertPlates()
        updateMochiCheeks()
        twoTickFollowerHook?.invoke()
        if (extraTwoTickHooks.isNotEmpty()) {
            extraTwoTickHooks.toList().forEach { it.invoke() }
        }
    }

    private fun updateStretchingMochis() {
        if (activeMochis.isEmpty()) return
        val iterator = activeMochis.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            entry.remainingTicks -= 2
            entry.ticksElapsed += 2

            val target = Bukkit.getEntity(entry.targetId)
            val display = Bukkit.getEntity(entry.displayId) as? Display
            if (
                entry.remainingTicks <= 0 ||
                target == null ||
                !target.isValid ||
                target.isDead ||
                target.world != entry.anchor.world ||
                display == null ||
                !display.isValid
            ) {
                display?.remove()
                mochiSplatKeys.remove(entry.targetId)?.let { (propKey, _) ->
                    modelBridge.removePropModel(propKey)
                }
                iterator.remove()
                continue
            }

            val attachOffsetY = (target.height * 0.45).coerceAtMost(2.4)
            val tx = target.location.x
            val ty = target.location.y + attachOffsetY
            val tz = target.location.z
            val tf = MochiStretchMath.computeStretchTransform(
                dx = tx - entry.anchor.x,
                dy = ty - entry.anchor.y,
                dz = tz - entry.anchor.z
            )

            display.interpolationDelay = 0
            display.interpolationDuration = 2
            display.transformation = tetherTransform(tf)

            if (target is LivingEntity) {
                target.addPotionEffect(
                    PotionEffect(
                        PotionEffectType.SLOWNESS,
                        10,
                        if (entry.isBoss) 0 else 1,
                        false,
                        false,
                        false
                    )
                )
            }

            if (isEnemyDisplaced(entry.targetId)) continue
            val pullVel = MochiStretchMath.computeRubberPullVelocity(
                dxToTarget = target.location.x - entry.anchor.x,
                dyToTarget = target.location.y - entry.anchor.y,
                dzToTarget = target.location.z - entry.anchor.z,
                currentVx = target.velocity.x,
                currentVy = target.velocity.y,
                currentVz = target.velocity.z,
                isBoss = entry.isBoss
            )
            if (pullVel != null) {
                target.velocity = Vector(pullVel.x.toDouble(), pullVel.y.toDouble(), pullVel.z.toDouble())
                if (entry.ticksElapsed % 8 == 0) {
                    val world = entry.anchor.world
                    val mid = Location(
                        world,
                        (entry.anchor.x + tx) * 0.5,
                        (entry.anchor.y + ty) * 0.5,
                        (entry.anchor.z + tz) * 0.5
                    )
                    val pitch = (1.2f + ((tf.distance - 2.2) * 0.15).toFloat()).coerceIn(1.15f, 1.7f)
                    world.playSound(mid, Sound.ENTITY_SLIME_JUMP, 0.75f, pitch)
                    world.spawnParticle(Particle.CLOUD, mid, 2, 0.12, 0.12, 0.12, 0.01)
                    world.spawnParticle(Particle.SNOWFLAKE, mid, 3, 0.15, 0.15, 0.15, 0.02)
                }
            }
        }
    }

    private fun updateProjectileVisuals() {
        if (projectilePropVisuals.isNotEmpty()) {
            val propIter = projectilePropVisuals.entries.iterator()
            while (propIter.hasNext()) {
                val (projId, vis) = propIter.next()
                val proj = vis.projectileRef.takeIf { it.isValid } ?: Bukkit.getEntity(projId)
                if (proj == null || !proj.isValid || proj.isDead) {
                    modelBridge.removePropModel(vis.propKey)
                    propIter.remove()
                    continue
                }
                modelBridge.movePropModel(vis.propKey, proj.location, proj.location.yaw)
                if (vis.trailSnow) {
                    proj.world.spawnParticle(Particle.SNOWFLAKE, proj.location, 2, 0.08, 0.08, 0.08, 0.01)
                    proj.world.spawnParticle(Particle.CLOUD, proj.location, 1, 0.04, 0.04, 0.04, 0.005)
                }
                if (vis.trailFlame) {
                    proj.world.spawnParticle(Particle.FLAME, proj.location, 2, 0.06, 0.06, 0.06, 0.01)
                    proj.world.spawnParticle(Particle.SMOKE, proj.location, 1, 0.04, 0.04, 0.04, 0.005)
                }
                if (vis.trailZunda) {
                    proj.world.spawnParticle(Particle.DUST, proj.location, 2, 0.08, 0.08, 0.08, 0.0, zundaDustOptions)
                    proj.world.spawnParticle(Particle.ITEM_SLIME, proj.location, 1, 0.05, 0.05, 0.05, 0.01)
                }
            }
        }
        if (projectileVisuals.isEmpty()) return
        val iterator = projectileVisuals.entries.iterator()
        while (iterator.hasNext()) {
            val (projId, vis) = iterator.next()
            val proj = vis.projectileRef.takeIf { it.isValid } ?: Bukkit.getEntity(projId)
            val display = vis.displayRef.takeIf { it.isValid } ?: Bukkit.getEntity(vis.displayId) as? Display
            if (
                proj == null ||
                !proj.isValid ||
                proj.isDead ||
                display == null ||
                !display.isValid ||
                proj.world != display.world
            ) {
                removeProjectileVisual(vis)
                iterator.remove()
                continue
            }

            if (vis.isPassenger) {
                if (display.vehicle != proj && !proj.addPassenger(display)) {
                    vis.isPassenger = false
                    display.teleportDuration = 1
                }
            }
            if (!vis.isPassenger) {
                display.teleport(
                    Location(proj.world, proj.location.x, proj.location.y, proj.location.z, 0f, 0f)
                )
            }
            if (vis.trailSnow) {
                proj.world.spawnParticle(Particle.SNOWFLAKE, proj.location, 2, 0.08, 0.08, 0.08, 0.01)
                proj.world.spawnParticle(Particle.CLOUD, proj.location, 1, 0.04, 0.04, 0.04, 0.005)
            }
            if (vis.trailFlame) {
                proj.world.spawnParticle(Particle.FLAME, proj.location, 2, 0.06, 0.06, 0.06, 0.01)
                proj.world.spawnParticle(Particle.SMOKE, proj.location, 1, 0.04, 0.04, 0.04, 0.005)
            }
            if (vis.trailZunda) {
                proj.world.spawnParticle(Particle.DUST, proj.location, 2, 0.08, 0.08, 0.08, 0.0, zundaDustOptions)
                proj.world.spawnParticle(Particle.ITEM_SLIME, proj.location, 1, 0.05, 0.05, 0.05, 0.01)
            }
        }
    }

    private fun updateEnemyAlertPlates() {
        if (enemyAlertPlates.isEmpty()) return
        val iterator = enemyAlertPlates.entries.iterator()
        while (iterator.hasNext()) {
            val plate = iterator.next().value
            plate.remainingTicks -= 2
            val target = Bukkit.getEntity(plate.targetId) as? LivingEntity
            val display = Bukkit.getEntity(plate.displayId) as? TextDisplay
            if (
                plate.remainingTicks <= 0 ||
                target == null ||
                !target.isValid ||
                target.isDead ||
                display == null ||
                !display.isValid ||
                target.world != display.world
            ) {
                display?.remove()
                iterator.remove()
                continue
            }
            val nextX = target.location.x
            val nextY = target.location.y + plate.yOffset
            val nextZ = target.location.z
            val dx = nextX - plate.lastX
            val dy = nextY - plate.lastY
            val dz = nextZ - plate.lastZ
            if (plate.lastX.isNaN() || (dx * dx + dy * dy + dz * dz) > 1.0e-4) {
                plate.lastX = nextX
                plate.lastY = nextY
                plate.lastZ = nextZ
                display.teleport(Location(target.world, nextX, nextY, nextZ, 0f, 0f))
            }
        }
    }

    private fun updateMochiCheeks() {
        if (mochiCheeks.isEmpty()) return
        val iterator = mochiCheeks.entries.iterator()
        while (iterator.hasNext()) {
            val cheeks = iterator.next().value
            cheeks.remainingTicks -= 2
            cheeks.ticksElapsed += 2

            val target = Bukkit.getEntity(cheeks.targetId) as? LivingEntity
            val leftDisplay = Bukkit.getEntity(cheeks.leftDisplayId) as? BlockDisplay
            val rightDisplay = Bukkit.getEntity(cheeks.rightDisplayId) as? BlockDisplay
            if (
                cheeks.remainingTicks <= 0 ||
                target == null ||
                !target.isValid ||
                target.isDead ||
                leftDisplay == null ||
                !leftDisplay.isValid ||
                rightDisplay == null ||
                !rightDisplay.isValid ||
                target.world != leftDisplay.world ||
                target.world != rightDisplay.world
            ) {
                leftDisplay?.remove()
                rightDisplay?.remove()
                iterator.remove()
                continue
            }

            val (leftLoc, rightLoc) = computeCheekLocations(target)
            val baseSize = (target.width * 0.42).toFloat().coerceIn(0.24f, 1.4f)
            val pulse = 1.0f + (sin(cheeks.ticksElapsed * 0.65) * 0.12).toFloat()
            val size = baseSize * pulse
            val half = size * 0.5f
            val tf = Transformation(
                Vector3f(-half, -half, -half),
                Quaternionf(),
                Vector3f(size, size, size),
                Quaternionf()
            )
            leftDisplay.interpolationDelay = 0
            leftDisplay.interpolationDuration = 2
            leftDisplay.transformation = tf
            leftDisplay.teleport(leftLoc)

            rightDisplay.interpolationDelay = 0
            rightDisplay.interpolationDuration = 2
            rightDisplay.transformation = tf
            rightDisplay.teleport(rightLoc)
        }
    }

    /**
     * 設置物（鍋・布団・修復資材置き場等）を残したまま、戦闘用の伸びるお餅・飛び道具 Display のみを一括削除する。
     */
    fun clearCombatDisplays(sessionId: String? = null): Int {
        var removed = 0

        val mochiIter = activeMochis.entries.iterator()
        while (mochiIter.hasNext()) {
            val tether = mochiIter.next().value
            if (sessionId == null || tether.sessionId == sessionId) {
                Bukkit.getEntity(tether.displayId)?.let {
                    it.remove()
                    removed++
                }
                mochiIter.remove()
            }
        }

        val splatIter = mochiSplatKeys.entries.iterator()
        while (splatIter.hasNext()) {
            val (propKey, taggedSession) = splatIter.next().value
            if (sessionId == null || taggedSession == sessionId) {
                modelBridge.removePropModel(propKey)
                removed++
                splatIter.remove()
            }
        }

        val zundaIter = zundaZoneVisuals.entries.iterator()
        while (zundaIter.hasNext()) {
            val vis = zundaIter.next().value
            if (sessionId == null || vis.sessionId == sessionId) {
                vis.propKeys.forEach {
                    modelBridge.removePropModel(it)
                    removed++
                }
                vis.fallbackDisplayIds.forEach { id ->
                    Bukkit.getEntity(id)?.let {
                        it.remove()
                        removed++
                    }
                }
                zundaIter.remove()
            }
        }

        val projPropIter = projectilePropVisuals.entries.iterator()
        while (projPropIter.hasNext()) {
            val vis = projPropIter.next().value
            if (sessionId == null || vis.sessionId == sessionId) {
                modelBridge.removePropModel(vis.propKey)
                removed++
                projPropIter.remove()
            }
        }

        val projIter = projectileVisuals.entries.iterator()
        while (projIter.hasNext()) {
            val vis = projIter.next().value
            val display = vis.displayRef.takeIf { it.isValid } ?: Bukkit.getEntity(vis.displayId)
            if (display != null) {
                val tagged = display.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING)
                if (sessionId == null || tagged == sessionId) {
                    removeProjectileVisual(vis)
                    removed++
                    projIter.remove()
                }
            } else {
                projIter.remove()
            }
        }

        val alertIter = enemyAlertPlates.entries.iterator()
        while (alertIter.hasNext()) {
            val plate = alertIter.next().value
            if (sessionId == null || plate.sessionId == sessionId) {
                Bukkit.getEntity(plate.displayId)?.let {
                    it.remove()
                    removed++
                }
                alertIter.remove()
            }
        }

        val nameplateIter = enemyNameplates.entries.iterator()
        while (nameplateIter.hasNext()) {
            val plate = nameplateIter.next().value
            val taggedSession = plate.display.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING)
            if (sessionId == null || taggedSession == sessionId) {
                plate.display.remove()
                removed++
                nameplateIter.remove()
            }
        }

        val cheekIter = mochiCheeks.entries.iterator()
        while (cheekIter.hasNext()) {
            val cheek = cheekIter.next().value
            if (sessionId == null || cheek.sessionId == sessionId) {
                Bukkit.getEntity(cheek.leftDisplayId)?.let {
                    it.remove()
                    removed++
                }
                Bukkit.getEntity(cheek.rightDisplayId)?.let {
                    it.remove()
                    removed++
                }
                cheekIter.remove()
            }
        }

        if (sessionId == null) {
            bossLastTetherMillis.clear()
        } else {
            bossLastTetherMillis.keys.removeIf { Bukkit.getEntity(it) == null }
        }

        for (world in Bukkit.getWorlds()) {
            for (entity in world.entities) {
                if (entity is Player) continue
                val pdc = entity.persistentDataContainer
                if (!pdc.has(KEY_COMBAT_DISPLAY, PersistentDataType.STRING)) continue
                val taggedSession = pdc.get(PdcKeys.SESSION_ID, PersistentDataType.STRING)
                if (sessionId == null || taggedSession == sessionId) {
                    entity.remove()
                    removed++
                }
            }
        }
        return removed
    }

    override fun cleanupSessionEntities(sessionId: String?): Int {
        activeMochis.values.forEach { Bukkit.getEntity(it.displayId)?.remove() }
        activeMochis.clear()
        mochiSplatKeys.values.forEach { (propKey, _) -> modelBridge.removePropModel(propKey) }
        mochiSplatKeys.clear()
        zundaZoneVisuals.values.forEach { vis ->
            vis.propKeys.forEach { modelBridge.removePropModel(it) }
            vis.fallbackDisplayIds.forEach { Bukkit.getEntity(it)?.remove() }
        }
        zundaZoneVisuals.clear()
        projectilePropVisuals.values.forEach { modelBridge.removePropModel(it.propKey) }
        projectilePropVisuals.clear()
        projectileVisuals.values.forEach { removeProjectileVisual(it) }
        projectileVisuals.clear()
        enemyAlertPlates.values.forEach { Bukkit.getEntity(it.displayId)?.remove() }
        enemyAlertPlates.clear()
        enemyNameplates.values.forEach { it.display.remove() }
        enemyNameplates.clear()
        mochiCheeks.values.forEach {
            Bukkit.getEntity(it.leftDisplayId)?.remove()
            Bukkit.getEntity(it.rightDisplayId)?.remove()
        }
        mochiCheeks.clear()
        bossLastTetherMillis.clear()

        var removed = 0
        for (world in Bukkit.getWorlds()) {
            for (entity in world.entities) {
                if (entity is Player) continue
                val pdc = entity.persistentDataContainer
                val taggedSession = pdc.get(PdcKeys.SESSION_ID, PersistentDataType.STRING) ?: continue
                if (sessionId == null || taggedSession == sessionId) {
                    entity.remove()
                    removed++
                }
            }
        }
        overheadPlates.clear()
        return removed
    }
}
