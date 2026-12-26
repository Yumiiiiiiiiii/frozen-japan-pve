package jp.contest.winter.display

import kotlin.math.ceil
import org.bukkit.event.player.PlayerItemHeldEvent
import org.bukkit.event.Listener
import org.bukkit.event.EventHandler
import org.bukkit.entity.Player
import org.bukkit.entity.Interaction
import jp.contest.winter.ui.dialog.DialogStationController
import jp.contest.winter.api.StationType
import jp.contest.winter.core.springDisplay
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.HudService
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.ToastPriority
import jp.contest.winter.api.WinterService
import jp.contest.winter.ui.hud.UiGlyphs
import jp.contest.winter.world.BaseDefenseServiceImpl
import jp.contest.winter.world.HearthLevelSpec
import jp.contest.winter.world.HearthRegion
import jp.contest.winter.world.stageDelta
import jp.contest.winter.world.HearthTemplateManager
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.TextDisplay
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 大囲炉裏 DisplayEntity 造形の純粋レイアウト計算（単体テスト対象）。
 */
data class HearthFootprint(
    val outerX: Float,
    val outerZ: Float,
    val rimWidth: Float,
    val innerX: Float,
    val innerZ: Float,
    val heightScale: Float
)

object HearthVisualLayout {
    /** 炎モデルの高さ(ブロック)。scripts/build_hearth_fire.py の寝かせた板(奥行き0.5px・傾き22.5°)に対応する。 */
    const val FLAME_MODEL_HEIGHT = 0.5f * 0.38268343f / 16f
    /**
     * 中央の薪の山の横の大きさ(モデルの拡大率)。炉の内寸に合わせて広がる。
     * 5×5 を超える炉は丸太が太くなりすぎないようにゆるやかにして、周りの薪の本数を増やす。
     */
    fun logSpan(pit: Float): Float =
        if (pit <= 4.4f) (pit * 0.5f).coerceAtLeast(0.8f) else min(2.2f + (pit - 4.4f) * 0.1f, 3.0f)

    /** 薪の山の縦の拡大率。広い炉でも高くなりすぎないようにする。 */
    fun logScaleY(span: Float): Float = 0.7f * min(span, 2.2f) + 0.3f * (span - 2.2f).coerceAtLeast(0f)

    /**
     * 選択された `HearthRegion` の水平サイズ（正方形・長方形とも）に自動フィットする寸法を算出する。
     */
    fun computeFootprint(region: HearthRegion): HearthFootprint {
        val outerX = region.sizeX.toFloat().coerceIn(3.5f, 16.0f)
        val outerZ = region.sizeZ.toFloat().coerceIn(3.5f, 16.0f)
        val minSpan = min(outerX, outerZ)
        val heightScale = sqrt((minSpan / 5.0f).toDouble()).toFloat().coerceIn(0.82f, 1.45f)
        val rimWidth = (minSpan * 0.115f).coerceIn(0.42f, 0.90f)
        val innerX = (outerX - rimWidth * 2f).coerceAtLeast(1.80f)
        val innerZ = (outerZ - rimWidth * 2f).coerceAtLeast(1.80f)
        return HearthFootprint(
            outerX = outerX,
            outerZ = outerZ,
            rimWidth = rimWidth,
            innerX = innerX,
            innerZ = innerZ,
            heightScale = heightScale
        )
    }

    /**
     * レベルごとの立体炎の想定先端高さオフセット（設置床面からの高さ m）。
     */
    fun computeFlamePeakOffset(level: Int, heightScale: Float): Float = when (level) {
        1 -> 1.40f * heightScale
        2 -> 1.90f * heightScale
        3 -> 2.45f * heightScale
        else -> 3.00f * heightScale
    }

    /**
     * 炎先端のすぐ上・かつ見上げすぎない位置に TextDisplay を自動配置する（`region.boxMaxY` 非依存）。
     */
    fun computeTextDisplayY(
        baseY: Double,
        level: Int,
        configuredOffset: Double = 2.05,
        heightScale: Float = 1.0f
    ): Double {
        val userDelta = configuredOffset - 2.05
        val flamePeak = computeFlamePeakOffset(level, heightScale.coerceAtMost(1.28f))
        return baseY + (flamePeak + 0.42 + userDelta).coerceIn(1.35, 4.40)
    }

    /**
     * ブロックのローカル中心が [center] に正確に一致する `Transformation` を返す。
     */
    fun centeredTransform(
        center: Vector3f,
        scale: Vector3f,
        rotation: Quaternionf = Quaternionf()
    ): Transformation {
        val half = Vector3f(scale.x * 0.5f, scale.y * 0.5f, scale.z * 0.5f)
        val rotatedHalf = Quaternionf(rotation).transform(half)
        val translation = Vector3f(center).sub(rotatedHalf)
        return Transformation(translation, Quaternionf(rotation), Vector3f(scale), Quaternionf())
    }
}

/**
 * 大囲炉裏の完全 DisplayEntity ビジュアル管理サービス。
 * - 5枚目コンセプト準拠：二段構えの明るい石縁（STONE_BRICKS 基礎 + SMOOTH_STONE 広縁 + 内側段差）＋掘り込み炉床
 * - 選択範囲（`HearthRegion`）の水平サイズへ自動フィット（正方形・長方形両対応）
 * - Lv.1〜Lv.4 で薪の山と炎が大きくなる。炎・熾火はパックのアニメテクスチャで動く
 * - 炎の大きさ・色・熾火・火の粉・薄い煙は火力(HP 割合)と薪の投入・雪の命中で変わる([HearthFireState])
 * - 頭上 TextDisplay を炎先端のすぐ上に見やすく自動配置
 */
