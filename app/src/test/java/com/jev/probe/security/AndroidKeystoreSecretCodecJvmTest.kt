package com.jev.probe.security

import org.junit.Assert.assertEquals
import org.junit.Test

class AndroidKeystoreSecretCodecJvmTest {
    @Test fun `blank secrets use an explicit sentinel without opening Android Keystore`() {
        val codec = AndroidKeystoreSecretCodec("unit-test-alias")

        SecretId.entries.forEach { id ->
            val sealed = codec.seal(id, "")

            assertEquals("empty-v1:${id.name}", sealed)
            assertEquals("", codec.open(id, sealed))
        }
    }
}
