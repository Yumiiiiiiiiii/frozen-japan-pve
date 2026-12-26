package jp.contest.winter.setup

import io.papermc.paper.datacomponent.DataComponentTypes
import io.papermc.paper.datacomponent.item.ItemLore
import jp.contest.winter.api.BlockPos
import jp.contest.winter.api.BoundingBox3i
import jp.contest.winter.api.PdcKeys
import jp.contest.winter.api.WinterService
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.NamespacedKey
import jp.contest.winter.skill.ItemLooks
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.entity.Display
import org.bukkit.entity.Player
import org.bukkit.entity.TextDisplay
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID

/**
 * 範囲選択ワンド（左クリック pos1 / 右クリック pos2）＆パーティクル枠・設定ポイント10秒可視化コントローラ。
 */
class SetupWandController(
    private val plugin: JavaPlugin,
    private val configManager: MapConfigManager,
    val available: () -> Boolean
) : WinterService, Listener {

    private val mm = MiniMessage.miniMessage()
    private val wandKey = NamespacedKey(PdcKeys.NAMESPACE, "winter_setup_wand")

    private val pos1Map = mutableMapOf<UUID, BlockPos>()
    private val pos2Map = mutableMapOf<UUID, BlockPos>()
    val visualizer = SpawnVisualizer(plugin, configManager, available)
    private var previewOwner: UUID? = null
    private val previewLabels = mutableListOf<TextDisplay>()

    private var previewTask: BukkitTask? = null
    private var destructiblePreviewTicks: Int = 0
    private var destructiblePreviewWorldName: String? = null
    private var pointsPreviewTicks: Int = 0
    private var pointsPreviewWorldName: String? = null

    override fun onEnable() {
        previewTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable { tickPreview() }, 10L, 10L)
    }

    override fun onDisable() {
        previewTask?.cancel()
        previewTask = null
        stopPreviews()
    }

    fun stopPreviews() {
        visualizer.stopAll()
        destructiblePreviewTicks = 0
        clearPreviewLabels()
    }

    fun stopFor(player: Player) {
        visualizer.stop(player.uniqueId)
        if (previewOwner == player.uniqueId) clearPreviewLabels()
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) = stopFor(event.player)

    @EventHandler
    fun onWorldChange(event: PlayerChangedWorldEvent) = stopFor(event.player)

    fun visualize(player: Player, mode: String = "toggle") {
        if (previewOwner == player.uniqueId) clearPreviewLabels()
        visualizer.toggle(player, mode)
    }

    fun giveWand(player: Player) {
        val wand = ItemStack.of(Material.BLAZE_ROD)
        wand.setData(
            DataComponentTypes.CUSTOM_NAME,
            mm.deserialize("<!italic><gold><bold>セットアップ範囲選択ワンド</bold></gold>")
        )
        wand.setData(
            DataComponentTypes.LORE,
            ItemLore.lore(
                listOf(
                    mm.deserialize("<!italic><yellow>左クリック:</yellow> <white>pos1 を選択</white>"),
                    mm.deserialize("<!italic><aqua>右クリック:</aqua> <white>pos2 を選択</white>"),
                    mm.deserialize("<!italic><gray>/winter setup で範囲を保存</gray>")
                )
            )
        )
        ItemLooks.apply(wand, "setup_wand")
        wand.editPersistentDataContainer { pdc ->
            pdc.set(wandKey, PersistentDataType.BYTE, 1.toByte())
        }
        player.inventory.addItem(wand)
        player.playSound(player.location, Sound.ENTITY_ITEM_PICKUP, 0.8f, 1.3f)
        player.sendMessage(mm.deserialize("<gold>[Setup]</gold> 範囲選択ワンドを付与しました（左=pos1 / 右=pos2）。"))
    }

    fun isWand(stack: ItemStack?): Boolean {
        if (stack == null || stack.type.isAir) return false
        return stack.persistentDataContainer.get(wandKey, PersistentDataType.BYTE) == 1.toByte()
    }

    fun getSelection(playerId: UUID): Pair<BlockPos?, BlockPos?> =
        pos1Map[playerId] to pos2Map[playerId]

    fun getSelectionBox(playerId: UUID): BoundingBox3i? {
        val p1 = pos1Map[playerId] ?: return null
        val p2 = pos2Map[playerId] ?: return null
        return BoundingBox3i.of(p1.x, p1.y, p1.z, p2.x, p2.y, p2.z)
    }

    private var areaPlacement = jp.contest.winter.world.StagePlacement("")
    private var pointPlacement = jp.contest.winter.world.StagePlacement("")

    fun previewDestructibles(player: Player) {
        areaPlacement = configManager.at(player.location)
        destructiblePreviewTicks = 20 // 10tick * 20 = 10秒
        destructiblePreviewWorldName = player.world.name
        player.sendMessage(mm.deserialize("<aqua>[Setup]</aqua> 破壊＆自動修復エリアを10秒間パーティクル表示します。"))
    }

    fun previewAllPoints(player: Player) {
        if (!available()) return
        clearPreviewLabels()
        previewOwner = player.uniqueId
        pointPlacement = configManager.at(player.location)
        visualizer.start(player, 20)
        val world = player.world
        val anchors = pointPlacement.project(configManager.currentConfig).mapAnchors
        val points = mutableListOf<Pair<String, Location>>()

        points.add("<gold>大囲炉裏</gold>" to anchors.hearth.toLocation(world))
        points.add("<yellow>修復資材置き場</yellow>" to anchors.repairDepot.toLocation(world))
        configManager.dashboardAnchor?.let {
            points.add("<aqua>拠点管理盤</aqua>" to pointPlacement.shift(it).toLocation(world))
        }
        configManager.garageAnchor?.let {
            points.add("<aqua>拠点車庫</aqua>" to pointPlacement.shift(it).toLocation(world))
        }
        points.add("<white>ロビー待機所</white>" to anchors.lobbySpawn.toLocation(world))
        anchors.playerSpawns.firstOrNull()?.let {
            points.add("<green>拠点スポーン</green>" to it.toLocation(world))
        }
        anchors.nabePots.forEach {
            points.add("<gold>調理鍋 (${it.id})</gold>" to it.point.toLocation(world))
        }
        anchors.gateThermometers.forEach {
            points.add("<aqua>温度計 (${it.id})</aqua>" to it.point.toLocation(world))
        }
        anchors.futons.forEach {
            points.add("<light_purple>布団 (${it.id})</light_purple>" to it.point.toLocation(world))
        }

        for ((label, loc) in points) {
            if (!world.isChunkLoaded(loc.blockX shr 4, loc.blockZ shr 4)) continue
            val entity = world.spawn(loc.clone().add(0.0, 1.5, 0.0), TextDisplay::class.java) { display ->
                display.text(mm.deserialize(label))
                display.backgroundColor = Color.fromARGB(100, 15, 23, 42)
                display.billboard = Display.Billboard.VERTICAL
                display.viewRange = 1.5f
                display.markPreview(player.uniqueId)
            }
            previewLabels.add(entity)
        }

        pointsPreviewTicks = 20
        pointsPreviewWorldName = world.name
        player.sendMessage(mm.deserialize("<gold>[Setup]</gold> 全設定ポイントを10秒間可視化します（${points.size}箇所）。"))
    }

    private fun clearPreviewLabels() {
        previewLabels.forEach { it.remove() }
        previewLabels.clear()
        pointsPreviewTicks = 0
        previewOwner = null
    }

    private fun tickPreview() {
        visualizer.tick()
        // 1. ワンド所持プレイヤーの選択範囲をパーティクル表示
        for (player in Bukkit.getOnlinePlayers()) {
            if (!isWand(player.inventory.itemInMainHand)) continue
            val box = getSelectionBox(player.uniqueId) ?: continue
            renderBoxEdges(player.world, box, Particle.END_ROD)
        }

        // 2. 破壊可能エリア10秒プレビュー
        if (destructiblePreviewTicks > 0) {
            destructiblePreviewTicks--
            val world = destructiblePreviewWorldName?.let { Bukkit.getWorld(it) }
            if (world != null) {
                configManager.namedDestructibles.forEach { reg ->
                    renderBoxEdges(world, areaPlacement.shift(reg.box), Particle.FLAME)
                }
            }
        }

        // 3. 全ポイント10秒プレビュー
        if (pointsPreviewTicks > 0) {
            pointsPreviewTicks--
            val world = pointsPreviewWorldName?.let { Bukkit.getWorld(it) }
            if (world != null) {
                val anchors = pointPlacement.project(configManager.currentConfig).mapAnchors
                world.spawnParticle(Particle.FLAME, anchors.hearth.toLocation(world).add(0.0, 0.8, 0.0), 4, 0.15, 0.4, 0.15, 0.01)
                anchors.nabePots.forEach {
                    world.spawnParticle(Particle.HAPPY_VILLAGER, it.point.toLocation(world).add(0.0, 0.8, 0.0), 4, 0.2, 0.3, 0.2, 0.01)
                }
            }
            if (pointsPreviewTicks <= 0) {
                clearPreviewLabels()
            }
        }
    }

    private fun renderBoxEdges(world: World, box: BoundingBox3i, particle: Particle) {
        val minX = box.minX.toDouble()
        val minY = box.minY.toDouble()
        val minZ = box.minZ.toDouble()
        val maxX = box.maxX.toDouble() + 1.0
        val maxY = box.maxY.toDouble() + 1.0
        val maxZ = box.maxZ.toDouble() + 1.0

        val step = 1.0
        var x = minX
        while (x <= maxX) {
            world.spawnParticle(particle, x, minY, minZ, 1, 0.0, 0.0, 0.0, 0.0)
            world.spawnParticle(particle, x, minY, maxZ, 1, 0.0, 0.0, 0.0, 0.0)
            world.spawnParticle(particle, x, maxY, minZ, 1, 0.0, 0.0, 0.0, 0.0)
            world.spawnParticle(particle, x, maxY, maxZ, 1, 0.0, 0.0, 0.0, 0.0)
            x += step
        }
        var z = minZ
        while (z <= maxZ) {
            world.spawnParticle(particle, minX, minY, z, 1, 0.0, 0.0, 0.0, 0.0)
            world.spawnParticle(particle, maxX, minY, z, 1, 0.0, 0.0, 0.0, 0.0)
            world.spawnParticle(particle, minX, maxY, z, 1, 0.0, 0.0, 0.0, 0.0)
            world.spawnParticle(particle, maxX, maxY, z, 1, 0.0, 0.0, 0.0, 0.0)
            z += step
        }
        var y = minY
        while (y <= maxY) {
            world.spawnParticle(particle, minX, y, minZ, 1, 0.0, 0.0, 0.0, 0.0)
            world.spawnParticle(particle, maxX, y, minZ, 1, 0.0, 0.0, 0.0, 0.0)
            world.spawnParticle(particle, minX, y, maxZ, 1, 0.0, 0.0, 0.0, 0.0)
            world.spawnParticle(particle, maxX, y, maxZ, 1, 0.0, 0.0, 0.0, 0.0)
            y += step
        }
    }

    @EventHandler
    fun onWandInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        val player = event.player
        if (!isWand(event.item)) return
        if (!player.isOp && !player.hasPermission("winter.admin")) return

        val block = event.clickedBlock ?: return
        val pos = BlockPos(block.x, block.y, block.z)
        when (event.action) {
            Action.LEFT_CLICK_BLOCK -> {
                event.isCancelled = true
                pos1Map[player.uniqueId] = pos
                player.playSound(player.location, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.2f)
                player.sendActionBar(mm.deserialize("<yellow>pos1 設定:</yellow> <white>(${pos.x}, ${pos.y}, ${pos.z})</white>"))
            }
            Action.RIGHT_CLICK_BLOCK -> {
                event.isCancelled = true
                pos2Map[player.uniqueId] = pos
                player.playSound(player.location, Sound.BLOCK_NOTE_BLOCK_CHIME, 0.8f, 1.5f)
                player.sendActionBar(mm.deserialize("<aqua>pos2 設定:</aqua> <white>(${pos.x}, ${pos.y}, ${pos.z})</white>"))
            }
            else -> Unit
        }
    }
}
