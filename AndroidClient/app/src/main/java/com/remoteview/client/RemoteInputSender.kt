package com.remoteview.client

import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.Executors

class RemoteInputSender internal constructor(
    host: HostInfo,
    private val onError: (Exception) -> Unit,
    private val socket: DatagramSocket = DatagramSocket()
) : Closeable {
    private val address = HostAddress.resolveIpv4(host.address)
    private val controlPort = host.controlPort
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "RemoteView-Input").apply { isDaemon = true }
    }
    @Volatile
    private var closed = false
    private var errorReported = false

    @Synchronized
    fun send(message: String) {
        if (closed) {
            return
        }
        val payload = message.toByteArray(StandardCharsets.UTF_8)
        ioExecutor.execute {
            try {
                socket.send(DatagramPacket(payload, payload.size, address, controlPort))
            } catch (ex: IOException) {
                reportError(ex)
            } catch (ex: SecurityException) {
                reportError(ex)
            } catch (ex: IllegalArgumentException) {
                reportError(ex)
            }
        }
    }

    private fun reportError(exception: Exception) {
        if (!closed && !errorReported) {
            errorReported = true
            onError(exception)
        }
    }

    fun moveTo(x: Int, y: Int) = send("RVINPUT|MOVE|$x|$y")

    fun moveBy(x: Int, y: Int) = send("RVINPUT|REL|$x|$y")

    fun moveTouchpadBy(x: Int, y: Int) = send("RVINPUT|PAD|$x|$y")

    fun setButton(button: String, pressed: Boolean) =
        send("RVINPUT|BUTTON|$button|${if (pressed) "DOWN" else "UP"}")

    fun setKey(virtualKey: Int, pressed: Boolean) =
        send("RVINPUT|KEY|${if (pressed) "DOWN" else "UP"}|$virtualKey")

    fun releaseAll() = send("RVINPUT|RELEASE")

    fun sendText(text: String) {
        if (text.isNotEmpty()) {
            val encoded = Base64.getEncoder().encodeToString(
                text.toByteArray(StandardCharsets.UTF_8)
            )
            send("RVINPUT|TEXT|$encoded")
        }
    }

    @Synchronized
    override fun close() {
        if (!closed) {
            closed = true
            ioExecutor.execute { socket.close() }
            ioExecutor.shutdown()
        }
    }
}
