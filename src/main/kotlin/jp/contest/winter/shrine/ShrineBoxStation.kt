package jp.contest.winter.shrine

import jp.contest.winter.core.springDisplay
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent
import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.BaseDefenseService
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.HudService
import jp.contest.winter.api.HudToast
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.ToastPriority
import jp.contest.winter.api.WinterService
import jp.contest.winter.core.WinterPermissions
import jp.contest.winter.display.DefaultDisplayFacade
import jp.contest.winter.shrine.ShrineTiming.Companion.WHEEL_START
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.ui.dialog.ShrineDialog
import jp.contest.winter.world.ChunkTicketRegistry
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerInteractAtEntityEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class ShrineBoxStation(
    private val plugin: JavaPlugin,
    private val anchorProvider: () -> List<AnchorPoint>,
    private val sessionProvider: () -> SessionService,
    private val mapStage: MapStageService,
    private val skills: SkillServiceImpl,
    private val temperature: TemperatureService,
    private val hearth: BaseDefenseService,
    private val hud: HudService,
    private val isDowned: (Player) -> Boolean,
    private val chunkTickets: ChunkTicketRegistry,
    private val display: DefaultDisplayFacade,
    private val bearSummoner: ((Location) -> Boolean)?
) : WinterService, Listener {
    private val loader = ShrineConfigLoader()
    private lateinit var config: ShrineConfig
    private val input = ShrineInputGate()
    private val stations = mutableListOf<Station>()
    private val active = linkedSetOf<Station>()
    private val dialogClicks = ConcurrentLinkedQueue<Runnable>()
    private val twoTickHook: () -> Unit = ::tick

    override fun onEnable() {
        config = loader.load(plugin)
        mapStage.registerBlackoutHook(BLACKOUT_HOOK, priority = 60) { _, stage, target ->
            val session = sessionProvider()
            if (stage == SeasonStage.RISSHUN) endSession()
            else if (session.phase != GamePhase.CLEAR && session.phase != GamePhase.FAILED) spawn(target, session.sessionId)
        }
        display.addTwoTickHook(twoTickHook)
    }

    override fun onDisable() {
        display.removeTwoTickHook(twoTickHook)
        mapStage.unregisterBlackoutHook(BLACKOUT_HOOK)
        dialogClicks.clear()
        endSession()
    }

    fun spawn(world: World, sessionId: String) {
        replaceStations(world)
        for (anchor in anchorProvider()) {
            if (anchor.y < world.minHeight || anchor.y + 3.25 >= world.maxHeight) {
                plugin.logger.warning("賽銭箱 ${anchor.toBlockPos()} はワールド ${world.name} の高さの範囲外です")
                continue
            }
            val station = Station(anchor, world, sessionId)
            try {
                station.refresh()
                stations.add(station)
            } catch (e: Exception) {
                station.remove()
                plugin.logger.warning("賽銭箱 ${anchor.toBlockPos()} を配置できませんでした: ${e.message}")
            }
        }
    }

    fun refresh() {
        stations.forEach { it.refresh() }
    }

    fun endSession() {
        active.forEach { it.state.take() }
        active.clear()
        stations.forEach { it.remove() }
        stations.clear()
        input.reset()
    }

    fun reload() {
        active.toList().forEach { it.finish() }
        config = loader.load(plugin)
        refresh()
    }

    fun debugSpin(player: Player, forcedId: String? = null): Boolean {
        val station = stations.asSequence().filter { it.world == player.world }
            .minByOrNull { it.anchor.toLocation(it.world).distanceSquared(player.location) }
        if (station == null || station.anchor.toLocation(player.world).distanceSquared(player.location) > 64.0) {
            player.sendMessage(Component.text("近くに賽銭箱がありません。設置済みの箱から8ブロック以内で実行してください。", NamedTextColor.RED))
            return false
        }
        station.refresh()
        return start(station, player, offering = null, forcedId = forcedId)
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onInteract(event: PlayerInteractEntityEvent) = interact(event)

    @EventHandler(priority = EventPriority.HIGH)
    fun onInteractAt(event: PlayerInteractAtEntityEvent) = interact(event)

    @EventHandler(priority = EventPriority.HIGH)
    fun onAttack(event: PrePlayerAttackEntityEvent) {
        if (stations.any { it.view.owns(event.attacked) }) event.isCancelled = true
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onQuit(event: PlayerQuitEvent) {
        val id = event.player.uniqueId
        active.filter { it.state.pending?.owner == id }.forEach { it.finish(offline = true) }
        input.forget(id, now())
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorldChange(event: PlayerChangedWorldEvent) {
        // 節の切替は暗転フックで、全員の移動後にまとめて精算する。
        if (sessionProvider().phase == GamePhase.TRANSITIONING) return
        active.filter { it.state.pending?.owner == event.player.uniqueId }.forEach { it.finish() }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onWorldUnload(event: WorldUnloadEvent) {
        val removed = stations.filter { it.world == event.world }
        removed.forEach {
            it.finish()
            it.remove()
        }
        stations.removeAll(removed.toSet())
    }

    private fun replaceStations(targetWorld: World) {
        active.toList().forEach { it.finish(destination = targetWorld) }
        stations.forEach { it.remove() }
        stations.clear()
    }

    private fun interact(event: PlayerInteractEntityEvent) {
        val station = stations.firstOrNull { it.view.owns(event.rightClicked) } ?: return
        val cancelled = event.isCancelled
        event.isCancelled = true
        if (sessionProvider().springDisplay) return
        val player = event.player
        if (event.hand != EquipmentSlot.HAND || !input.acceptClick(player.uniqueId, now())) return
        if (cancelled) {
            refuse(player, "今は賽銭箱を使えません。")
            return
        }
        val held = player.inventory.itemInMainHand
        if (player.isSneaking || held.type.isAir) {
            val error = refusal(station, player, checkingSpin = false)
            when {
                error != null -> refuse(player, error)
                config.offerings.isEmpty() -> refuse(player, "受付中のお供えはありません。")
                config.fortunes.isEmpty() -> refuse(player, "現在、抽選できる景品がありません。")
                else -> openDialog(player, event.rightClicked.uniqueId)
            }
            return
        }
        val offering = identifyOffering(held)
        if (offering == null) {
            refuse(player, "この品はお供えできません。空の手で右クリックすると一覧を開けます。")
            return
        }
        start(station, player, offering)
    }

    private fun identifyOffering(stack: ItemStack): ShrineOffering? {
        val custom = skills.identifyItem(stack)
        val tagged = stack.persistentDataContainer.has(PdcKeys.ITEM_ID)
        return config.offerings.firstOrNull { it.item.matches(stack.type, custom, tagged) }
    }

    private fun stock(player: Player): List<ShrineSlot> {
        val inventory = player.inventory
        val hand = inventory.heldItemSlot
        return inventory.storageContents.mapIndexedNotNull { index, stack ->
            if (stack == null || stack.type.isAir) return@mapIndexedNotNull null
            val offering = identifyOffering(stack) ?: return@mapIndexedNotNull null
            ShrineSlot(index, offering.item, stack.amount)
        }.sortedByDescending { it.index == hand }
    }

    private fun openDialog(player: Player, box: UUID) {
        val owner = player.uniqueId
        player.showDialog(ShrineDialog.create(config, skills, stock(player)) { actor, offering ->
            val click = Runnable {
                if (!actor.isOnline) return@Runnable
                val station = stations.firstOrNull { it.view.interactionId == box }
                when {
                    actor.uniqueId != owner -> refuse(actor, "自分の賽銭箱画面からお供えしてください。")
                    station == null || config.offerings.none { it === offering } ->
                        refuse(actor, "賽銭箱が更新されました。もう一度開いてください。")
                    else -> start(station, actor, offering)
                }
            }
            if (Bukkit.isPrimaryThread()) click.run() else dialogClicks.add(click)
        })
    }

    private fun refuse(player: Player, reason: String): Boolean {
        player.sendMessage(Component.text(reason, NamedTextColor.YELLOW))
        return false
    }

    private fun refusal(station: Station, player: Player, checkingSpin: Boolean, debug: Boolean = false): String? {
        val session = sessionProvider()
        val eligible = when (session.phase) {
            GamePhase.ACTIVE -> player.uniqueId in session.getParticipants()
            GamePhase.LOBBY -> WinterPermissions.hasAdmin(player)
            else -> false
        }
        val sameWorld = player.world == station.world
        return ShrineOfferingLogic.refusal(
            current = station.sessionId == session.sessionId && sameWorld && station.view.isIntact,
            eligible = eligible && player.isOnline && !player.isDead && player.gameMode != GameMode.SPECTATOR,
            frozen = temperature.isFrozen(player.uniqueId), downed = isDowned(player),
            distanceSquared = if (sameWorld && !debug) station.anchor.toLocation(station.world).distanceSquared(player.location) else 0.0,
            busy = checkingSpin && station.state.pending != null,
            coolingDown = checkingSpin && input.isCoolingDown(player.uniqueId, now())
        )
    }

    private fun start(
        station: Station, player: Player, offering: ShrineOffering?, forcedId: String? = null
    ): Boolean {
        refusal(station, player, checkingSpin = true, debug = offering == null)?.let { return refuse(player, it) }
        val now = now()
        val inventory = player.inventory
        val payment: Map<Int, Int> = if (offering == null) emptyMap() else {
            val slots = stock(player)
            ShrineOfferingLogic.payment(slots, offering) ?: run {
                val missing = offering.amount - ShrineOfferingLogic.held(slots, offering.item)
                player.sendMessage(offering.item.displayName().append(Component.text("があと${missing}個必要です。", NamedTextColor.YELLOW)))
                return false
            }
        }
        val result = ShrineDraw.draw(config, offering?.luck ?: 0.0, forcedId, Random.Default)
        if (result == null) {
            val ids = config.fortunes.joinToString("、") { it.id }
            val message = if (config.fortunes.isEmpty()) "現在、抽選できる景品がありません。"
            else "運勢IDが見つかりません。有効なIDは $ids です。"
            player.sendMessage(Component.text(message, NamedTextColor.RED))
            return false
        }
        val before = payment.keys.associateWith { slot ->
            inventory.getItem(slot)?.clone() ?: return refuse(player, "所持品が変わりました。もう一度お試しください。")
        }
        val coin = before.values.firstOrNull()?.clone()?.apply { amount = 1 } ?: ItemStack.of(Material.GOLD_NUGGET)
        val presentation = Presentation(
            result, result.wheel.map { it.icon.stack(skills) }, coin,
            player.eyeLocation.add(0.0, -0.35, 0.0), player.name, config.spinTicks
        )
        if (!station.state.start(player.uniqueId, now, presentation)) return refuse(player, "抽選中です。")
        try {
            payment.forEach { (slot, take) ->
                val stack = before.getValue(slot)
                inventory.setItem(slot, if (stack.amount == take) null else stack.clone().apply { amount -= take })
            }
        } catch (e: Exception) {
            station.state.take()
            before.forEach { (slot, stack) -> inventory.setItem(slot, stack) }
            plugin.logger.warning("賽銭箱への奉納を取り消しました: ${e.message}")
            return refuse(player, "お供えを受け取れませんでした。")
        }
        active.add(station)
        input.startCooldown(player.uniqueId, now, config.cooldownTicks)
        return true
    }

    private fun tick() {
        // 非同期で届いた操作も、演出と同じメインスレッドで判定する。
        while (true) (dialogClicks.poll() ?: break).run()
        if (active.isEmpty() || sessionProvider().phase == GamePhase.TRANSITIONING) return
        val now = now()
        for (station in active.toList()) {
            try {
                station.animate(now)
            } catch (e: Exception) {
                plugin.logger.log(java.util.logging.Level.WARNING, "賽銭箱の演出を中断します", e)
                station.finish()
            }
        }
    }

    private fun now(): Long = Bukkit.getCurrentTick().toLong()

    private fun summonBear(location: Location): Boolean = try {
        bearSummoner?.invoke(location) == true
    } catch (e: Exception) {
        plugin.logger.warning("賽銭箱の熊を呼べませんでした: ${e.message}")
        false
    }

    private class Presentation(
        val result: ShrineResult,
        val icons: List<ItemStack>,
        val coin: ItemStack,
        val coinStart: Location,
        val playerName: String,
        spinTicks: Long
    ) {
        val timing = ShrineTiming(spinTicks)
        var lastTick = -1L
        var announced = false
    }

    private inner class Station(val anchor: AnchorPoint, val world: World, val sessionId: String) {
        private val ticket = "shrine_box:${anchor.toBlockPos()}"
        var view = ShrineBoxView(anchor, world, sessionId)
            private set
        val state = ShrineSpinState<Presentation>()

        fun refresh() {
            if (view.isIntact) return
            chunkTickets.hold(ticket, anchor.toLocation(world), radius = 1.5)
            view.despawn()
            view = ShrineBoxView(anchor, world, sessionId)
            view.spawn(sessionProvider().springDisplay)
        }

        fun remove() {
            view.despawn()
            chunkTickets.release(ticket)
        }

        fun animate(now: Long) {
            val pending = state.pending ?: return
            val player = Bukkit.getPlayer(pending.owner)?.takeIf { it.isOnline }
            val spin = pending.value
            val timing = spin.timing
            val elapsed = now - pending.startedAt
            if (player == null || player.world != world || elapsed >= timing.finishAt) {
                finish(offline = player == null)
                return
            }
            refresh()
            fun crossed(tick: Long) = spin.lastTick < tick && elapsed >= tick

            if (elapsed < COIN_END || crossed(COIN_END)) {
                view.moveCoin(spin.coin, spin.coinStart, (elapsed.toDouble() / COIN_END).coerceAtMost(1.0))
            }
            if (crossed(COIN_END + 2)) {
                view.removeCoin()
                view.coinClink()
            }
            if (crossed(BELL_AT)) view.ringBell()
            if (crossed(18L)) view.clap()
            if (crossed(22L)) view.clap()
            if (elapsed in BELL_AT until 46L) {
                val t = (elapsed - BELL_AT).toDouble()
                view.swingBell((0.37 * sin(t * 0.46) * (1 - t / 32)).toFloat())
            } else if (crossed(46L)) view.swingBell(0f)

            val winner = spin.result.winningSlot
            val seconds = timing.remainingSeconds(elapsed)
            if (elapsed < timing.revealAt) {
                view.showSpinning(seconds)
                if (elapsed >= WHEEL_START) {
                    val progress = timing.progress(elapsed, WHEEL_START, timing.stopAt)
                    val rotation = ShrineWheel.rotation(winner, progress, timing.wheelTicks)
                    val previous = ShrineWheel.rotation(winner,
                        timing.progress(spin.lastTick, WHEEL_START, timing.stopAt), timing.wheelTicks)
                    view.drawWheel(spin.icons, rotation)
                    if ((rotation / ShrineWheel.SLOT_ANGLE).roundToInt() != (previous / ShrineWheel.SLOT_ANGLE).roundToInt()) {
                        view.tickSound(ShrineWheel.pitch(progress))
                    }
                }
            } else {
                view.showFortune(spin.result, seconds)
                view.reveal(spin.icons, winner, timing.progress(elapsed, timing.revealAt, timing.paperAt))
                if (elapsed >= timing.paperAt) {
                    view.raisePaper(spin.result.fortune, timing.progress(elapsed, timing.paperAt, timing.raisedAt))
                }
                if (elapsed >= timing.flightAt) {
                    view.movePrize(player.eyeLocation, timing.progress(elapsed, timing.flightAt, timing.finishAt - 4))
                }

                // 札と当選品を先に確定し、音や光の失敗で表示時間を短縮しない。
                if (crossed(timing.revealAt)) announce(spin, player)
                try {
                    if (crossed(timing.revealAt)) view.celebrate(spin.result.celebration)
                    if (crossed(timing.paperAt)) view.clearSparks()
                    if (crossed(timing.raisedAt) && spin.result.celebration == ShrineCelebration.JACKPOT) {
                        view.jackpotFinale()
                    }
                    if (crossed(timing.raisedAt + 10)) view.clearSparks()
                } catch (e: Exception) {
                    plugin.logger.warning("賽銭箱の効果音・光を省略しました: ${e.message}")
                }
            }
            spin.lastTick = elapsed
        }

        fun finish(offline: Boolean = false, destination: World = world) {
            val pending = state.take() ?: return
            active.remove(this)
            val session = sessionProvider()
            val player = if (offline) null else Bukkit.getPlayer(pending.owner)?.takeIf { it.isOnline }
            val spin = pending.value
            try {
                if (session.sessionId != sessionId || session.phase == GamePhase.CLEAR || session.phase == GamePhase.FAILED) return
                val drop = view.dropLocation.apply { this.world = destination }
                spin.result.prize.grant(
                    ShrineRewardContext(
                        pending.owner, player, drop, sessionId, session.getParticipants(),
                        skills, temperature, hearth, ::summonBear
                    )
                )
                announce(spin, player)
            } catch (e: Exception) {
                plugin.logger.severe("賽銭箱の景品を渡せませんでした（${pending.owner}）: ${e.message}")
            } finally {
                view.clearSpin()
            }
        }
    }

    private fun announce(spin: Presentation, player: Player?) {
        if (spin.announced) return
        spin.announced = true
        val result = spin.result
        player?.sendMessage(Component.text("おみくじ  ", NamedTextColor.GOLD)
            .append(Component.text(result.fortune.name, result.fortune.colour))
            .append(Component.text(" ／ ")).append(result.prize.label))
        if (result.celebration == ShrineCelebration.JACKPOT) {
            val participants = sessionProvider().getParticipants().mapNotNull { Bukkit.getPlayer(it) }
            hud.pushToast(
                HudToast(Component.text("${spin.playerName} が賽銭箱で${result.fortune.name}を引いた！", result.fortune.colour),
                    ToastPriority.EVENT, 70L),
                participants
            )
        }
    }

    private companion object {
        const val BLACKOUT_HOOK = "winter_shrine_box_sync"
        const val COIN_END = 12L
        const val BELL_AT = 16L
    }
}
