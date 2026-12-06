package com.lyricautopsy.app.library

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportCancellationGateTest {
    @Test
    fun `active gate runs the write and returns its result`() = runBlocking {
        val gate = ImportCancellationGate()
        var writes = 0

        val result = gate.runIfActive {
            writes += 1
            "saved"
        }

        assertEquals("saved", result)
        assertEquals(1, writes)
    }

    @Test
    fun `cancelled gate never starts the write`() = runBlocking {
        val gate = ImportCancellationGate()
        gate.cancel()
        var writes = 0

        val result = gate.runIfActive {
            writes += 1
            "saved"
        }

        assertNull(result)
        assertEquals(0, writes)
        assertTrue(gate.isCancelled)
    }

    @Test
    fun `cancellation during a write discards its result`() = runBlocking {
        val gate = ImportCancellationGate()
        var writes = 0

        val result = gate.runIfActive {
            writes += 1
            gate.cancel()
            "saved"
        }

        assertNull(result)
        assertEquals(1, writes)
        assertNull(gate.runIfActive { "another write" })
    }

    @Test
    fun `a fresh run gets an active gate while the stale one stays cancelled`() = runBlocking {
        val stale = ImportCancellationGate()
        stale.cancel()
        val fresh = ImportCancellationGate()

        assertNull(stale.runIfActive { "stale write" })
        assertEquals("fresh write", fresh.runIfActive { "fresh write" })
    }
}
