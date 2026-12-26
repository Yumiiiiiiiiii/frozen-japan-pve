package jp.contest.winter.ui.hud

import jp.contest.winter.api.BossHud
import jp.contest.winter.api.HealthText
import jp.contest.winter.temp.TemperatureServiceImpl
import org.bukkit.Location
import jp.contest.winter.api.ZoneId
import jp.contest.winter.world.zoneAt
import io.papermc.paper.scoreboard.numbers.NumberFormat
import jp.contest.winter.api.BaseDefenseService
import jp.contest.winter.api.DangerLevel
import jp.contest.winter.api.FadeStyle
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.HudService
import jp.contest.winter.api.HudToast
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.SkillService
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.ToastPriority
import jp.contest.winter.api.WeaponRegistry
import jp.contest.winter.core.SessionServiceImpl
import jp.contest.winter.combat.BeanMachineGunHandler
import jp.contest.winter.combat.MochiAmmoType
import jp.contest.winter.combat.MochiLauncherHandler
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import org.bukkit.scoreboard.Criteria
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.scoreboard.Objective
import org.bukkit.scoreboard.Scoreboard
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/**
 * カスタムフォント HUD 4スロット統合管理サービス。
 * - BossBar #1: 常時表示トップバー（大囲炉裏HP / 節 / 残り時間 / 現在地気温）
 * - BossBar #2: 優先度付き警告・イベントトースト
 * - ActionBar: 常時体温・状態バッジ・餅弾残量（氷漬け中は専用SOS表示）
 * - Sidebar: NumberFormat.blank() で赤数字を消した拠点状況スコアボード
 */
