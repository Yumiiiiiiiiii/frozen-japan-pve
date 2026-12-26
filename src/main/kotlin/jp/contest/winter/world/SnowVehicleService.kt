package jp.contest.winter.world

import jp.contest.winter.core.springDisplay
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.EnemyType
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.HudService
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.SkillId
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.WinterService
import jp.contest.winter.display.VehiclePdcKeys
import jp.contest.winter.display.VehicleView
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.temp.TemperatureServiceImpl
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.entity.Display
import org.bukkit.entity.Interaction
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDismountEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * 雪上軽トラ／除雪バギーの統括サービス。
 * - 二人乗り（運転席＋助手席）の搭乗・独立降車・運転権限分離に対応
 * - 全車両の物理演算・旋回・段差乗り越え・薄い雪（Material.SNOW）除雪・バンパー接触を単一の 2tick 共有タスクで駆動
 * - 荷台はユーザー明示仕様の標準インベントリ（27スロット「軽トラの荷台」）を保持
 * - 4ワールド遷移時は preTeleportHook / blackoutHook で車両状態・荷台中身・乗員2名を安全に引き継ぐ
 */
class SnowVehicleService(
    private val plugin: JavaPlugin,
    private val configProvider: () -> GameConfig,
    private val garageAnchorProvider: () -> AnchorPoint?,
    private val sessionProvider: () -> SessionService,
    private val mapStageService: MapStageServiceImpl,
    private val baseDefenseService: BaseDefenseServiceImpl,
    private val temperatureService: TemperatureService,
    private val skillService: SkillServiceImpl,
    private val hudService: HudService,
    private val onBumperHit: (LivingEntity, Location, Player?) -> Unit
) : WinterService, Listener {

    private data class PendingRemount(
        val driverId: UUID?,
        val passengerId: UUID?
    )

    private val mm = MiniMessage.miniMessage()
    private val states = linkedMapOf<String, VehicleState>()
    private val views = linkedMapOf<String, VehicleView>()
    private val pendingRemounts = linkedMapOf<String, PendingRemount>()

    private var driveTask: BukkitTask? = null
    private var vehicleCounter: Int = 0
    private var fxTickCounter: Long = 0L
    private var transitionInProgress: Boolean = false

    private var garageInteractionId: UUID? = null
    private var garageLabelId: UUID? = null
    private var garageLabelRef: TextDisplay? = null

    var chunkTickets: ChunkTicketRegistry? = null
    var downedService: jp.contest.winter.temp.PlayerDownedService? = null

    override fun onEnable() {
        mapStageService.registerPreTeleportHook("winter_vehicle_pre_tp") {
            handlePreTeleport()
        }
        mapStageService.registerBlackoutHook(
            id = "winter_vehicle_sync",
            priority = 60
        ) { from, to, targetWorld ->
            if (to == jp.contest.winter.api.SeasonStage.RISSHUN) clearAll()
            else handleWorldBlackout(targetWorld, mapStageService.mapper.delta(from, to))
        }
        startScheduler()
    }

    override fun onDisable() {
        stopScheduler()
        mapStageService.unregisterPreTeleportHook("winter_vehicle_pre_tp")
        mapStageService.unregisterBlackoutHook("winter_vehicle_sync")
        despawnGarageStation()
        clearAll()
    }

    private fun startScheduler() {
        stopScheduler()
        driveTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { tickVehicles() },
            2L,
            2L
        )
    }

    private fun stopScheduler() {
        driveTask?.cancel()
        driveTask = null
    }

    // ---- 公開状態取得API ----

    fun getVehicleState(vehicleId: String): VehicleState? = states[vehicleId]

    fun getAllStates(): List<VehicleState> = states.values.toList()

    fun getActiveVehicleCount(): Int = states.size

    fun findVehicleDrivenBy(playerId: UUID): VehicleState? =
        states.values.firstOrNull { it.driverId == playerId }

    fun findVehicleWithOccupant(playerId: UUID): VehicleState? =
        states.values.firstOrNull { it.driverId == playerId || it.passengerId == playerId }

    fun getWarmthBonusForPlayer(playerId: UUID): Double {
        if (findVehicleWithOccupant(playerId) == null) return 0.0
        if (temperatureService.isFrozen(playerId)) return 0.0
        return VehicleBalance.CABIN_WARMTH_BONUS_C
    }

    fun resolveGarageSpawnAnchor(): AnchorPoint {
        garageAnchorProvider()?.let { return it }
        val baseSpawn = configProvider().mapAnchors.playerSpawns.firstOrNull()
            ?: configProvider().mapAnchors.hearth
        return baseSpawn.copy(x = baseSpawn.x + 3.5, z = baseSpawn.z + 2.5)
    }

    // ---- 車庫ステーション（garageAnchor 設定時に表示） ----

    fun spawnGarageStation(world: World, sessionId: String) {
        despawnGarageStation()
        val anchor = garageAnchorProvider() ?: return
        val loc = anchor.toLocation(world)
        loc.chunk.load(true)
        val interaction = world.spawn(loc, Interaction::class.java) { entity ->
            entity.interactionWidth = 1.6f
            entity.interactionHeight = 1.8f
            entity.isResponsive = true
            entity.isPersistent = false
            entity.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
            entity.persistentDataContainer.set(VehiclePdcKeys.VEHICLE_PART, PersistentDataType.STRING, "GARAGE")
        }
        garageInteractionId = interaction.uniqueId

        val text = if (sessionProvider().springDisplay) mm.deserialize("<aqua><bold>【雪上軽トラ車庫】</bold></aqua>") else mm.deserialize(
            "<aqua><bold>【雪上軽トラ車庫】</bold></aqua>\n" +
                "<yellow>右クリックで軽トラ配備</yellow>\n" +
                "<gray>(上限 ${VehicleBalance.MAX_ACTIVE_VEHICLES}台 / 技術Lv.${VehicleBalance.GARAGE_TECH_REQUIRED_LEVEL})</gray>"
        )
        val label = world.spawn(loc.clone().add(0.0, 2.15, 0.0), TextDisplay::class.java) { td ->
            td.text(text)
            td.backgroundColor = Color.fromARGB(0, 0, 0, 0)
            td.billboard = Display.Billboard.VERTICAL
            td.viewRange = 1.35f
            td.isShadowed = true
            td.isPersistent = false
            td.persistentDataContainer.set(PdcKeys.SESSION_ID, PersistentDataType.STRING, sessionId)
        }
        garageLabelRef = label
        garageLabelId = label.uniqueId
    }

    fun despawnGarageStation() {
        garageInteractionId?.let { Bukkit.getEntity(it)?.remove() }
        garageInteractionId = null
        garageLabelRef?.remove()
        garageLabelId?.let { Bukkit.getEntity(it)?.remove() }
        garageLabelRef = null
        garageLabelId = null
    }

    // ---- 召喚・回収・全削除 ----

    fun spawnVehicle(location: Location, summoner: Player? = null, ignoreLimit: Boolean = false): VehicleState? {
        if (!ignoreLimit && states.size >= VehicleBalance.MAX_ACTIVE_VEHICLES) {
            summoner?.playSound(summoner.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 0.9f)
            summoner?.sendMessage(
                mm.deserialize("<red>雪上軽トラの同時稼働上限（最大 ${VehicleBalance.MAX_ACTIVE_VEHICLES}台）に達しています。</red>")
            )
            return null
        }

        val world = location.world ?: mapStageService.getWorld(sessionProvider().currentStage) ?: return null
        val safeLoc = snapToSafeGround(location, world)
        val vehicleId = "vehicle_${++vehicleCounter}_${System.currentTimeMillis() % 10000}"
        val holder = VehicleCargoHolder(vehicleId)
        val cargoInventory = Bukkit.createInventory(
            holder,
            VehicleBalance.CARGO_INVENTORY_SIZE,
            Component.text("軽トラの荷台")
        )
        holder.attach(cargoInventory)

        val state = VehicleState(
            vehicleId = vehicleId,
            x = safeLoc.x,
            y = safeLoc.y,
            z = safeLoc.z,
            yaw = VehiclePhysicsLogic.normalizeYaw(safeLoc.yaw),
            worldName = world.name,
            cargoInventory = cargoInventory,
            cargoStorage = BukkitVehicleCargoStorage(cargoInventory)
        )
        val view = VehicleView(vehicleId, baseDefenseService.rollback)
        states[vehicleId] = state
        views[vehicleId] = view
        chunkTickets?.hold("vehicle:$vehicleId", world, state.x, state.z, 2.5)
        view.spawn(world, sessionProvider().sessionId, state)

        val fxLoc = safeLoc.clone().add(0.0, 0.7, 0.0)
        world.spawnParticle(Particle.CLOUD, fxLoc, 16, 0.8, 0.4, 0.8, 0.03)
        world.spawnParticle(Particle.SNOWFLAKE, fxLoc, 14, 0.8, 0.4, 0.8, 0.04)
        world.playSound(fxLoc, Sound.BLOCK_ANVIL_PLACE, 0.75f, 1.15f)
        world.playSound(fxLoc, Sound.ENTITY_MINECART_RIDING, 0.65f, 0.9f)

        summoner?.sendMessage(
            mm.deserialize(
                "<aqua><bold>[雪上軽トラ]</bold></aqua> <green>配備完了！</green> " +
                    "<gray>(キャビン右クリックで乗車［2人乗り］ / 荷台右クリックで荷台インベントリ)</gray>"
            )
        )
        return state
    }

    fun trySummonAtGarage(player: Player): Boolean {
        if (sessionProvider().springDisplay) return false
        if (temperatureService.isFrozen(player.uniqueId)) {
            player.sendMessage(mm.deserialize("<aqua>氷漬け中のため配備できません。</aqua>"))
            return false
        }
        if (states.size >= VehicleBalance.MAX_ACTIVE_VEHICLES) {
            player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 0.9f)
            player.sendMessage(
                mm.deserialize("<red>雪上軽トラの同時稼働上限（最大 ${VehicleBalance.MAX_ACTIVE_VEHICLES}台）に達しています。</red>")
            )
            return false
        }

        val world = mapStageService.getWorld(sessionProvider().currentStage) ?: player.world
        val anchor = resolveGarageSpawnAnchor()
        val spawnLoc = anchor.toLocation(world)

        // 車両アイテムを持っていれば消費して即配備
        if (skillService.countItem(player, ItemId.SNOW_VEHICLE) > 0) {
            val spawned = spawnVehicle(spawnLoc, player) ?: return false
            if (player.gameMode != GameMode.CREATIVE) {
                skillService.consumeItem(player, ItemId.SNOW_VEHICLE, 1)
            }
            return spawned.vehicleId.isNotBlank()
        }

        // 未所持の場合は技術Lv＋素材消費で車庫召喚
        val techLevel = skillService.getSkillLevel(player.uniqueId, SkillId.TECH)
        if (techLevel < VehicleBalance.GARAGE_TECH_REQUIRED_LEVEL) {
            player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 0.95f)
            player.sendMessage(
                mm.deserialize(
                    "<red>雪上軽トラの車庫配備には 技術Lv.${VehicleBalance.GARAGE_TECH_REQUIRED_LEVEL} または車両アイテムが必要です（現在 Lv.$techLevel）。</red>"
                )
            )
            return false
        }

        val missing = VehicleBalance.GARAGE_SUMMON_COST.entries.filter { (item, req) ->
            skillService.countItem(player, item) < req
        }
        if (missing.isNotEmpty()) {
            val text = missing.joinToString("・") { (item, req) -> "${item.displayName}×$req" }
            player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 1.0f)
            player.sendMessage(mm.deserialize("<red>素材が不足しています（必要: $text）</red>"))
            return false
        }

        for ((item, req) in VehicleBalance.GARAGE_SUMMON_COST) {
            if (!skillService.consumeItem(player, item, req)) {
                player.sendMessage(mm.deserialize("<red>素材の消費に失敗しました。</red>"))
                return false
            }
        }
        return spawnVehicle(spawnLoc, player) != null
    }

    fun packVehicleToItem(player: Player, vehicleId: String): Boolean {
        val state = states[vehicleId] ?: return false
        if (state.hasOccupants()) {
            player.sendMessage(mm.deserialize("<yellow>乗車中の車両は回収できません。</yellow>"))
            return false
        }

        // 荷台の中身はロスト防止のため回収または足元ドロップする
        val world = Bukkit.getWorld(state.worldName) ?: player.world
        val dropLoc = Location(world, state.x, state.y + 0.5, state.z)
        state.cargoInventory?.let { inv ->
            inv.viewers.toList().forEach { it.closeInventory() }
            for (stack in inv.contents) {
                if (stack == null || stack.type.isAir || stack.amount <= 0) continue
                val leftovers = player.inventory.addItem(stack.clone())
                leftovers.values.forEach { world.dropItemNaturally(dropLoc, it) }
            }
        }
        state.clearCargo()

        val view = views.remove(vehicleId)
        view?.despawn()
        states.remove(vehicleId)
        chunkTickets?.release("vehicle:$vehicleId")

        val item = skillService.createItem(ItemId.SNOW_VEHICLE, 1)
        val leftovers = player.inventory.addItem(item)
        leftovers.values.forEach { player.world.dropItemNaturally(player.location, it) }
        player.playSound(player.location, Sound.ENTITY_ITEM_PICKUP, 0.9f, 1.15f)
        player.sendMessage(mm.deserialize("<aqua>[雪上軽トラ]</aqua> <green>車両をアイテムとして回収しました。</green>"))
        return true
    }

    fun clearAll(): Int {
        transitionInProgress = false
        val count = states.size
        for (vehicleId in states.keys) {
            chunkTickets?.release("vehicle:$vehicleId")
        }
        for (state in states.values) {
            state.clearCargo()
            state.driverId = null
            state.passengerId = null
        }
        pendingRemounts.clear()
        views.values.forEach { it.despawn() }
        views.clear()
        states.clear()
        return count
    }

    // ---- 荷台インベントリ操作 ----

    fun openCargoInventory(player: Player, vehicleId: String) {
        val state = states[vehicleId] ?: run {
            player.sendMessage(mm.deserialize("<gray>この車両はすでに回収または撤去されています。</gray>"))
            return
        }
        if (temperatureService.isFrozen(player.uniqueId)) {
            player.sendMessage(mm.deserialize("<aqua>氷漬け中のため荷台を開けません。</aqua>"))
            return
        }
        val world = Bukkit.getWorld(state.worldName)
        if (world == null || player.world != world) {
            player.sendMessage(mm.deserialize("<gray>車両が別ワールドにあるため荷台を開けません。</gray>"))
            return
        }
        if (player.location.distanceSquared(Location(world, state.x, state.y, state.z)) > 64.0) {
            player.sendMessage(mm.deserialize("<yellow>車両から離れすぎています。</yellow>"))
            return
        }
        val inv = state.cargoInventory ?: return
        player.openInventory(inv)
        player.playSound(player.location, Sound.BLOCK_CHEST_OPEN, 0.75f, 1.05f)
    }

    // ---- 二人乗り乗降制御 ----

    fun mountOccupant(player: Player, vehicleId: String): Boolean {
        val state = states[vehicleId] ?: return false
        val view = views[vehicleId] ?: return false
        if (temperatureService.isFrozen(player.uniqueId)) {
            player.sendMessage(mm.deserialize("<aqua>氷漬け中のため乗車できません。</aqua>"))
            return false
        }
        if (sessionProvider().isSleeping(player.uniqueId)) {
            player.sendMessage(mm.deserialize("<yellow>就寝中は乗車できません。</yellow>"))
            return false
        }

        val seatCheck = VehicleSeatLogic.assignSeat(state.driverId, state.passengerId, player.uniqueId)
        if (seatCheck is SeatAssignmentResult.Full) {
            player.playSound(player.location, Sound.ENTITY_VILLAGER_NO, 0.9f, 1.0f)
            player.sendMessage(mm.deserialize("<yellow>雪上軽トラは満席です（運転席・助手席とも乗車中）。</yellow>"))
            return false
        }
        if (seatCheck is SeatAssignmentResult.AlreadySeated) {
            return true
        }

        findVehicleWithOccupant(player.uniqueId)?.let { existing ->
            if (existing.vehicleId != vehicleId) {
                dismountOccupant(existing, player.uniqueId, safeTeleport = true)
            }
        }

        val assigned = (seatCheck as SeatAssignmentResult.Assigned).seat
        val seatEntity = when (assigned) {
            VehicleSeat.DRIVER -> view.getSeatEntity()
            VehicleSeat.PASSENGER -> view.getPassengerSeatEntity()
        } ?: return false

        seatEntity.addPassenger(player)
        VehicleSeatLogic.mount(state, player.uniqueId)
        view.updateLabelIfDirty(state)

        player.playSound(player.location, Sound.BLOCK_IRON_DOOR_CLOSE, 0.7f, 1.15f)
        when (assigned) {
            VehicleSeat.DRIVER -> player.sendActionBar(
                mm.deserialize(
                    "<aqua><bold>運転席に乗車！</bold></aqua> " +
                        "<gray>WASD:運転 / Space:ブレーキ / Sneak:降車</gray> " +
                        "<gold>(防寒+${VehicleBalance.CABIN_WARMTH_BONUS_C.toInt()}℃)</gold>"
                )
            )
            VehicleSeat.PASSENGER -> player.sendActionBar(
                mm.deserialize(
                    "<aqua><bold>助手席に乗車！</bold></aqua> " +
                        "<gray>周囲の警戒・アイテム操作が可能 / Sneak:降車</gray> " +
                        "<gold>(防寒+${VehicleBalance.CABIN_WARMTH_BONUS_C.toInt()}℃)</gold>"
                )
            )
        }
        return true
    }

    fun dismountDriver(state: VehicleState, safeTeleport: Boolean) {
        val driverId = state.driverId ?: return
        dismountOccupant(state, driverId, safeTeleport)
    }

    fun dismountPassenger(state: VehicleState, safeTeleport: Boolean) {
        val passengerId = state.passengerId ?: return
        dismountOccupant(state, passengerId, safeTeleport)
    }

    fun dismountOccupant(state: VehicleState, playerId: UUID, safeTeleport: Boolean) {
        val seatType = VehicleSeatLogic.dismount(state, playerId) ?: return
        val view = views[state.vehicleId]
        val seatEntity = when (seatType) {
            VehicleSeat.DRIVER -> view?.getSeatEntity()
            VehicleSeat.PASSENGER -> view?.getPassengerSeatEntity()
        }
        val player = Bukkit.getPlayer(playerId)
        if (seatEntity != null && player != null && seatEntity.passengers.contains(player)) {
            seatEntity.removePassenger(player)
        }
        if (seatType == VehicleSeat.DRIVER) {
            view?.clearHeadlight()
        }
        view?.updateLabelIfDirty(state)

        if (safeTeleport && player != null && !temperatureService.isFrozen(playerId)) {
            val world = Bukkit.getWorld(state.worldName) ?: player.world
            val safeExit = findSafeDismountLocation(world, state, preferRightSide = seatType == VehicleSeat.PASSENGER)
            player.teleport(safeExit.apply {
                yaw = player.location.yaw
                pitch = player.location.pitch
            })
            player.playSound(safeExit, Sound.BLOCK_IRON_DOOR_OPEN, 0.65f, 1.1f)
        }
    }

    // ---- 4ワールド切替フック ----

    private fun handlePreTeleport() {
        transitionInProgress = true
        pendingRemounts.clear()
        for ((vehicleId, state) in states) {
            val driverId = state.driverId
            val passengerId = state.passengerId
            if (driverId != null || passengerId != null) {
                pendingRemounts[vehicleId] = PendingRemount(driverId = driverId, passengerId = passengerId)
                val view = views[vehicleId]
                driverId?.let { id ->
                    val seat = view?.getSeatEntity()
                    val player = Bukkit.getPlayer(id)
                    if (seat != null && player != null && seat.passengers.contains(player)) {
                        seat.removePassenger(player)
                    }
                }
                passengerId?.let { id ->
                    val seat = view?.getPassengerSeatEntity()
                    val player = Bukkit.getPlayer(id)
                    if (seat != null && player != null && seat.passengers.contains(player)) {
                        seat.removePassenger(player)
                    }
                }
            }
            state.speed = 0.0
            state.verticalSpeed = 0.0
            views[vehicleId]?.despawn()
        }
    }

    internal fun positions() = states.values.map { AnchorPoint(it.x, it.y, it.z) }

    private fun handleWorldBlackout(targetWorld: World, delta: StagePlacement) {
        val sessionId = sessionProvider().sessionId
        spawnGarageStation(targetWorld, sessionId)

        for ((vehicleId, state) in states) {
            state.x += delta.offsetX
            state.y += delta.offsetY
            state.z += delta.offsetZ
            state.worldName = targetWorld.name
            chunkTickets?.hold("vehicle:$vehicleId", targetWorld, state.x, state.z, 2.5)
            val view = views.getOrPut(vehicleId) { VehicleView(vehicleId, baseDefenseService.rollback) }
            view.spawn(targetWorld, sessionId, state)

            val saved = pendingRemounts[vehicleId]
            state.driverId = remountIfEligible(targetWorld, state, saved?.driverId, view.getSeatEntity(), VehicleSeat.DRIVER)
            state.passengerId = remountIfEligible(targetWorld, state, saved?.passengerId, view.getPassengerSeatEntity(), VehicleSeat.PASSENGER)
            view.updateLabelIfDirty(state)
        }
        pendingRemounts.clear()
        transitionInProgress = false
    }

    private fun remountIfEligible(
        targetWorld: World,
        state: VehicleState,
        playerId: UUID?,
        seat: TextDisplay?,
        seatType: VehicleSeat
    ): UUID? {
        val player = playerId?.let { Bukkit.getPlayer(it) } ?: return null
        if (seat == null || !player.isOnline || player.isDead || player.world != targetWorld) return null
        if (temperatureService.isFrozen(player.uniqueId)) return null
        val distSq = player.location.distanceSquared(Location(targetWorld, state.x, state.y, state.z))
        if (distSq > 36.0) return null

        if (!seat.addPassenger(player)) return null
        when (seatType) {
            VehicleSeat.DRIVER -> state.mountGraceTicks = VehicleBalance.MOUNT_GRACE_TICKS + 4
            VehicleSeat.PASSENGER -> state.passengerMountGraceTicks = VehicleBalance.MOUNT_GRACE_TICKS + 4
        }
        return player.uniqueId
    }

    // ---- 共有 2tick 物理＆演出ループ ----

    private fun tickVehicles() {
        if (transitionInProgress || states.isEmpty()) return
        fxTickCounter += 2L
        val isNight = sessionProvider().currentStage.isNight

        for ((vehicleId, state) in states.toMap()) {
            val view = views[vehicleId] ?: continue
            val world = Bukkit.getWorld(state.worldName) ?: continue

            VehiclePhysicsLogic.tickCooldowns(state.bumperCooldowns, 2L)
            if (state.collisionSoundCooldownTicks > 0) {
                state.collisionSoundCooldownTicks = (state.collisionSoundCooldownTicks - 2).coerceAtLeast(0)
            }
            if (state.plowSoundCooldownTicks > 0) {
                state.plowSoundCooldownTicks = (state.plowSoundCooldownTicks - 2).coerceAtLeast(0)
            }

            // 1tick サブステップを2回回してすり抜け防止＋スムーズ補間
            var shouldBreakLoop = false
            repeat(2) {
                if (!shouldBreakLoop) {
                    shouldBreakLoop = stepVehiclePhysics(world, state, view)
                }
            }

            view.syncTransform(world, state)
            chunkTickets?.hold("vehicle:$vehicleId", world, state.x, state.z, 2.5)

            // 夜間ヘッドライト補助
            val headlightActive = isNight && (state.driverId != null || abs(state.speed) > 0.02)
            view.updateHeadlight(world, state, headlightActive)

            // 走行演出（雪煙・エンジン音・ヘッドライト光粒子）
            if (abs(state.speed) > 0.05) {
                val (fx, fz) = VehiclePhysicsLogic.forwardVectorXZ(state.yaw)
                val rx = -fz
                val rz = fx
                val rearLeft = Location(world, state.x - fx * 0.72 + rx * 0.62, state.y + 0.15, state.z - fz * 0.72 + rz * 0.62)
                val rearRight = Location(world, state.x - fx * 0.72 - rx * 0.62, state.y + 0.15, state.z - fz * 0.72 - rz * 0.62)
                world.spawnParticle(Particle.SNOWFLAKE, rearLeft, 2, 0.12, 0.08, 0.12, 0.03)
                world.spawnParticle(Particle.SNOWFLAKE, rearRight, 2, 0.12, 0.08, 0.12, 0.03)
                world.spawnParticle(Particle.CLOUD, rearLeft, 1, 0.10, 0.05, 0.10, 0.02)
                world.spawnParticle(Particle.CLOUD, rearRight, 1, 0.10, 0.05, 0.10, 0.02)

                if (fxTickCounter % 6L == 0L) {
                    val pitch = (0.70f + (abs(state.speed) / VehicleBalance.MAX_FORWARD_SPEED).toFloat() * 0.75f)
                        .coerceIn(0.65f, 1.55f)
                    world.playSound(Location(world, state.x, state.y + 0.6, state.z), Sound.ENTITY_MINECART_RIDING, 0.35f, pitch)
                }
            }
            if (headlightActive && fxTickCounter % 4L == 0L) {
                val (fx, fz) = VehiclePhysicsLogic.forwardVectorXZ(state.yaw)
                val beamPos = Location(world, state.x + fx * 2.4, state.y + 0.75, state.z + fz * 2.4)
                world.spawnParticle(Particle.END_ROD, beamPos, 1, 0.25, 0.08, 0.25, 0.0)
            }
        }
    }

    /**
     * 1tick 分の物理演算。運転手降車が発生してサブステップを打ち切る場合に true を返す。
     */
    private fun stepVehiclePhysics(world: World, state: VehicleState, view: VehicleView): Boolean {
        // 助手席の有効性確認＆独立スニーク降車（運転は継続）
        state.passengerId?.let { passengerId ->
            val passenger = Bukkit.getPlayer(passengerId)
            val passengerSeat = view.getPassengerSeatEntity()
            val invalidPassenger = passenger == null ||
                !passenger.isOnline ||
                passenger.isDead ||
                passenger.world != world ||
                temperatureService.isFrozen(passengerId) ||
                sessionProvider().isSleeping(passengerId) ||
                passengerSeat == null ||
                !passengerSeat.passengers.contains(passenger)

            if (invalidPassenger) {
                state.passengerId = null
                state.passengerMountGraceTicks = 0
                view.updateLabelIfDirty(state)
            } else if (state.passengerMountGraceTicks > 0) {
                state.passengerMountGraceTicks--
            } else if (passenger.currentInput.isSneak) {
                dismountPassenger(state, safeTeleport = true)
            }
        }

        val driverId = state.driverId
        val driver = driverId?.let { Bukkit.getPlayer(it) }
        val inputSnapshot: VehicleInputSnapshot

        if (driverId != null) {
            val seat = view.getSeatEntity()
            val invalidDriver = driver == null ||
                !driver.isOnline ||
                driver.isDead ||
                driver.world != world ||
                temperatureService.isFrozen(driverId) ||
                sessionProvider().isSleeping(driverId) ||
                seat == null ||
                !seat.passengers.contains(driver)

            if (invalidDriver) {
                state.driverId = null
                state.speed = 0.0
                state.mountGraceTicks = 0
                view.clearHeadlight()
                view.updateLabelIfDirty(state)
                inputSnapshot = VehicleInputSnapshot()
            } else {
                val rawInput = driver.currentInput
                inputSnapshot = VehicleInputSnapshot(
                    forward = rawInput.isForward,
                    backward = rawInput.isBackward,
                    left = rawInput.isLeft,
                    right = rawInput.isRight,
                    jump = rawInput.isJump,
                    sneak = rawInput.isSneak
                )
                if (state.mountGraceTicks > 0) {
                    state.mountGraceTicks--
                } else if (inputSnapshot.sneak) {
                    dismountDriver(state, safeTeleport = true)
                    return true
                }
            }
        } else {
            inputSnapshot = VehicleInputSnapshot()
        }

        // 加減速＆旋回
        state.speed = VehiclePhysicsLogic.computeNextSpeed(state.speed, inputSnapshot)
        state.yaw = VehiclePhysicsLogic.applySteering(state.yaw, state.speed, inputSnapshot)
        state.wheelSpinRad = (state.wheelSpinRad + (state.speed * 1.4).toFloat())

        // 水平移動＋薄い雪の除雪＋自動段差乗り越え＋衝突判定
        if (abs(state.speed) > 1.0e-4) {
            val subSteps = if (abs(state.speed) > 0.45) 2 else 1
            val stepSpeed = state.speed / subSteps
            val (fx, fz) = VehiclePhysicsLogic.forwardVectorXZ(state.yaw)
            val probeDir = if (state.speed >= 0.0) 1.0 else -1.0

            for (stepIdx in 0 until subSteps) {
                plowThinSnow(world, state)

                val nextX = state.x + fx * stepSpeed
                val nextZ = state.z + fz * stepSpeed
                val probeX = nextX + fx * probeDir * 0.72
                val probeZ = nextZ + fz * probeDir * 0.72

                when (val outcome = evaluateTerrainStep(world, probeX, probeZ, state.y, fx, fz)) {
                    is StepOutcome.ClearAtCurrentY -> {
                        state.x = nextX
                        state.z = nextZ
                    }
                    is StepOutcome.Climb -> {
                        state.x = nextX
                        state.z = nextZ
                        state.y = outcome.targetY
                        state.verticalSpeed = 0.0
                    }
                    is StepOutcome.Blocked -> {
                        if (abs(state.speed) >= VehicleBalance.COLLISION_SOUND_MIN_SPEED &&
                            state.collisionSoundCooldownTicks <= 0
                        ) {
                            state.collisionSoundCooldownTicks = VehicleBalance.COLLISION_SOUND_COOLDOWN_TICKS
                            val hitLoc = Location(world, probeX, state.y + 0.6, probeZ)
                            world.playSound(hitLoc, Sound.BLOCK_ANVIL_LAND, 0.55f, 0.85f)
                            world.spawnParticle(Particle.CLOUD, hitLoc, 6, 0.25, 0.2, 0.25, 0.03)
                        }
                        state.speed = 0.0
                        break
                    }
                }
            }
        }

        // 重力＆着地処理（下り坂・段差降り）
        val groundY = findGroundTopYBelow(world, state.x, state.y, state.z)
        if (groundY != null && state.y - groundY <= 0.12 && state.verticalSpeed <= 0.0) {
            state.y = groundY
            state.verticalSpeed = 0.0
        } else {
            state.verticalSpeed = (state.verticalSpeed - VehicleBalance.GRAVITY_PER_TICK)
                .coerceAtLeast(-VehicleBalance.MAX_FALL_SPEED)
            val nextY = state.y + state.verticalSpeed
            if (groundY != null && nextY <= groundY) {
                state.y = groundY
                state.verticalSpeed = 0.0
            } else if (nextY < world.minHeight + 1.0) {
                state.y = (world.minHeight + 1.0)
                state.verticalSpeed = 0.0
            } else {
                state.y = nextY
            }
        }

        // 除雪バンパー接触（野盗・雪鬼の子分）
        if (state.speed >= VehicleBalance.BUMPER_MIN_SPEED) {
            checkBumperHits(world, state, driver)
        }
        return false
    }

    private fun plowThinSnow(world: World, state: VehicleState) {
        if (abs(state.speed) < VehicleBalance.PLOW_MIN_SPEED) return
        val positions = SnowPlowLogic.computeScanPositions(state.x, state.y, state.z, state.yaw)
        var plowedCount = 0
        for (pos in positions) {
            if (pos.y !in world.minHeight until world.maxHeight) continue
            val block = world.getBlockAt(pos.x, pos.y, pos.z)
            if (SnowPlowLogic.tryPlowBlock(block, baseDefenseService.rollback)) {
                plowedCount++
            }
        }
        if (plowedCount > 0) {
            val (fx, fz) = VehiclePhysicsLogic.forwardVectorXZ(state.yaw)
            val fxLoc = Location(world, state.x + fx * 1.45, state.y + 0.45, state.z + fz * 1.45)
            world.spawnParticle(Particle.SNOWFLAKE, fxLoc, (plowedCount * 2).coerceAtMost(8), 0.55, 0.2, 0.55, 0.05)
            world.spawnParticle(
                Particle.BLOCK,
                fxLoc,
                (plowedCount * 2).coerceAtMost(6),
                0.45,
                0.15,
                0.45,
                0.08,
                Material.SNOW.createBlockData()
            )
            if (state.plowSoundCooldownTicks <= 0) {
                state.plowSoundCooldownTicks = VehicleBalance.PLOW_SOUND_COOLDOWN_TICKS
                world.playSound(fxLoc, Sound.BLOCK_SNOW_BREAK, 0.35f, 1.2f)
            }
        }
    }

    private fun evaluateTerrainStep(
        world: World,
        probeX: Double,
        probeZ: Double,
        currentY: Double,
        fx: Double,
        fz: Double
    ): StepOutcome {
        val rx = -fz
        val rz = fx
        val samplePoints = listOf(
            probeX to probeZ,
            (probeX + rx * 0.45) to (probeZ + rz * 0.45),
            (probeX - rx * 0.45) to (probeZ - rz * 0.45)
        )

        var highestObstacleY: Double? = null
        val minScanBy = floor(currentY).toInt()
        val maxScanBy = floor(currentY + VehicleBalance.VEHICLE_CLEARANCE_HEIGHT).toInt()
        for ((sx, sz) in samplePoints) {
            val bx = floor(sx).toInt()
            val bz = floor(sz).toInt()

            // 水・溶岩には進入させない
            val feetBlock = world.getBlockAt(bx, minScanBy, bz)
            if (feetBlock.type == Material.WATER || feetBlock.type == Material.LAVA) {
                return StepOutcome.Blocked
            }

            // 車両の高さ範囲と重なる衝突ボックスのみを走査（薄い雪は除雪対象のためスキップ）
            for (by in minScanBy..maxScanBy) {
                val block = world.getBlockAt(bx, by, bz)
                if (block.type.isAir || block.isPassable || SnowPlowLogic.isPlowable(block.type)) continue
                for (box in block.collisionShape.boundingBoxes) {
                    val worldMinY = by + box.minY
                    val worldMaxY = by + box.maxY
                    if (worldMaxY <= currentY + 0.02 || worldMinY >= currentY + VehicleBalance.VEHICLE_CLEARANCE_HEIGHT) {
                        continue
                    }
                    if (worldMaxY - currentY > VehicleBalance.MAX_STEP_HEIGHT + 1.0e-6) {
                        return StepOutcome.Blocked
                    }
                    highestObstacleY = max(highestObstacleY ?: worldMaxY, worldMaxY)
                }
            }
        }

        val targetBaseY = highestObstacleY ?: currentY
        val headroomClear = samplePoints.all { (sx, sz) ->
            isColumnHeadroomClear(world, floor(sx).toInt(), floor(sz).toInt(), targetBaseY)
        }
        return VehiclePhysicsLogic.evaluateVerticalStep(
            currentY = currentY,
            obstacleTopY = highestObstacleY,
            headroomClear = headroomClear,
            maxStepHeight = VehicleBalance.MAX_STEP_HEIGHT
        )
    }

    private fun isColumnHeadroomClear(world: World, bx: Int, bz: Int, baseY: Double): Boolean {
        val startCheck = baseY + 0.05
        val endCheck = baseY + VehicleBalance.VEHICLE_CLEARANCE_HEIGHT
        val minBy = floor(startCheck).toInt()
        val maxBy = floor(endCheck).toInt()
        for (by in minBy..maxBy) {
            val block = world.getBlockAt(bx, by, bz)
            if (block.type.isAir || block.isPassable || SnowPlowLogic.isPlowable(block.type)) continue
            val boxes = block.collisionShape.boundingBoxes
            for (box in boxes) {
                val worldMinY = by + box.minY
                val worldMaxY = by + box.maxY
                if (worldMaxY > startCheck && worldMinY < endCheck) {
                    return false
                }
            }
        }
        return true
    }

    private fun maxCollisionTopY(block: Block): Double? {
        if (block.type.isAir || block.isPassable || SnowPlowLogic.isPlowable(block.type)) return null
        val boxes = block.collisionShape.boundingBoxes
        if (boxes.isEmpty()) return null
        val maxLocalY = boxes.maxOfOrNull { it.maxY } ?: return null
        return block.y + maxLocalY
    }

    private fun findGroundTopYBelow(world: World, x: Double, currentY: Double, z: Double): Double? {
        val bx = floor(x).toInt()
        val bz = floor(z).toInt()
        val startBy = floor(currentY + 0.25).toInt()
        val minBy = (startBy - 4).coerceAtLeast(world.minHeight)
        var bestTop: Double? = null
        for (by in startBy downTo minBy) {
            val block = world.getBlockAt(bx, by, bz)
            val topY = maxCollisionTopY(block) ?: continue
            if (topY <= currentY + 0.25) {
                if (bestTop == null || topY > bestTop) {
                    bestTop = topY
                }
                break
            }
        }
        return bestTop
    }

    private fun checkBumperHits(world: World, state: VehicleState, driver: Player?) {
        val (fx, fz) = VehiclePhysicsLogic.forwardVectorXZ(state.yaw)
        val bumperCenter = Location(
            world,
            state.x + fx * VehicleBalance.BUMPER_REACH_FORWARD,
            state.y + 0.65,
            state.z + fz * VehicleBalance.BUMPER_REACH_FORWARD
        )
        val radius = VehicleBalance.BUMPER_HIT_RADIUS
        for (entity in world.getNearbyEntities(bumperCenter, radius, 1.2, radius)) {
            val living = entity as? LivingEntity ?: continue
            if (living.isDead) continue
            val enemyType = resolveEnemyType(living) ?: continue
            if (!VehiclePhysicsLogic.canTriggerBumperHit(state.speed, enemyType, living.uniqueId, state.bumperCooldowns)) {
                continue
            }

            state.bumperCooldowns[living.uniqueId] = VehicleBalance.BUMPER_HIT_COOLDOWN_TICKS
            onBumperHit(living, Location(world, state.x, state.y, state.z), driver)

            state.speed *= 0.82
            val fxLoc = living.location.clone().add(0.0, 0.8, 0.0)
            world.playSound(fxLoc, Sound.ENTITY_PLAYER_ATTACK_KNOCKBACK, 1.0f, 0.9f)
            world.spawnParticle(Particle.CRIT, fxLoc, 10, 0.3, 0.3, 0.3, 0.12)
            world.spawnParticle(Particle.SNOWFLAKE, fxLoc, 12, 0.4, 0.3, 0.4, 0.08)
        }
    }

    private fun resolveEnemyType(entity: LivingEntity): EnemyType? {
        val raw = entity.persistentDataContainer.get(PdcKeys.ENEMY_TYPE, PersistentDataType.STRING) ?: return null
        return runCatching { EnemyType.valueOf(raw) }.getOrNull()
    }

    private fun findSafeDismountLocation(world: World, state: VehicleState, preferRightSide: Boolean): Location {
        val (fx, fz) = VehiclePhysicsLogic.forwardVectorXZ(state.yaw)
        val rx = -fz
        val rz = fx
        val rightCandidate = Location(world, state.x + rx * 1.45, state.y, state.z + rz * 1.45)
        val leftCandidate = Location(world, state.x - rx * 1.45, state.y, state.z - rz * 1.45)
        val candidates = if (preferRightSide) {
            listOf(
                rightCandidate,
                leftCandidate,
                Location(world, state.x - fx * 1.75, state.y, state.z - fz * 1.75),
                Location(world, state.x, state.y + 1.85, state.z)
            )
        } else {
            listOf(
                leftCandidate,
                rightCandidate,
                Location(world, state.x - fx * 1.75, state.y, state.z - fz * 1.75),
                Location(world, state.x, state.y + 1.85, state.z)
            )
        }
        for (cand in candidates) {
            val bx = cand.blockX
            val bz = cand.blockZ
            val by = floor(cand.y + 0.1).toInt()
            for (dy in 0..1) {
                val below = world.getBlockAt(bx, by + dy - 1, bz)
                val feet = world.getBlockAt(bx, by + dy, bz)
                val head = world.getBlockAt(bx, by + dy + 1, bz)
                if (!below.isPassable && feet.isPassable && head.isPassable) {
                    return Location(world, cand.x, (by + dy).toDouble(), cand.z)
                }
            }
        }
        return Location(world, state.x, state.y + 1.85, state.z)
    }

    private fun snapToSafeGround(loc: Location, world: World): Location {
        val bx = loc.blockX
        val bz = loc.blockZ
        val startY = loc.blockY.coerceIn(world.minHeight + 2, world.maxHeight - 3)
        for (delta in 0..6) {
            for (y in listOf(startY + delta, startY - delta).distinct()) {
                if (y <= world.minHeight + 1 || y >= world.maxHeight - 3) continue
                val below = world.getBlockAt(bx, y - 1, bz)
                val feet = world.getBlockAt(bx, y, bz)
                val head = world.getBlockAt(bx, y + 1, bz)
                val topY = maxCollisionTopY(below) ?: continue
                if (feet.isPassable && head.isPassable) {
                    return Location(world, loc.x, topY, loc.z, loc.yaw, 0f)
                }
            }
        }
        return Location(world, loc.x, loc.y, loc.z, loc.yaw, 0f)
    }

    // ---- イベントハンドラ ----

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBlockPlace(event: BlockPlaceEvent) {
        if (skillService.identifyItem(event.itemInHand) == ItemId.SNOW_VEHICLE) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onUseVehicleItem(event: PlayerInteractEvent) {
        val hand = event.hand ?: return
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) return
        // 両手持ち中などでオフハンドの使用が止められている
        if (hand == EquipmentSlot.OFF_HAND && event.useItemInHand() == Event.Result.DENY) return
        if (event.action != Action.RIGHT_CLICK_BLOCK && event.action != Action.RIGHT_CLICK_AIR) return
        val item = event.item ?: return
        if (skillService.identifyItem(item) != ItemId.SNOW_VEHICLE) return

        event.isCancelled = true
        if (sessionProvider().springDisplay) return
        val player = event.player
        if (temperatureService.isFrozen(player.uniqueId)) {
            player.sendMessage(mm.deserialize("<aqua>氷漬け中は召喚できません。</aqua>"))
            return
        }

        val spawnLoc = if (event.action == Action.RIGHT_CLICK_BLOCK && event.clickedBlock != null) {
            val clicked = event.clickedBlock!!
            val targetBlock = if (clicked.isPassable) clicked else clicked.getRelative(event.blockFace)
            val below = targetBlock.getRelative(BlockFace.DOWN)
            if (!below.type.isSolid && below.isPassable) {
                player.location.clone()
            } else {
                Location(
                    targetBlock.world,
                    targetBlock.x + 0.5,
                    targetBlock.y.toDouble(),
                    targetBlock.z + 0.5,
                    player.location.yaw,
                    0f
                )
            }
        } else {
            val (fx, fz) = VehiclePhysicsLogic.forwardVectorXZ(player.location.yaw)
            player.location.clone().add(fx * 2.5, 0.0, fz * 2.5)
        }

        val spawned = spawnVehicle(spawnLoc, player) ?: return
        if (player.gameMode != GameMode.CREATIVE && spawned.vehicleId.isNotBlank()) {
            if (item.amount <= 1) {
                if (hand == EquipmentSlot.HAND) {
                    player.inventory.setItemInMainHand(null)
                } else {
                    player.inventory.setItemInOffHand(null)
                }
            } else {
                item.amount -= 1
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onInteractVehicle(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val entity = event.rightClicked as? Interaction ?: return
        val part = entity.persistentDataContainer.get(VehiclePdcKeys.VEHICLE_PART, PersistentDataType.STRING)
            ?: return
        val player = event.player

        if (part == "GARAGE") {
            event.isCancelled = true
            trySummonAtGarage(player)
            return
        }

        val vehicleId = entity.persistentDataContainer.get(VehiclePdcKeys.VEHICLE_ID, PersistentDataType.STRING)
            ?: return
        event.isCancelled = true

        if (temperatureService.isFrozen(player.uniqueId)) {
            player.sendMessage(mm.deserialize("<aqua>氷漬け中のため操作できません。</aqua>"))
            return
        }

        when (part) {
            VehiclePdcKeys.PART_DRIVER -> {
                // キャビン付近で氷漬け・ダウン中の味方がいる場合は乗車より救出操作を優先する
                val rescued = (temperatureService as? TemperatureServiceImpl)
                    ?.tryRescueNear(player, entity.location, isRightClick = true) == true ||
                    downedService?.tryRescueNear(player, entity.location, isRightClick = true) == true
                if (rescued) return
                if (player.isSneaking) {
                    openCargoInventory(player, vehicleId)
                } else {
                    mountOccupant(player, vehicleId)
                }
            }
            VehiclePdcKeys.PART_CARGO -> {
                openCargoInventory(player, vehicleId)
            }
        }
    }

    @EventHandler
    fun onCargoInventoryClose(event: InventoryCloseEvent) {
        val holder = event.inventory.holder as? VehicleCargoHolder ?: return
        val state = states[holder.vehicleId] ?: return
        val world = Bukkit.getWorld(state.worldName) ?: return
        views[holder.vehicleId]?.syncCargoDisplay(world, sessionProvider().sessionId, state)
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onDamageVehicleInteraction(event: EntityDamageByEntityEvent) {
        val helper = event.damager as? Player ?: return
        val entity = event.entity as? Interaction ?: return
        val part = entity.persistentDataContainer.get(VehiclePdcKeys.VEHICLE_PART, PersistentDataType.STRING)
            ?: return
        if (part != VehiclePdcKeys.PART_DRIVER && part != VehiclePdcKeys.PART_CARGO) return
        val rescued = (temperatureService as? TemperatureServiceImpl)
            ?.tryRescueNear(helper, entity.location, isRightClick = false) == true
        if (rescued) {
            event.isCancelled = true
        }
    }

    @EventHandler
    fun onDismount(event: EntityDismountEvent) {
        if (transitionInProgress) return
        val player = event.entity as? Player ?: return
        val vehicleId = event.dismounted.persistentDataContainer.get(VehiclePdcKeys.VEHICLE_ID, PersistentDataType.STRING)
            ?: return
        val state = states[vehicleId] ?: return
        val seat = state.seatOf(player.uniqueId) ?: return

        val graceTicks = when (seat) {
            VehicleSeat.DRIVER -> state.mountGraceTicks
            VehicleSeat.PASSENGER -> state.passengerMountGraceTicks
        }
        if (graceTicks > 0 && !temperatureService.isFrozen(player.uniqueId)) {
            event.isCancelled = true
            return
        }

        VehicleSeatLogic.dismount(state, player.uniqueId)
        if (seat == VehicleSeat.DRIVER) {
            views[vehicleId]?.clearHeadlight()
        }
        views[vehicleId]?.updateLabelIfDirty(state)

        if (!temperatureService.isFrozen(player.uniqueId)) {
            val world = Bukkit.getWorld(state.worldName) ?: player.world
            val safeExit = findSafeDismountLocation(world, state, preferRightSide = seat == VehicleSeat.PASSENGER)
            Bukkit.getScheduler().runTask(plugin, Runnable {
                if (player.isOnline && !player.isDead && !temperatureService.isFrozen(player.uniqueId)) {
                    safeExit.yaw = player.location.yaw
                    safeExit.pitch = player.location.pitch
                    player.teleport(safeExit)
                    player.playSound(safeExit, Sound.BLOCK_IRON_DOOR_OPEN, 0.65f, 1.1f)
                }
            })
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) = releaseOccupant(event.player.uniqueId)

    internal fun releaseOccupant(id: UUID) {
        val state = findVehicleWithOccupant(id) ?: return
        dismountOccupant(state, id, safeTeleport = false)
    }
}
