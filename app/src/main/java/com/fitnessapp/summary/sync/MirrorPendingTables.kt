package com.fitnessapp.summary.sync

/**
 * Pending work for the single mirror drain. The caller serializes access.
 * Taking a batch never marks it successful, and completing it never removes
 * changes that arrived after it was taken.
 */
internal class MirrorPendingTables {
    private val tables = linkedSetOf<String>()
    fun add(names: Iterable<String>) { tables.addAll(names) }
    fun take(): Set<String> = tables.toSet().also { tables.clear() }
    fun finish(batch: Set<String>, success: Boolean) {
        if (!success) tables.addAll(batch)
    }
    fun isEmpty(): Boolean = tables.isEmpty()
    fun clear() { tables.clear() }
}
