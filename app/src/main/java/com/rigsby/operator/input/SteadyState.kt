package com.rigsby.operator.input

/** Reports a value only once it has stayed equal for [steadyMs]; a change or a null starts over. */
internal class SteadyState<T : Any>(private val steadyMs: Long) {
    private var value: T? = null
    private var since = 0L

    fun update(current: T?, nowMs: Long): T? {
        if (current == null || current != value) {
            value = current
            since = nowMs
            return null
        }
        return current.takeIf { nowMs - since >= steadyMs }
    }
}
