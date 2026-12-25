package xyz.xynsia.invcaptive

import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockbukkit.mockbukkit.MockBukkit
import java.util.UUID
import kotlin.test.*

class InventorySyncTest {
    private lateinit var state: InventorySync
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()

    @BeforeEach fun setup() { MockBukkit.mock(); state = InventorySync(); state.unlocked.fill(true) }
    @AfterEach fun teardown() { MockBukkit.unmock() }
    private fun stack(amount: Int) = ItemStack(Material.STONE, amount)
    private fun baseline(vararg entries: Pair<Int, ItemStack>) {
        entries.forEach { (slot, item) -> state.items[slot] = item.clone() }
        state.delivered(a, state.items); state.delivered(b, state.items)
    }
    private fun replica() = InventorySync.copy(state.items)
    private fun tool(damage: Int): ItemStack = ItemStack(Material.DIAMOND_PICKAXE).also {
        it.itemMeta = (it.itemMeta as Damageable).apply { this.damage = damage }
    }

    @Test fun differentSlotsAreReadBeforeAnyBroadcast() {
        baseline(0 to stack(20), 1 to ItemStack(Material.BREAD, 10))
        val first = replica().also { it[0]!!.amount = 19 }
        val second = replica().also { it[1]!!.amount = 9 }
        assertEquals(0, state.capture(linkedMapOf(a to first, b to second)))
        assertEquals(19, state.items[0]!!.amount); assertEquals(9, state.items[1]!!.amount)
    }
    @Test fun simultaneousSameStackConsumptionIsAdditive() {
        baseline(0 to stack(20))
        val first = replica().also { it[0]!!.amount-- }
        val second = replica().also { it[0]!!.amount-- }
        state.capture(linkedMapOf(a to first, b to second))
        assertEquals(18, state.items[0]!!.amount)
    }
    @Test fun identicalFinalSnapshotsAreNotMistakenForOneAction() {
        baseline(0 to stack(2))
        val first = replica().also { it[0]!!.amount = 1 }
        val second = replica().also { it[0]!!.amount = 1 }
        state.capture(linkedMapOf(a to first, b to second))
        assertNull(state.items[0])
    }
    @Test fun sameSlotPickupsCombine() {
        baseline()
        val first = replica().also { it[0] = stack(3) }
        val second = replica().also { it[0] = stack(4) }
        state.capture(linkedMapOf(a to first, b to second))
        assertEquals(7, state.items[0]!!.amount)
    }
    @Test fun noNegativeStacksOnOverConsumption() {
        baseline(0 to stack(1))
        val first = replica().also { it[0] = null }
        val second = replica().also { it[0] = null }
        assertEquals(1, state.capture(linkedMapOf(a to first, b to second)))
        assertNull(state.items[0])
    }
    @Test fun snapshotsAreDeepCopied() {
        baseline(0 to stack(3))
        val first = replica(); first[0]!!.amount = 2
        state.capture(mapOf(a to first)); first[0]!!.amount = 40
        assertEquals(2, state.items[0]!!.amount)
        val saved = state.baseline(a)!!; saved[0]!!.amount = 50
        assertEquals(2, state.baseline(a)!![0]!!.amount)
    }
    @Test fun repeatedCaptureDoesNotReplayConsumption() {
        baseline(0 to stack(5))
        val first = replica().also { it[0]!!.amount = 4 }
        state.capture(mapOf(a to first)); state.capture(mapOf(a to first))
        assertEquals(4, state.items[0]!!.amount)
    }
    @Test fun unknownJoiningPlayerCannotReplaceSharedState() {
        baseline(0 to stack(3))
        state.capture(mapOf(UUID.randomUUID() to replica().also { it[0] = stack(64) }))
        assertEquals(3, state.items[0]!!.amount)
    }
    @Test fun lockedSlotsIgnoreLocalChanges() {
        baseline(1 to ItemStack(Material.BARRIER)); state.unlocked[1] = false
        state.capture(mapOf(a to replica().also { it[1] = ItemStack(Material.DIAMOND) }))
        assertEquals(Material.BARRIER, state.items[1]!!.type)
    }
    @Test fun airIsAnEmptySlot() {
        baseline(0 to stack(1))
        state.capture(mapOf(a to replica().also { it[0] = ItemStack(Material.AIR) }))
        assertNull(state.items[0])
    }
    @Test fun durabilityChangesCombine() {
        baseline(0 to tool(10))
        val first = replica().also { it[0] = tool(11) }
        val second = replica().also { it[0] = tool(12) }
        assertEquals(0, state.capture(linkedMapOf(a to first, b to second)))
        assertEquals(13, (state.items[0]!!.itemMeta as Damageable).damage)
    }
    @Test fun repairAndDamageCombine() {
        baseline(0 to tool(10))
        state.capture(linkedMapOf(a to replica().also { it[0] = tool(5) }, b to replica().also { it[0] = tool(12) }))
        assertEquals(7, (state.items[0]!!.itemMeta as Damageable).damage)
    }
    @Test fun brokenToolsAreNotResurrectedByStaleReplica() {
        baseline(0 to tool(1560))
        val first = replica().also { it[0] = null }
        val second = replica()
        state.capture(linkedMapOf(a to first, b to second))
        assertNull(state.items[0])
    }
    @Test fun incompatibleReplacementIsRejectedNotDuplicated() {
        baseline(0 to stack(1))
        val first = replica().also { it[0] = ItemStack(Material.BUCKET) }
        val second = replica().also { it[0] = ItemStack(Material.DIAMOND) }
        assertEquals(1, state.capture(linkedMapOf(a to first, b to second)))
        assertEquals(Material.BUCKET, state.items[0]!!.type)
    }
    @Test fun allArmorAndOffhandSlotsAreIncluded() {
        baseline()
        val first = replica().also { it[36] = ItemStack(Material.DIAMOND_BOOTS); it[40] = ItemStack(Material.SHIELD) }
        state.capture(mapOf(a to first))
        assertEquals(Material.DIAMOND_BOOTS, state.items[36]!!.type)
        assertEquals(Material.SHIELD, state.items[40]!!.type)
    }
}
