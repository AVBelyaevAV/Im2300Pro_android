package ru.prom.im2300pro.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import ru.prom.im2300pro.protocol.BridgeTransport
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

class TcpBridgeTransport(
    private val host: String,
    private val port: Int
) : BridgeTransport {

    override val name: String = "TCP Мост ($host:$port)"
    private var socket: Socket? = null

    override suspend fun connect() = withContext(Dispatchers.IO) {
        disconnect()
        val s = Socket()
        s.connect(InetSocketAddress(host, port), 3000)
        s.soTimeout = 1500
        socket = s
    }

    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        runCatching { socket?.close() }
        socket = null
    }

    override suspend fun sendAndReceive(request: ByteArray, timeoutMs: Long): ByteArray =
        withContext(Dispatchers.IO) {
            val s = socket ?: throw IllegalStateException("TCP-соединение не установлено")
            withTimeout(timeoutMs) {
                s.soTimeout = timeoutMs.toInt()
                val out: OutputStream = s.getOutputStream()
                val inp: InputStream = s.getInputStream()
                out.write(request)
                out.flush()
                val buf = ByteArray(512)
                val read = inp.read(buf)
                if (read <= 0) throw IllegalStateException("Пустой ответ от TCP-моста")
                buf.copyOf(read)
            }
        }
}

class BluetoothBridgeTransport(
    private val adapter: BluetoothAdapter,
    private val macAddress: String
) : BridgeTransport {

    override val name: String = "Bluetooth SPP ($macAddress)"
    private var btSocket: BluetoothSocket? = null

    @SuppressLint("MissingPermission")
    override suspend fun connect() = withContext(Dispatchers.IO) {
        disconnect()
        val device = adapter.getRemoteDevice(macAddress)
        val uuid = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        val sock = device.createRfcommSocketToServiceRecord(uuid)
        adapter.cancelDiscovery()
        sock.connect()
        btSocket = sock
    }

    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        runCatching { btSocket?.close() }
        btSocket = null
    }

    override suspend fun sendAndReceive(request: ByteArray, timeoutMs: Long): ByteArray =
        withContext(Dispatchers.IO) {
            val sock = btSocket ?: throw IllegalStateException("Bluetooth-сокет не подключен")
            withTimeout(timeoutMs) {
                val out = sock.outputStream
                val inp = sock.inputStream
                out.write(request)
                out.flush()
                val buf = ByteArray(512)
                val read = inp.read(buf)
                if (read <= 0) throw IllegalStateException("Пустой ответ по Bluetooth")
                buf.copyOf(read)
            }
        }
}
