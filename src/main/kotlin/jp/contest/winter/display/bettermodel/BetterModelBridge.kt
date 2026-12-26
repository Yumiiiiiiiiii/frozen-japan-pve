package jp.contest.winter.display.bettermodel

import kr.toxicity.model.api.BetterModel
import kr.toxicity.model.api.animation.AnimationIterator
import kr.toxicity.model.api.animation.AnimationModifier
import kr.toxicity.model.api.bukkit.platform.BukkitAdapter
import kr.toxicity.model.api.tracker.DummyTracker
import kr.toxicity.model.api.tracker.EntityHideOption
import kr.toxicity.model.api.tracker.EntityTracker
import kr.toxicity.model.api.tracker.ModelScaler
import kr.toxicity.model.api.tracker.Tracker
import kr.toxicity.model.api.tracker.TrackerModifier
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import java.util.UUID
import java.util.logging.Logger

/**
 * BetterModel 3.8.0 導入環境向けの [ModelBridge] 実装。
 * このクラスのみが `kr.toxicity.model.*` を import する（未導入環境ではロードされない）。
 */
class BetterModelBridge(
    private val logger: Logger
) : ModelBridge {

    private data class EntityEntry(
        val entityId: UUID,
        val modelId: String,
        val worldName: String,
        val tracker: EntityTracker
    )

    private data class PropEntry(
        val key: String,
        val modelId: String,
        var worldName: String,
        val tracker: DummyTracker
    )

    private val entityTrackers = linkedMapOf<UUID, EntityEntry>()
    private val propTrackers = linkedMapOf<String, PropEntry>()
    private val playback = AnimationPlaybackTracker()

    /*
     * BetterModel の sight-trace は、視界外と判定した視聴者にアニメーション更新を送らない。
     * 更新は変化分だけで、誰か1人が受け取ると送信済みになる。部位は大きさ0で生成されて最初の更新で
     * 本来の大きさになるため、その瞬間に別の方向を見ていた視聴者には、動かない部位（待機中の脚や腰）が
     * 消えたままになる。モデルごとに無効化し、追跡中の全員へ同じ更新を送る。
     */
    private val trackerModifier = TrackerModifier.DEFAULT.toBuilder().sightTrace(false).build()

    override val isAvailable: Boolean = true

    override fun isModelLoaded(modelId: String): Boolean =
        runCatching { BetterModel.modelOrNull(modelId) != null }.getOrDefault(false)

    override fun getLoadedModelIds(): Set<String> =
        runCatching { BetterModel.modelKeys().toSet() }.getOrDefault(emptySet())

    override fun getModelAnimationNames(modelId: String): Set<String> =
        runCatching {
            BetterModel.modelOrNull(modelId)?.animations()?.keys?.toSet() ?: emptySet()
        }.getOrDefault(emptySet())

    override fun attachEntityModel(entity: Entity, modelId: String, scale: Float): Boolean {
        var createdTracker: EntityTracker? = null
        return try {
            val renderer = BetterModel.modelOrNull(modelId) ?: return false
            detachModel(entity)
            val hideBase = EntityHideOption(true, true, true, false)
            val safeScale = scale.takeIf { it.isFinite() && it > 0f } ?: 1.0f
            val tracker = renderer.getOrCreate(BukkitAdapter.adapt(entity), trackerModifier) { created ->
                createdTracker = created
                created.scaler(ModelScaler.value(safeScale))
                // 配信開始前に検証し、モデルを受信した視聴者にだけ非表示を適用する。
                created.hideOption(
                    if (!created.isClosed && created.bones().isNotEmpty()) hideBase else EntityHideOption.FALSE
                )
            }
            createdTracker = tracker
            if (tracker.isClosed || tracker.bones().isEmpty()) {
                closeQuietly(tracker)
                return false
            }
            // BetterModel がモデルを配信した視聴者にだけベース非表示を適用する。
            // 未配信の視聴者にはバニラ表示が残る。
            tracker.hideOption(hideBase)
            entityTrackers[entity.uniqueId] = EntityEntry(entity.uniqueId, modelId, entity.world.name, tracker)
            true
        } catch (t: Throwable) {
            createdTracker?.let(::closeQuietly)
            logger.warning("[BetterModelBridge] モデル '$modelId' を ${entity.uniqueId} に適用できません: ${t.message}")
            false
        }
    }

    override fun hasEntityModel(entityId: UUID): Boolean {
        val entry = entityTrackers[entityId] ?: return false
        if (!entry.tracker.isClosed) return true
        detachModel(entityId)
        return false
    }

    override fun getAttachedModelId(entityId: UUID): String? =
        entityTrackers[entityId]?.takeUnless { it.tracker.isClosed }?.modelId

    override fun updateEntityScale(entityId: UUID, scale: Float) {
        entityTrackers[entityId]?.tracker?.takeUnless { it.isClosed }?.scaler(ModelScaler.value(scale))
    }

    override fun spawnPropModel(key: String, location: Location, modelId: String, yaw: Float): Boolean {
        val world = location.world ?: return false
        val renderer = BetterModel.modelOrNull(modelId) ?: return false
        removePropModel(key)

        return try {
            val loc = Location(world, location.x, location.y, location.z, yaw, 0f)
            val tracker = renderer.create(BukkitAdapter.adapt(loc), trackerModifier)
            propTrackers[key] = PropEntry(
                key = key,
                modelId = modelId,
                worldName = world.name,
                tracker = tracker
            )
            // DummyTracker は生成直後に明示的に spawn(player) を送らないとクライアントに表示されない
            for (player in world.players) {
                if (player.isOnline) {
                    try {
                        tracker.spawn(BukkitAdapter.adapt(player))
                    } catch (_: Throwable) {
                        // Ignore per-player packet send errors safely
                    }
                }
            }
            true
        } catch (t: Throwable) {
            logger.warning("[BetterModelBridge] Failed to spawn prop '$modelId' (key=$key): ${t.message}")
            false
        }
    }

    override fun movePropModel(key: String, location: Location, yaw: Float) {
        val entry = propTrackers[key] ?: return
        val world = location.world ?: return
        if (entry.tracker.isClosed) {
            propTrackers.remove(key)
            playback.clearTarget("prop:$key")
            return
        }
        try {
            val loc = Location(world, location.x, location.y, location.z, yaw, 0f)
            entry.worldName = world.name
            entry.tracker.location(BukkitAdapter.adapt(loc))
        } catch (_: Throwable) {
            // Ignore transient world unload moves safely
        }
    }

    override fun removePropModel(key: String): Boolean {
        playback.clearTarget("prop:$key")
        val entry = propTrackers.remove(key) ?: return false
        closeQuietly(entry.tracker)
        return true
    }

    override fun hasPropModel(key: String): Boolean = propTrackers.containsKey(key)

    override fun getPropModelId(propKey: String): String? = propTrackers[propKey]?.modelId

    override fun getActivePropKeys(): Set<String> = propTrackers.keys.toSet()

    override fun syncPropsForPlayer(player: Player) {
        if (!player.isOnline) return
        val worldName = player.world.name
        val adapted = BukkitAdapter.adapt(player)
        for (entry in propTrackers.values) {
            if (entry.worldName != worldName || entry.tracker.isClosed) continue
            try {
                if (!entry.tracker.isSpawned(player.uniqueId)) {
                    entry.tracker.spawn(adapted)
                }
            } catch (_: Throwable) {
                // Ignore per-player packet send errors safely
            }
        }
    }

    override fun playAnimation(
        entity: Entity,
        animationName: String,
        loop: Boolean?,
        forceRestart: Boolean,
        speed: Float
    ): Boolean {
        val entry = entityTrackers[entity.uniqueId] ?: return false
        if (entry.tracker.isClosed) {
            entityTrackers.remove(entity.uniqueId)
            playback.clearTarget("entity:${entity.uniqueId}")
            return false
        }
        return playOnTracker(
            targetKey = "entity:${entity.uniqueId}",
            modelId = entry.modelId,
            tracker = entry.tracker,
            animationName = animationName,
            loop = loop,
            forceRestart = forceRestart,
            speed = speed
        )
    }

    override fun playAnimation(
        propKey: String,
        animationName: String,
        loop: Boolean?,
        forceRestart: Boolean
    ): Boolean {
        val entry = propTrackers[propKey] ?: return false
        if (entry.tracker.isClosed) {
            propTrackers.remove(propKey)
            playback.clearTarget("prop:$propKey")
            return false
        }
        return playOnTracker(
            targetKey = "prop:$propKey",
            modelId = entry.modelId,
            tracker = entry.tracker,
            animationName = animationName,
            loop = loop,
            forceRestart = forceRestart,
            speed = 1.0f
        )
    }

    private fun playOnTracker(
        targetKey: String,
        modelId: String,
        tracker: Tracker,
        animationName: String,
        loop: Boolean?,
        forceRestart: Boolean,
        speed: Float
    ): Boolean {
        val anim = tracker.renderer().animation(animationName).orElse(null)
        if (anim == null) {
            if (playback.shouldWarnMissing(modelId, animationName)) {
                logger.warning("[BetterModelBridge] Animation '$animationName' not found in model '$modelId'.")
            }
            return false
        }

        val targetType: AnimationIterator.Type = when (loop) {
            true -> AnimationIterator.Type.LOOP
            false -> AnimationIterator.Type.PLAY_ONCE
            null -> anim.loop()
        }
        val mode = when (targetType) {
            AnimationIterator.Type.LOOP -> PlaybackLoopMode.LOOP
            AnimationIterator.Type.HOLD_ON_LAST -> PlaybackLoopMode.HOLD
            AnimationIterator.Type.PLAY_ONCE -> PlaybackLoopMode.ONCE
        }

        val decision = playback.recordPlayAttempt(targetKey, animationName, mode, forceRestart)
        if (!decision.shouldPlay) {
            return false
        }

        return try {
            // 直前のカスタムアニメを停止して PriorityMap 内の残留競合を防ぐ
            decision.previousAnimationToStop?.let { prev ->
                try {
                    tracker.stopAnimation(prev)
                } catch (_: Throwable) {
                    // Ignore stop failures
                }
            }
            val safeSpeed = speed.takeIf { it.isFinite() && it > 0f } ?: 1.0f
            // priority(10) を指定して組み込み idle / walk (priority=0) より優先させる
            val modifier = AnimationModifier.builder()
                .type(targetType)
                .priority(10)
                .speed(safeSpeed)
                .override(true)
                .build()
            val played = when (mode) {
                PlaybackLoopMode.LOOP, PlaybackLoopMode.HOLD -> tracker.animate(anim, modifier)
                PlaybackLoopMode.ONCE -> tracker.animate(anim, modifier) {
                    playback.onOneShotFinished(targetKey, animationName)
                }
            }
            if (!played) {
                playback.onStopped(targetKey, animationName)
            }
            played
        } catch (t: Throwable) {
            playback.onStopped(targetKey, animationName)
            logger.warning("[BetterModelBridge] Failed to play animation '$animationName' on '$modelId': ${t.message}")
            false
        }
    }

    override fun stopAnimation(entity: Entity, animationName: String): Boolean {
        val entry = entityTrackers[entity.uniqueId] ?: return false
        playback.onStopped("entity:${entity.uniqueId}", animationName)
        return runCatching { entry.tracker.stopAnimation(animationName) }.getOrDefault(false)
    }

    override fun stopAnimation(propKey: String, animationName: String): Boolean {
        val entry = propTrackers[propKey] ?: return false
        playback.onStopped("prop:$propKey", animationName)
        return runCatching { entry.tracker.stopAnimation(animationName) }.getOrDefault(false)
    }

    override fun animationTicks(entity: Entity, animationName: String): Long? {
        val entry = entityTrackers[entity.uniqueId] ?: return null
        val animation = entry.tracker.renderer().animation(animationName).orElse(null) ?: return null
        return kotlin.math.ceil(animation.length() * 20.0f - 0.001f).toLong()
    }

    override fun getBoneWorldLocation(entity: Entity, boneName: String): Location? {
        val entry = entityTrackers[entity.uniqueId] ?: return null
        if (entry.tracker.isClosed) return null
        return try {
            val bone = entry.tracker.bone(boneName) ?: return null
            // RenderedBone.worldPosition() はトラッカー原点からの相対オフセットを返すため、基準座標を加算する
            val offset = bone.worldPosition()
            if (!offset.x.isFinite() || !offset.y.isFinite() || !offset.z.isFinite()) return null
            val base = entry.tracker.location()
            Location(
                entity.world,
                base.x() + offset.x.toDouble(),
                base.y() + offset.y.toDouble(),
                base.z() + offset.z.toDouble()
            )
        } catch (_: Throwable) {
            null
        }
    }

    override fun detachModel(entity: Entity): Boolean = detachModel(entity.uniqueId)

    override fun detachModel(entityId: UUID): Boolean {
        playback.clearTarget("entity:$entityId")
        val entry = entityTrackers.remove(entityId) ?: return false
        closeQuietly(entry.tracker)
        return true
    }

    override fun purgeWorldTrackers(worldName: String) {
        val entityIter = entityTrackers.entries.iterator()
        while (entityIter.hasNext()) {
            val entry = entityIter.next().value
            if (entry.worldName == worldName) {
                playback.clearTarget("entity:${entry.entityId}")
                closeQuietly(entry.tracker)
                entityIter.remove()
            }
        }
        val propIter = propTrackers.entries.iterator()
        while (propIter.hasNext()) {
            val entry = propIter.next().value
            if (entry.worldName == worldName) {
                playback.clearTarget("prop:${entry.key}")
                closeQuietly(entry.tracker)
                propIter.remove()
            }
        }
    }

    override fun clearAll() {
        entityTrackers.values.forEach { closeQuietly(it.tracker) }
        entityTrackers.clear()
        propTrackers.values.forEach { closeQuietly(it.tracker) }
        propTrackers.clear()
        playback.clearAll()
    }

    private fun closeQuietly(tracker: Tracker) {
        try {
            if (!tracker.isClosed) {
                tracker.close()
            }
        } catch (_: Throwable) {
            // Ignore close errors during teardown
        }
    }
}
