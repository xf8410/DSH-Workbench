package io.github.jackwener.dsh.core.engine

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Test

class EngineRecoveryTest {
    @Test fun repeatedFailuresNeverReuseRetiredIds() {
        assertEquals(1, nextEngineGeneration(0, 0))
        assertEquals(2, nextEngineGeneration(1, 1))
        assertEquals(3, nextEngineGeneration(1, 2))
        assertEquals(4, nextEngineGeneration(1, 3))
    }

    @Test fun requestAfterEofFailsWithoutWriting() = runBlocking {
        val output = ByteArrayOutputStream()
        val peer = JsonRpcPeer("sdk", ByteArrayInputStream(byteArrayOf()), output, this,
            onRequest = { _, _ -> JsonNull }, onNotification = { _, _ -> }, onClosed = {})
        peer.start()
        withTimeout(2000L) { peer.closed.await() }
        val failure = runCatching { withTimeout(2000L) { peer.request("initialize") } }.exceptionOrNull()
        assertEquals(-32000, (failure as? JsonRpcException)?.code)
        assertEquals(0, output.size())
    }
}