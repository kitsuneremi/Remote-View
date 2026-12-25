package com.remoteview.client

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.io.IOException
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteInputSenderTest {
    @Test
    fun sendsNormalizedPointerButtonsKeysAndUnicodeText() {
        val loopback = InetAddress.getByName("127.0.0.1")
        DatagramSocket(0, loopback).use { server ->
            server.soTimeout = 2_000
            RemoteInputSender(
                HostInfo("test", loopback.hostAddress!!, server.localPort),
                {}
            ).use { sender ->
                sender.moveTo(0, 65535)
                sender.moveTouchpadBy(12, -8)
                sender.setButton("RIGHT", true)
                sender.setKey(65, true)
                sender.sendText("Xin chào")

                assertEquals("RVINPUT|MOVE|0|65535", receiveText(server))
                assertEquals("RVINPUT|PAD|12|-8", receiveText(server))
                assertEquals("RVINPUT|BUTTON|RIGHT|DOWN", receiveText(server))
                assertEquals("RVINPUT|KEY|DOWN|65", receiveText(server))
                val expectedText = Base64.getEncoder().encodeToString(
                    "Xin chào".toByteArray(Charsets.UTF_8)
                )
                assertEquals("RVINPUT|TEXT|$expectedText", receiveText(server))
            }
        }
    }

    @Test
    fun reportsSocketFailureWithoutThrowingFromInputEvents() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val failure = IOException("network unavailable")
        val failingSocket = object : DatagramSocket() {
            override fun send(packet: DatagramPacket) {
                throw failure
            }
        }
        val reportedErrors = mutableListOf<Exception>()
        val errorReported = CountDownLatch(1)

        RemoteInputSender(
            HostInfo("test", loopback.hostAddress!!, 5002),
            {
                reportedErrors.add(it)
                errorReported.countDown()
            },
            failingSocket
        ).use { sender ->
            sender.setButton("LEFT", true)
            sender.setButton("LEFT", false)
            assertEquals(true, errorReported.await(2, TimeUnit.SECONDS))
        }

        assertEquals(listOf(failure), reportedErrors)
    }

    private fun receiveText(socket: DatagramSocket): String {
        val buffer = ByteArray(1500)
        val packet = DatagramPacket(buffer, buffer.size)
        socket.receive(packet)
        return String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
    }
}
