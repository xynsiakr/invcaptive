/* GPL-3.0; see LICENSE.md. */
package xyz.xynsia.invcaptive

import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import java.util.UUID

/** Main-thread only. Each replica is compared with its own last delivered snapshot. */
internal class InventorySync(val size: Int = 41) {
    val items = arrayOfNulls<ItemStack>(size)
    val unlocked = BooleanArray(size)
    private val baselines = mutableMapOf<UUID, Array<ItemStack?>>()
    private val overflow = mutableListOf<Pair<UUID, ItemStack>>()

    fun baseline(id: UUID): Array<ItemStack?>? = baselines[id]?.let(::copy)
    fun forget(id: UUID) { baselines.remove(id) }
    fun delivered(id: UUID, contents: Array<ItemStack?>) { baselines[id] = copy(contents) }

    /** Read ALL replicas before writing any of them; otherwise pending edits are erased. */
    fun capture(observed: Map<UUID, Array<ItemStack?>>): Int {
        var conflicts = 0
        for ((id, contents) in observed) {
            val previous = baselines[id] ?: continue // A joining player's old inventory is not shared state.
            for (slot in 0 until size) {
                if (!unlocked[slot]) continue
                val before = clean(previous[slot])
                val after = clean(contents[slot])
                if (before == after) continue
                val current = clean(items[slot])
                if (current == before) {
                    items[slot] = after
                } else {
                    val merged = merge(before, after, current)
                    if (merged.accepted) {
                        items[slot] = merged.item
                        merged.remainder?.let { overflow.add(id to it) }
                    } else {
                        // Uncancellable close events can return different items into the
                        // same empty replica slot. Preserve additions, never stale removals.
                        if (before == null && after != null) overflow.add(id to after.clone())
                        else conflicts++
                    }
                }
            }
            // Never apply the same delta twice, including when capture is followed by a save.
            baselines[id] = copy(contents)
        }
        return conflicts
    }

    fun drainOverflow(): List<Pair<UUID, ItemStack>> = overflow.toList().also { overflow.clear() }

    /** Redistribute completed returns/refunds only into unlocked storage slots. */
    fun insert(item: ItemStack): ItemStack? {
        val remaining = item.clone()
        for (slot in 0 until minOf(36, size)) {
            if (!unlocked[slot]) continue
            val target = items[slot] ?: continue
            if (target.isSimilar(remaining)) {
                val count = minOf(remaining.amount, (target.maxStackSize - target.amount).coerceAtLeast(0))
                target.amount += count
                remaining.amount -= count
                if (remaining.amount == 0) return null
            }
        }
        for (slot in 0 until minOf(36, size)) {
            if (!unlocked[slot] || items[slot] != null) continue
            val count = minOf(remaining.amount, remaining.maxStackSize)
            items[slot] = remaining.clone().also { it.amount = count }
            remaining.amount -= count
            if (remaining.amount == 0) return null
        }
        return remaining
    }

    private data class Merge(val accepted: Boolean, val item: ItemStack? = null, val remainder: ItemStack? = null)

    private fun merge(before: ItemStack?, after: ItemStack?, current: ItemStack?): Merge {
        // Same-stack additions/removals combine, rather than last-writer-wins.
        val prototype = before ?: after ?: return Merge(false)
        if (listOfNotNull(before, after, current).all { prototype.isSimilar(it) }) {
            val amount = (current?.amount ?: 0) + (after?.amount ?: 0) - (before?.amount ?: 0)
            if (amount < 0) return Merge(false)
            val remainder = if (amount > prototype.maxStackSize) prototype.clone().also { it.amount = amount - prototype.maxStackSize } else null
            return Merge(true, if (amount == 0) null else prototype.clone().also { it.amount = minOf(amount, prototype.maxStackSize) }, remainder)
        }
        // Damage and repair are deltas too. Retain all other item components.
        if (before != null && after != null && current != null &&
            before.amount == after.amount && before.amount == current.amount &&
            withoutDamage(before).isSimilar(withoutDamage(after)) &&
            withoutDamage(before).isSimilar(withoutDamage(current))) {
            val oldMeta = before.itemMeta as? Damageable ?: return Merge(false)
            val newMeta = after.itemMeta as? Damageable ?: return Merge(false)
            val sharedMeta = current.itemMeta as? Damageable ?: return Merge(false)
            val damage = (sharedMeta.damage + newMeta.damage - oldMeta.damage).coerceAtLeast(0)
            val maxDamage = if (sharedMeta.hasMaxDamage()) sharedMeta.maxDamage else current.type.maxDurability.toInt()
            if (maxDamage > 0 && damage >= maxDamage) return Merge(true)
            return Merge(true, current.clone().also {
                sharedMeta.damage = damage
                it.itemMeta = sharedMeta
            })
        }
        // Never resurrect an item that another replica already removed/replaced. Normal
        // player transactions are rebased/cancelled by the event guards before this point.
        return Merge(false)
    }

    private fun withoutDamage(item: ItemStack): ItemStack = item.clone().also {
        val meta = it.itemMeta
        if (meta is Damageable) { meta.damage = 0; it.itemMeta = meta }
    }

    companion object {
        fun clean(item: ItemStack?): ItemStack? =
            item?.takeUnless { it.type.isAir || it.amount <= 0 }?.clone()
        fun copy(items: Array<ItemStack?>): Array<ItemStack?> = Array(items.size) { clean(items[it]) }
    }
}
