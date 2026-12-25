package com.remoteview.client

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

object ConnectionRequester {
    fun request(
        host: HostInfo,
        width: Int,
        height: Int,
        fps: Int,
        quality: Int,
        bandwidthLimitMbps: Int
    ) {
        val address = HostAddress.resolveIpv4(host.address)
        DatagramSocket().use { socket ->
            sendConfig(socket, address, host.controlPort, width, height, fps)
            val streamSettings =
                "RVSTREAM|$quality|$bandwidthLimitMbps".toByteArray(Charsets.UTF_8)
            socket.send(DatagramPacket(streamSettings, streamSettings.size, address, host.controlPort))
        }
    }

    fun configureDisplay(host: HostInfo, width: Int, height: Int, fps: Int) {
        val address = HostAddress.resolveIpv4(host.address)
        DatagramSocket().use { socket ->
            sendConfig(socket, address, host.controlPort, width, height, fps)
        }
    }

    fun configureStream(host: HostInfo, quality: Int, bandwidthLimitMbps: Int) {
        val payload = "RVSTREAM|$quality|$bandwidthLimitMbps".toByteArray(Charsets.UTF_8)
        val address = HostAddress.resolveIpv4(host.address)
        DatagramSocket().use { socket ->
            socket.send(DatagramPacket(payload, payload.size, address, host.controlPort))
        }
    }

    fun disconnect(host: HostInfo) {
        val payload = "RVDISCONNECT".toByteArray(Charsets.UTF_8)
        val address = HostAddress.resolveIpv4(host.address)
        DatagramSocket().use { socket ->
            socket.send(DatagramPacket(payload, payload.size, address, host.controlPort))
        }
    }

    fun heartbeat(host: HostInfo) {
        val payload = "RVHEARTBEAT".toByteArray(Charsets.UTF_8)
        val address = HostAddress.resolveIpv4(host.address)
        DatagramSocket().use { socket ->
            socket.send(DatagramPacket(payload, payload.size, address, host.controlPort))
        }
    }

    fun measureLatency(host: HostInfo, timeoutMs: Int = 700): Long? {
        val address = HostAddress.resolveIpv4(host.address)
        val token = UUID.randomUUID().toString().replace("-", "")
        val payload = "RVPING|$token".toByteArray(Charsets.UTF_8)
        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMs
            val startedAt = System.nanoTime()
            socket.send(
                DatagramPacket(payload, payload.size, address, host.controlPort)
            )
            val responseBuffer = ByteArray(128)
            val response = DatagramPacket(responseBuffer, responseBuffer.size)
            try {
                socket.receive(response)
            } catch (_: SocketTimeoutException) {
                return null
            }

            val message = String(
                response.data,
                response.offset,
                response.length,
                Charsets.UTF_8
            )
            if (response.address != address ||
                response.port != host.controlPort ||
                message != "RVPONG|$token"
            ) {
                return null
            }
            return TimeUnit.NANOSECONDS.toMillis(
                System.nanoTime() - startedAt
            )
        }
    }

    private fun sendConfig(
        socket: DatagramSocket,
        address: InetAddress,
        controlPort: Int,
        width: Int,
        height: Int,
        fps: Int
    ) {
        val requestId = UUID.randomUUID().toString().replace("-", "")
        val config =
            "RVCONFIG|$width|$height|$fps|$requestId".toByteArray(Charsets.UTF_8)
        val destination = DatagramPacket(config, config.size, address, controlPort)
        socket.soTimeout = CONFIG_ACK_TIMEOUT_MS
        var acknowledged = false
        for (attempt in 0 until CONFIG_ATTEMPTS) {
            socket.send(destination)
            try {
                val responseBuffer = ByteArray(128)
                val response = DatagramPacket(responseBuffer, responseBuffer.size)
                socket.receive(response)
                val message = String(
                    response.data,
                    response.offset,
                    response.length,
                    Charsets.UTF_8
                )
                if (response.address == address &&
                    message == "RVCONFIGACK|$requestId"
                ) {
                    acknowledged = true
                    break
                }
            } catch (_: SocketTimeoutException) {
                // Retry the same request ID so the host can safely deduplicate it.
            }
        }
        if (!acknowledged) {
            throw IOException("Host không xác nhận yêu cầu tạo màn hình ảo.")
        }
    }

    private const val CONFIG_ACK_TIMEOUT_MS = 700
    private const val CONFIG_ATTEMPTS = 4
}
