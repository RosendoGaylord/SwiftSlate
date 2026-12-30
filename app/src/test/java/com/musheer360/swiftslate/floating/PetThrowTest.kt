package com.musheer360.swiftslate.floating

import com.musheer360.swiftslate.floating.engine.PetSim
import org.junit.Assert.*
import org.junit.Test

class PetThrowTest {
    private fun ready() = PetSim(1f).apply {
        boundsW = 400f
        boundsH = 800f
        step(1f/60f)
        onDragStart()
        onDrag(400f,0f)
    }

    @Test fun throwReboundsAndSlowsDown() {
        val sim = ready()
        sim.onDragEnd(2000f,0f)
        sim.step(1f/60f)
        assertTrue(sim.vx < 0f && sim.vx > -2000f)
        val bounced = sim.x
        repeat(6) { sim.step(1f/60f) }
        assertTrue(sim.x < bounced && sim.x > 0f)
    }

    @Test fun gentleReleaseStaysPut() {
        val sim = ready()
        val start = sim.x
        sim.onDragEnd(4f,5f)
        repeat(8) { sim.step(1f/60f) }
        assertEquals(start,sim.x,0.01f)
    }
}
