package com.indigo.mobileobservatory.stacking

/** Independent maxima over the phases of one task. The physical peak includes both heaps. */
internal data class StackWorkingSet(val heapBytes: Long, val totalBytes: Long = heapBytes) {
    fun peak(other: StackWorkingSet) =
        StackWorkingSet(maxOf(heapBytes, other.heapBytes), maxOf(totalBytes, other.totalBytes))

    fun plus(heap: Long, native: Long = 0) = StackWorkingSet(heapBytes + heap, totalBytes + heap + native)

    fun fits(heapBudget: Long, systemBudget: Long) = heapBytes <= heapBudget && totalBytes <= systemBudget
}
