package dev.mollikey.core

import dev.mollikey.core.runtime.Lifetime
import org.junit.Assert.*
import org.junit.Test

/** D51: whatever a lifetime held is switched off when it closes, newest first, even when one switch-off fails. */
class LifetimeTest {
    @Test fun everythingHeldIsSwitchedOffNewestFirst() {
        val off = mutableListOf<String>()
        val l = Lifetime()
        l.hold("watcher", "w") { off += it }
        l.onClose("session") { off += "s" }
        l.hold("sound", "p") { off += it }
        assertEquals(listOf("watcher", "session", "sound"), l.names)
        assertTrue(l.close().isEmpty())
        assertEquals(listOf("p", "s", "w"), off)
        assertEquals(emptyList<String>(), l.names); assertFalse(l.isOpen)
    }

    @Test fun oneFailureDoesNotLeaveTheRestOn() {
        val off = mutableListOf<String>()
        val l = Lifetime()
        l.onClose("a") { off += "a" }
        l.onClose("broken") { throw IllegalStateException("can't") }
        l.onClose("c") { off += "c" }
        val failures = l.close()
        assertEquals(listOf("c", "a"), off)
        assertEquals(1, failures.size)
    }

    @Test fun closingTwiceDoesNothingAndLateHoldsAreSwitchedOffAtOnce() {
        var count = 0
        val l = Lifetime()
        l.onClose("x") { count++ }
        l.close(); l.close()
        assertEquals(1, count)
        l.onClose("late") { count += 10 }
        assertEquals("held after closing: switched off at once, not kept", 11, count)
        assertEquals(emptyList<String>(), l.names)
    }
}
