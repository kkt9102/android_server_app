package dev.phoneserver.app

import org.junit.Assert.*
import org.junit.Test

class UpdateSafetyTest {
    @Test fun requiresConnectedAndIdle() {
        for (bits in 0..31) {
            assertEquals(bits == 1, UpdateSafety.canInstall(bits and 1 != 0, bits and 2 != 0,
                bits and 4 != 0, bits and 8 != 0, bits and 16 != 0))
        }
    }
}
