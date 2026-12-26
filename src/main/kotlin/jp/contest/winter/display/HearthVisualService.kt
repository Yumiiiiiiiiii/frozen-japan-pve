package jp.contest.winter.display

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
import org.bukkit.entity.TextDisplay
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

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
        1 -> 0.90f * heightScale
        2 -> 1.48f * heightScale
        3 -> 2.15f * heightScale
        else -> 2.85f * heightScale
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
 * - Lv.1〜Lv.4 で薪の本数（6→14→24→36本）と `Material.FIRE` 多層ピラミッド炎が劇的に成長
 * - 煙系パーティクルを完全廃止し、頭上 TextDisplay を炎先端のすぐ上に見やすく自動配置
 */
class HearthVisualService(
    private val plugin: JavaPlugin,
    private val sessionProvider: () -> SessionService,
    private val mapStageService: MapStageService,
    private val baseDefenseService: BaseDefenseServiceImpl,
    private val hudService: HudService,
    val templateManager: HearthTemplateManager
) : WinterService {

    private data class AnimatedFlamePart(
        val display: BlockDisplay,
        val baseCenterX: Float,
        val baseCenterY: Float,
        val baseCenterZ: Float,
        val baseScaleXZ: Float,
        val baseScaleY: Float,
        val baseYawRad: Float,
        val phaseOffset: Float
    )

    private val mm = MiniMessage.miniMessage()

    private val decoEntities = mutableListOf<Entity>()
    private val decoEntityIds = mutableListOf<UUID>()
    private val animatedFlames = mutableListOf<AnimatedFlamePart>()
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
        ) { _, _, targetWorld ->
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
        if (baseDefenseService.rollback.pendingRecovery) return
        despawn()
        val region = baseDefenseService.hearthRegion
        val level = baseDefenseService.currentHearthLevel
        val visualCfg = baseDefenseService.hearthUpgradeConfig.visual
        val center = region.center()
        val fp = HearthVisualLayout.computeFootprint(region)

        val appliedTemplate = if (applyTemplate) {
            templateManager.applyTemplateIfPresent(world, region, level)
        } else {
            templateManager.hasTemplate(level)
        }
        val baseY = if (!appliedTemplate) {
            prepareDisplaySpace(world, region, clearBlocks = visualCfg.clearRegionBlocksForDisplay)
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
        val textY = HearthVisualLayout.computeTextDisplayY(baseY, level, visualCfg.textHeightOffset, fp.heightScale)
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
        lastRenderedKey = key

        renderedWorldName = world.name
        renderedLevel = level
        renderedRegion = region
        renderedBaseY = baseY
        renderedTextOffset = visualCfg.textHeightOffset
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
        val emberH = 0.07f * h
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

        // 5. レベルごとに劇的に増える薪の山（6本 → 14本 → 24本 → 36本）
        val fireBaseY = pitFloorH + emberH * 0.85f
        if (PropModels.enabled) {
            val span = (min(innerX, innerZ) * 0.5f).coerceIn(0.8f, 2.2f)
            spawnHearthModel(origin, "hearth_core_$level", Vector3f(0f, pitFloorH, 0f), 0f, Vector3f(span, span * 0.7f, span), sessionId)
        } else {
            spawnLogPile(world, origin, innerX, innerZ, fireBaseY, h, level, sessionId)
        }

        // 6. レベルごとに巨大化する Material.FIRE 多層立体アニメーション炎ピラミッド（煙ゼロ・火傷ゼロ）
        spawnLayeredFire(world, origin, innerX, innerZ, fireBaseY, h, level, sessionId)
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
    ) {
        val turn = Quaternionf().rotateY(Math.toRadians(turnDegrees.toDouble()).toFloat())
        track(PropModels.spawn(origin, name, sessionId, PropModels.transform(offset, turn, scale)) { it.viewRange = 2.0f })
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
            animatedFlames.add(
                AnimatedFlamePart(
                    display = bd,
                    baseCenterX = cx,
                    baseCenterY = centerY,
                    baseCenterZ = cz,
                    baseScaleXZ = scaleXZ,
                    baseScaleY = scaleY,
                    baseYawRad = yaw,
                    phaseOffset = phase
                )
            )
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
        animatedFlames.add(AnimatedFlamePart(bd, 0f, 0.45f * fp.heightScale + fh * 0.5f, 0f, w, fh, (PI / 4.0).toFloat(), 0f))
    }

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

    private fun track(entity: Entity) {
        decoEntities.add(entity)
        decoEntityIds.add(entity.uniqueId)
    }

    private fun tickLoop() {
        tickStep++
        baseDefenseService.updateRepairDepotDisplayIfDirty()
        val session = sessionProvider()
        if (session.phase == GamePhase.CLEAR || session.phase == GamePhase.FAILED) return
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

        animateFlames()
        updateOverheadTextIfDirty()
        spawnAmbientParticles(world, region, level)
    }

    private fun animateFlames() {
        if (animatedFlames.isEmpty()) return
        val t = tickStep * 0.55f
        for (part in animatedFlames) {
            if (!part.display.isValid) continue
            val pulse = 1.0f + sin(t + part.phaseOffset) * 0.14f
            val widthPulse = 1.0f - sin(t + part.phaseOffset) * 0.06f
            val scaleY = part.baseScaleY * pulse
            val scaleXZ = part.baseScaleXZ * widthPulse
            val centerY = part.baseCenterY + (scaleY - part.baseScaleY) * 0.5f
            val yaw = part.baseYawRad + sin(t * 0.65f + part.phaseOffset) * 0.16f
            part.display.interpolationDelay = 0
            part.display.interpolationDuration = 10
            part.display.transformation = HearthVisualLayout.centeredTransform(
                center = Vector3f(part.baseCenterX, centerY, part.baseCenterZ),
                scale = Vector3f(scaleXZ, scaleY, scaleXZ),
                rotation = Quaternionf().rotateY(yaw)
            )
        }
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
        val danger = baseDefenseService.hearthHp > 0.0 && ratio < 0.30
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

    /**
     * 煙系パーティクルを一切出さず、レベル別の炎・火の粉・黄金の暖気粒子で迫力を出す。
     */
    private fun spawnAmbientParticles(world: World, region: HearthRegion, level: Int) {
        val c = region.center()
        val fp = HearthVisualLayout.computeFootprint(region)
        val baseLoc = Location(world, c.x, renderedBaseY + 0.55 * fp.heightScale, c.z)
        if (world.players.none { it.location.distanceSquared(baseLoc) <= 72.0 * 72.0 }) return

        val sx = fp.innerX * 0.24
        val sz = fp.innerZ * 0.24
        when (level) {
            1 -> {
                world.spawnParticle(Particle.SMALL_FLAME, baseLoc, 3, sx * 0.6, 0.22 * fp.heightScale, sz * 0.6, 0.01)
            }
            2 -> {
                world.spawnParticle(Particle.FLAME, baseLoc, 5, sx * 0.8, 0.35 * fp.heightScale, sz * 0.8, 0.015)
                if (tickStep % 2L == 0L) {
                    world.spawnParticle(Particle.LAVA, baseLoc, 1, sx * 0.6, 0.25 * fp.heightScale, sz * 0.6, 0.01)
                }
            }
            3 -> {
                world.spawnParticle(Particle.FLAME, baseLoc, 10, sx, 0.55 * fp.heightScale, sz, 0.025)
                world.spawnParticle(Particle.LAVA, baseLoc, 2, sx * 0.8, 0.35 * fp.heightScale, sz * 0.8, 0.02)
                if (tickStep % 2L == 0L) {
                    world.spawnParticle(Particle.END_ROD, baseLoc.clone().add(0.0, 0.35 * fp.heightScale, 0.0), 1, sx * 1.1, 0.25, sz * 1.1, 0.01)
                }
            }
            else -> {
                // Lv.4 御神火: 豪快な炎・火の粉＋蒼炎アクセント＋外周リング（TextDisplay より下に収める）
                world.spawnParticle(Particle.FLAME, baseLoc.clone().add(0.0, 0.25 * fp.heightScale, 0.0), 14, sx * 1.05, 0.72 * fp.heightScale, sz * 1.05, 0.03)
                world.spawnParticle(Particle.SOUL_FIRE_FLAME, baseLoc.clone().add(0.0, 0.30 * fp.heightScale, 0.0), 5, sx * 0.55, 0.55 * fp.heightScale, sz * 0.55, 0.02)
                world.spawnParticle(Particle.LAVA, baseLoc, 3, sx * 0.9, 0.45 * fp.heightScale, sz * 0.9, 0.025)
                val ringRX = fp.outerX * 0.50 + 0.22
                val ringRZ = fp.outerZ * 0.50 + 0.22
                val angleOffset = (tickStep % 16) * (PI / 8.0)
                repeat(4) { i ->
                    val a = angleOffset + i * (PI / 2.0)
                    val px = c.x + cos(a) * ringRX
                    val pz = c.z + sin(a) * ringRZ
                    world.spawnParticle(Particle.END_ROD, px, renderedBaseY + 0.60 * fp.heightScale, pz, 1, 0.0, 0.04, 0.0, 0.008)
                }
            }
        }
    }
}
