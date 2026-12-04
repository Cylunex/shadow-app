package com.shadow.life

import org.junit.Assume.assumeTrue
import org.junit.Test

class SamsungRuntimeTest {
    @Test fun `Samsung builds can load the Parceler interface at runtime`() {
        assumeTrue(BuildConfig.SAMSUNG_HEALTH_DATA_AVAILABLE)
        Class.forName("kotlinx.parcelize.Parceler")
    }
}
