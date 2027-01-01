package com.feelime.ime.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    @Test fun requiresMatchingReleaseIdentityAndNewerCode() {
        fun accept(pkg: String = "ime", code: Int = 92, signer: Array<String>? = arrayOf("release"),
                   version: String? = "1.8.0") =
            acceptsUpdate("ime", 91, arrayOf("release"), "1.8.0", pkg, code, signer, version)
        assertTrue(accept())
        assertFalse(accept(pkg = "ime.dev"))
        assertFalse(accept(code = 91))
        assertFalse(accept(code = 90))
        assertFalse(accept(signer = arrayOf("other")))
        assertFalse(accept(signer = null))
        assertFalse(accept(version = "1.9.0"))
        assertFalse(acceptsUpdate("ime", 91, emptyArray<String>(), "1.8.0", "ime", 92, emptyArray(), "1.8.0"))
    }
}
