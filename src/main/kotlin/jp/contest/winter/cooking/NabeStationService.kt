package jp.contest.winter.cooking

import jp.contest.winter.core.SessionStatsTracker

import jp.contest.winter.api.BaseDefenseService
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.SkillId
import jp.contest.winter.api.StationType
import jp.contest.winter.api.WinterService
import jp.contest.winter.skill.SkillServiceImpl
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.Interaction
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask

/**
 * 体験型大鍋調理システム（共有5tickスケジューラ＋4ワールド切替状態保持）。
 */
class NabeStationService(
    private val plugin: JavaPlugin,
    private val configProvider: () -> GameConfig,
    private val sessionProvider: () -> SessionService,
    private val mapStageService: MapStageService,
    private val baseDefenseService: BaseDefenseService,
    private val skillService: SkillServiceImpl,
    private val chunkTickets: jp.contest.winter.world.ChunkTicketRegistry,
    private val mochiUsuStation: MochiUsuStation
) : WinterService, Listener {

    private val config: GameConfig get() = configProvider()

    private val mm = MiniMessage.miniMessage()
    internal var stats: SessionStatsTracker? = null
    private val states = linkedMapOf<String, NabeState>()
    private val views = linkedMapOf<String, NabeStationView>()

    private var tickTask: BukkitTask? = null
    private var tickCounter: Long = 0L

    override fun onEnable() {
        config.mapAnchors.nabePots.forEach { anchor ->
            states[anchor.id] = NabeState(anchor.id)
            views[anchor.id] = NabeStationView(anchor.id, anchor.point)
        }
        mapStageService.registerBlackoutHook(
            id = "winter_nabe_sync",
            priority = 60
        ) { _, _, targetWorld ->
            syncAnchorsAndRespawn(targetWorld, sessionProvider().sessionId)
        }
        startTickScheduler()
    }

    override fun onDisable() {
        stopTickScheduler()
        mapStageService.unregisterBlackoutHook("winter_nabe_sync")
        despawnAll()
    }

    fun spawnAll(world: World, sessionId: String) {
        try {
            for ((id, view) in views) {
                chunkTickets.hold("nabe:$id", view.anchor.toLocation(world), 0.0)
                view.spawn(world, sessionId, states.getValue(id))
            }
        } catch (e: Exception) {
            despawnAll()
            throw e
        }
    }

    fun respawnAllInWorld(targetWorld: World, sessionId: String) {
        despawnAll()
        spawnAll(targetWorld, sessionId)
    }

    /**
     * config/map-anchors.yml の最新アンカーへ views を同期し、
     * 既存の NabeState を保持したまま旧エンティティ破棄 → 新位置へ即再配置する。
     */
    fun syncAnchorsAndRespawn(world: World, sessionId: String) {
        despawnAll()
        val updatedViews = linkedMapOf<String, NabeStationView>()
        config.mapAnchors.nabePots.forEach { anchor ->
            updatedViews[anchor.id] = NabeStationView(anchor.id, anchor.point)
        }
        states.syncStations(updatedViews.keys, ::NabeState)
        views.clear()
        views.putAll(updatedViews)
        spawnAll(world, sessionId)
    }

    fun despawnAll() {
        views.forEach { (id, view) ->
            view.despawn()
            chunkTickets.release("nabe:$id")
        }
    }

    fun resetAll() {
        val world = mapStageService.getWorld(sessionProvider().currentStage)
        val sessionId = sessionProvider().sessionId
        for ((id, state) in states) {
            state.reset()
            val view = views[id] ?: continue
            if (world != null && view.isSpawned()) {
                view.syncIngredientDisplays(world, sessionId, state.ingredients)
                view.updateStatusIfDirty(state)
            }
        }
    }

    fun forceComplete(stationId: String = states.keys.firstOrNull() ?: "nabe_main"): Boolean {
        val state = states[stationId] ?: return false
        val teamCookLv = resolveTeamMaxCookingLevel()
        val completed = state.forceComplete { skillService.matchCookingRecipe(it, teamCookLv) }
        if (completed) {
            stats?.completeNabe()
            val view = views[stationId]
            val world = mapStageService.getWorld(sessionProvider().currentStage)
            if (view != null && world != null && view.isSpawned()) {
                view.syncIngredientDisplays(world, sessionProvider().sessionId, state.ingredients)
                view.updateStatusIfDirty(state)
                val loc = view.anchor.toLocation(world).add(0.0, 1.1, 0.0)
                world.spawnParticle(Particle.END_ROD, loc, 16, 0.35, 0.3, 0.35, 0.05)
                world.playSound(loc, Sound.BLOCK_BELL_USE, 0.9f, 1.35f)
            }
        }
        return completed
    }

    fun getState(stationId: String): NabeState? = states[stationId]

    /**
     * オンライン参加者（未開始時は全オンラインプレイヤー）の中で最大の料理スキルLvを返す。
     */
    private fun resolveTeamMaxCookingLevel(): Int {
        val participants = sessionProvider().getParticipants()
        val ids = if (participants.isNotEmpty()) {
            participants.filter { Bukkit.getPlayer(it) != null }
        } else {
            Bukkit.getOnlinePlayers().map { it.uniqueId }
        }
        return ids.maxOfOrNull { skillService.getSkillLevel(it, SkillId.COOKING) } ?: 1
    }

    private fun startTickScheduler() {
        stopTickScheduler()
        tickTask = Bukkit.getScheduler().runTaskTimer(
            plugin,
            Runnable { tickLoop() },
            NabeLayout.TICK_INTERVAL,
            NabeLayout.TICK_INTERVAL
        )
    }

    private fun stopTickScheduler() {
        tickTask?.cancel()
        tickTask = null
    }

    private fun tickLoop() {
        tickCounter++
        mochiUsuStation.tick(NabeLayout.TICK_INTERVAL)
        val activeWorld = mapStageService.getWorld(sessionProvider().currentStage) ?: return
        val maxHp = baseDefenseService.hearthMaxHp
        val hpRatio = if (maxHp > 0.0) (baseDefenseService.hearthHp / maxHp).coerceIn(0.0, 1.0) else 0.0

        val teamCookLv = resolveTeamMaxCookingLevel()
        for ((id, state) in states) {
            val view = views[id] ?: continue
            if (!view.isSpawned()) continue

            val event = state.tick(NabeLayout.TICK_INTERVAL, hpRatio) {
                skillService.matchCookingRecipe(it, teamCookLv)
            }

            if (state.ingredients.isNotEmpty() && !state.completed && tickCounter % 2L == 0L) {
                val loc = view.anchor.toLocation(activeWorld).add(0.0, 1.0, 0.0)
                activeWorld.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, loc, 1, 0.15, 0.1, 0.15, 0.01)
                if (state.stirWindowActive) {
                    activeWorld.spawnParticle(Particle.FLAME, loc, 3, 0.2, 0.1, 0.2, 0.02)
                }
            }

            when (event) {
                NabeTickEvent.STIR_WINDOW_STARTED -> {
                    val loc = view.anchor.toLocation(activeWorld).add(0.0, 1.0, 0.0)
                    activeWorld.playSound(loc, Sound.BLOCK_LAVA_POP, 1.0f, 1.2f)
                }
                NabeTickEvent.COMPLETED -> {
                    stats?.completeNabe()
                    val loc = view.anchor.toLocation(activeWorld).add(0.0, 1.1, 0.0)
                    activeWorld.spawnParticle(Particle.END_ROD, loc, 18, 0.35, 0.3, 0.35, 0.05)
                    activeWorld.playSound(loc, Sound.BLOCK_BELL_USE, 0.9f, 1.3f)
                }
                else -> Unit
            }

            view.animateFloatingItems(tickCounter)
            view.updateStatusIfDirty(state)
        }
    }

    @EventHandler
    fun onNabeInteract(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val entity = event.rightClicked as? Interaction ?: return
        val type = entity.persistentDataContainer.get(PdcKeys.STATION_TYPE, PersistentDataType.STRING)
        if (type != StationType.NABE_POT.name) return

        event.isCancelled = true
        val stationId = entity.persistentDataContainer.get(PdcKeys.STATION_ID, PersistentDataType.STRING) ?: return
        val state = states[stationId] ?: return
        val view = views[stationId] ?: return
        val player = event.player
        val world = entity.world
        val sessionId = sessionProvider().sessionId

        // 1. 完成済みなら料理を回収
        if (state.completed) {
            collectCompletedDish(player, state, view, world, sessionId)
            return
        }

        // 2. 混ぜタイミング中ならかき混ぜ成功
        if (state.stirWindowActive) {
            if (state.tryStir()) {
                stats?.assistCooking(player.uniqueId)
                val loc = entity.location.clone().add(0.0, 1.0, 0.0)
                world.spawnParticle(Particle.HEART, loc, 5, 0.3, 0.25, 0.3, 0.02)
                world.playSound(loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.35f)
                player.sendActionBar(
                    mm.deserialize("<gold><bold>混ぜ成功！</bold></gold> <yellow>品質ランク ${state.qualityTier}（進行UP）</yellow>")
                )
                view.updateStatusIfDirty(state)
            }
            return
        }

        // 3. 食材投入
        val held = player.inventory.itemInMainHand
        val ingredientId = skillService.resolveNabeIngredient(held)
        if (ingredientId == null) {
            player.sendActionBar(mm.deserialize("<gray>雪中野菜・薪・スクラップ・つきたて餅を持って右クリックで投入</gray>"))
            return
        }

        if (!state.addIngredient(ingredientId)) {
            player.sendActionBar(mm.deserialize("<yellow>鍋はいっぱいです（最大4枠）</yellow>"))
            return
        }
        stats?.assistCooking(player.uniqueId)

        if (held.amount <= 1) {
            player.inventory.setItemInMainHand(null)
        } else {
            held.amount -= 1
        }

        val loc = entity.location.clone().add(0.0, 0.95, 0.0)
        world.spawnParticle(Particle.SPLASH, loc, 10, 0.25, 0.15, 0.25, 0.05)
        world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, loc, 3, 0.2, 0.15, 0.2, 0.02)
        world.playSound(loc, Sound.ENTITY_GENERIC_SPLASH, 0.8f, 1.15f)
        player.sendActionBar(
            mm.deserialize("<green>${ingredientId.displayName} を投入しました</green> <gray>(${state.ingredients.size}/${NabeState.MAX_SLOTS})</gray>")
        )
        view.syncIngredientDisplays(world, sessionId, state.ingredients)
        view.updateStatusIfDirty(state)
    }

    private fun collectCompletedDish(
        player: Player,
        state: NabeState,
        view: NabeStationView,
        world: World,
        sessionId: String
    ) {
        val recipe = state.completedRecipeId?.let { id ->
            skillService.getExtendedRecipes(SkillId.COOKING).firstOrNull { it.entry.id == id }
        }
        val rewardStack = if (recipe != null) {
            skillService.createItem(recipe.entry.resultItem, recipe.entry.resultAmount, state.qualityTier)
        } else {
            skillService.createYaminabe(1, state.qualityTier)
        }
        val expReward = recipe?.expReward ?: 15

        val leftovers = player.inventory.addItem(rewardStack)
        leftovers.values.forEach { world.dropItemNaturally(player.location, it) }

        val dishName = recipe?.entry?.resultItem?.displayName ?: "温かい闇鍋"
        player.playSound(player.location, Sound.ENTITY_ITEM_PICKUP, 0.9f, 1.15f)
        player.sendActionBar(
            mm.deserialize("<gold>完成！</gold> <white>$dishName</white> <gray>を受け取りました (+${expReward} EXP)</gray>")
        )
        skillService.addSkillExp(player, SkillId.COOKING, expReward)

        state.reset()
        view.syncIngredientDisplays(world, sessionId, state.ingredients)
        view.updateStatusIfDirty(state)
    }
}

/** 番号が変わっても同じ設備の進行度を維持し、撤去した設備だけを忘れる。 */
internal fun <K, V : Any> MutableMap<K, V>.syncStations(keys: Collection<K>, create: (K) -> V) {
    this.keys.retainAll(keys.toSet())
    for (key in keys) if (key !in this) this[key] = create(key)
}
