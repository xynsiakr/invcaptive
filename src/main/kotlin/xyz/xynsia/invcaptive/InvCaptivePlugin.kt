/*
 * Modified Kotlin port/fork of monun/inv-captive.
 * Original project: https://github.com/monun/inv-captive
 * License: GPL-3.0; see LICENSE.md.
 */
package xyz.xynsia.invcaptive

import org.bukkit.Bukkit
import org.bukkit.ChatColor
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Firework
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.ItemSpawnEvent
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.player.PlayerDropItemEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerSwapHandItemsEvent
import org.bukkit.event.world.WorldSaveEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import java.io.File
import java.io.PrintWriter
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.EnumMap
import java.util.Random

class InvCaptivePlugin : JavaPlugin(), Listener {
    companion object { private const val TOTAL_SLOTS = 41 }

    private val shared = arrayOfNulls<ItemStack>(TOTAL_SLOTS)
    private val unlocked = BooleanArray(TOTAL_SLOTS)
    private val releaseSlots = EnumMap<Material, Int>(Material::class.java)
    private var seed = 0L

    override fun onEnable() {
        dataFolder.mkdirs()
        loadSeed()
        buildReleaseMap()
        loadInventory()
        server.pluginManager.registerEvents(this, this)
        Bukkit.getOnlinePlayers().forEach(::apply)
    }

    override fun onDisable() {
        captureFromOnlinePlayers()
        saveInventory()
    }

    private fun loadSeed() {
        val config = YamlConfiguration()
        val file = File(dataFolder, "config.yml")
        try { if (file.exists()) config.load(file) }
        catch (ex: Exception) { logger.warning("Could not load config.yml: ${ex.message}") }
        if (config.contains("seed")) { seed = config.getLong("seed"); return }
        seed = Random().nextLong()
        config["seed"] = seed
        try { config.save(file) }
        catch (ex: Exception) { logger.warning("Could not save config.yml: ${ex.message}") }
    }

    private fun buildReleaseMap() {
        val blocks = Material.values().filter { it.isBlock && !it.isAir }.toMutableList()
        Collections.shuffle(blocks, Random(seed))
        releaseSlots.clear()
        for (slot in 0 until minOf(TOTAL_SLOTS, blocks.size)) releaseSlots[blocks[slot]] = slot
        saveMapping()
    }

    private fun saveMapping() {
        val bySlot = arrayOfNulls<Material>(TOTAL_SLOTS)
        releaseSlots.forEach { (material, slot) -> if (slot < TOTAL_SLOTS) bySlot[slot] = material }
        try {
            PrintWriter(File(dataFolder, "mapping.json"), StandardCharsets.UTF_8).use { out ->
                out.println("{\"seed\":$seed,\"slots\":[")
                for (slot in 0 until TOTAL_SLOTS) {
                    if (slot > 0) out.println(",")
                    out.print("{\"slot\":$slot,\"material\":\"${bySlot[slot]?.name ?: ""}\"}")
                }
                out.println("]}")
            }
        } catch (ex: Exception) { logger.warning("Could not save mapping.json: ${ex.message}") }
    }

    private fun resetState() {
        for (i in 0 until TOTAL_SLOTS) { unlocked[i] = false; shared[i] = barrier() }
        unlocked[0] = true
        shared[0] = null
    }

    private fun loadInventory() {
        resetState()
        val file = File(dataFolder, "inventory.yml")
        if (!file.exists()) return
        val yaml = YamlConfiguration.loadConfiguration(file)
        val savedUnlocked = yaml.getBooleanList("unlocked")
        val savedSlots = yaml.getList("slots")
        for (i in 0 until TOTAL_SLOTS) {
            if (i < savedUnlocked.size) unlocked[i] = savedUnlocked[i]
            val saved = savedSlots?.getOrNull(i)
            if (saved is ItemStack && !(unlocked[i] && isBarrier(saved))) shared[i] = saved.clone()
            else if (unlocked[i]) shared[i] = null
        }
        for (i in 0 until TOTAL_SLOTS) if (!unlocked[i]) shared[i] = barrier()
    }

    private fun saveInventory() {
        val yaml = YamlConfiguration()
        yaml["unlocked"] = unlocked.toList()
        yaml["slots"] = (0 until TOTAL_SLOTS).map { shared[it]?.clone() }
        try { yaml.save(File(dataFolder, "inventory.yml")) }
        catch (ex: Exception) { logger.warning("Could not save inventory.yml: ${ex.message}") }
    }

    private fun barrier(): ItemStack = ItemStack(Material.BARRIER).also {
        it.itemMeta = it.itemMeta.apply { isHideTooltip = true }
    }

    private fun isBarrier(item: ItemStack?): Boolean = item?.type == Material.BARRIER
    private fun locked(slot: Int): Boolean = slot in 0 until TOTAL_SLOTS && !unlocked[slot]
    private fun cloneOrNull(item: ItemStack?): ItemStack? = item?.clone()
    private fun unlockToken(): ItemStack = ItemStack(Material.GOLDEN_APPLE)

    private fun apply(player: Player) {
        val inventory = player.inventory
        inventory.storageContents = Array(36) { cloneOrNull(shared[it]) }
        inventory.armorContents = Array(4) { cloneOrNull(shared[36 + it]) }
        inventory.setItemInOffHand(cloneOrNull(shared[40]))
        player.updateInventory()
    }

