package jp.contest.winter.world

import jp.contest.winter.core.SessionStatsTracker

import jp.contest.winter.api.BaseDefenseService
import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SkillService
import jp.contest.winter.api.StationType
import jp.contest.winter.api.TimePreset
import jp.contest.winter.display.bettermodel.ModelBridge
import jp.contest.winter.display.bettermodel.ModelConfig
import jp.contest.winter.display.bettermodel.NoOpModelBridge
import jp.contest.winter.ui.hud.UiGlyphs
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.block.data.Bisected
import org.bukkit.block.data.type.Bed
import org.bukkit.block.data.type.Door
import org.bukkit.block.data.type.Lantern
import jp.contest.winter.combat.EnemyBlockBreakRules
import org.bukkit.entity.Display
import org.bukkit.entity.Interaction
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID

/**
 * 大囲炉裏HP管理・破壊可能ブロック4ワールド同期・修復資材納品＆自動修復サービス。
 */
class BaseDefenseServiceImpl(
    private val plugin: JavaPlugin,
    private val configProvider: () -> GameConfig,
    private val mapStageService: MapStageService,
    private val skillService: SkillService
) : BaseDefenseService, Listener {

    internal val rollback = WorldBlockRollbackService(
        BlockRollbackJournal(plugin.dataFolder.toPath().resolve("block-rollback.wal")) { error ->
            plugin.logger.log(java.util.logging.Level.SEVERE, "ブロック復元記録の書き込みに失敗しました", error)
        },
        storage = PaperBlockStorage(plugin)
    )
    private val config: GameConfig get() = configProvider()

    private val mm = MiniMessage.miniMessage()
    internal var stats: SessionStatsTracker? = null

    var hearthUpgradeConfig: HearthUpgradeConfig = HearthUpgradeConfig.default()
        private set
    val hearthUpgradeTracker: HearthUpgradeTracker = HearthUpgradeTracker(maxLevel = 4)
    var presetProvider: () -> TimePreset = { config.presets.defaultPreset }
    var participantCountProvider: () -> Int = { Bukkit.getOnlinePlayers().size.coerceAtLeast(1) }
    var hearthRegionProvider: () -> HearthRegion = { HearthRegion.defaultFromCenter(config.mapAnchors.hearth) }

    val currentHearthLevel: Int
        get() = hearthUpgradeTracker.currentLevel

    val currentLevelSpec: HearthLevelSpec
        get() = hearthUpgradeConfig.levelSpec(hearthUpgradeTracker.currentLevel)

    val hearthRegion: HearthRegion
        get() = hearthRegionProvider()

    private val defaultMaxHp: Double
        get() = hearthUpgradeConfig.levelSpec(1).maxHp

    private val hearthModel = HearthModel(hearthUpgradeConfig.levelSpec(1).maxHp)
    private val repairQueue = RepairQueueModel<String>()

    private lateinit var destructiblesConfig: DestructiblesConfig
    private var autoRepairTask: BukkitTask? = null
    private var repairDepotEntityId: UUID? = null
    private var repairDepotTextId: UUID? = null
    private var repairDepotTextRef: TextDisplay? = null
    private var lastRepairDepotKey: String = ""
    private var activeSessionId: String = "lobby"
    private var activeWorldProvider: () -> World? = { mapStageService.getWorld(SeasonStage.SHIWASU) }
    private var lastHearthDamagedMillis: Long = 0L

    var onHearthDefeated: (() -> Unit)? = null
    internal var onStructureBroken: ((category: BaseStructureCategory, brokenCount: Int) -> Unit)? = null
    /** 薪(備長炭を含む)が受け取られた。見た目の演出用。 */
    var onHearthFuelAdded: (() -> Unit)? = null
    /** 大囲炉裏がダメージを受けた。見た目の演出用。 */
    var onHearthDamaged: ((cause: String?) -> Unit)? = null
    var onHearthDanger: ((hp: Double, maxHp: Double) -> Unit)? = null
    var onHearthLevelUp: ((newLevel: Int, spec: HearthLevelSpec, isDebug: Boolean) -> Unit)? = null
    var onHearthUpgradesReloaded: (() -> Unit)? = null
    var modelBridge: ModelBridge = NoOpModelBridge
    var modelConfig: ModelConfig = ModelConfig.EMPTY

    val hearthUpgradeLevel: Int
        get() = hearthUpgradeTracker.currentLevel

    val hearthRadiusBonus: Double
        get() = currentLevelSpec.heatRadiusBonus

    private var hearthDangerAlertSent: Boolean = false
    private var lastBarricadeToastMillis: Long = 0L

    override val hearthHp: Double
        get() = hearthModel.hp

    override val hearthMaxHp: Double
        get() = hearthModel.maxHp

    override val hearthFuelSeconds: Int
        get() = hearthModel.fuelSeconds

    override val repairMaterialPool: Int
        get() = repairQueue.repairMaterialPool

    override fun onEnable() {
        reloadDestructibles()
        reloadHearthUpgrades(notify = false)
        hearthModel.reset(currentLevelSpec.maxHp)
    }

    fun reloadHearthUpgrades(notify: Boolean = true): HearthUpgradeConfig {
        hearthUpgradeConfig = HearthUpgradeConfig.load(plugin)
        val spec = currentLevelSpec
        hearthModel.updateMaxHp(spec.maxHp, healBonus = 0.0)
        if (autoRepairTask != null) {
            startAutoRepairTask()
        }
        if (hearthMaxHp > 0.0 && hearthHp / hearthMaxHp >= 0.40) {
            hearthDangerAlertSent = false
        }
        if (notify) {
            onHearthUpgradesReloaded?.invoke()
        }
        return hearthUpgradeConfig
    }

    internal var isSpringDisplay: () -> Boolean = { false }
    internal var destructiblesProvider: (() -> DestructiblesConfig)? = null

    fun reloadDestructibles() {
        destructiblesConfig = destructiblesProvider?.invoke() ?: DestructiblesConfig.load(plugin, config.mapAnchors.barricadeRegions)
        repairQueue.materialCostPerBlock = destructiblesConfig.materialCostPerBlock
    }

    override fun onDisable() {
        stopAutoRepairTask()
        despawnRepairDepot()
        restoreAllDestructiblesAcrossWorlds()
    }

    fun bindSessionContext(sessionId: String, worldProvider: () -> World?) {
        activeSessionId = sessionId
        activeWorldProvider = worldProvider
    }

    fun startAutoRepairTask() {
        stopAutoRepairTask()
        val baseInterval = if (::destructiblesConfig.isInitialized) destructiblesConfig.repairIntervalTicks else 35L
        val mult = currentLevelSpec.autoRepairSpeedMultiplier.coerceAtLeast(0.1)
        val interval = (baseInterval / mult).toLong().coerceAtLeast(10L)
        autoRepairTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { tryAutoRepairTick() },
            interval,
            interval
        )
    }

    fun stopAutoRepairTask() {
        autoRepairTask?.cancel()
        autoRepairTask = null
    }

    internal var isSessionPaused: () -> Boolean = { false }

    override fun damageHearth(amount: Double, cause: String?) {
        if (isSessionPaused()) return
        if (amount > 0.0) {
            lastHearthDamagedMillis = System.currentTimeMillis()
        }
        hearthModel.damage(amount) {
            onHearthDefeated?.invoke()
        }
        checkHearthDangerAlert()
        if (amount > 0.0) onHearthDamaged?.invoke(cause)
    }

    fun tickHearthPassiveRegen(intervalSeconds: Double = 0.5, nowMillis: Long = System.currentTimeMillis()) {
        if (isSessionPaused()) return
        val spec = currentLevelSpec
        if (spec.passiveRegenPerSec <= 0.0 || hearthHp <= 0.0 || hearthHp >= hearthMaxHp) return
        val delayMillis = spec.passiveRegenCombatDelaySec.coerceAtLeast(0) * 1000L
        if (nowMillis - lastHearthDamagedMillis < delayMillis) return
        healHearth(spec.passiveRegenPerSec * intervalSeconds.coerceAtLeast(0.0))
    }

    fun setHearthHp(value: Double) {
        hearthModel.setHp(value) {
            onHearthDefeated?.invoke()
        }
        checkHearthDangerAlert()
    }

    override fun healHearth(amount: Double) {
        hearthModel.heal(amount)
        if (hearthMaxHp > 0.0 && hearthHp / hearthMaxHp >= 0.40) {
            hearthDangerAlertSent = false
        }
    }

    fun getRequiredCostsForNextLevel(): Map<HearthCostCategory, Int> =
        hearthUpgradeConfig.computeScaledCostsForNextLevel(
            currentLevel = currentHearthLevel,
            preset = presetProvider(),
            playerCount = participantCountProvider()
        )

    fun deliverUpgradeMaterial(category: HearthCostCategory, availableAmount: Int): DeliveryOutcome {
        val required = getRequiredCostsForNextLevel()
        val outcome = hearthUpgradeTracker.tryDeliver(category, availableAmount, required)
        if (outcome is DeliveryOutcome.LeveledUp) {
            applyLevelSpecAfterChange(outcome.newLevel, heal = true, isDebug = false)
        }
        if (category == HearthCostCategory.FIREWOOD &&
            (outcome is DeliveryOutcome.LeveledUp || outcome is DeliveryOutcome.Delivered)
        ) onHearthFuelAdded?.invoke()
        return outcome
    }

    internal fun reconcileUpgradeCosts() {
        val newLevel = hearthUpgradeTracker.completeIfSatisfied(getRequiredCostsForNextLevel()) ?: return
        applyLevelSpecAfterChange(newLevel, heal = true, isDebug = false)
    }

    internal fun deliverBinchotan(player: Player, available: Int): BinchotanDelivery {
        val category = HearthCostCategory.FIREWOOD
        val needed = hearthUpgradeTracker.remainingFor(category, getRequiredCostsForNextLevel())
        val result = HearthCaveSupplies.deliverBinchotan(
            available, needed, hearthMaxHp - hearthHp, { deliverUpgradeMaterial(category, it) }, ::healHearth
        )
        if (result.consumed > 0) {
            playCaveSupplyEffect(player.world, steam = false)
            // 強化に使わず回復だけでくべた場合も炎は大きくなる
            if (result.firewood == 0) onHearthFuelAdded?.invoke()
        }
        return result
    }

    internal fun infuseYunohana(world: World, participants: Set<UUID>, warm: (UUID, Double) -> Unit) {
        HearthCaveSupplies.infuseYunohana(::healHearth) { amount ->
            for (player in world.players) {
                if (player.uniqueId in participants && !player.isDead &&
                    hearthRegion.distanceToSurface(player.location) <= HearthCaveSupplies.YUNOHANA_RADIUS) {
                    warm(player.uniqueId, amount)
                }
            }
        }
        playCaveSupplyEffect(world, steam = true)
    }

    private fun playCaveSupplyEffect(world: World, steam: Boolean) {
        val center = hearthRegion.center().toLocation(world)
        val particle = if (steam) Particle.CAMPFIRE_COSY_SMOKE else Particle.FLAME
        world.spawnParticle(particle, center, 12, 0.65, 0.5, 0.65, 0.012)
        world.playSound(center, Sound.BLOCK_CAMPFIRE_CRACKLE, 0.9f, if (steam) 1.2f else 0.9f)
    }

    fun setHearthLevelDebug(level: Int): HearthLevelSpec {
        hearthUpgradeTracker.setLevel(level)
        return applyLevelSpecAfterChange(hearthUpgradeTracker.currentLevel, heal = true, isDebug = true)
    }

    private fun applyLevelSpecAfterChange(level: Int, heal: Boolean, isDebug: Boolean): HearthLevelSpec {
        val spec = hearthUpgradeConfig.levelSpec(level)
        hearthModel.updateMaxHp(spec.maxHp, healBonus = if (heal) spec.healOnUpgrade else 0.0)
        if (autoRepairTask != null) {
            startAutoRepairTask()
        }
        if (hearthMaxHp > 0.0 && hearthHp / hearthMaxHp >= 0.40) {
            hearthDangerAlertSent = false
        }
        onHearthLevelUp?.invoke(spec.level, spec, isDebug)
        return spec
    }

    fun upgradeHearth(bonusMaxHp: Double = 30.0, bonusRadius: Double = 2.0): Int {
        if (currentHearthLevel < hearthUpgradeConfig.maxLevel) {
            hearthUpgradeTracker.setLevel(currentHearthLevel + 1)
            applyLevelSpecAfterChange(hearthUpgradeTracker.currentLevel, heal = true, isDebug = false)
        }
        return currentHearthLevel
    }

    private fun checkHearthDangerAlert() {
        val ratio = if (hearthMaxHp > 0.0) hearthHp / hearthMaxHp else 0.0
        if (hearthHp > 0.0 && ratio < 0.30) {
            if (!hearthDangerAlertSent) {
                hearthDangerAlertSent = true
                onHearthDanger?.invoke(hearthHp, hearthMaxHp)
            }
        } else if (ratio >= 0.40) {
            hearthDangerAlertSent = false
        }
    }

    override fun addHearthFuel(seconds: Int): Int = hearthModel.addFuel(seconds)

    override fun registerDestructibleBlock(pos: BlockPos, originalBlockData: String) {
        repairQueue.register(pos, originalBlockData)
    }

    override fun isDestructibleBlock(pos: BlockPos): Boolean = repairQueue.isRegistered(pos)

    fun registeredBlockCount(): Int = repairQueue.registeredCount

    /**
     * ベースワールドの destructibles.yml 対象領域をスキャンし、ホワイトリストに一致するブロックを記録する。
     */
    fun scanDestructiblesFromWorld(world: World): Int {
        reloadDestructibles()
        repairQueue.clearRegistrations()
        var count = 0
        for (region in destructiblesConfig.regions) {
            for (x in region.minX..region.maxX) {
                for (y in region.minY..region.maxY) {
                    for (z in region.minZ..region.maxZ) {
                        val block = world.getBlockAt(x, y, z)
                        if (destructiblesConfig.isAllowedMaterial(block.type)) {
                            repairQueue.register(BlockPos(x, y, z), block.blockData.asString)
                            count++
                        }
                    }
                }
            }
        }
        return count
    }

    fun breakBlock(pos: BlockPos): Boolean {
        val originalDataString = repairQueue.breakBlock(pos) ?: return false
        val world = activeWorldProvider() ?: return true
        val block = world.getBlockAt(pos.x, pos.y, pos.z)
        val particleData = runCatching { Bukkit.createBlockData(originalDataString) }.getOrElse { block.blockData }
        rollback.recordBeforeChange(block)
        block.setType(Material.AIR, false)
        clearDependentAttachments(world, pos, trackInRepairQueue = true, silentEffect = false)
        val center = pos.toLocation(world).add(0.5, 0.5, 0.5)
        world.spawnParticle(Particle.BLOCK, center, 14, 0.25, 0.25, 0.25, 0.05, particleData)
        world.playSound(center, Sound.BLOCK_WOOD_BREAK, 1.0f, 0.9f)
        notifyStructureBroken(particleData.material)
        return true
    }

    /**
     * 敵による動的ブロック破壊（`destructibles.yml` 未登録ブロックも対象）。
     * 必ず [WorldBlockRollbackService.recordBeforeChange] を呼んでから `Material.AIR` へ置換する。
     */
    fun breakBlockDynamic(
        world: World,
        pos: BlockPos,
        trackInRepairQueue: Boolean,
        silentEffect: Boolean = false,
        reserveBlocks: (Int) -> Boolean = { true }
    ): Boolean {
        val block = world.getBlockAt(pos.x, pos.y, pos.z)
        if (block.type.isAir) return false
        val originalData = block.blockData
        // ドア・ベッドの相方と付着物を含めて、変更前に必要な予算を確保する。
        val other = when (originalData) {
            is Bed -> {
                val face = if (originalData.part == Bed.Part.FOOT) originalData.facing else originalData.facing.oppositeFace
                block.getRelative(face).takeIf { it.type == block.type }
            }
            is Door -> {
                val face = if (originalData.half == Bisected.Half.TOP) BlockFace.DOWN else BlockFace.UP
                block.getRelative(face).takeIf {
                    it.type == block.type && (it.blockData as? Door)?.half != originalData.half
                }
            }
            else -> null
        }
        val attachments = dependentAttachments(world, pos)
        val affected = listOfNotNull(other, block) + attachments
        if (!reserveBlocks(affected.size)) return false
        affected.forEach(rollback::recordBeforeChange)
        for (removed in affected) {
            if (!silentEffect && removed in attachments && removed.type == Material.SNOW) playRemovedSnowEffect(removed)
            removeRecordedBlock(removed, trackInRepairQueue)
        }

        if (!silentEffect) {
            val center = pos.toLocation(world).add(0.5, 0.5, 0.5)
            world.spawnParticle(Particle.BLOCK, center, 14, 0.28, 0.28, 0.28, 0.06, originalData)
            world.playSound(center, originalData.soundGroup.breakSound, 1.0f, 0.9f)
        }

        if (trackInRepairQueue) notifyStructureBroken(originalData.material)
        return true
    }

    private fun notifyStructureBroken(material: Material) {
        val now = System.currentTimeMillis()
        if (now - lastBarricadeToastMillis < 5_000L) return
        lastBarricadeToastMillis = now
        onStructureBroken?.invoke(BaseStructureCategory.classify(material), repairQueue.brokenCount)
    }

    /**
     * 本体ブロック破壊時に直上（積雪レイヤー・草花・カーペット等）や直下（吊りランタン・つらら等）が
     * 宙に浮いたまま残らないよう、`rollback.recordBeforeChange` で記録してから同時に `AIR` 化する。
     */
    private fun clearDependentAttachments(
        world: World,
        pos: BlockPos,
        trackInRepairQueue: Boolean,
        silentEffect: Boolean
    ) {
        for (block in dependentAttachments(world, pos)) {
            rollback.recordBeforeChange(block)
            if (!silentEffect && block.type == Material.SNOW) playRemovedSnowEffect(block)
            removeRecordedBlock(block, trackInRepairQueue)
        }
    }

    private fun dependentAttachments(world: World, pos: BlockPos): List<Block> = buildList {
        val region = hearthRegion
        for (cy in (pos.y + 1)..(pos.y + 3)) {
            if (cy >= world.maxHeight || region.containsBlock(pos.x, cy, pos.z)) break
            val above = world.getBlockAt(pos.x, cy, pos.z)
            if (!EnemyBlockBreakRules.isDependentSurfaceCover(above.type)) break
            add(above)
        }
        val belowY = pos.y - 1
        if (belowY >= world.minHeight && !region.containsBlock(pos.x, belowY, pos.z)) {
            val below = world.getBlockAt(pos.x, belowY, pos.z)
            val isHangingLantern = (below.blockData as? Lantern)?.isHanging == true
            if (EnemyBlockBreakRules.isHangingUnderCover(below.type, isHangingLantern)) add(below)
        }
    }

    private fun playRemovedSnowEffect(block: Block) {
        val fx = block.location.add(0.5, 0.25, 0.5)
        block.world.spawnParticle(Particle.SNOWFLAKE, fx, 4, 0.25, 0.12, 0.25, 0.03)
    }

    private fun removeRecordedBlock(block: Block, trackInRepairQueue: Boolean) {
        if (trackInRepairQueue) {
            val pos = BlockPos(block.x, block.y, block.z)
            if (!repairQueue.isRegistered(pos)) repairQueue.register(pos, block.blockData.asString)
            repairQueue.breakBlock(pos)
        }
        block.setType(Material.AIR, false)
    }

    override fun markBlockBroken(pos: BlockPos): Boolean = breakBlock(pos)

    fun breakRandomBlocks(count: Int): Int {
        if (count <= 0) return 0
        val candidates = repairQueue.getIntactBlocks().shuffled().take(count)
        var broken = 0
        for (pos in candidates) {
            if (breakBlock(pos)) broken++
        }
        return broken
    }

    override fun getBrokenBlocks(): Set<BlockPos> = repairQueue.getBrokenBlocks()

    internal fun moveRegistrations(delta: StagePlacement) = repairQueue.move(delta)

    fun syncBrokenBlocksToActiveWorld(targetWorld: World, delta: StagePlacement = StagePlacement(targetWorld.name)) {
        for (original in repairQueue.getBrokenBlocks()) {
            val pos = delta.shift(original)
            val block = targetWorld.getBlockAt(pos.x, pos.y, pos.z)
            if (!block.type.isAir) {
                rollback.beforeReplace(block)
                block.setType(Material.AIR, false)
                clearDependentAttachments(targetWorld, pos, trackInRepairQueue = false, silentEffect = true)
            }
        }
    }

    override fun syncBrokenBlocksToWorld(stage: SeasonStage) {
        val world = mapStageService.getWorld(stage) ?: return
        syncBrokenBlocksToActiveWorld(world, deltaTo(stage))
    }

    fun addRepairMaterial(amount: Int, contributor: UUID? = null): Int {
        val total = repairQueue.addMaterial(amount)
        stats?.deposit(amount, contributor)
        return total
    }

    override fun depositRepairMaterials(amount: Int): Int = addRepairMaterial(amount)

    override fun tryAutoRepairTick(): Int {
        val repaired = repairQueue.tryRepairOne() ?: return 0
        val (pos, dataString) = repaired
        val world = activeWorldProvider()
        if (world != null) {
            val blockData = runCatching { Bukkit.createBlockData(dataString) }.getOrNull()
            if (blockData != null) {
                val block = world.getBlockAt(pos.x, pos.y, pos.z)
                rollback.beforeReplace(block)
                block.setBlockData(blockData, false)
                stats?.autoRepair()
                val center = pos.toLocation(world).add(0.5, 0.5, 0.5)
                world.spawnParticle(Particle.BLOCK, center, 12, 0.25, 0.25, 0.25, 0.04, blockData)
                world.playSound(center, Sound.BLOCK_WOOD_PLACE, 0.9f, 1.0f)
                world.playSound(center, Sound.BLOCK_ANVIL_USE, 0.4f, 1.35f)
            }
        }
        return 1
    }

    fun spawnRepairDepotInteraction(world: World) {
        despawnRepairDepot()
        val loc = config.mapAnchors.repairDepot.toLocation(world)
        loc.chunk.load(true)
        val interaction = world.spawn(loc, Interaction::class.java) { entity ->
            entity.interactionWidth = 1.4f
            entity.interactionHeight = 1.5f
            entity.isResponsive = true
            entity.isPersistent = false
            entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, activeSessionId)
            entity.persistentDataContainer.set(
                PdcKeys.STATION_TYPE,
                PersistentDataType.STRING,
                StationType.REPAIR_DEPOT.name
            )
            entity.persistentDataContainer.set(PdcKeys.STATION_ID, PersistentDataType.STRING, "repair_depot")
        }
        repairDepotEntityId = interaction.uniqueId

        repairQueue.consumeDisplayDirty()
        val (comp, key) = buildRepairDepotComponent()
        val textDisplay = world.spawn(loc.clone().add(0.0, 1.95, 0.0), TextDisplay::class.java) { td ->
            td.text(comp)
            td.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            td.billboard = Display.Billboard.VERTICAL
            td.viewRange = 1.25f
            td.isShadowed = true
            td.isPersistent = false
            td.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, activeSessionId)
        }
        repairDepotTextId = textDisplay.uniqueId
        repairDepotTextRef = textDisplay
        lastRepairDepotKey = key

        val depotProp = modelConfig.resolveBoundProp("repair_depot")
        if (depotProp != null && modelBridge.isModelLoaded(depotProp.modelId)) {
            modelBridge.spawnPropModel("station:repair_depot", loc, depotProp.modelId, loc.yaw)
        }
    }

    fun updateRepairDepotDisplayIfDirty() {
        val td = repairDepotTextRef?.takeIf { it.isValid }
            ?: repairDepotTextId?.let { Bukkit.getEntity(it) as? TextDisplay }
            ?: return
        repairDepotTextRef = td
        if (!repairQueue.consumeDisplayDirty()) return
        val (comp, key) = buildRepairDepotComponent()
        if (key != lastRepairDepotKey) {
            lastRepairDepotKey = key
            td.text(comp)
        }
    }

    private fun buildRepairDepotComponent(): Pair<Component, String> {
        if (isSpringDisplay()) return mm.deserialize("<yellow><bold>【修復資材置き場】</bold></yellow>") to "spring"
        val pool = repairQueue.repairMaterialPool
        val broken = repairQueue.brokenCount
        val key = "$pool|$broken"
        val brokenColor = if (broken > 0) "<red>$broken</red>" else "<gray>0</gray>"
        val comp = Component.empty()
            .append(UiGlyphs.glyph(UiGlyphs.ICON_SHIELD))
            .append(mm.deserialize(" <yellow><bold>【修復資材置き場】</bold></yellow>\n"))
            .append(mm.deserialize("<white>資材: <green>$pool</green> / 破損柵: $brokenColor</white>\n"))
            .append(mm.deserialize("<gray>木材・スクラップ右クリックで納品</gray>"))
        return comp to key
    }

    fun despawnRepairDepot() {
        modelBridge.removePropModel("station:repair_depot")
        repairDepotEntityId?.let { Bukkit.getEntity(it)?.remove() }
        repairDepotEntityId = null
        repairDepotTextRef?.remove()
        repairDepotTextId?.let { Bukkit.getEntity(it)?.remove() }
        repairDepotTextRef = null
        repairDepotTextId = null
        lastRepairDepotKey = ""
    }

    @EventHandler
    fun onRepairDepotInteract(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val entity = event.rightClicked
        if (entity !is Interaction) return
        val stationType = entity.persistentDataContainer.get(PdcKeys.STATION_TYPE, PersistentDataType.STRING)
        if (stationType != StationType.REPAIR_DEPOT.name) return
        if (isSpringDisplay() || !rollback.active || rollback.isRecovering) {
            event.isCancelled = true
            return
        }

        val player = event.player
        val item = player.inventory.itemInMainHand
        if (item.type.isAir) {
            player.sendActionBar(mm.deserialize("<yellow>木材・スクラップを持って右クリックで納品できます</yellow>"))
            return
        }

        val unitPoints = resolveRepairPoints(item.type, skillService.identifyItem(item))
        if (unitPoints <= 0) {
            player.sendActionBar(mm.deserialize("<gray>このアイテムは修復資材として納品できません</gray>"))
            return
        }

        val consumeCount = if (player.isSneaking) item.amount else 1
        val addedPoints = unitPoints * consumeCount
        if (item.amount <= consumeCount) {
            player.inventory.setItemInMainHand(null)
        } else {
            item.amount -= consumeCount
        }

        val totalPool = addRepairMaterial(addedPoints, player.uniqueId)
        player.playSound(entity.location, Sound.BLOCK_WOOD_PLACE, 0.9f, 1.15f)
        player.sendActionBar(
            mm.deserialize("<green>修復資材 +$addedPoints</green> <gray>(合計: <white>$totalPool</white>)</gray>")
        )
    }

    private fun resolveRepairPoints(material: Material, customItemId: ItemId?): Int {
        when (customItemId) {
            ItemId.REPAIR_KIT -> return 5
            ItemId.FIREWOOD, ItemId.SCRAP -> return 2
            else -> Unit
        }
        return if (::destructiblesConfig.isInitialized) {
            destructiblesConfig.repairItems[material] ?: 0
        } else {
            0
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onDestructibleBlockBreak(event: BlockBreakEvent) {
        val pos = BlockPos.from(event.block.location)
        if (!repairQueue.isRegistered(pos)) return
        repairQueue.breakBlock(pos)
    }

    private fun deltaTo(stage: SeasonStage) = mapStageService.stageDelta(
        (mapStageService as? MapStageServiceImpl)?.activeStage ?: SeasonStage.SHIWASU, stage
    )

    fun restoreAllDestructiblesAcrossWorlds(): Int {
        // 試合中は各ワールドの実際の初期状態を共通ロールバックで復元する。
        if (rollback.active || rollback.pendingRecovery) {
            repairQueue.collectBrokenAndReset()
            repairQueue.clearRegistrations()
            return 0
        }
        val toRestore = repairQueue.collectAllOriginalAndReset()
        if (toRestore.isEmpty()) return 0
        val targets = SeasonStage.entries.mapNotNull { stage ->
            mapStageService.getWorld(stage)?.let { it to deltaTo(stage) }
        }.distinct()
        var restoredCount = 0
        for ((world, delta) in targets) {
            for ((original, dataString) in toRestore) {
                val pos = delta.shift(original)
                val block = world.getBlockAt(pos.x, pos.y, pos.z)
                if (block.blockData.asString == dataString) continue
                val data = runCatching { Bukkit.createBlockData(dataString) }.getOrNull() ?: continue
                block.setBlockData(data, false)
                restoredCount++
            }
        }
        return restoredCount
    }

    fun reset() {
        stopAutoRepairTask()
        despawnRepairDepot()
        restoreAllDestructiblesAcrossWorlds()
        hearthDangerAlertSent = false
        lastBarricadeToastMillis = 0L
        lastHearthDamagedMillis = 0L
        hearthUpgradeTracker.reset()
        hearthModel.reset(defaultMaxHp)
    }

    override fun resetForNewSession(maxHp: Double) {
        restoreAllDestructiblesAcrossWorlds()
        hearthDangerAlertSent = false
        lastBarricadeToastMillis = 0L
        lastHearthDamagedMillis = 0L
        hearthUpgradeTracker.reset()
        val initialMaxHp = hearthUpgradeConfig.levelSpec(1).maxHp.coerceAtLeast(1.0)
        hearthModel.reset(initialMaxHp)
    }
}