class HudServiceImpl(
    private val plugin: JavaPlugin,
    private val configProvider: () -> GameConfig,
    private val sessionProvider: () -> SessionService,
    private val baseDefenseProvider: () -> BaseDefenseService,
    private val temperatureProvider: () -> TemperatureService,
    private val weaponRegistry: WeaponRegistry,
    private val skillService: SkillService,
    private val allyCountProvider: () -> Pair<Int, Int> = { 0 to 0 },
    private val downedSnapshotProvider: (UUID) -> jp.contest.winter.temp.DownedHudSnapshot? = { null },
    private val bossProvider: () -> BossHud? = { null }
) : HudService, Listener {

    private val config: GameConfig get() = configProvider()

    private data class PlayerHudState(
        val topBar: BossBar,
        val toastBar: BossBar,
        val scoreboard: Scoreboard,
        val objective: Objective,
        val queue: ToastQueue = ToastQueue(),
        val tracker: PlayerZoneTracker = PlayerZoneTracker(),
        var zoneContext: Triple<String, SeasonStage, UUID>? = null,
        var entry: HudToast? = null,
        var previewUntil: Long = 0,
        var previousBoard: Scoreboard? = null,
        var lastTopBarKey: String = "",
        var lastToastVisible: Boolean = false,
        var lastToastId: Long = -1L,
        var lastActionBarKey: String = "",
        var lastActionBarSentTick: Long = -999L,
        var lastSidebarKeys: List<String> = emptyList(),
        var bossBar: BossBar? = null,
        var lastBoss: BossHud? = null
    )

    private val plainSerializer = PlainTextComponentSerializer.plainText()
    private val playerStates = linkedMapOf<UUID, PlayerHudState>()


    private var schedulerTask: BukkitTask? = null
    private var tickCounter: Long = 0L

    internal var zoneProvider: ((Location) -> ZoneId?)? = null

    override fun onEnable() {
        startScheduler()
    }

    override fun onDisable() {
        stopScheduler()
        clearAll()
    }

    private fun startScheduler() {
        stopScheduler()
        schedulerTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { scheduledTick() },
            HudLayout.HUD_TICK_INTERVAL,
            HudLayout.HUD_TICK_INTERVAL
        )
    }

    private fun stopScheduler() {
        schedulerTask?.cancel()
        schedulerTask = null
    }

    fun preview(player: Player) {
        val previous = player.scoreboard
        if (player.uniqueId !in playerStates) {
            attachPlayer(player)
            playerStates.getValue(player.uniqueId).previousBoard = previous
        }
        val state = playerStates.getValue(player.uniqueId)
        state.previewUntil = tickCounter + 200
        renderPlayer(player, state)
    }

    override fun attachPlayer(player: Player) {
        playerStates[player.uniqueId]?.let {
            it.previousBoard = null
            it.zoneContext = null
            it.previewUntil = 0
            return
        }

        val topBar = BossBar.bossBar(
            Component.empty(),
            HudLayout.BOSSBAR_PROGRESS,
            HudLayout.BOSSBAR_COLOR,
            HudLayout.BOSSBAR_OVERLAY
        )
        val toastBar = BossBar.bossBar(
            Component.empty(),
            HudLayout.BOSSBAR_PROGRESS,
            HudLayout.BOSSBAR_COLOR,
            HudLayout.BOSSBAR_OVERLAY
        )

        val scoreboard = Bukkit.getScoreboardManager().newScoreboard
        val objective = scoreboard.registerNewObjective(
            "winter_hud",
            Criteria.DUMMY,
            HudStrip("side_title").build()
        )
        objective.displaySlot = DisplaySlot.SIDEBAR
        objective.numberFormat(NumberFormat.blank())

        val state = PlayerHudState(
            topBar = topBar,
            toastBar = toastBar,
            scoreboard = scoreboard,
            objective = objective
        )
        playerStates[player.uniqueId] = state

        player.showBossBar(topBar)
        player.scoreboard = scoreboard
        renderPlayer(player, state)
    }

    override fun detachPlayer(player: Player) {
        val state = playerStates.remove(player.uniqueId) ?: return
        player.hideBossBar(state.topBar)
        state.bossBar?.let(player::hideBossBar)
        player.hideBossBar(state.toastBar)
        player.scoreboard = state.previousBoard ?: Bukkit.getScoreboardManager().mainScoreboard
        player.sendActionBar(Component.empty())
    }

    override fun tickUpdate() {
        // 単一スケジューラで駆動しているため、外部からは即時差分描画のみトリガ
        for ((uuid, state) in playerStates) {
            val player = Bukkit.getPlayer(uuid) ?: continue
            renderPlayer(player, state)
        }
    }

    /**
     * 特定プレイヤー1名のみの ActionBar を即時差分更新する（武器連射時の全プレイヤー走査を回避）。
     */
    fun updatePlayerActionBar(player: Player) {
        val state = playerStates[player.uniqueId] ?: return
        renderActionBar(player, state, temperatureProvider())
    }

    private fun scheduledTick() {
        tickCounter += HudLayout.HUD_TICK_INTERVAL
        if (playerStates.isEmpty()) return
        for ((uuid, state) in playerStates.toMap()) {
            val player = Bukkit.getPlayer(uuid) ?: continue
            if (state.previousBoard != null && tickCounter >= state.previewUntil) detachPlayer(player)
            else {
                val (active, started) = state.queue.tick(HudLayout.HUD_TICK_INTERVAL)
                if (started && active != null && active.toast !== state.entry) playToastSound(player, active)
                renderPlayer(player, state)
            }
        }
    }

    override fun pushToast(toast: HudToast, targetPlayers: Collection<Player>?) {
        for (player in targetPlayers ?: playerStates.keys.mapNotNull { Bukkit.getPlayer(it) }) {
            val state = playerStates[player.uniqueId] ?: continue
            if (state.queue.push(toast) != ToastQueue.PushOutcome.QUEUED) {
                state.queue.current()?.let { playToastSound(player, it) }
                if (tickCounter >= state.previewUntil) renderToastBar(player, state)
            }
        }
    }

    override fun pushToast(message: Component, priority: ToastPriority, durationTicks: Long) {
        pushToast(HudToast(message = message, priority = priority, durationTicks = durationTicks), null)
    }

    override fun playScreenFade(
        players: Collection<Player>,
        style: FadeStyle,
        fadeInTicks: Int,
        stayTicks: Int,
        fadeOutTicks: Int
    ) {
        if (style == FadeStyle.INSTANT || players.isEmpty()) return
        val fadeGlyph = when (style) {
            FadeStyle.BLACKOUT -> UiGlyphs.glyph(UiGlyphs.FADE_BLACK)
            FadeStyle.WHITEOUT -> UiGlyphs.glyph(UiGlyphs.FADE_WHITE)
            FadeStyle.INSTANT -> return
        }
        val title = Title.title(fadeGlyph, Component.empty(), fadeInTicks, stayTicks, fadeOutTicks)
        for (player in players) {
            player.showTitle(title)
        }
    }

    override fun clearAll() {

        val mainScoreboard = Bukkit.getScoreboardManager().mainScoreboard
        for ((uuid, state) in playerStates) {
            val player = Bukkit.getPlayer(uuid) ?: continue
            player.hideBossBar(state.topBar)
            state.bossBar?.let(player::hideBossBar)
            player.hideBossBar(state.toastBar)
            player.scoreboard = state.previousBoard ?: mainScoreboard
        }
        playerStates.clear()
    }

    private fun renderPlayer(player: Player, state: PlayerHudState) {
        if (tickCounter < state.previewUntil) {
            val secondHalf = state.previewUntil - tickCounter <= 100
            val previewKey = "preview|$secondHalf"
            if (state.lastTopBarKey == previewKey) {
                if (tickCounter - state.lastActionBarSentTick >= HudLayout.ACTIONBAR_REFRESH_INTERVAL_TICKS) {
                    player.sendActionBar(TemperatureActionBar.build(
                        78, "safe", "×12", ammo = if (secondHalf) MochiAmmoType.ROASTED else MochiAmmoType.FRESH
                    ))
                    state.lastActionBarSentTick = tickCounter
                }
                return
            }
            state.topBar.name(top(840, 1000, SeasonStage.SHOGATSU, 222, -18))
            state.toastBar.name(warning(if (state.previewUntil - tickCounter > 100) "野盗接近中！" else "山麓の町（拠点）", !secondHalf))
            if (!state.lastToastVisible) player.showBossBar(state.toastBar)
            state.lastToastVisible = true
            state.lastToastId = -1
            state.lastTopBarKey = previewKey
            state.lastActionBarKey = ""
            player.sendActionBar(TemperatureActionBar.build(
                78, "safe", "×12", ammo = if (secondHalf) MochiAmmoType.ROASTED else MochiAmmoType.FRESH
            ))
            state.lastActionBarSentTick = tickCounter
            sidebar(state, listOf("24/50", "0", "1/2", "1/1", "2/4人", "大囲炉裏を守ろう"), false)
            return
        }
        val session = sessionProvider()
        val baseDefense = baseDefenseProvider()
        val temperature = temperatureProvider()

        val context = Triple(session.sessionId, session.currentStage, player.world.uid)
        val silent = session.phase != GamePhase.ACTIVE || state.zoneContext != context
        state.zoneContext = context.takeIf { session.phase == GamePhase.ACTIVE }
        val previous = state.tracker.current
        val notify = state.tracker.observe((zoneProvider ?: { loc: Location -> config.zoneAt(loc) })(player.location), tickCounter, silent)
        val zone = state.tracker.current
        if (silent || previous != zone) {
            state.entry?.let(state.queue::discard)
            state.entry = null
        }
        if (notify) {
            val text = if (zone == ZoneDisplayMeta.CAVE) zone.description
                else listOf(zone.title, zone.description).filter(String::isNotEmpty).joinToString("  ")
            val entry = HudToast(Component.text(text), ToastPriority.INFO, 50L)
            state.entry = entry
            state.queue.push(entry)
            player.playSound(player.location, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.3f, 1.2f)
        }
        renderTopBar(player, state, session, baseDefense, temperature)
        renderBossBar(player, state, session)
        renderToastBar(player, state)
        renderActionBar(player, state, temperature)
        renderSidebar(state, session, baseDefense)
    }

    /** 雪鬼がいる間、参加者にだけ2段目のボスバーを出す。内容が変わったときだけ送る。 */
    private fun renderBossBar(player: Player, state: PlayerHudState, session: SessionService) {
        val boss = if (session.phase == GamePhase.ACTIVE && player.gameMode != org.bukkit.GameMode.SPECTATOR &&
            player.uniqueId in session.getParticipants()
        ) {
            bossProvider()
        } else {
            null
        }
        val shown = state.bossBar
        if (boss == null) {
            if (shown != null) {
                player.hideBossBar(shown)
                state.bossBar = null
                state.lastBoss = null
            }
            return
        }
        if (boss == state.lastBoss && shown != null) return
        state.lastBoss = boss
        val ratio = HealthText.ratio(boss.health, boss.maxHealth)
        if (shown != null) {
            shown.name(BossPlate.name(boss))
            shown.progress(ratio)
            shown.color(BossPlate.color(ratio))
            return
        }
        val bar = BossBar.bossBar(BossPlate.name(boss), ratio, BossPlate.color(ratio), BossBar.Overlay.PROGRESS)
        state.bossBar = bar
        // クライアントは追加順に並べるので、通知が出ていれば一度外して下の段に回す
        if (state.lastToastVisible) player.hideBossBar(state.toastBar)
        player.showBossBar(bar)
        if (state.lastToastVisible) player.showBossBar(state.toastBar)
    }

    private fun renderTopBar(
        player: Player,
        state: PlayerHudState,
        session: SessionService,
        baseDefense: BaseDefenseService,
        temperature: TemperatureService
    ) {
        val hp = baseDefense.hearthHp.roundToInt()
        val maxHp = baseDefense.hearthMaxHp.roundToInt().coerceAtLeast(1)
        val stage = session.currentStage
        val remaining = session.remainingSeconds
        val tempC = temperature.diagnose(player).effectiveTempC.roundToInt()

        val key = "$hp/$maxHp|${stage.name}|$remaining|$tempC|${state.tracker.current}"
        if (key == state.lastTopBarKey) return
        state.lastTopBarKey = key

        state.topBar.name(top(hp, maxHp, stage, remaining, tempC, state.tracker.current))
    }

    private fun top(hp: Int, max: Int, stage: SeasonStage, remaining: Int?, temp: Int, zone: ZoneDisplayMeta = ZoneDisplayMeta.BASE_TOWN): Component {
        val health = "$hp/$max"
        val time = formatStageTime(stage, remaining)
        return HudStrip("top").part(28, "hp_${(20.0 * hp / max).roundToInt().coerceIn(0, 20)}")
            .part(120, "stage_${stage.name.lowercase()}").text(113 - HudLayout.estimateTextWidthPx(health), health)
            .text(170, time, 0x295574).text(218, "$temp℃", 0x295574)
            .apply {
                if (zone == ZoneDisplayMeta.CAVE) text(257, zone.short, zone.color)
                else part(253, "zone_${zone.name.lowercase()}")
            }.build()
    }

    private fun warning(message: String, critical: Boolean = true): Component {
        val value = if (HudLayout.estimateTextWidthPx(message) <= 236) message else message.take(25) + "…"
        val width = HudLayout.estimateTextWidthPx(value)
        if (critical && width <= 88) return HudStrip("alert").text(18 + (90 - width) / 2, value, 0xfffbf2).build()
        val x = (288 - width) / 2
        return HudStrip(if (critical) "warning" else "event").text(x, value, if (critical) 0xfffbf2 else 0x295574).build()
    }

    private fun renderToastBar(player: Player, state: PlayerHudState) {
        val active = state.queue.current()
        if (active == null || (active.targetPlayerIds != null && player.uniqueId !in active.targetPlayerIds)) {
            if (state.lastToastVisible) {
                player.hideBossBar(state.toastBar)
                state.lastToastVisible = false
                state.lastToastId = -1L
            }
            return
        }

        if (state.lastToastId != active.id || !state.lastToastVisible) {
            val message = plainSerializer.serialize(active.toast.message)
            if (HudLayout.estimateTextWidthPx(message) > 236) player.sendMessage(active.toast.message)
            state.toastBar.name(warning(message, active.toast.priority == ToastPriority.CRITICAL))
            if (!state.lastToastVisible) {
                player.showBossBar(state.toastBar)
                state.lastToastVisible = true
            }
            state.lastToastId = active.id
        }
    }

    private fun renderActionBar(
        player: Player,
        state: PlayerHudState,
        temperature: TemperatureService
    ) {
        if (tickCounter < state.previewUntil) return
        val downed = downedSnapshotProvider(player.uniqueId)
        if (downed != null && downed.isDowned) {
            val pct = downed.reviveProgressPercent
            val sec = downed.emergencyCountdownSecondsRemaining
            val key = "downed|$pct|$sec"
            if (key == state.lastActionBarKey &&
                tickCounter - state.lastActionBarSentTick < HudLayout.ACTIONBAR_REFRESH_INTERVAL_TICKS) return
            val suffix = if (sec != null) " <gold>(救急搬送まで ${sec}秒)</gold>" else ""
            player.sendActionBar(
                net.kyori.adventure.text.minimessage.MiniMessage.miniMessage().deserialize(
                    "<red><bold>⚠ ダウン中！仲間の救助を待とう</bold></red> <yellow>[救助 ${pct}%]</yellow>$suffix"
                )
            )
            state.lastActionBarKey = key
            state.lastActionBarSentTick = tickCounter
            return
        }
        val frozen = temperature.isFrozen(player.uniqueId)
        val danger = if (frozen) DangerLevel.FROZEN else temperature.getDangerLevel(player.uniqueId)
        val pct = (if (frozen) temperature.getFrozenSnapshot(player).thawProgress * 100
            else temperature.getBodyTemperature(player.uniqueId)).roundToInt().coerceIn(0, 100)
        val blink = (tickCounter / 10L) % 2L == 0L
        val badge = when (danger) {
            DangerLevel.SAFE -> "safe"
            DangerLevel.CAUTION -> "caution"
            DangerLevel.WARNING -> "warning_badge"
            DangerLevel.CRITICAL -> "critical"
            DangerLevel.FROZEN -> "frozen"
        }
        val handler = weaponRegistry.resolveHeldWeapon(player)
        val isBeanGun = handler is BeanMachineGunHandler || handler?.weaponItemId == ItemId.BEAN_MACHINE_GUN
        var roasted = 0
        var fresh = 0
        var zunda = 0
        var beans = 0
        for (stack in player.inventory.contents) {
            if (stack == null || stack.type.isAir) continue
            when (skillService.identifyItem(stack)) {
                ItemId.ROASTED_MOCHI -> roasted += stack.amount
                ItemId.FRESH_MOCHI -> fresh += stack.amount
                ItemId.ZUNDA_MOCHI -> zunda += stack.amount
                ItemId.ROASTED_BEANS -> beans += stack.amount
                else -> Unit
            }
        }
        val ammo = (handler as? MochiLauncherHandler)?.selectedAmmo(player, fresh, roasted, zunda)
        val count = when {
            isBeanGun -> beans
            ammo == MochiAmmoType.FRESH -> fresh
            ammo == MochiAmmoType.ROASTED -> roasted
            ammo == MochiAmmoType.ZUNDA -> zunda
            else -> roasted + fresh + zunda
        }
        val cooldown = (handler as? MochiLauncherHandler)?.remainingMillis(player) ?: 0L
        val label = when {
            frozen -> "しゃがんでSOS"
            handler != null && player.gameMode == GameMode.CREATIVE -> "×∞"
            handler != null && count == 0 -> "弾切れ"
            cooldown > 0 -> "×$count 装填%.1fs".format(Locale.ROOT, cooldown / 1000.0)
            else -> "×$count"
        }
        val flash = blink && danger in listOf(DangerLevel.CRITICAL, DangerLevel.WARNING, DangerLevel.FROZEN)
        val warmerSeconds = if (frozen) 0 else
            (temperature as? TemperatureServiceImpl)?.handWarmerSeconds(player.uniqueId) ?: 0
        val key = "$warmerSeconds|$pct|$badge|${handler?.weaponItemId?.key}|${ammo?.name}|$label|$flash"
        if (key == state.lastActionBarKey &&
            tickCounter - state.lastActionBarSentTick < HudLayout.ACTIONBAR_REFRESH_INTERVAL_TICKS) return
        player.sendActionBar(TemperatureActionBar.build(pct, badge, label, flash, ammo, isBeanGun, warmerSeconds))
        state.lastActionBarKey = key
        state.lastActionBarSentTick = tickCounter
    }

    private fun renderSidebar(
        state: PlayerHudState,
        session: SessionService,
        baseDefense: BaseDefenseService
    ) {
        val pool = baseDefense.repairMaterialPool
        val broken = baseDefense.getBrokenBlocks().size
        val sleep = session.getSleepStatus()
        val sleepNotice = (session as? SessionServiceImpl)?.isSleepNoticeActive == true
        val stage = session.currentStage

        val (snow, dog) = allyCountProvider()
        sidebar(state, listOf("$pool/${HudLayout.REPAIR_POOL_DISPLAY_CAP}", broken.toString(), "$snow/2", "$dog/1",
            "${sleep.sleepingCount}/${sleep.requiredCount}人", stageObjectiveText(stage)), sleepNotice)
    }

    private fun sidebar(state: PlayerHudState, lines: List<String>, notice: Boolean) {
        val zone = (if (state.previewUntil > tickCounter) ZoneDisplayMeta.BASE_TOWN else state.tracker.current)
        val keys = lines + notice.toString() + zone.name
        if (state.lastSidebarKeys == keys) return
        val previous = state.lastSidebarKeys
        state.lastSidebarKeys = keys
        val parts = listOf("repair", "damage", "snow", "dog", "sleep", "goal")
        if (previous.isEmpty()) state.objective.getScore("padding").apply {
            score = parts.size * 2 + 3
            customName(HudStrip("side_pad").build())
            numberFormat(NumberFormat.blank())
        }
        if (zone.name != previous.lastOrNull()) state.objective.getScore("zone").apply {
            score = parts.size * 2 + 2
            val strip = if (zone == ZoneDisplayMeta.CAVE) HudStrip("side_pad").text(9, zone.title, zone.color)
                else HudStrip("side_zone_${zone.name.lowercase()}")
            customName(strip.build())
            numberFormat(NumberFormat.blank())
        }
        if (previous.isEmpty()) state.objective.getScore("zone_gap").apply {
            score = parts.size * 2 + 1
            customName(HudStrip("side_gap").build())
            numberFormat(NumberFormat.blank())
        }
        lines.forEachIndexed { i, value ->
            val noticeChanged = parts[i] == "sleep" && previous.getOrNull(lines.size) != notice.toString()
            if (value == previous.getOrNull(i) && !noticeChanged) return@forEachIndexed
            val score = state.objective.getScore("line_$i")
            score.score = (lines.size - i) * 2
            // スコアボードの行高は固定。項目間だけに余白と罫線を挿入する。
            if (i != parts.lastIndex && (previous.isEmpty() || i == 0)) {
                val gap = state.objective.getScore("gap_$i")
                gap.score = score.score - 1
                val strip = HudStrip(if (i == 0) "side_pad" else "side_gap")
                if (i == 0) {
                    val pool = value.substringBefore('/').toInt()
                    strip.part(18, "repair_${(20.0 * pool / HudLayout.REPAIR_POOL_DISPLAY_CAP).roundToInt().coerceIn(0, 20)}")
                }
                gap.customName(strip.build())
                gap.numberFormat(NumberFormat.blank())
            }
            val x = 148 - HudLayout.estimateTextWidthPx(value)
            score.customName(HudStrip("side_${parts[i]}").text(x, value,
                when (parts[i]) {
                    "damage" -> if (value == "0") 0x207455 else 0xc73822
                    "sleep" -> if (notice) 0xb93e20 else 0x4a3423
                    "goal" -> 0x924313
                    else -> 0x4a3423
                }).build())
            score.numberFormat(NumberFormat.blank())
        }
    }

    private fun playToastSound(player: Player, active: ToastQueue.ActiveToast) {
        val (sound, pitch) = when (active.toast.priority) {
            ToastPriority.CRITICAL -> Sound.BLOCK_NOTE_BLOCK_BASS to 0.75f
            ToastPriority.EVENT -> Sound.BLOCK_BELL_USE to 1.15f
            ToastPriority.INFO -> Sound.BLOCK_NOTE_BLOCK_CHIME to 1.2f
        }
        player.playSound(player.location, sound, 0.85f, pitch)
    }

    private fun stageObjectiveText(stage: SeasonStage): String = when (stage) {
        SeasonStage.SHIWASU -> "資源調達と強化"
        SeasonStage.SHOGATSU -> "拠点防衛と修復"
        SeasonStage.SETSUBUN -> "雪鬼を討伐せよ"
        SeasonStage.RISSHUN -> "春を取り戻した！"
    }

    private fun formatStageTime(stage: SeasonStage, remainingSeconds: Int?): String {
        if (stage == SeasonStage.RISSHUN) return "春の朝"
        if (!stage.hasTimeLimit || remainingSeconds == null) return "∞ ボス戦"
        val safe = remainingSeconds.coerceAtLeast(0)
        val minutes = safe / 60
        val seconds = safe % 60
        return "%02d:%02d".format(minutes, seconds)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        detachPlayer(event.player)
    }
}
