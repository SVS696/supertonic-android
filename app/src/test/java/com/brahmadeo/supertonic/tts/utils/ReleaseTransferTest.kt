package com.brahmadeo.supertonic.tts.utils

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory

class ReleaseTransferTest {
    private val payload = ByteArray(400_000) { it.toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
    private fun files(test: (File, File) -> Unit) {
        val dir = createTempDirectory().toFile()
        try { test(File(dir, "part"), File(dir, "apk")) } finally { dir.deleteRecursively() }
    }

    @Test fun slowTransferReportsProgressAndChecksFileBeforeHandoff() = files { part, apk ->
        val progress = mutableListOf<UpdateProgress>()
        var time = 0L
        var checks = 0
        val t = ReleaseTransfer(hash, { progress += it }, {
            assertFalse(apk.exists())
            assertEquals(part, it)
            assertArrayEquals(payload, it.readBytes())
            checks++
        }, {}, { time += 500L; time })
        assertEquals(apk, t.receive(payload.inputStream(), payload.size.toLong(), part, apk))
        assertEquals(1, checks)
        assertFalse(part.exists())
        assertArrayEquals(payload, apk.readBytes())
        assertTrue(progress.any { it.percent == 32 && it.speed == 262144L })
        assertTrue(progress.any { it.percent == 100 })
        assertTrue(progress.takeLast(2).first().label.contains("SHA-256"))
        assertTrue(progress.last().label.contains("пакет"))
    }

    @Test fun unknownLengthNeverInventsPercentage() = files { part, apk ->
        val progress = mutableListOf<UpdateProgress>()
        var time = 0L
        ReleaseTransfer(hash, { progress += it }, {}, {}, { time += 1000L; time })
            .receive(payload.inputStream(), -1, part, apk)
        assertTrue(progress.all { it.percent == null && "%" !in it.detail() })
        assertTrue(progress.any { it.bytes == payload.size.toLong() && it.speed != null })
    }

    @Test fun interruptedAndTruncatedTransfersAreNotInstalled() = files { part, apk ->
        val t = ReleaseTransfer(hash, {}, { fail("unexpected package validation") }, {})
        val broken = object : InputStream() { override fun read(): Int = throw IOException("offline") }
        for (stream in listOf(broken, payload.take(12).toByteArray().inputStream())) {
            assertTrue(runCatching { t.receive(stream, payload.size.toLong(), part, apk) }.isFailure)
            assertFalse(part.exists() || apk.exists())
        }
    }

    @Test fun wrongDigestOrPackageBlocksInstaller() = files { part, apk ->
        for (digest in listOf("incorrect", hash)) {
            val t = ReleaseTransfer(digest, {}, {
                assertEquals(hash, digest)
                error("package")
            }, {})
            val error = runCatching { t.receive(payload.inputStream(), -1, part, apk) }.exceptionOrNull()
            assertTrue(error is IllegalStateException)
            assertFalse(part.exists() || apk.exists())
        }
    }

    @Test fun cachedApkMustPassBothChecks() = files { _, apk ->
        var verified = 0
        val t = ReleaseTransfer(hash, {}, { verified++ }, {})
        apk.writeText("bad")
        assertFalse(t.cached(apk))
        assertEquals(0, verified)
        apk.writeBytes(payload)
        assertTrue(t.cached(apk))
        assertEquals(1, verified)
    }
}
