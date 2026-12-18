package io.github.wangnan05563.airmirror.pc.multi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatibilityPolicyTest {

    @Test
    fun `compatibility baseline accepts supported desktop and android matrix and rejects unsupported`() {
        assertTrue(CompatibilityPolicy.checkDesktop("Windows 11", "amd64", "17.0.12").isEmpty())
        assertTrue(CompatibilityPolicy.checkDesktop("Windows 10", "x86_64", "17").isEmpty())
        assertTrue(CompatibilityPolicy.checkDesktop("Windows 8.1", "amd64", "17").any { it.code == "unsupported_os" })
        assertTrue(CompatibilityPolicy.checkDesktop("Windows 11", "aarch64", "17").any { it.code == "unsupported_arch" })
        assertTrue(CompatibilityPolicy.checkDesktop("Windows 11", "amd64", "11.0.22").any { it.code == "unsupported_java" })

        val matrix = CompatibilityPolicy.representativeMatrix()
        assertEquals(6, matrix.size)
        assertEquals(3, matrix.count { it.orientation == ScreenOrientation.PORTRAIT })
        assertEquals(3, matrix.count { it.orientation == ScreenOrientation.LANDSCAPE })
        matrix.forEach { snapshot ->
            assertTrue("${snapshot.widthPx}x${snapshot.heightPx} 应兼容", CompatibilityPolicy.checkAndroid(snapshot).isEmpty())
        }
        assertTrue(CompatibilityPolicy.checkAndroid(AndroidCompatibilitySnapshot(23, 1080, 1920)).any { it.code == "unsupported_api" })
        assertTrue(CompatibilityPolicy.checkAndroid(AndroidCompatibilitySnapshot(28, 800, 600)).any { it.code == "unsupported_resolution" })
        assertTrue(CompatibilityPolicy.checkAndroid(AndroidCompatibilitySnapshot(28, 1080, 1080)).any { it.code == "square_resolution" })
    }
}