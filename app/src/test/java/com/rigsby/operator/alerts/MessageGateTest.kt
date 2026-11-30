package com.rigsby.operator.alerts

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageGateTest {
    private val gate = MessageGate(quietMs = 30_000, maxChats = 2)

    @Test
    fun aRepostedNotificationIsNotANewMessage() {
        assertTrue(gate.accept("a", 100, 0, away = true))
        assertFalse(gate.accept("a", 100, 60_000, away = true))
        assertTrue(gate.accept("a", 101, 60_000, away = true))
    }

    @Test
    fun aBurstAlertsOnce() {
        assertTrue(gate.accept("a", 100, 0, away = true))
        assertFalse(gate.accept("b", 100, 29_999, away = true))
        assertTrue(gate.accept("b", 101, 30_000, away = true))
    }

    @Test
    fun aMessageSeenWhileUsingThePhoneNeverAlertsLater() {
        assertFalse(gate.accept("a", 100, 0, away = false))
        assertFalse(gate.accept("a", 100, 1_000, away = true))
        assertTrue(gate.accept("a", 101, 2_000, away = true))
    }

    @Test
    fun anAlertThatDidNotGoOutDoesNotSilenceTheNextMessage() {
        assertTrue(gate.accept("a", 100, 0, away = true))
        gate.notSent()
        assertTrue(gate.accept("a", 101, 1, away = true))
    }
}
