package com.freeutils.dualroute.core.network

import com.freeutils.dualroute.data.model.NetworkSnapshot
import com.freeutils.dualroute.data.model.NetworkType
import java.net.DatagramSocket
import java.nio.channels.SocketChannel

/** Abstraction used by forwarding engines to obtain protected, network-bound outbound sockets. */
interface NetworkBinder {
    fun currentSnapshot(): NetworkSnapshot
    fun hasNetwork(type: NetworkType): Boolean
    fun openSocketChannel(type: NetworkType, protect: (SocketChannel) -> Boolean): SocketChannel
    fun openDatagramSocket(type: NetworkType, protect: (DatagramSocket) -> Boolean): DatagramSocket
}
