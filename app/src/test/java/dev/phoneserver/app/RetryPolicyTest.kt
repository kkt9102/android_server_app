package dev.phoneserver.app

import org.junit.Assert.*
import org.junit.Test

class RetryPolicyTest {
    @Test fun retriesStopAfterThreeAttempts() {
        assertEquals(listOf(5000L,15000L,60000L,null,null), (0..4).map(RetryPolicy::delay))
    }

    @Test fun bootRequiresOptInAndRunningIntentAndInstallation() {
        for (bits in 0..7) {
            assertEquals(bits == 7, RetryPolicy.shouldResume(bits and 1 != 0, bits and 2 != 0, bits and 4 != 0))
        }
    }

    @Test fun slowSshNeverForcesVmOrManualStop() {
        assertFalse(RetryPolicy.restartListener(EngineMode.VM, 100, false))
        assertFalse(RetryPolicy.restartListener(EngineMode.PROOT, 6, true))
        assertFalse(RetryPolicy.restartListener(EngineMode.PROOT, 5, false))
        assertTrue(RetryPolicy.restartListener(EngineMode.PROOT, 6, false))
    }
}
