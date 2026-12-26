package com.feelime.ime.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class CompileGuardStateTest {
    @Test fun fastJobStopsOnlyAfterForegroundPromotion() {
        val guard = CompileGuardState()
        var stops = 0
        guard.start { true }
        guard.stop { error("stopped before foreground") }
        guard.started(true) { stops++ }
        assertEquals(1, stops)
    }

    @Test fun nextJobCanReusePendingStart() {
        val guard = CompileGuardState()
        var stops = 0
        guard.start { true }
        guard.stop { error("premature stop") }
        guard.start { error("duplicate start") }
        guard.started(true) { error("second job still active") }
        guard.stop { stops++ }
        assertEquals(1, stops)
    }

    @Test fun destroyDoesNotCancelANewerPendingStart() {
        val guard = CompileGuardState()
        var starts = 0
        guard.start { starts++; true }
        guard.started(true) { error("job active") }
        guard.destroyed()
        guard.stop { error("service gone") }
        guard.start { starts++; true }
        guard.destroyed()
        guard.started(true) { error("new job active") }
        assertEquals(2, starts)
    }

    @Test fun deniedServiceDoesNotBlockTheNextJob() {
        val guard = CompileGuardState()
        var stops = 0
        guard.start { false }
        guard.stop { error("service was never started") }
        guard.start { true }
        guard.started(false) { stops++ }
        guard.stop { error("already stopped") }
        guard.start { true }
        guard.started(true) { error("job still active") }
        guard.stop { stops++ }
        assertEquals(2, stops)
    }
}
