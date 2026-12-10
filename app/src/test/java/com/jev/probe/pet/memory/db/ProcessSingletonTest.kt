package com.jev.probe.pet.memory.db

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessSingletonTest {
    @Test
    fun provider_evidence_policy_rejects_sidecars_without_main_but_allows_fresh_absence() {
        assertFalse(hasOrphanDatabaseSidecars(mainExists = false, walExists = false, shmExists = false))
        assertFalse(hasOrphanDatabaseSidecars(mainExists = true, walExists = true, shmExists = true))
        assertTrue(hasOrphanDatabaseSidecars(mainExists = false, walExists = true, shmExists = false))
        assertTrue(hasOrphanDatabaseSidecars(mainExists = false, walExists = false, shmExists = true))
    }

    @Test
    fun existing_database_requires_a_complete_supported_sqlite_header_before_writable_open() {
        val validHeader = ByteArray(100).also { header ->
            "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(header)
            header[63] = 1
        }
        val unstartedHeader = validHeader.copyOf().also { it[63] = 0 }
        val futureHeader = validHeader.copyOf().also { it[63] = 2 }

        assertTrue(hasSupportedSqliteV1Header(validHeader, fileSize = 4096))
        assertFalse(hasSupportedSqliteV1Header(byteArrayOf(), fileSize = 0))
        assertFalse(hasSupportedSqliteV1Header("not sqlite".toByteArray(), fileSize = 4096))
        assertFalse(hasSupportedSqliteV1Header(validHeader, fileSize = 99))
        assertFalse(hasSupportedSqliteV1Header(unstartedHeader, fileSize = 4096))
        assertTrue(hasSupportedSqliteV1Header(unstartedHeader, fileSize = 4096, hasWal = true))
        assertFalse(hasSupportedSqliteV1Header(futureHeader, fileSize = 4096))
    }

    @Test
    fun opened_value_is_published_before_cancelled_caller_resumes() = runTest {
        val callerScheduler = TestCoroutineScheduler()
        val ioScheduler = TestCoroutineScheduler()
        val caller = StandardTestDispatcher(callerScheduler)
        val io = StandardTestDispatcher(ioScheduler)
        val value = Any()
        var opens = 0
        val singleton = ProcessSingleton(io) {
            opens++
            value
        }
        val scope = CoroutineScope(SupervisorJob() + caller)

        val cancelled = scope.async { singleton.get() }
        callerScheduler.runCurrent()
        ioScheduler.runCurrent()
        cancelled.cancel()
        callerScheduler.runCurrent()

        assertThrows(CancellationException::class.java) { runBlocking { cancelled.await() } }
        val reused = scope.async { singleton.get() }
        callerScheduler.runCurrent()
        assertSame(value, runBlocking { reused.await() })
        assertEquals(1, opens)
    }
}
