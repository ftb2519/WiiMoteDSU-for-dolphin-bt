package nl.dijkitech.wiimote_dsu

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import kotlin.concurrent.thread

class BluetoothDsuServer(
    private val context: Context,
    private val onStatus: (Map<String, Any?>) -> Unit
) {
    @Volatile
    private var running = false

    @Volatile
    private var listener: BluetoothServerSocket? = null

    @Volatile
    private var connection: BluetoothSocket? = null

    @Volatile
    private var udpSocket: DatagramSocket? = null

    private val writeLock = Any()

    val isRunning: Boolean
        get() = running

    fun start() {
        if (running) return
        val adapter = getAdapter()
            ?: throw IllegalStateException("Bluetooth is not available on this device")
        if (!adapter.isEnabled) {
            throw IllegalStateException("Turn on Bluetooth before starting the DSU server")
        }
        running = true
        thread(name = "WiiMoteDSU-BluetoothServer", isDaemon = true) {
            acceptLoop(adapter)
        }
        postStatus("listening")
    }

    fun stop() {
        if (!running && listener == null && connection == null && udpSocket == null) return
        running = false
        try {
            listener?.close()
        } catch (_: IOException) {
        }
        listener = null
        try {
            connection?.close()
        } catch (_: IOException) {
        }
        connection = null
        udpSocket?.close()
        udpSocket = null
        postStatus("off")
    }

    private fun getAdapter(): BluetoothAdapter? {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            ?: return null
        return manager.adapter
    }

    private fun acceptLoop(adapter: BluetoothAdapter) {
        while (running) {
            var server: BluetoothServerSocket? = null
            try {
                val serverSocket = adapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SPP_UUID)
                server = serverSocket
                listener = serverSocket
                postStatus("listening")
                val socket = serverSocket.accept()
                try {
                    serverSocket.close()
                } catch (_: IOException) {
                }
                if (listener === serverSocket) listener = null
                if (!running) {
                    socket.close()
                    break
                }
                handleConnection(socket)
            } catch (e: Exception) {
                if (running) {
                    postStatus("error", e.message ?: "Bluetooth server error")
                    try {
                        Thread.sleep(500L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            } finally {
                try {
                    server?.close()
                } catch (_: IOException) {
                }
                if (listener === server) listener = null
            }
        }
    }

    private fun handleConnection(socket: BluetoothSocket) {
        connection = socket
        val udp = DatagramSocket(null)
        try {
            udp.bind(InetSocketAddress(LOOPBACK, 0))
            udp.soTimeout = UDP_TIMEOUT_MS
            udpSocket = udp
            postStatus("connected", socket.remoteDevice.name ?: "paired device")
            val receiver = thread(name = "WiiMoteDSU-BluetoothUDP", isDaemon = true) {
                receiveUdp(udp, socket)
            }
            try {
                val input = socket.inputStream
                while (running && socket.isConnected) {
                    val packet = readPacket(input) ?: break
                    udp.send(DatagramPacket(packet, packet.size, LOOPBACK, DSU_PORT))
                }
            } finally {
                try {
                    socket.close()
                } catch (_: IOException) {
                }
                udp.close()
                try {
                    receiver.join(500L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        } finally {
            udpSocket = null
            connection = null
            udp.close()
            try {
                socket.close()
            } catch (_: IOException) {
            }
            if (running) postStatus("listening")
        }
    }

    private fun receiveUdp(udp: DatagramSocket, socket: BluetoothSocket) {
        val buffer = ByteArray(MAX_PACKET_SIZE)
        while (running && !udp.isClosed && socket.isConnected) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                udp.receive(packet)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: IOException) {
                break
            }
            if (packet.length == 0) continue
            val data = packet.data.copyOf(packet.length)
            try {
                writePacket(socket.outputStream, data)
            } catch (e: IOException) {
                Log.w(TAG, "Failed to write DSU packet to Bluetooth", e)
                try {
                    socket.close()
                } catch (_: IOException) {
                }
                break
            }
        }
    }

    private fun readPacket(input: InputStream): ByteArray? {
        val header = ByteArray(4)
        if (!readFully(input, header, true)) return null
        val length = (header[0].toInt() and 0xFF) or
            ((header[1].toInt() and 0xFF) shl 8) or
            ((header[2].toInt() and 0xFF) shl 16) or
            ((header[3].toInt() and 0xFF) shl 24)
        if (length <= 0 || length > MAX_PACKET_SIZE) {
            throw IOException("Invalid DSU frame length: $length")
        }
        val packet = ByteArray(length)
        readFully(input, packet, false)
        return packet
    }

    private fun readFully(input: InputStream, buffer: ByteArray, allowEof: Boolean): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count < 0) {
                if (allowEof && offset == 0) return false
                throw IOException("Bluetooth stream ended unexpectedly")
            }
            offset += count
        }
        return true
    }

    private fun writePacket(output: OutputStream, packet: ByteArray) {
        val frame = ByteArray(packet.size + 4)
        frame[0] = (packet.size and 0xFF).toByte()
        frame[1] = ((packet.size ushr 8) and 0xFF).toByte()
        frame[2] = ((packet.size ushr 16) and 0xFF).toByte()
        frame[3] = ((packet.size ushr 24) and 0xFF).toByte()
        packet.copyInto(frame, 4)
        synchronized(writeLock) {
            output.write(frame)
            output.flush()
        }
    }

    private fun postStatus(status: String, message: String? = null) {
        onStatus(mapOf<String, Any?>("status" to status, "message" to message))
    }

    companion object {
        private const val TAG = "WiiMoteDSUBluetooth"
        private const val SERVICE_NAME = "WiiMoteDSU"
        private const val DSU_PORT = 26760
        private const val MAX_PACKET_SIZE = 64 * 1024
        private const val UDP_TIMEOUT_MS = 200
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private val LOOPBACK: InetAddress = InetAddress.getByName("127.0.0.1")
    }
}
