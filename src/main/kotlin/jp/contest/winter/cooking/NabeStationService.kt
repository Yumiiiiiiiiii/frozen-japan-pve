package jp.contest.winter.cooking

import jp.contest.winter.core.springDisplay
import jp.contest.winter.core.SessionStatsTracker

import jp.contest.winter.api.BaseDefenseService
import jp.contest.winter.api.GameConfig
import jp.contest.winter.api.GamePhase
import jp.contest.winter.api.ItemId
import jp.contest.winter.api.TemperatureService
import jp.contest.winter.api.MapStageService
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.RecipeEntry
import jp.contest.winter.api.SessionService
import jp.contest.winter.api.SkillId
import jp.contest.winter.api.StationType
import jp.contest.winter.api.WinterService
import jp.contest.winter.skill.SkillServiceImpl
import jp.contest.winter.core.SessionDrops
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.Interaction
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID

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
    private val mochiUsuStation: MochiUsuStation,
    private val temperature: TemperatureService,
    private val isDowned: (UUID) -> Boolean,
    private val openRecipes: (Player, UUID) -> Unit
) : WinterService, Listener {

    private val config: GameConfig get() = configProvider()

    private val mm = MiniMessage.miniMessage()
    internal var stats: SessionStatsTracker? = null
    private val states = linkedMapOf<String, NabeState>()
    private val views = linkedMapOf<String, NabeStationView>()
    private var spawnedWorld: UUID? = null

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
        ) { _, to, targetWorld ->
            if (to == jp.contest.winter.api.SeasonStage.RISSHUN) return@registerBlackoutHook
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
                val state = states.getValue(id)
                view.spawn(world, sessionId, state, prediction(state))
            }
            spawnedWorld = world.uid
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
            updatedViews[anchor.id] = NabeStationView(anchor.id, anchor.point, sessionProvider().springDisplay)
        }
        states.syncStations(updatedViews.keys, ::NabeState)
        views.clear()
        views.putAll(updatedViews)
        spawnAll(world, sessionId)
    }

    fun despawnAll() {
        spawnedWorld = null
        views.forEach { (id, view) ->
            view.despawn()
            chunkTickets.release("nabe:$id")
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onWorldUnload(event: WorldUnloadEvent) {
        if (spawnedWorld == event.world.uid) despawnAll()
    }

    @EventHandler
    fun onWorldLoad(event: WorldLoadEvent) {
        val game = sessionProvider()
        if (spawnedWorld == null && game.phase == GamePhase.ACTIVE &&
            mapStageService.getWorld(game.currentStage) == event.world) spawnAll(event.world, game.sessionId)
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
     * チームの最大料理Lvを返す。切断中の参加者も同じ試合のチームに含める。
     */
    internal fun resolveTeamMaxCookingLevel(): Int {
        val participants = sessionProvider().getParticipants()
        val ids = if (participants.isNotEmpty()) {
            participants
        } else {
            Bukkit.getOnlinePlayers().map { it.uniqueId }
        }
        return ids.maxOfOrNull { skillService.getSkillLevel(it, SkillId.COOKING) } ?: 1
    }

    private fun prediction(state: NabeState, level: Int = resolveTeamMaxCookingLevel()): String {
        if (state.completed || state.ingredients.isEmpty()) return ""
        return NabeRecipeLogic.prediction(state.ingredients, skillService.getExtendedRecipes(SkillId.COOKING), level)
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
        val game = sessionProvider()
        if (game.phase != GamePhase.ACTIVE) return
        val activeWorld = mapStageService.getWorld(game.currentStage) ?: return
        if (spawnedWorld != activeWorld.uid) return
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
            view.updateStatusIfDirty(state, prediction(state, teamCookLv))
        }
    }

    @EventHandler(ignoreCancelled = true)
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
        val game = sessionProvider()
        if (game.springDisplay || !ownsPot(view, entity, player, game)) return
        val sessionId = game.sessionId

        val held = player.inventory.itemInMainHand
        if (NabeRecipeLogic.opensBook(state, player.isSneaking, held.type.isAir)) {
            openRecipes(player, entity.uniqueId)
            return
        }

        NabeRecipeLogic.accessIssue(
            player.location.distanceSquared(entity.location), game.phase == GamePhase.ACTIVE,
            player.uniqueId in game.getParticipants(), incapacitated(player)
        )?.let {
            player.sendActionBar(Component.text(it.message))
            return
        }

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
                view.updateStatusIfDirty(state, prediction(state))
            }
            return
        }

        // 3. 食材投入
        val ingredientId = skillService.resolveNabeIngredient(held)
        if (ingredientId == null) {
            player.sendActionBar(mm.deserialize("<gray>食材や薪などの材料を持って大鍋を右クリックで投入</gray>"))
            return
        }

        val slot = player.inventory.heldItemSlot
        if (!putIngredients(player, state, view, entity, mapOf(ingredientId to 1), slot..slot)) {
            player.sendActionBar(mm.deserialize("<yellow>鍋はいっぱいです（最大4枠）</yellow>"))
        }
    }

    private data class TransferTarget(val state: NabeState, val view: NabeStationView, val entity: Interaction)

    private val reopenPot = NabeTransferIssue(NabeTransferIssue.Reason.POT, "大鍋を開き直してください")

    // 開いたときの Interaction に限定し、暗転や再配置をまたいだ操作を受け付けない。
    private fun transferTarget(player: Player, pot: UUID): TransferTarget? {
        val game = sessionProvider()
        val entity = Bukkit.getEntity(pot) as? Interaction ?: return null
        val pdc = entity.persistentDataContainer
        val id = pdc.get(PdcKeys.STATION_ID, PersistentDataType.STRING) ?: return null
        val state = states[id] ?: return null
        val view = views[id] ?: return null
        if (!ownsPot(view, entity, player, game)) return null
        return TransferTarget(state, view, entity)
    }

    internal fun transferIssue(
        player: Player, pot: UUID, recipe: RecipeEntry, counts: Map<ItemId, Int>, level: Int
    ): NabeTransferIssue? {
        val target = transferTarget(player, pot) ?: return reopenPot
        return transferIssue(player, target, recipe, counts, level)
    }

    private fun transferIssue(
        player: Player, target: TransferTarget, recipe: RecipeEntry, counts: Map<ItemId, Int>, level: Int
    ): NabeTransferIssue? {
        val game = sessionProvider()
        return NabeRecipeLogic.transferIssue(
            target.state, recipe, counts, level,
            player.location.distanceSquared(target.entity.location), game.phase == GamePhase.ACTIVE,
            player.uniqueId in game.getParticipants(), incapacitated(player)
        ) { items -> skillService.matchCookingRecipe(items, level)?.entry }
    }

    internal fun transferRecipe(player: Player, pot: UUID, recipeId: String): String? {
        val target = transferTarget(player, pot) ?: return reopenPot.message
        val recipe = skillService.getRecipes(SkillId.COOKING).singleOrNull { it.id.equals(recipeId, true) }
            ?: return "このレシピは利用できません"
        val level = resolveTeamMaxCookingLevel()
        val counts = skillService.buildInventoryItemCounts(player, SkillId.COOKING)
        transferIssue(player, target, recipe, counts, level)?.let { return it.message }
        return if (putIngredients(player, target.state, target.view, target.entity, recipe.ingredients, 0 until player.inventory.size))
            null else "大鍋または所持素材を確認してください"
    }

    private fun incapacitated(player: Player) =
        !player.isOnline || player.isDead || player.gameMode == GameMode.SPECTATOR || player.gameMode == GameMode.CREATIVE ||
            temperature.isFrozen(player.uniqueId) || isDowned(player.uniqueId)

    private fun ownsPot(view: NabeStationView, entity: Interaction, player: Player, game: SessionService) =
        entity.isValid && view.ownsInteraction(entity.uniqueId) &&
            entity.persistentDataContainer.get(PdcKeys.SESSION_ID, PersistentDataType.STRING) == game.sessionId &&
            player.world == entity.world && entity.world == mapStageService.getWorld(game.currentStage)

    private fun putIngredients(
        player: Player, state: NabeState, view: NabeStationView, entity: Interaction,
        cost: Map<ItemId, Int>, slots: IntRange
    ): Boolean {
        val inv = player.inventory
        val remaining = cost.toMutableMap()
        val before = mutableMapOf<Int, ItemStack>()
        val after = mutableMapOf<Int, ItemStack?>()
        val items = mutableListOf<ItemId>()
        for (slot in slots) {
            val stack = inv.getItem(slot) ?: continue
            val id = skillService.resolveNabeIngredient(stack) ?: continue
            val need = remaining[id] ?: continue
            val take = minOf(stack.amount, need)
            before[slot] = stack.clone()
            after[slot] = if (take == stack.amount) null else stack.clone().apply { amount -= take }
            repeat(take) { items.add(id) }
            if (take == need) remaining.remove(id) else remaining[id] = need - take
            if (remaining.isEmpty()) break
        }
        if (remaining.isNotEmpty() || state.completed || state.ingredients.size + items.size > NabeState.MAX_SLOTS)
            return false

        // 全枠を確定してから消費し、投入できなければ代用品や品質も含め元のスロットへ戻す。
        var added = false
        try {
            after.forEach { (slot, stack) -> inv.setItem(slot, stack) }
            added = state.addIngredients(items)
        } finally {
            if (!added) before.forEach { (slot, stack) -> inv.setItem(slot, stack) }
        }
        if (!added) return false

        val world = entity.world
        val loc = entity.location.clone().add(0.0, 0.95, 0.0)
        repeat(items.size) {
            stats?.assistCooking(player.uniqueId)
            world.spawnParticle(Particle.SPLASH, loc, 10, 0.25, 0.15, 0.25, 0.05)
            world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, loc, 3, 0.2, 0.15, 0.2, 0.02)
            world.playSound(loc, Sound.ENTITY_GENERIC_SPLASH, 0.8f, 1.15f)
        }
        val name = items.singleOrNull()?.displayName ?: "材料${items.size}個"
        player.sendActionBar(
            mm.deserialize("<green>$name を投入しました</green> <gray>(${state.ingredients.size}/${NabeState.MAX_SLOTS})</gray>")
        )
        view.syncIngredientDisplays(world, sessionProvider().sessionId, state.ingredients)
        view.updateStatusIfDirty(state, prediction(state))
        return true
    }

    private fun collectCompletedDish(
        player: Player,
        state: NabeState,
        view: NabeStationView,
        world: World,
        sessionId: String
    ) {
        val dish = state.takeDish() ?: return
        val recipe = dish.recipe
        val rewardStack = if (recipe != null) {
            skillService.createItem(recipe.entry.resultItem, recipe.entry.resultAmount, dish.qualityTier)
        } else {
            skillService.createYaminabe(1, dish.qualityTier)
        }
        val expReward = dish.expReward

        val leftovers = player.inventory.addItem(rewardStack)
        leftovers.values.forEach { SessionDrops.drop(world, player.location, it, sessionId) }

        val dishName = recipe?.entry?.resultItem?.displayName ?: "温かい闇鍋"
        player.playSound(player.location, Sound.ENTITY_ITEM_PICKUP, 0.9f, 1.15f)
        val expNote = if (expReward > 0) " (+${expReward} EXP)" else ""
        player.sendActionBar(mm.deserialize("<gold>完成！</gold> <white>$dishName</white> <gray>を受け取りました$expNote</gray>"))
        if (expReward > 0) skillService.addSkillExp(player, SkillId.COOKING, expReward)

        view.syncIngredientDisplays(world, sessionId, state.ingredients)
        view.updateStatusIfDirty(state)
    }
}

/** 番号が変わっても同じ設備の進行度を維持し、撤去した設備だけを忘れる。 */
internal fun <K, V : Any> MutableMap<K, V>.syncStations(keys: Collection<K>, create: (K) -> V) {
    this.keys.retainAll(keys.toSet())
    for (key in keys) if (key !in this) this[key] = create(key)
}
