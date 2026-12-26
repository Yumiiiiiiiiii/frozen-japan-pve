package jp.contest.winter.display

import jp.contest.winter.api.AnchorPoint
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.SeasonStage
import jp.contest.winter.world.StageCoordinateMapper
import jp.contest.winter.world.StagePlacement
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Entity
import org.bukkit.entity.Interaction
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.TextDisplay
import org.bukkit.persistence.PersistentDataContainer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.function.Consumer

class WorkbenchViewTest {
    @Test
    fun `model label and click box follow all four mapped anchors and replace old stage entities`() {
        val shared = FakeWorld()
        val dedicated = FakeWorld()
        val placements = mapOf(
            SeasonStage.SHIWASU to StagePlacement("shared"),
            SeasonStage.SHOGATSU to StagePlacement("shared", 320, 5, -128),
            SeasonStage.SETSUBUN to StagePlacement("setsubun"),
            SeasonStage.RISSHUN to StagePlacement("shared", -640, -3, 384)
        )
        val mapper = StageCoordinateMapper(placements) { if (it == "shared") shared.world else dedicated.world }
        val base = AnchorPoint(12.5, 65.0, -5.5, 45f, 28f)
        val view = fakeView(shared, dedicated)

        for ((stage, placement) in placements) {
            val mapped = mapper.toStageLocation(base, stage)!!
            val target = if (stage == SeasonStage.SETSUBUN) dedicated else shared
            val point = mapper.toStagePoint(base, stage)
            view.show(
                WorkbenchLayout.floor(point).toLocation(mapped.world),
                WorkbenchLayout.label(point).toLocation(mapped.world),
                Component.text("拠点管理盤"), stage.name
            ) {}
            view.refresh()
            val live = (shared.parts + dedicated.parts).filter { it.valid }
            assertEquals(3, live.size)
            assertTrue(live.all { it.at.world === target.world })
            val model = live.single { it.type == ItemDisplay::class.java }
            val hitbox = live.single { it.type == Interaction::class.java }
            val label = live.single { it.type == TextDisplay::class.java }
            assertEquals(base.x + placement.offsetX, model.at.x)
            assertEquals(base.y + placement.offsetY, model.at.y)
            assertEquals(base.z + placement.offsetZ, model.at.z)
            assertEquals(45f, model.at.yaw)
            assertEquals(0f, model.at.pitch)
            assertEquals(model.at, hitbox.at)
            assertEquals(WorkbenchLayout.interactionWidth(model.at.yaw), hitbox.width)
            assertEquals(WorkbenchLayout.MODEL_HEIGHT, hitbox.height)
            assertEquals(model.at.y + 1.95, label.at.y, 1e-6)
            assertTrue(label.at.y > model.at.y + hitbox.height)
            assertTrue(live.all { !it.persistent && it.sessionId == stage.name })
        }
        view.despawn()
        view.refresh()
        assertTrue((shared.parts + dedicated.parts).none { it.valid })
    }

    @Test
    fun `unloaded old station is never spawned after transition and lost model is repaired once`() {
        val old = FakeWorld(loaded = false)
        val current = FakeWorld()
        val view = fakeView(old, current)
        val initial = Location(old.world, 0.5, 65.0, 0.5)
        val target = Location(current.world, 0.5, 65.0, 0.5)
        view.show(initial, initial.clone().add(0.0, 1.95, 0.0), Component.empty(), "old") {}
        view.show(target, target.clone().add(0.0, 1.95, 0.0), Component.empty(), "current") {}
        old.loaded = true
        current.parts.single { it.type == ItemDisplay::class.java }.valid = false
        view.refresh()
        view.refresh()
        assertTrue(old.parts.isEmpty())
        assertEquals(6, current.parts.size)
        assertEquals(3, current.parts.count { it.valid })
    }

    private fun fakeView(vararg worlds: FakeWorld) = WorkbenchView { at, sessionId ->
        val part = Part(at, ItemDisplay::class.java).apply {
            this.sessionId = sessionId
            persistent = false
        }
        worlds.single { it.world === at.world }.parts.add(part)
        part.entity
    }

    private class FakeWorld(var loaded: Boolean = true) {
        val parts = mutableListOf<Part>()
        val world: World = fake(World::class.java) { method, args ->
            when (method) {
                "getUID" -> UUID(0, 1)
                "isChunkLoaded" -> loaded
                "spawn" -> {
                    @Suppress("UNCHECKED_CAST")
                    val part = Part(args[0] as Location, args[1] as Class<out Entity>)
                    parts.add(part)
                    @Suppress("UNCHECKED_CAST")
                    (args.last() as Consumer<Entity>).accept(part.entity)
                    part.entity
                }
                else -> error(method)
            }
        }
    }

    private class Part(val at: Location, val type: Class<out Entity>) {
        var valid = true
        var persistent = true
        var sessionId: String? = null
        var width = 0f
        var height = 0f
        private val tags = fake(PersistentDataContainer::class.java) { method, args ->
            check(method == "set")
            if (args[0] == PdcKeys.SESSION_ID) sessionId = args[2] as String
            null
        }
        val entity: Entity = fake(type) { method, args ->
            when (method) {
                "remove" -> { valid = false; null }
                "isValid" -> valid
                "setPersistent" -> { persistent = args[0] as Boolean; null }
                "getPersistentDataContainer" -> tags
                "setInteractionWidth" -> { width = args[0] as Float; null }
                "setInteractionHeight" -> { height = args[0] as Float; null }
                else -> null
            }
        }
    }

    companion object {
        private fun <T> fake(type: Class<T>, methodBody: (String, Array<out Any?>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { receiver, method, args ->
                when (method.name) {
                    "equals" -> receiver === args[0]
                    "hashCode" -> System.identityHashCode(receiver)
                    else -> methodBody(method.name, args ?: emptyArray())
                }
            })
    }
}