    private fun getPlayerSlot(player: Player, slot: Int): ItemStack? = when {
        slot < 36 -> player.inventory.storageContents[slot]
        slot < 40 -> player.inventory.armorContents[slot - 36]
        else -> player.inventory.itemInOffHand
    }

    private fun capture(player: Player) {
        for (i in 0 until TOTAL_SLOTS) if (unlocked[i]) {
            val item = getPlayerSlot(player, i)
            shared[i] = if (isBarrier(item)) null else cloneOrNull(item)
        }
        Bukkit.getOnlinePlayers().forEach(::apply)
    }

    private fun captureFromOnlinePlayers() = Bukkit.getOnlinePlayers().forEach(::capture)
    private fun captureNextTick(player: Player) = Bukkit.getScheduler().runTask(this, Runnable {
        if (player.isOnline) capture(player)
    })

    private fun release(material: Material): Boolean {
        val slot = releaseSlots[material] ?: return false
        if (!locked(slot)) return false
        unlocked[slot] = true
        shared[slot] = unlockToken()
        return true
    }

    private fun broadcastUnlock(player: Player, material: Material) {
        val name = material.translationKey.replace("block.minecraft.", "")
        Bukkit.broadcastMessage("${ChatColor.GOLD}${player.name} unlocked $name!")
        Bukkit.getOnlinePlayers().forEach { online -> online.world.spawn(online.location, Firework::class.java) }
    }

    @EventHandler fun onJoin(event: PlayerJoinEvent) = apply(event.player)
    @EventHandler fun onRespawn(event: PlayerRespawnEvent) {
        Bukkit.getScheduler().runTask(this, Runnable { apply(event.player) })
    }
    @EventHandler fun onQuit(event: PlayerQuitEvent) { capture(event.player); saveInventory() }
    @EventHandler fun onWorldSave(event: WorldSaveEvent) { captureFromOnlinePlayers(); saveInventory() }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    fun onBlockBreak(event: BlockBreakEvent) {
        if (release(event.block.type)) {
            broadcastUnlock(event.player, event.block.type)
            Bukkit.getOnlinePlayers().forEach(::apply)
            saveInventory()
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onInventoryClick(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        var invalid = isBarrier(event.currentItem) || isBarrier(event.cursor)
        if (event.click == ClickType.SWAP_OFFHAND && locked(40)) invalid = true
        if (event.clickedInventory == player.inventory && locked(event.slot)) invalid = true
        if (event.click.isKeyboardClick && locked(event.hotbarButton)) invalid = true
        if (invalid) {
            event.isCancelled = true
            Bukkit.getScheduler().runTask(this, Runnable { if (player.isOnline) apply(player) })
            return
        }
        captureNextTick(player)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onInventoryDrag(event: InventoryDragEvent) {
        val player = event.whoClicked as? Player ?: return
        if (isBarrier(event.oldCursor)) { event.isCancelled = true; return }
        for (raw in event.rawSlots) {
            if (raw < event.view.topInventory.size) continue
            if (locked(event.view.convertSlot(raw))) { event.isCancelled = true; return }
        }
        captureNextTick(player)
    }

    @EventHandler fun onClose(event: InventoryCloseEvent) { (event.player as? Player)?.let(::captureNextTick) }
    @EventHandler fun onPickup(event: EntityPickupItemEvent) { (event.entity as? Player)?.let(::captureNextTick) }
    @EventHandler fun onDrop(event: PlayerDropItemEvent) {
        if (isBarrier(event.itemDrop.itemStack)) event.isCancelled = true else captureNextTick(event.player)
    }
    @EventHandler fun onInteract(event: PlayerInteractEvent) { if (isBarrier(event.item)) event.isCancelled = true }
    @EventHandler fun onSwap(event: PlayerSwapHandItemsEvent) {
        // Never allow a hand swap while the off-hand slot is locked. Otherwise
        // a valid main-hand item can move into the locked slot and be lost on capture.
        if (locked(40) || isBarrier(event.mainHandItem) || isBarrier(event.offHandItem)) {
            event.isCancelled = true
            Bukkit.getScheduler().runTask(this, Runnable { if (event.player.isOnline) apply(event.player) })
        } else captureNextTick(event.player)
    }
    @EventHandler fun onItemSpawn(event: ItemSpawnEvent) { if (isBarrier(event.entity.itemStack)) event.isCancelled = true }

    @EventHandler fun onDeath(event: PlayerDeathEvent) {
        event.keepInventory = true
        event.drops.clear()
        val player = event.entity
        for (slot in 0 until TOTAL_SLOTS) {
            val item = getPlayerSlot(player, slot)
            if (unlocked[slot] && item != null && !item.type.isAir && !isBarrier(item)) event.drops.add(item.clone())
            if (unlocked[slot]) shared[slot] = null
        }
        player.inventory.clear()
        player.inventory.armorContents = emptyArray()
        player.inventory.setItemInOffHand(null)
        Bukkit.getScheduler().runTask(this, Runnable {
            Bukkit.getOnlinePlayers().forEach(::apply)
            saveInventory()
        })
    }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (!command.name.equals("invcaptive", true)) return false
        resetState()
        Bukkit.getOnlinePlayers().forEach(::apply)
        saveInventory()
        sender.sendMessage("${ChatColor.GREEN}Inventory locks reset.")
        return true
    }
}
