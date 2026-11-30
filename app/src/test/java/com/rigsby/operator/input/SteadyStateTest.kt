package com.rigsby.operator.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SteadyStateTest {
    private val steady = SteadyState<String>(600)

    @Test
    fun aValueSeenForTheFirstTimeIsNotSteady() {
        assertNull(steady.update("grid", 1_000))
        assertNull(steady.update("grid", 1_599))
        assertEquals("grid", steady.update("grid", 1_600))
    }

    @Test
    fun aChangeRestartsTheWait() {
        assertNull(steady.update("unfocused", 0))
        assertNull(steady.update("focused", 500))
        assertNull(steady.update("focused", 1_000))
        assertEquals("focused", steady.update("focused", 1_100))
    }

    @Test
    fun disappearingRestartsTheWait() {
        assertNull(steady.update("grid", 0))
        assertNull(steady.update(null, 300))
        assertNull(steady.update("grid", 400))
        assertNull(steady.update("grid", 900))
        assertEquals("grid", steady.update("grid", 1_000))
    }
}