class HearthVisualService(
    private val plugin: JavaPlugin,
    private val sessionProvider: () -> SessionService,
    private val mapStageService: MapStageService,
    private val baseDefenseService: BaseDefenseServiceImpl,
    private val hudService: HudService,
    val templateManager: HearthTemplateManager
) : WinterService, Listener {

    /** 炎1つ。足元([x], [bottomY], [z])を固定して大きさと傾きだけを変える。 */
    private class FlamePart(
        val display: Display,
        val x: Float,
        val bottomY: Float,
        val z: Float,
        val width: Float,
        val height: Float,
        val yaw: Float,
        val phase: Float,
        /** パックの炎モデルの種類(a/b/c)。BlockDisplay 表示では null。 */
        val variant: String?,
        val soul: Boolean = false,
        var model: String = "",
        /** 薪の山の高さ。この下は弱い火でも燃え続け、大きさの変化は上の部分にかける。 */
        val pile: Float = 0f,
        /** 井桁の中の芯の炎が、最上段の薪を突き抜けないための上限。 */
        val maxHeight: Float = Float.MAX_VALUE,
        /** 熾火から立つ炎の通し番号。薪の上の炎は -1。 */
        val bed: Int = -1
    ) {
        var hidden = false
    }

    private class EmberBed(val display: ItemDisplay, val y: Float, val sizeX: Float, val sizeZ: Float, var model: String = "")

    private val mm = MiniMessage.miniMessage()

    private val decoEntities = mutableListOf<Entity>()
    private val decoEntityIds = mutableListOf<UUID>()
    private val animatedFlames = mutableListOf<FlamePart>()
    private var emberBed: EmberBed? = null
    private val hitboxes = mutableListOf<Interaction>()
    /** 強火のときの中央の炎の先端(設置面からの高さ)。頭上表示が炎に重ならないようにする。 */
    private var flameTop = 0f
    private var core: ItemDisplay? = null
    private var coreCold = false
    private var fireState = HearthFireState()
    private var fireSessionId: String? = null
    private var appliedTier: HearthFireTier? = null
    private var indoor = false
    private var lastRespawnTick = 0L
    private var lastBurstTick = -100L
    private var overheadTextRef: TextDisplay? = null
    private var overheadTextId: UUID? = null
    private var lastRenderedKey: String = ""
    private var renderedWorldName: String? = null
    private var renderedLevel: Int = 0
    private var renderedRegion: HearthRegion? = null
    private var renderedBaseY: Double = 0.0
    private var renderedTextOffset: Double = 2.05

    private var tickTask: BukkitTask? = null
    private var tickStep: Long = 0L

    override fun onEnable() {
        templateManager.load()
        mapStageService.registerBlackoutHook(
            id = "winter_hearth_visual",
            priority = 90
        ) { _, to, targetWorld ->
            if (to == SeasonStage.RISSHUN) return@registerBlackoutHook
            rebuildInWorld(targetWorld, sessionProvider().sessionId, applyTemplate = true)
        }
        startScheduler()
    }

    override fun onDisable() {
        stopScheduler()
        mapStageService.unregisterBlackoutHook("winter_hearth_visual")
        despawn()
    }

    private fun startScheduler() {
        stopScheduler()
        tickTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { tickLoop() },
            10L,
            10L
        )
    }

    private fun stopScheduler() {
        tickTask?.cancel()
        tickTask = null
    }

    fun despawn() {
        decoEntities.forEach { it.remove() }
        decoEntities.clear()
        decoEntityIds.forEach { Bukkit.getEntity(it)?.remove() }
        decoEntityIds.clear()
        animatedFlames.clear()
        emberBed = null
        hitboxes.clear()
        flameTop = 0f
        core = null
        coreCold = false
        appliedTier = null
        overheadTextRef?.remove()
        overheadTextId?.let { Bukkit.getEntity(it)?.remove() }
        overheadTextRef = null
        overheadTextId = null
        lastRenderedKey = ""
        renderedWorldName = null
        renderedLevel = 0
        renderedRegion = null
    }

    /**
     * 領域外周4方向の隣接ブロックを見て、WorldEdit選択の `minY` に床自体が含まれているかを安全に判定する。
     */
    private fun detectBaseY(world: World, region: HearthRegion): Pair<Int, Double> {
        val cx = floor(region.center().x).toInt()
        val cz = floor(region.center().z).toInt()
        val probes = listOf(
            Triple(cx, region.minY, region.minZ - 1),
            Triple(cx, region.minY, region.maxZ + 1),
            Triple(region.minX - 1, region.minY, cz),
            Triple(region.maxX + 1, region.minY, cz)
        )
        val floorMatches = probes.count { (x, y, z) ->
            val here = world.getBlockAt(x, y, z)
            val above = world.getBlockAt(x, y + 1, z)
            here.type.isSolid && here.type.isOccluding && above.isPassable
        }
        return if (floorMatches >= 3) {
            (region.minY + 1) to (region.minY + 1).toDouble()
        } else {
            region.minY to region.minY.toDouble()
        }
    }

    /**
     * テンプレート未保存かつ `clear-region-blocks-for-display` 有効時、床を保護して旧ブロックを AIR 化する。
     * @return 設置基準床面 Y 座標（`baseY`）
     */
    private fun prepareDisplaySpace(world: World, region: HearthRegion, clearBlocks: Boolean): Double {
        val (clearStartY, baseY) = detectBaseY(world, region)
        if (!clearBlocks) return baseY
        val limit = HearthRegion.OVERSIZE_WARN_THRESHOLD
        if (region.sizeX > limit || region.sizeY > limit || region.sizeZ > limit) return baseY

        for (x in region.minX..region.maxX) {
            for (y in clearStartY..region.maxY) {
                for (z in region.minZ..region.maxZ) {
                    val block = world.getBlockAt(x, y, z)
                    if (!block.type.isAir) {
                        baseDefenseService.rollback.beforeReplace(block)
                        block.setType(Material.AIR, false)
                    }
                }
            }
        }
        return baseY
    }

    /**
     * 全ステージワールドの `HearthRegion` 内にある旧ブロック（バニラ焚き火・旧石枠）を床保護付きで手動クリアする。
     */
    fun clearRegionBlocksAcrossStageWorlds(): Int {
        val targets = SeasonStage.entries.mapNotNull { stage ->
            val world = mapStageService.getWorld(stage) ?: return@mapNotNull null
            world to mapStageService.stageDelta(sessionProvider().currentStage, stage).shift(baseDefenseService.hearthRegion)
        }.distinct()
        var cleared = 0
        for ((world, region) in targets) {
            val (clearStartY, _) = detectBaseY(world, region)
            for (x in region.minX..region.maxX) {
                for (y in clearStartY..region.maxY) {
                    for (z in region.minZ..region.maxZ) {
                        val block = world.getBlockAt(x, y, z)
                        if (!block.type.isAir) {
                            baseDefenseService.rollback.beforeReplace(block)
                            block.setType(Material.AIR, false)
                            cleared++
                        }
                    }
                }
            }
        }
        val activeWorld = mapStageService.getWorld(sessionProvider().currentStage)
        if (activeWorld != null) {
            rebuildInWorld(activeWorld, sessionProvider().sessionId, applyTemplate = false)
        }
        return cleared
    }

    fun rebuildInWorld(world: World, sessionId: String, applyTemplate: Boolean) {
        val spring = sessionProvider().springDisplay
        val canMutateWorldBlocks = !baseDefenseService.rollback.pendingRecovery && !spring
        despawn()
        val region = baseDefenseService.hearthRegion
        val level = baseDefenseService.currentHearthLevel
        val visualCfg = baseDefenseService.hearthUpgradeConfig.visual
        val center = region.center()
        val fp = HearthVisualLayout.computeFootprint(region)

        val appliedTemplate = if (spring) {
            showSpringTemplate(world, region, level, sessionId)
        } else if (applyTemplate && canMutateWorldBlocks) {
            templateManager.applyTemplateIfPresent(world, region, level)
        } else {
            templateManager.hasTemplate(level)
        }
        val baseY = if (!appliedTemplate) {
            prepareDisplaySpace(world, region, clearBlocks = canMutateWorldBlocks && visualCfg.clearRegionBlocksForDisplay)
        } else {
            detectBaseY(world, region).second
        }

        val origin = Location(world, center.x, baseY, center.z, 0f, 0f)

        // 層1：5枚目コンセプト準拠の大囲炉裏モデル（InteractionEntity 不使用）
        if (!appliedTemplate) {
            spawnFullHearthModel(world, origin, fp, level, sessionId)
        } else {
            spawnTemplateOverlayFlames(world, origin, fp, level, sessionId)
        }

        // 頭上 TextDisplay（炎先端のすぐ上・見上げすぎない高さ・囲炉裏サイズに応じて微スケール）
        val textY = maxOf(
            HearthVisualLayout.computeTextDisplayY(baseY, level, visualCfg.textHeightOffset, fp.heightScale),
            baseY + (flameTop + 0.3).coerceAtMost(7.0)
        )
        val textScale = (1.06f + fp.heightScale * 0.14f).coerceIn(1.10f, 1.38f)
        val plateLoc = Location(world, center.x, textY, center.z)
        val (comp, key) = buildOverheadComponent()
        val td = world.spawn(plateLoc, TextDisplay::class.java) { display ->
            display.text(comp)
            display.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            display.billboard = Display.Billboard.VERTICAL
            display.viewRange = 2.0f
            display.isShadowed = true
            display.brightness = Display.Brightness(15, 15)
            display.transformation = Transformation(Vector3f(), Quaternionf(), Vector3f(textScale), Quaternionf())
            display.isPersistent = false
            display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        }
        track(td)
        overheadTextRef = td
        overheadTextId = td.uniqueId
        spawnHitboxes(origin, fp, sessionId)
        lastRenderedKey = key

        renderedWorldName = world.name
        renderedLevel = level
        renderedRegion = region
        renderedBaseY = baseY
        renderedTextOffset = visualCfg.textHeightOffset

        if (fireSessionId != sessionId) {
            fireSessionId = sessionId
            fireState = HearthFireState()
        }
        // 雨よけの下(屋内)では煙を控える
        indoor = (1..6).any { world.getBlockAt(origin.blockX, origin.blockY + it + 2, origin.blockZ).type.isSolid }
        applyFire(currentFrame(), blendTicks = 0)
    }

    fun playLevelUpBurst(world: World, newLevel: Int, spec: HearthLevelSpec, isDebug: Boolean) {
        val region = baseDefenseService.hearthRegion
        val fp = HearthVisualLayout.computeFootprint(region)
        val center = region.center()
        val baseY = renderedBaseY.takeIf { it > 0.0 } ?: region.minY.toDouble()
        val fxCenter = Location(world, center.x, baseY + 0.65 * fp.heightScale, center.z)
        val spreadX = fp.innerX * 0.42
        val spreadZ = fp.innerZ * 0.42
        world.spawnParticle(Particle.FLAME, fxCenter, 55, spreadX, 0.75 * fp.heightScale, spreadZ, 0.07)
        world.spawnParticle(Particle.LAVA, fxCenter, 16, spreadX * 0.7, 0.5, spreadZ * 0.7, 0.05)
        world.spawnParticle(Particle.END_ROD, fxCenter.clone().add(0.0, 0.4, 0.0), 30, spreadX, 0.7, spreadZ, 0.06)
        if (newLevel >= 4) {
            world.spawnParticle(Particle.SOUL_FIRE_FLAME, fxCenter, 36, spreadX * 0.8, 0.9 * fp.heightScale, spreadZ * 0.8, 0.06)
            world.spawnParticle(Particle.TOTEM_OF_UNDYING, fxCenter.clone().add(0.0, 0.5, 0.0), 32, spreadX, 0.7, spreadZ, 0.14)
        }
        world.playSound(fxCenter, Sound.ITEM_FIRECHARGE_USE, 1.0f, 1.0f)
        world.playSound(fxCenter, Sound.ENTITY_PLAYER_LEVELUP, 0.9f, 1.1f)
        if (newLevel >= 3) {
            world.playSound(fxCenter, Sound.BLOCK_BEACON_ACTIVATE, 0.9f, if (newLevel >= 4) 1.25f else 1.0f)
        }

        rebuildInWorld(world, sessionProvider().sessionId, applyTemplate = true)

        if (!isDebug) {
            val suffix = if (spec.townWideColdImmunity) "（町全域・完全防寒解放！）" else ""
            hudService.pushToast(
                mm.deserialize("<gold><bold>大囲炉裏 Lv.${spec.level}「${spec.displayName}」に強化！</bold></gold>$suffix"),
                ToastPriority.EVENT,
                90L
            )
        }
    }

    /**
     * 5枚目画像準拠の二段構え石縁＋掘り込み炉床＋レベル連動の薪山＆立体アニメーション炎。
     */
    private fun spawnFullHearthModel(
        world: World,
        origin: Location,
        fp: HearthFootprint,
        level: Int,
        sessionId: String
    ) {
        val outerX = fp.outerX
        val outerZ = fp.outerZ
        val rim = fp.rimWidth
        val innerX = fp.innerX
        val innerZ = fp.innerZ
        val h = fp.heightScale
        val halfX = outerX * 0.5f
        val halfZ = outerZ * 0.5f
        val rimCenterX = halfX - rim * 0.5f
        val rimCenterZ = halfZ - rim * 0.5f

        if (PropModels.enabled) {
            spawnRimModels(origin, fp, level, sessionId)
        } else {
            // 1. 下段の石レンガ基礎（外側にわずかに張り出す重厚な台座、Zファイティング回避）
            val lowerH = 0.24f * h
            val lowerY = lowerH * 0.5f
            val lowerLip = 0.14f
            val lowerOuterX = outerX + lowerLip * 2f
            val lowerOuterZ = outerZ + lowerLip * 2f
            val lowerBand = rim + lowerLip
            val lowerCenterX = halfX + lowerLip - lowerBand * 0.5f
            val lowerCenterZ = halfZ + lowerLip - lowerBand * 0.5f

            val lowerMat = Material.STONE_BRICKS
            spawnCenteredPart(world, origin, lowerMat, Vector3f(0f, lowerY, -lowerCenterZ), Vector3f(lowerOuterX, lowerH, lowerBand), sessionId = sessionId)
            spawnCenteredPart(world, origin, lowerMat, Vector3f(0f, lowerY, lowerCenterZ), Vector3f(lowerOuterX, lowerH, lowerBand), sessionId = sessionId)
            spawnCenteredPart(world, origin, lowerMat, Vector3f(-lowerCenterX, lowerY, 0f), Vector3f(lowerBand, lowerH, innerZ), sessionId = sessionId)
            spawnCenteredPart(world, origin, lowerMat, Vector3f(lowerCenterX, lowerY, 0f), Vector3f(lowerBand, lowerH, innerZ), sessionId = sessionId)

            // 2. 上段の明るい滑らかな石枠（5枚目のワイドな石縁）
            val upperH = 0.18f * h
            val upperY = lowerH + upperH * 0.5f
            val upperMat = Material.SMOOTH_STONE
            spawnCenteredPart(world, origin, upperMat, Vector3f(0f, upperY, -rimCenterZ), Vector3f(outerX, upperH, rim), sessionId = sessionId)
            spawnCenteredPart(world, origin, upperMat, Vector3f(0f, upperY, rimCenterZ), Vector3f(outerX, upperH, rim), sessionId = sessionId)
            spawnCenteredPart(world, origin, upperMat, Vector3f(-rimCenterX, upperY, 0f), Vector3f(rim, upperH, innerZ), sessionId = sessionId)
            spawnCenteredPart(world, origin, upperMat, Vector3f(rimCenterX, upperY, 0f), Vector3f(rim, upperH, innerZ), sessionId = sessionId)

            // Lv.4 は石枠の四隅にさりげない金象嵌（視界を遮る柱なし）
            if (level >= 4) {
                val inlaySize = rim * 0.55f
                val inlayY = lowerH + upperH + 0.015f
                for ((cx, cz) in listOf(-rimCenterX to -rimCenterZ, rimCenterX to -rimCenterZ, -rimCenterX to rimCenterZ, rimCenterX to rimCenterZ)) {
                    spawnCenteredPart(
                        world, origin, Material.GOLD_BLOCK,
                        Vector3f(cx, inlayY, cz),
                        Vector3f(inlaySize, 0.03f, inlaySize),
                        sessionId = sessionId,
                        fullBright = true
                    )
                }
            }
        }

        // 3. 内側の段差石縁（掘り込みの立体感を強調）
        val stepW = (rim * 0.34f).coerceIn(0.14f, 0.28f)
        val stepH = 0.14f * h
        val stepY = 0.10f * h + stepH * 0.5f
        val innerEdgeX = innerX * 0.5f - stepW * 0.5f
        val innerEdgeZ = innerZ * 0.5f - stepW * 0.5f
        val stepMat = Material.ANDESITE
        spawnCenteredPart(world, origin, stepMat, Vector3f(0f, stepY, -innerEdgeZ), Vector3f(innerX, stepH, stepW), sessionId = sessionId)
        spawnCenteredPart(world, origin, stepMat, Vector3f(0f, stepY, innerEdgeZ), Vector3f(innerX, stepH, stepW), sessionId = sessionId)
        spawnCenteredPart(world, origin, stepMat, Vector3f(-innerEdgeX, stepY, 0f), Vector3f(stepW, stepH, (innerZ - stepW * 2f).coerceAtLeast(0.5f)), sessionId = sessionId)
        spawnCenteredPart(world, origin, stepMat, Vector3f(innerEdgeX, stepY, 0f), Vector3f(stepW, stepH, (innerZ - stepW * 2f).coerceAtLeast(0.5f)), sessionId = sessionId)

        // 4. 掘り込み炉床（温かみのある土灰＋レベル連動の炭床・赤熱熾火床）
        val pitFloorH = 0.10f * h
        spawnCenteredPart(
            world, origin, Material.PACKED_MUD,
            Vector3f(0f, pitFloorH * 0.5f, 0f),
            Vector3f(innerX, pitFloorH, innerZ),
            sessionId = sessionId
        )

        val emberH = 0.07f * h
        if (PropModels.enabled) {
            val ratio = emberRatio(level)
            spawnEmberBed(origin, pitFloorH + 0.015f, innerX * ratio, innerZ * ratio, sessionId)
        } else {
            val coalRatio = when (level) {
                1 -> 0.44f
                2 -> 0.62f
                3 -> 0.78f
                else -> 0.90f
            }
            val coalH = 0.05f * h
            val coalY = pitFloorH + coalH * 0.5f
            spawnCenteredPart(
                world, origin, Material.COAL_BLOCK,
                Vector3f(0f, coalY, 0f),
                Vector3f(innerX * coalRatio, coalH, innerZ * coalRatio),
                sessionId = sessionId
            )

            val emberRatio = when (level) {
                1 -> 0.30f
                2 -> 0.48f
                3 -> 0.68f
                else -> 0.84f
            }
            val emberY = pitFloorH + coalH * 0.6f + emberH * 0.5f
            spawnCenteredPart(
                world, origin, Material.MAGMA_BLOCK,
                Vector3f(0f, emberY, 0f),
                Vector3f(innerX * emberRatio, emberH, innerZ * emberRatio),
                sessionId = sessionId,
                fullBright = true
            )

            if (level >= 3) {
                val coreRatio = if (level >= 4) 0.52f else 0.34f
                spawnCenteredPart(
                    world, origin, Material.SHROOMLIGHT,
                    Vector3f(0f, emberY + 0.03f * h, 0f),
                    Vector3f(innerX * coreRatio, 0.06f * h, innerZ * coreRatio),
                    rotation = Quaternionf().rotateY((PI / 4.0).toFloat()),
                    sessionId = sessionId,
                    fullBright = true
                )
            }
        }

        // 5. レベルごとに劇的に増える薪の山（6本 → 14本 → 24本 → 36本）
        val fireBaseY = pitFloorH + emberH * 0.85f
        if (PropModels.enabled) {
            val span = HearthVisualLayout.logSpan(min(innerX, innerZ))
            val scale = Vector3f(span, HearthVisualLayout.logScaleY(span), span)
            core = spawnHearthModel(origin, "hearth_core_$level", Vector3f(0f, pitFloorH, 0f), 0f, scale, sessionId)
        } else {
            spawnLogPile(world, origin, innerX, innerZ, fireBaseY, h, level, sessionId)
        }

        // 6. 炎。火傷しない表示専用
        if (PropModels.enabled) {
            spawnModelFire(origin, innerX, innerZ, pitFloorH, h, level, sessionId)
        } else {
            spawnLayeredFire(world, origin, innerX, innerZ, fireBaseY, h, level, sessionId)
        }
    }

    /** 石縁を「1ブロックの辺」と「角」のモデルで敷き詰める。大きさは設置範囲（footprint）に合わせる。 */
    private fun spawnRimModels(origin: Location, fp: HearthFootprint, level: Int, sessionId: String) {
        val tier = level.coerceIn(1, 4)
        val rim = fp.rimWidth
        val height = 0.75f * fp.heightScale
        val centerX = fp.outerX * 0.5f - rim * 0.5f
        val centerZ = fp.outerZ * 0.5f - rim * 0.5f
        val corner = Vector3f(rim, height, rim)
        // yaw 0 のモデルは外面が +Z、角は (+X, +Z) 側
        spawnHearthModel(origin, "hearth_corner_$tier", Vector3f(centerX, 0f, centerZ), 0f, corner, sessionId)
        spawnHearthModel(origin, "hearth_corner_$tier", Vector3f(centerX, 0f, -centerZ), 90f, corner, sessionId)
        spawnHearthModel(origin, "hearth_corner_$tier", Vector3f(-centerX, 0f, -centerZ), 180f, corner, sessionId)
        spawnHearthModel(origin, "hearth_corner_$tier", Vector3f(-centerX, 0f, centerZ), -90f, corner, sessionId)

        val lengthX = fp.outerX - rim * 2f
        val countX = lengthX.roundToInt().coerceAtLeast(1)
        val pieceX = lengthX / countX
        for (i in 0 until countX) {
            val x = -lengthX * 0.5f + pieceX * (i + 0.5f)
            val scale = Vector3f(pieceX, height, rim)
            spawnHearthModel(origin, "hearth_side_$tier", Vector3f(x, 0f, centerZ), 0f, scale, sessionId)
            spawnHearthModel(origin, "hearth_side_$tier", Vector3f(x, 0f, -centerZ), 180f, scale, sessionId)
        }
        val lengthZ = fp.outerZ - rim * 2f
        val countZ = lengthZ.roundToInt().coerceAtLeast(1)
        val pieceZ = lengthZ / countZ
        for (i in 0 until countZ) {
            val z = -lengthZ * 0.5f + pieceZ * (i + 0.5f)
            val scale = Vector3f(pieceZ, height, rim)
            spawnHearthModel(origin, "hearth_side_$tier", Vector3f(centerX, 0f, z), 90f, scale, sessionId)
            spawnHearthModel(origin, "hearth_side_$tier", Vector3f(-centerX, 0f, z), -90f, scale, sessionId)
        }
    }

    private fun spawnHearthModel(
        origin: Location,
        name: String,
        offset: Vector3f,
        turnDegrees: Float,
        scale: Vector3f,
        sessionId: String
    ): ItemDisplay {
        val turn = Quaternionf().rotateY(Math.toRadians(turnDegrees.toDouble()).toFloat())
        val display = PropModels.spawn(origin, name, sessionId, PropModels.transform(offset, turn, scale)) { it.viewRange = 2.0f }
        track(display)
        return display
    }

    private fun spawnLogPile(
        world: World,
        origin: Location,
        innerX: Float,
        innerZ: Float,
        baseY: Float,
        h: Float,
        level: Int,
        sessionId: String
    ) {
        val logPalette = listOf(
            Material.OAK_LOG,
            Material.SPRUCE_LOG,
            Material.DARK_OAK_LOG,
            Material.STRIPPED_DARK_OAK_LOG
        )
        val minInner = min(innerX, innerZ)

        // Lv.1: 素朴な薪 6本（内向き斜め）
        if (level == 1) {
            val rx = innerX * 0.22f
            val rz = innerZ * 0.22f
            val len = (minInner * 0.44f).coerceIn(0.65f, 1.8f)
            val thick = (0.14f * h).coerceIn(0.12f, 0.22f)
            for (i in 0 until 6) {
                val angle = (i * (2.0 * PI / 6.0)).toFloat()
                val rot = Quaternionf().rotateY(-angle).rotateZ(0.32f)
                spawnCenteredPart(
                    world, origin, logPalette[i % 2],
                    Vector3f(cos(angle) * rx, baseY + 0.14f * h, sin(angle) * rz),
                    Vector3f(len, thick, thick),
                    rotation = rot,
                    sessionId = sessionId
                )
            }
            return
        }

        // Lv.2: 井桁土台 4本 + 斜め薪 10本 = 計14本
        if (level == 2) {
            val cribbageLenX = innerX * 0.56f
            val cribbageLenZ = innerZ * 0.56f
            val offX = innerX * 0.16f
            val offZ = innerZ * 0.16f
            val thickBase = (0.18f * h).coerceIn(0.15f, 0.28f)
            spawnCenteredPart(world, origin, Material.SPRUCE_LOG, Vector3f(0f, baseY + thickBase * 0.4f, -offZ), Vector3f(cribbageLenX, thickBase, thickBase), sessionId = sessionId)
            spawnCenteredPart(world, origin, Material.SPRUCE_LOG, Vector3f(0f, baseY + thickBase * 0.4f, offZ), Vector3f(cribbageLenX, thickBase, thickBase), sessionId = sessionId)
            spawnCenteredPart(world, origin, Material.OAK_LOG, Vector3f(-offX, baseY + thickBase * 1.15f, 0f), Vector3f(thickBase, thickBase, cribbageLenZ), sessionId = sessionId)
            spawnCenteredPart(world, origin, Material.OAK_LOG, Vector3f(offX, baseY + thickBase * 1.15f, 0f), Vector3f(thickBase, thickBase, cribbageLenZ), sessionId = sessionId)

            val rx = innerX * 0.24f
            val rz = innerZ * 0.24f
            val len = (minInner * 0.50f).coerceIn(0.85f, 2.2f)
            val thick = (0.16f * h).coerceIn(0.14f, 0.26f)
            for (i in 0 until 10) {
                val angle = (i * (2.0 * PI / 10.0) + 0.15).toFloat()
                val tilt = if (i % 2 == 0) 0.44f else 0.54f
                val rot = Quaternionf().rotateY(-angle).rotateZ(tilt)
                spawnCenteredPart(
                    world, origin, logPalette[i % 3],
                    Vector3f(cos(angle) * rx, baseY + (0.28f + (i % 2) * 0.08f) * h, sin(angle) * rz),
                    Vector3f(len, thick, thick),
                    rotation = rot,
                    sessionId = sessionId
                )
            }
            return
        }

        // Lv.3: 3段組みの大薪山 24本（外周基礎丸太8 + 中段斜め丸太10 + 上段急角度割木6）
        if (level == 3) {
            spawnLogRing(world, origin, logPalette, count = 8, rx = innerX * 0.34f, rz = innerZ * 0.34f, centerY = baseY + 0.14f * h, len = minInner * 0.52f, thick = 0.22f * h, tiltZ = 0.18f, phase = 0.0f, sessionId = sessionId)
            spawnLogRing(world, origin, logPalette, count = 10, rx = innerX * 0.25f, rz = innerZ * 0.25f, centerY = baseY + 0.38f * h, len = minInner * 0.54f, thick = 0.19f * h, tiltZ = 0.48f, phase = 0.28f, sessionId = sessionId)
            spawnLogRing(world, origin, logPalette, count = 6, rx = innerX * 0.15f, rz = innerZ * 0.15f, centerY = baseY + 0.68f * h, len = minInner * 0.46f, thick = 0.16f * h, tiltZ = 0.78f, phase = 0.52f, sessionId = sessionId)
            return
        }

        // Lv.4: 圧倒的な3段大薪山 36本（太丸太12 + 中段14 + 高層芯木10）
        spawnLogRing(world, origin, logPalette, count = 12, rx = innerX * 0.37f, rz = innerZ * 0.37f, centerY = baseY + 0.16f * h, len = minInner * 0.56f, thick = 0.26f * h, tiltZ = 0.20f, phase = 0.0f, sessionId = sessionId)
        spawnLogRing(world, origin, logPalette, count = 14, rx = innerX * 0.27f, rz = innerZ * 0.27f, centerY = baseY + 0.46f * h, len = minInner * 0.58f, thick = 0.22f * h, tiltZ = 0.50f, phase = 0.22f, sessionId = sessionId)
        spawnLogRing(world, origin, logPalette, count = 10, rx = innerX * 0.17f, rz = innerZ * 0.17f, centerY = baseY + 0.80f * h, len = minInner * 0.52f, thick = 0.18f * h, tiltZ = 0.82f, phase = 0.44f, sessionId = sessionId)
    }

    private fun spawnLogRing(
        world: World,
        origin: Location,
        palette: List<Material>,
        count: Int,
        rx: Float,
        rz: Float,
        centerY: Float,
        len: Float,
        thick: Float,
        tiltZ: Float,
        phase: Float,
        sessionId: String
    ) {
        val safeLen = len.coerceIn(0.65f, 3.2f)
        val safeThick = thick.coerceIn(0.14f, 0.42f)
        for (i in 0 until count) {
            val angle = (i * (2.0 * PI / count) + phase).toFloat()
            val jitterY = ((i % 3) - 1) * 0.03f
            val rot = Quaternionf().rotateY(-angle).rotateZ(tiltZ + (i % 2) * 0.05f)
            spawnCenteredPart(
                world, origin, palette[i % palette.size],
                Vector3f(cos(angle) * rx, centerY + jitterY, sin(angle) * rz),
                Vector3f(safeLen, safeThick, safeThick),
                rotation = rot,
                sessionId = sessionId
            )
        }
    }

    /**
     * `Material.FIRE` の BlockDisplay を多層ピラミッド状に配置し、煙ゼロ・火傷ゼロの迫力ある大炎を構築する。
     */
    private fun spawnLayeredFire(
        world: World,
        origin: Location,
        innerX: Float,
        innerZ: Float,
        baseY: Float,
        h: Float,
        level: Int,
        sessionId: String
    ) {
        val minInner = min(innerX, innerZ)
        fun addFlame(cx: Float, bottomY: Float, cz: Float, scaleXZ: Float, scaleY: Float, yaw: Float, phase: Float, mat: Material = Material.FIRE) {
            val centerY = bottomY + scaleY * 0.5f
            val bd = spawnCenteredPart(
                world, origin, mat,
                Vector3f(cx, centerY, cz),
                Vector3f(scaleXZ, scaleY, scaleXZ),
                rotation = Quaternionf().rotateY(yaw),
                sessionId = sessionId,
                fullBright = true
            )
            animatedFlames.add(FlamePart(bd, cx, bottomY, cz, scaleXZ, scaleY, yaw, phase, variant = null))
        }

        when (level) {
            1 -> {
                // Lv.1: 小さな揺らぎ炎（2枚交差）
                val w = (minInner * 0.34f).coerceIn(0.65f, 1.4f)
                val fh = 0.85f * h
                addFlame(0f, baseY, 0f, w, fh, 0f, 0.0f)
                addFlame(0f, baseY, 0f, w * 0.92f, fh * 0.90f, (PI / 4.0).toFloat(), 1.6f)
            }
            2 -> {
                // Lv.2: 中型キャンプファイヤー（下段4 + 中央2 = 6層）
                val rx = innerX * 0.16f
                val rz = innerZ * 0.16f
                val wOuter = (minInner * 0.34f).coerceIn(0.75f, 1.7f)
                for (i in 0 until 4) {
                    val a = (i * (PI / 2.0) + 0.3).toFloat()
                    addFlame(cos(a) * rx, baseY + 0.06f * h, sin(a) * rz, wOuter, 1.05f * h, a, i * 1.1f)
                }
                addFlame(0f, baseY + 0.12f * h, 0f, wOuter * 1.15f, 1.42f * h, 0f, 0.5f)
                addFlame(0f, baseY + 0.12f * h, 0f, wOuter * 1.02f, 1.32f * h, (PI / 4.0).toFloat(), 2.2f)
            }
            3 -> {
                // Lv.3: 5枚目さながらの大型篝火（外周6 + 中胴3 + 先端2 = 11層ピラミッド）
                val rx = innerX * 0.22f
                val rz = innerZ * 0.22f
                val wBase = (minInner * 0.42f).coerceIn(0.95f, 2.3f)
                for (i in 0 until 6) {
                    val a = (i * (2.0 * PI / 6.0)).toFloat()
                    addFlame(cos(a) * rx, baseY + 0.10f * h, sin(a) * rz, wBase, 1.35f * h, a, i * 0.95f)
                }
                for (i in 0 until 3) {
                    val a = (i * (2.0 * PI / 3.0) + 0.4).toFloat()
                    addFlame(cos(a) * rx * 0.42f, baseY + 0.42f * h, sin(a) * rz * 0.42f, wBase * 0.92f, 1.48f * h, a, 1.3f + i * 1.2f)
                }
                addFlame(0f, baseY + 0.72f * h, 0f, wBase * 0.74f, 1.42f * h, 0.1f, 0.7f)
                addFlame(0f, baseY + 0.76f * h, 0f, wBase * 0.62f, 1.38f * h, (PI / 4.0).toFloat(), 2.4f)
            }
            else -> {
                // Lv.4: 町全域を暖める巨大御神火（外周8 + 中胴4 + 高層3 + 蒼炎核1 = 16層大炎柱）
                val rx = innerX * 0.25f
                val rz = innerZ * 0.25f
                val wBase = (minInner * 0.48f).coerceIn(1.15f, 2.8f)
                for (i in 0 until 8) {
                    val a = (i * (2.0 * PI / 8.0)).toFloat()
                    addFlame(cos(a) * rx, baseY + 0.10f * h, sin(a) * rz, wBase, 1.55f * h, a, i * 0.78f)
                }
                for (i in 0 until 4) {
                    val a = (i * (PI / 2.0) + 0.38).toFloat()
                    addFlame(cos(a) * rx * 0.48f, baseY + 0.54f * h, sin(a) * rz * 0.48f, wBase * 0.95f, 1.75f * h, a, 0.9f + i * 1.15f)
                }
                for (i in 0 until 3) {
                    val a = (i * (2.0 * PI / 3.0) + 0.2).toFloat()
                    addFlame(cos(a) * rx * 0.18f, baseY + 1.05f * h, sin(a) * rz * 0.18f, wBase * 0.72f, 1.68f * h, a, 1.6f + i * 1.3f)
                }
                // 御神火の象徴として中心奥に蒼炎の芯を1つだけ重ねる
                addFlame(0f, baseY + 0.35f * h, 0f, wBase * 0.52f, 1.95f * h, (PI / 4.0).toFloat(), 0.2f, mat = Material.SOUL_FIRE)
            }
        }
    }

    private fun spawnTemplateOverlayFlames(
        world: World,
        origin: Location,
        fp: HearthFootprint,
        level: Int,
        sessionId: String
    ) {
        if (level < 2) return
        if (PropModels.enabled) {
            val inner = min(fp.innerX, fp.innerZ)
            val tall = HearthVisualLayout.computeFlamePeakOffset(level, fp.heightScale) * 0.80f
            val base = 0.45f * fp.heightScale
            val rim = 0.6f * fp.heightScale
            addModelFlame(origin, "c", 0f, base, 0f, inner * 0.36f, tall, 0.4f, 0f, sessionId, soul = level >= 4, pile = rim)
            addModelFlame(origin, "a", inner * 0.11f, base, inner * 0.06f, inner * 0.26f, tall * 0.7f, 1.9f, 1.7f, sessionId, pile = rim * 0.8f)
            addModelFlame(origin, "b", -inner * 0.10f, base, -inner * 0.08f, inner * 0.24f, tall * 0.62f, 3.1f, 3.9f, sessionId, pile = rim * 0.7f)
            return
        }
        val w = (min(fp.innerX, fp.innerZ) * 0.38f).coerceIn(0.8f, 2.0f)
        val fh = HearthVisualLayout.computeFlamePeakOffset(level, fp.heightScale) * 0.85f
        val bd = spawnCenteredPart(
            world, origin,
            if (level >= 4) Material.SOUL_FIRE else Material.FIRE,
            Vector3f(0f, 0.45f * fp.heightScale + fh * 0.5f, 0f),
            Vector3f(w, fh, w),
            rotation = Quaternionf().rotateY((PI / 4.0).toFloat()),
            sessionId = sessionId,
            fullBright = true
        )
        animatedFlames.add(FlamePart(bd, 0f, 0.45f * fp.heightScale, 0f, w, fh, (PI / 4.0).toFloat(), 0f, variant = null))
    }

    /**
     * レベルごとの薪の炎の並び。幅は炉の内寸に対する割合なので、縁の外へは出ない。
     * Lv.2 以上は薪を井桁に積むので、大きな炎は山の上から立て、山の中には隙間に収まる芯だけを置く
     * (下から大きな炎を通すと、上の段の薪を板が突き抜ける)。
     */
    private fun spawnModelFire(
        origin: Location, innerX: Float, innerZ: Float, floorY: Float, h: Float, level: Int, sessionId: String
    ) {
        // 薪の上の炎は薪の大きさに合わせる
        val pit = min(innerX, innerZ)
        val span = HearthVisualLayout.logSpan(pit)
        val inner = min(pit, span * 2f)
        val tallness = h
        // パックの薪モデル(hearth_core_N)の一番上の薪の高さ(px)
        val pileTop = when (level) {
            1 -> 5.2f
            2 -> 9.2f
            3 -> 15.2f
            else -> 16.4f
        }
        val pile = pileTop / 16f * HearthVisualLayout.logScaleY(span)
        val baseY = floorY + 0.04f
        val variants = listOf("a", "b", "c")
        var index = 0
        fun ring(
            count: Int, radius: Float, width: Float, height: Float, turn: Float, y: Float, inPile: Float,
            radiusZ: Float = radius
        ) {
            repeat(count) { i ->
                val a = (i * (2.0 * PI / count)).toFloat() + turn
                val jitter = 1f + ((index * 37 % 7) - 3) * 0.05f
                addModelFlame(
                    origin, variants[index % 3], cos(a) * inner * radius, y, sin(a) * inner * radiusZ,
                    inner * width * jitter, height * tallness * jitter, a + 0.7f, index * 1.7f, sessionId, pile = inPile
                )
                index++
            }
        }
        if (level == 1) {
            addModelFlame(origin, "c", 0f, baseY, 0f, inner * 0.46f, 1.90f * tallness, 0.3f, 0f, sessionId, pile = pile)
            ring(2, 0.06f, 0.30f, 1.40f, 0.6f, baseY, pile)
            flameTop = baseY + 1.90f * tallness * 1.2f
            spawnOuterLogs(origin, innerX, innerZ, floorY, tallness, level, sessionId)
            return
        }
        // 先頭ほど弱い火でも残る
        val top = floorY + pile - 0.02f
        val main = when (level) {
            2 -> 1.55f
            3 -> 1.85f
            else -> 2.20f
        }
        flameTop = top + main * tallness * 1.2f
        addModelFlame(origin, "a", 0f, top, 0f, inner * (0.38f + 0.05f * level), main * tallness, 0.3f, 0f, sessionId)
        // 井桁の中の芯
        addModelFlame(
            origin, "b", 0f, baseY, 0f, inner * 0.24f, pile * 0.55f, 0.9f, 3.3f, sessionId,
            maxHeight = pile * 0.62f - 0.04f
        )
        when (level) {
            2 -> ring(3, 0.13f, 0.30f, 1.05f, 0.4f, top, 0f)
            // Lv.3・4 の最上段は X 方向に長い2本。その上からはみ出すと炎が宙に浮いて見える
            3 -> ring(4, 0.16f, 0.30f, 1.30f, 0.3f, top, 0f, radiusZ = 0.06f)
            else -> {
                // 御神火の象徴の蒼い芯
                addModelFlame(origin, "c", inner * 0.02f, top, inner * 0.02f, inner * 0.30f, 1.80f * tallness, 1.1f, 2.4f, sessionId, soul = true)
                ring(4, 0.16f, 0.30f, 1.55f, 0.2f, top, 0f, radiusZ = 0.06f)
            }
        }
        spawnOuterLogs(origin, innerX, innerZ, floorY, tallness, level, sessionId)
    }

    /**
     * 中央の薪の周りに並べる薪と、その上から立つ炎。
     * 薪の太さは変えず、炉が広いほど本数と列を増やす。置く隙間がない小さな炉には置かない。
     */
    private fun spawnOuterLogs(
        origin: Location, innerX: Float, innerZ: Float, floorY: Float, tallness: Float, level: Int, sessionId: String
    ) {
        val span = HearthVisualLayout.logSpan(min(innerX, innerZ))
        // パックの薪モデル(hearth_core_N)の半分の幅(px)
        val pileHalf = when (level) {
            1 -> 9f
            2 -> 11f
            3 -> 13f
            else -> 14f
        } / 16f * span
        // 内側の段差石の手前まで
        val gapX = innerX * 0.5f - 0.32f - pileHalf
        val gapZ = innerZ * 0.5f - 0.32f - pileHalf
        val scale = span.coerceIn(1.2f, 2.0f)
        val thick = 3.2f / 16f * scale
        val length = 18f / 16f * scale

        data class Spot(val x: Float, val z: Float, val alongX: Boolean, val sideGap: Float)
        // 長方形の炉は辺ごとに隙間が違うので、置けるかどうかと列の数は向きごとに決める。広ければ二重
        fun rows(gap: Float) = when {
            gap < thick + 0.04f -> emptyList()
            gap >= 1.3f -> listOf(0.28f, 0.76f)
            else -> listOf(0.5f)
        }
        fun side(half: Float): List<Float> {
            val count = (half * 2f / (length * 1.02f)).roundToInt().coerceAtLeast(1)
            return List(count) { -half + half * 2f * (it + 0.5f) / count }
        }
        val spots = rows(gapZ).flatMap { at ->
            val halfX = pileHalf + gapX.coerceAtLeast(0f) * at
            val z = pileHalf + gapZ * at
            side(halfX).flatMap { listOf(Spot(it, -z, true, gapZ), Spot(it, z, true, gapZ)) }
        } + rows(gapX).flatMap { at ->
            val x = pileHalf + gapX * at
            val halfZ = pileHalf + gapZ.coerceAtLeast(0f) * at
            side(halfZ).flatMap { listOf(Spot(-x, it, false, gapX), Spot(x, it, false, gapX)) }
        }
        if (spots.isEmpty()) return

        val logY = floorY + 0.02f
        spots.forEachIndexed { i, spot ->
            // 少しずつ向きを崩す。隙間からはみ出さない角度まで
            val room = ((spot.sideGap - thick) / length).coerceIn(0f, 0.4f)
            val jitter = asin(room) * ((i * 37 % 7) - 3) / 3f
            val yaw = (if (spot.alongX) 0f else (PI / 2.0).toFloat()) + jitter
            // 角で交差する薪の面が重ならないよう、向きごとに高さをずらす
            val y = logY + if (spot.alongX) 0f else thick * 0.12f
            spawnLog(origin, spot.x, y, spot.z, yaw, scale, sessionId)
            // 強化するほど上にも積む
            if (level >= 3 && i % 3 == 0) {
                val upperYaw = yaw - jitter * 2f
                spawnLog(origin, spot.x, y + thick, spot.z, upperYaw, scale * 0.75f, sessionId)
            }
        }

        // 炎は薪の上から立てる。本数が少なければ1本の薪に2つ、多ければ間引く
        val base = when (level) {
            1 -> 0.80f
            2 -> 0.95f
            3 -> 1.10f
            else -> 1.25f
        } * tallness
        val perLog = if (spots.size <= 14) listOf(-0.24f, 0.24f) else listOf(0f)
        val places = spots.flatMap { spot -> perLog.map { spot to it } }
        val count = min(places.size, 32)
        val variants = listOf("a", "b", "c")
        repeat(count) { index ->
            val (spot, along) = places[index * places.size / count]
            val x = spot.x + if (spot.alongX) along * length else 0f
            val z = spot.z + if (spot.alongX) 0f else along * length
            val jitter = 1f + ((index * 37 % 7) - 3) * 0.07f
            // 炎の絵の両脇は透明なので、置ける幅より少し広くしても中央の薪や石縁にはかからない
            val width = (spot.sideGap * 1.2f).coerceIn(0.7f, 1.4f) * jitter.coerceAtMost(1f)
            addModelFlame(
                origin, variants[index % 3], x, logY + thick * 0.8f, z, width, base * jitter,
                index * 0.9f, index * 2.3f, sessionId, bed = index
            )
        }
    }

    private fun spawnLog(origin: Location, x: Float, y: Float, z: Float, yaw: Float, scale: Float, sessionId: String) {
        val display = PropModels.spawn(
            origin, "hearth_log", sessionId,
            PropModels.transform(Vector3f(x, y, z), Quaternionf().rotateY(yaw), Vector3f(scale, scale, scale))
        ) { it.viewRange = 2.0f }
        track(display)
    }

    private fun emberRatio(level: Int): Float = when (level) {
        1 -> 0.62f
        2 -> 0.72f
        3 -> 0.82f
        else -> 0.90f
    }

    private fun addModelFlame(
        origin: Location,
        variant: String,
        x: Float,
        bottomY: Float,
        z: Float,
        width: Float,
        height: Float,
        yaw: Float,
        phase: Float,
        sessionId: String,
        soul: Boolean = false,
        pile: Float = 0f,
        maxHeight: Float = Float.MAX_VALUE,
        bed: Int = -1
    ) {
        val model = "hearth_flame_${variant}_${if (soul) "soul" else "bright"}"
        val display = PropModels.spawn(origin, model, sessionId, flameTransform(x, bottomY, z, 0f, 0f, yaw, 0f)) {
            it.viewRange = 2.0f
            it.brightness = Display.Brightness(15, 15)
        }
        track(display)
        animatedFlames.add(FlamePart(display, x, bottomY, z, width.coerceAtLeast(0.35f), height, yaw, phase, variant, soul, model, pile, maxHeight, bed))
    }

    private fun spawnEmberBed(origin: Location, y: Float, sizeX: Float, sizeZ: Float, sessionId: String) {
        val display = PropModels.spawn(
            origin, "hearth_embers_hot", sessionId,
            PropModels.transform(Vector3f(0f, y, 0f), scale = Vector3f(sizeX, 1f, sizeZ))
        ) {
            it.viewRange = 2.0f
            it.brightness = Display.Brightness(15, 15)
        }
        track(display)
        emberBed = EmberBed(display, y, sizeX, sizeZ, "hearth_embers_hot")
    }

    /**
     * 炎モデルは幅1ブロックで、陰影を受けないようにほぼ寝かせてある(高さ [HearthVisualLayout.FLAME_MODEL_HEIGHT])。
     * 縦に引き伸ばして立てる。原点が足元なので、拡大と傾きで根元は動かない。
     */
    private fun flameTransform(
        x: Float, y: Float, z: Float, width: Float, height: Float, yaw: Float, tilt: Float, wind: Float = 0f
    ) =
        Transformation(
            Vector3f(x, y, z),
            Quaternionf().rotateZ(-wind).rotateY(yaw).rotateZ(tilt),
            Vector3f(width, height / HearthVisualLayout.FLAME_MODEL_HEIGHT, width),
            Quaternionf()
        )

    private fun spawnCenteredPart(
        world: World,
        origin: Location,
        material: Material,
        center: Vector3f,
        scale: Vector3f,
        rotation: Quaternionf = Quaternionf(),
        sessionId: String,
        fullBright: Boolean = false
    ): BlockDisplay {
        val display = world.spawn(origin, BlockDisplay::class.java) { bd ->
            bd.block = material.createBlockData()
            bd.transformation = HearthVisualLayout.centeredTransform(center, scale, rotation)
            bd.isPersistent = false
            bd.viewRange = 2.0f
            if (fullBright) {
                bd.brightness = Display.Brightness(15, 15)
            }
            bd.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        }
        track(display)
        return display
    }

    // 復旧中も春マップには書き込まない。大きなテンプレートは通常のレベル別モデルで表示する。
    private fun showSpringTemplate(world: World, region: HearthRegion, level: Int, sid: String): Boolean {
        val template = templateManager.getTemplate(level) ?: return false
        val parts = template.displayParts(region)
        if (parts.isEmpty()) return false
        for ((pos, raw) in parts) {
            val data = runCatching { Bukkit.createBlockData(raw) }.getOrNull() ?: continue
            if (data.material.isAir) continue
            track(world.spawn(pos.toLocation(world), BlockDisplay::class.java) { display ->
                display.block = data
                display.isPersistent = false
                display.viewRange = 2f
                display.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sid)
            })
        }
        return true
    }

    /**
     * 素手の右クリックを受ける当たり判定。素手では何もない所を指しても何も送られないため置く。
     * 武器や道具を持つ人には見せないので、攻撃や射撃の邪魔にならない。
     */
    private fun spawnHitboxes(origin: Location, fp: HearthFootprint, sessionId: String) {
        // 当たり判定は正方形なので、長方形の炉は並べて覆う
        val side = min(fp.outerX, fp.outerZ)
        val alongX = fp.outerX >= fp.outerZ
        val length = if (alongX) fp.outerX else fp.outerZ
        val count = ceil(length / side).toInt().coerceAtLeast(1)
        repeat(count) { i ->
            val offset = if (count == 1) 0f else (length - side) * (i.toFloat() / (count - 1) - 0.5f)
            val at = origin.clone().add(
                (if (alongX) offset else 0f).toDouble(), 0.0, (if (alongX) 0f else offset).toDouble()
            )
            val box = at.world.spawn(at, Interaction::class.java) {
                it.interactionWidth = side
                it.interactionHeight = 2.2f * fp.heightScale
                it.isPersistent = false
                it.isVisibleByDefault = false
                it.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
                it.persistentDataContainer.set(PdcKeys.STATION_TYPE, PersistentDataType.STRING, StationType.HEARTH.name)
                it.persistentDataContainer.set(DialogStationController.DASHBOARD_ONLY_KEY, PersistentDataType.BYTE, 1)
                it.persistentDataContainer.set(DialogStationController.HEARTH_HITBOX_KEY, PersistentDataType.BYTE, 1)
            }
            track(box)
            hitboxes.add(box)
        }
        updateHitboxViewers()
    }

    /** 素手の人にだけ当たり判定を見せる。 */
    private fun updateHitboxViewers() {
        val box = hitboxes.firstOrNull { it.isValid } ?: return
        for (player in box.world.players) {
            val bare = isBareHanded(player)
            for (hitbox in hitboxes) {
                if (!hitbox.isValid || player.canSee(hitbox) == bare) continue
                if (bare) player.showEntity(plugin, hitbox) else player.hideEntity(plugin, hitbox)
            }
        }
    }

    private fun isBareHanded(player: Player): Boolean {
        if (!player.inventory.itemInMainHand.type.isAir) return false
        // オフハンドに何か持っていれば出さない(カイロや武器の使用を優先する)
        return player.inventory.itemInOffHand.type.isAir
    }

    @EventHandler
    fun onHeldItemChange(event: PlayerItemHeldEvent) {
        // 持ち替えが反映された後で見直す
        Bukkit.getScheduler().runTask(plugin, Runnable { updateHitboxViewers() })
    }

    private fun track(entity: Entity) {
        decoEntities.add(entity)
        decoEntityIds.add(entity.uniqueId)
    }

    private fun tickLoop() {
        tickStep++
        updateHitboxViewers()
        baseDefenseService.updateRepairDepotDisplayIfDirty()
        val session = sessionProvider()
        if (session.phase == GamePhase.FAILED || (session.phase == GamePhase.CLEAR && !session.springDisplay)) return
        if (session.phase == GamePhase.ACTIVE) {
            baseDefenseService.tickHearthPassiveRegen(intervalSeconds = 0.5)
        }

        val world = mapStageService.getWorld(session.currentStage) ?: return
        val region = baseDefenseService.hearthRegion
        val level = baseDefenseService.currentHearthLevel
        val textOffset = baseDefenseService.hearthUpgradeConfig.visual.textHeightOffset
        if (renderedWorldName != world.name ||
            renderedLevel != level ||
            renderedRegion != region ||
            renderedTextOffset != textOffset
        ) {
            rebuildInWorld(world, session.sessionId, applyTemplate = false)
            return
        }

        updateOverheadTextIfDirty()
        if (respawnIfLost(world, session.sessionId)) return
        val frame = currentFrame()
        val watched = hasViewer(world, region)
        if (watched || frame.tier != appliedTier) applyFire(frame, frame.blendTicks)
        if (watched) spawnAmbientEffects(world, region, level, frame)
    }

    private fun now(): Long = Bukkit.getCurrentTick().toLong()

    private fun currentFrame(): HearthFireFrame {
        val stage = sessionProvider().currentStage
        val ratio = baseDefenseService.hearthHp / baseDefenseService.hearthMaxHp.coerceAtLeast(1.0)
        return fireState.frame(ratio, now(), windy = stage == SeasonStage.SETSUBUN, calm = stage == SeasonStage.RISSHUN)
    }

    /** 表示が消えていたら(チャンクの再読み込みなど)作り直す。 */
    private fun respawnIfLost(world: World, sessionId: String): Boolean {
        val lost = animatedFlames.any { !it.display.isValid } || emberBed?.display?.isValid == false ||
            core?.isValid == false
        if (!lost || now() - lastRespawnTick < 100L) return false
        val center = baseDefenseService.hearthRegion.center()
        if (!world.isChunkLoaded(floor(center.x).toInt() shr 4, floor(center.z).toInt() shr 4)) return false
        lastRespawnTick = now()
        rebuildInWorld(world, sessionId, applyTemplate = false)
        return true
    }

    private fun applyFire(frame: HearthFireFrame, blendTicks: Int) {
        val alreadyOut = frame.tier == HearthFireTier.OUT && appliedTier == HearthFireTier.OUT
        appliedTier = frame.tier
        val t = now() * 0.11f
        // 熾火の炎は末尾に足すので、薪の上の炎は先頭から連番になる
        val count = animatedFlames.count { it.bed < 0 }
        val visible = kotlin.math.ceil(count * frame.tier.flameShare).toInt()
        val redCount = (count * frame.tier.redShare).roundToInt()
        for ((index, part) in animatedFlames.withIndex()) {
            if (alreadyOut || !part.display.isValid) continue
            // 消えかけの火は途切れながら燃える
            val flickeredOut = (frame.tier == HearthFireTier.DYING && Random.nextFloat() < 0.35f) ||
                (frame.tier == HearthFireTier.WEAK && index > 0 && Random.nextFloat() < 0.15f)
            val shown = if (part.bed < 0) {
                index < visible && !flickeredOut
            } else {
                floor((part.bed + 1) * frame.tier.bedShare) > floor(part.bed * frame.tier.bedShare)
            }
            // 消したままの炎は送り直さない
            if (!shown && part.hidden) continue
            part.hidden = !shown
            val wave = sin(t + part.phase) * 0.6f + sin(t * 2.3f + part.phase * 1.9f) * 0.4f
            val burning = part.pile * (frame.height * 2.2f).coerceAtMost(1f) +
                (part.height - part.pile).coerceAtLeast(0f) * frame.height
            val height = if (shown) {
                (burning * (1f + wave * 0.12f * frame.sway.coerceAtMost(2.4f))).coerceAtMost(part.maxHeight)
            } else 0f
            val width = if (shown) part.width * frame.width * (1f - wave * 0.05f) else 0f
            val lean = sin(t * 1.7f + part.phase * 0.7f) * 0.07f * frame.sway
            val yaw = part.yaw + sin(t * 0.8f + part.phase) * 0.22f
            part.display.interpolationDelay = 0
            part.display.interpolationDuration = blendTicks
            val display = part.display
            if (display is ItemDisplay) {
                // 外側の炎から先に赤くする
                val red = if (part.bed < 0) index >= count - redCount else frame.tier.redShare > 0f
                val palette = if (red) "red" else if (part.soul) "soul" else "bright"
                val model = "hearth_flame_${part.variant}_$palette"
                if (model != part.model) {
                    part.model = model
                    display.setItemStack(PropModels.item(model))
                }
                display.transformation = flameTransform(part.x, part.bottomY, part.z, width, height, yaw, lean, frame.wind)
            } else {
                display.transformation = HearthVisualLayout.centeredTransform(
                    center = Vector3f(part.x, part.bottomY + height * 0.5f, part.z),
                    scale = Vector3f(width, height, width),
                    rotation = Quaternionf().rotateY(yaw)
                )
            }
        }
        val cold = frame.embers == HearthEmbers.ASH
        core?.takeIf { it.isValid && cold != coreCold }?.let {
            coreCold = cold
            it.setItemStack(PropModels.item("hearth_core_$renderedLevel" + if (cold) "_cold" else ""))
        }
        val bed = emberBed ?: return
        if (!bed.display.isValid) return
        val model = "hearth_embers_${frame.embers.name.lowercase()}"
        if (model != bed.model) {
            bed.model = model
            bed.display.setItemStack(PropModels.item(model))
            bed.display.brightness = when (frame.embers) {
                HearthEmbers.HOT -> Display.Brightness(15, 15)
                HearthEmbers.DIM -> Display.Brightness(9, 9)
                HearthEmbers.ASH -> null
            }
        }
    }

    private fun hearthBase(world: World, region: HearthRegion): Location =
        Location(world, region.center().x, renderedBaseY, region.center().z)

    private fun hasViewer(world: World, region: HearthRegion): Boolean {
        val base = hearthBase(world, region)
        return world.players.any { it.location.distanceSquared(base) <= 72.0 * 72.0 }
    }

    /** 薪がくべられた: 炎が一時的に大きくなり、火の粉が舞う。 */
    fun onFuelAdded() {
        val world = mapStageService.getWorld(sessionProvider().currentStage) ?: return
        if (renderedWorldName != world.name || !fireState.feed(now())) return
        val frame = currentFrame()
        applyFire(frame, frame.blendTicks)
        if (now() - lastBurstTick < 10L) return
        lastBurstTick = now()
        val region = baseDefenseService.hearthRegion
        val fp = HearthVisualLayout.computeFootprint(region)
        val at = hearthBase(world, region).add(0.0, 0.45 * fp.heightScale, 0.0)
        world.spawnParticle(Particle.FLAME, at, 14, fp.innerX * 0.12, 0.2, fp.innerZ * 0.12, 0.02)
        repeat(16) { spark(world, at, fp, speed = 0.13, wind = frame.wind) }
        world.playSound(at, Sound.ITEM_FIRECHARGE_USE, 0.5f, 0.9f)
        world.playSound(at, Sound.BLOCK_CAMPFIRE_CRACKLE, 1.0f, 0.9f)
    }

    /** 雪の攻撃が命中した: 炎が一瞬つぶれ、雪と湯気が上がる。 */
    fun onSnowHit() {
        val world = mapStageService.getWorld(sessionProvider().currentStage) ?: return
        if (renderedWorldName != world.name || !fireState.hitBySnow(now())) return
        val frame = currentFrame()
        applyFire(frame, frame.blendTicks)
        val region = baseDefenseService.hearthRegion
        val fp = HearthVisualLayout.computeFootprint(region)
        val at = hearthBase(world, region).add(0.0, 0.5 * fp.heightScale, 0.0)
        world.spawnParticle(Particle.CLOUD, at, 6, fp.innerX * 0.18, 0.2, fp.innerZ * 0.18, 0.03)
        world.spawnParticle(Particle.SNOWFLAKE, at, 10, fp.innerX * 0.2, 0.25, fp.innerZ * 0.2, 0.05)
        world.playSound(at, Sound.BLOCK_FIRE_EXTINGUISH, 0.8f, 0.9f)
    }

    private fun spark(world: World, at: Location, fp: HearthFootprint, speed: Double, wind: Float = 0f) {
        val x = at.x + (Random.nextDouble() - 0.5) * fp.innerX * 0.34
        val z = at.z + (Random.nextDouble() - 0.5) * fp.innerZ * 0.34
        // count=0 では偏差が速度になる。上へ昇りながら消える
        world.spawnParticle(
            Particle.SMALL_FLAME, x, at.y + Random.nextDouble() * 0.3, z, 0,
            (Random.nextDouble() - 0.5) * 0.3 + wind * 3.0, 0.5 + Random.nextDouble() * 0.7, (Random.nextDouble() - 0.5) * 0.3,
            speed * (0.5 + Random.nextDouble() * 0.6)
        )
    }

    fun updateOverheadTextIfDirty() {
        val td = overheadTextRef?.takeIf { it.isValid }
            ?: overheadTextId?.let { Bukkit.getEntity(it) as? TextDisplay }
            ?: return
        overheadTextRef = td
        val (comp, key) = buildOverheadComponent()
        if (key != lastRenderedKey) {
            lastRenderedKey = key
            td.text(comp)
        }
    }

    private fun buildOverheadComponent(): Pair<Component, String> {
        val spec = baseDefenseService.currentLevelSpec
        val hp = baseDefenseService.hearthHp.roundToInt()
        val maxHp = baseDefenseService.hearthMaxHp.roundToInt().coerceAtLeast(1)
        val ratio = (baseDefenseService.hearthHp / baseDefenseService.hearthMaxHp.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
        val spring = sessionProvider().springDisplay
        val danger = !spring && baseDefenseService.hearthHp > 0.0 && ratio < 0.30
        val nextCosts = baseDefenseService.getRequiredCostsForNextLevel()
        val done = baseDefenseService.hearthUpgradeTracker.getDeliveredSnapshot()
        val progressKey = nextCosts.entries.joinToString(",") { (cat, req) -> "${cat.key}:${done[cat] ?: 0}/$req" }
        val key = "${spec.level}|$hp/$maxHp|$danger|$progressKey"

        val titleColor = when (spec.level) {
            4 -> "<gold><bold>"
            3 -> "<yellow><bold>"
            else -> "<gold><bold>"
        }
        val titleClose = "</bold></${titleColor.substringAfter('<').substringBefore('>')}>"
        val dangerBadge = if (danger) mm.deserialize(" <red><bold>[! 危険]</bold></red>") else Component.empty()
        val subLine = when {
            spring -> "<gold>みんなで守り抜いた大囲炉裏</gold>"
            spec.townWideColdImmunity -> "<aqua>【町全域・完全防寒】</aqua> <gray>右クリックで拠点管理</gray>"
            nextCosts.isEmpty() -> "<yellow>右クリックで拠点管理</yellow>"
            else -> {
                val pText = nextCosts.entries.joinToString(" ") { (cat, req) ->
                    "${cat.displayName}${done[cat] ?: 0}/$req"
                }
                "<gray>次Lv.${spec.level + 1}: $pText</gray>"
            }
        }

        val comp = Component.empty()
            .append(UiGlyphs.glyph(UiGlyphs.ICON_FLAME))
            .append(mm.deserialize(" ${titleColor}大囲炉裏 Lv.${spec.level} ${spec.displayName}$titleClose <white>$hp/$maxHp</white>\n"))
            .append(UiGlyphs.barHearth(ratio))
            .append(dangerBadge)
            .append(mm.deserialize("\n$subLine"))
        return comp to key
    }

    /** 火の粉・薄い煙・薪のはぜる音。量は火力に合わせ、間隔は不規則にする。 */
    private fun spawnAmbientEffects(world: World, region: HearthRegion, level: Int, frame: HearthFireFrame) {
        val fp = HearthVisualLayout.computeFootprint(region)
        val c = region.center()
        val base = hearthBase(world, region)
        val from = base.clone().add(0.0, 0.35 * fp.heightScale, 0.0)

        val sparks = frame.sparks * (0.7f + 0.2f * level) * Random.nextFloat() * 2f
        repeat(sparks.toInt() + if (Random.nextFloat() < sparks % 1f) 1 else 0) { spark(world, from, fp, speed = 0.08, wind = frame.wind) }
        if (Random.nextFloat() < frame.smoke * (if (indoor) 0.35f else 1f)) {
            val top = HearthVisualLayout.computeFlamePeakOffset(level, fp.heightScale) * frame.height.coerceIn(0.25f, 1f)
            repeat(if (frame.tier == HearthFireTier.OUT) 2 else 1) {
                world.spawnParticle(
                    Particle.WHITE_SMOKE,
                    c.x + (Random.nextDouble() - 0.5) * 0.4, base.y + top, c.z + (Random.nextDouble() - 0.5) * 0.4,
                    0, 0.25 * frame.sway.coerceAtLeast(0.6f), 1.0, 0.08, 0.045
                )
            }
        }
        if (!fireState.isOut && Random.nextFloat() < 0.08f) {
            world.playSound(base, Sound.BLOCK_CAMPFIRE_CRACKLE, 0.45f, 0.85f + Random.nextFloat() * 0.3f)
        }
        // Lv.4 御神火の金色の暖気の輪
        if (level >= 4 && frame.tier <= HearthFireTier.STEADY) {
            val angle = (tickStep % 16) * (PI / 8.0)
            repeat(4) { i ->
                val a = angle + i * (PI / 2.0)
                world.spawnParticle(
                    Particle.END_ROD,
                    c.x + cos(a) * (fp.outerX * 0.5 + 0.22), base.y + 0.60 * fp.heightScale,
                    c.z + sin(a) * (fp.outerZ * 0.5 + 0.22), 1, 0.0, 0.04, 0.0, 0.008
                )
            }
        }
    }
}
