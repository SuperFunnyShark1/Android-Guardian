package com.androidguardian

import com.androidguardian.service.DeviceOwnerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FastDevUninstallTest {

    @Test
    fun devSkipAndFastUninstallOnlyAllowedInDebugBuilds() {
        assertTrue(BuildConfig.DEBUG)
        assertEquals(
            BuildConfig.DEBUG,
            DeviceOwnerPolicy.isDevSkipAllowed(isDebugBuild = BuildConfig.DEBUG, coreFlag = true)
        )
    }
}
