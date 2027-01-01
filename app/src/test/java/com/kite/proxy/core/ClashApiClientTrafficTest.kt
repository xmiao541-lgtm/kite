package com.kite.proxy.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStreamWriter
import java.net.ServerSocket
import java.util.concurrent.Executors

class ClashApiClientTrafficTest {

    /** 回归测试：mihomo /traffic 是永不结束的 chunked 流，必须只读第一帧后立即关闭。 */
    @Test
    fun traffic_readsFirstFrameWithoutWaitingForStreamEnd() {
        val srv = ServerSocket(0)
        val port = srv.localPort
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            try {
                srv.accept().use { sock ->
                    val out = OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8)
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n")
                    var up = 1234L
                    while (!sock.isClosed) {
                        val frame = "{\"up\":$up,\"down\":5678,\"upTotal\":100,\"downTotal\":200}\n"
                        out.write("${frame.length.toString(16)}\r\n$frame\r\n")
                        out.flush()
                        up += 1
                        Thread.sleep(100)
                    }
                }
            } catch (_: Throwable) {
            }
        }
        try {
            val client = ClashApiClient(port, "test")
            val start = System.currentTimeMillis()
            val frame = client.traffic()
            val elapsed = System.currentTimeMillis() - start
            assertNotNull("traffic() should return first frame", frame)
            assertEquals(1234L, frame!!.optLong("up"))
            assertEquals(5678L, frame.optLong("down"))
            assertTrue("traffic() blocked for ${elapsed}ms", elapsed < 3000)
        } finally {
            srv.close()
            executor.shutdownNow()
        }
    }
}
