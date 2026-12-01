package dev.dunno.emula

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SamsungHostRoutingTest {
    private class FakeGateway(var routes: SamsungHostRouting.Routes) : SamsungHostRouting.Gateway {
        var writes = 0
        var commits = 0
        var failRestoreReadback = false

        override fun readRoutes(): SamsungHostRouting.Routes = routes

        override fun writeRoutes(protocol: Int, technology: Int, emptyAid: Int, systemCode: Int) {
            writes++
            if (!failRestoreReadback) {
                routes = SamsungHostRouting.Routes(emptyAid, protocol, technology)
            }
        }

        override fun commitRouting(): Int {
            commits++
            return 0
        }
    }

    private class MemoryStore : SamsungHostRouting.Store {
        var saved: SamsungHostRouting.Routes? = null
        override fun loadBaseline(): SamsungHostRouting.Routes? = saved
        override fun saveBaseline(routes: SamsungHostRouting.Routes) { saved = routes }
        override fun clear() { saved = null }
    }

    @Test
    fun activatesDhAndRestoresSavedEseBaseline() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(1, 1, 1))
        val store = MemoryStore()
        val report = RawOperationReport(RawOperationReport.Operation.ACTIVATE)

        SamsungHostRouting.activate(gateway, store, report)

        assertEquals(SamsungHostRouting.Routes(1, 1, 1), store.saved)
        assertEquals(SamsungHostRouting.Routes(0, 0, 0), gateway.routes)
        assertEquals(1, gateway.writes)
        assertEquals(1, gateway.commits)

        // Switching to a second card while DH is active must preserve the original eSE baseline.
        SamsungHostRouting.activate(gateway, store, report)
        assertEquals(SamsungHostRouting.Routes(1, 1, 1), store.saved)
        assertEquals(1, gateway.writes)

        val stopReport = RawOperationReport(RawOperationReport.Operation.DEACTIVATE)
        SamsungHostRouting.restore(gateway, store, stopReport)
        assertEquals(SamsungHostRouting.Routes(1, 1, 1), gateway.routes)
        assertNull(store.saved)
    }

    @Test
    fun retainsBaselineWhenRestoreVerificationDiffers() {
        val gateway = FakeGateway(SamsungHostRouting.Routes(0, 0, 0)).apply {
            failRestoreReadback = true
        }
        val store = MemoryStore().apply {
            saved = SamsungHostRouting.Routes(1, 1, 1)
        }

        assertThrows(IllegalStateException::class.java) {
            SamsungHostRouting.restore(gateway, store, RawOperationReport(RawOperationReport.Operation.DEACTIVATE))
        }
        assertNotNull(store.saved)
    }
}
