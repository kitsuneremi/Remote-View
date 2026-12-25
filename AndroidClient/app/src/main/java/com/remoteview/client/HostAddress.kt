package com.remoteview.client

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress

object HostAddress {
    fun resolveIpv4(hostname: String): InetAddress {
        return InetAddress.getAllByName(hostname)
            .firstOrNull { it is Inet4Address }
            ?: throw IOException("Host không có địa chỉ IPv4 để kết nối.")
    }
}
