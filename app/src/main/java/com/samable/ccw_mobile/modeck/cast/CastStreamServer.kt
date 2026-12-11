package com.samable.ccw_mobile.modeck.cast

import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/** TS 帧汇聚：编码线程 publish，电视连接线程消费（单订阅者，队列满丢旧帧保实时） */
class TsHub {
    private val lock = Object()
    private val queue = ArrayDeque<ByteArray>()
    private var closed = false
    private var subscriber: Thread? = null

    val busy: Boolean get() = synchronized(lock) { subscriber != null }

    fun reset() {
        synchronized(lock) {
            queue.clear()
            closed = false
            lock.notifyAll()
        }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
    }

    fun publish(bytes: ByteArray) {
        synchronized(lock) {
            if (closed) { return }
            while (queue.size >= 64) { queue.removeFirst() }
            queue.addLast(bytes)
            lock.notifyAll()
        }
    }

    /** 阻塞把帧写给订阅者；连接断开抛 IOException */
    fun drainTo(out: OutputStream) {
        synchronized(lock) {
            if (closed) { throw IOException("hub closed") }
            if (subscriber != null) { throw IOException("hub busy") }
            subscriber = Thread.currentThread()
        }
        try {
            while (true) {
                val bytes = synchronized(lock) {
                    while (queue.isEmpty() && !closed) { lock.wait(500) }
                    queue.removeFirstOrNull()
                }
                if (bytes != null) {
                    out.write(bytes)
                    out.flush()
                }
                if (synchronized(lock) { closed }) { return }
            }
        } finally {
            synchronized(lock) { subscriber = null }
        }
    }
}

/**
 * 极简 HTTP 服务：GET /live.ts 以 video/mp2t 长连接持续输出 TS 流。
 * 每连接一个线程；已有订阅者时新连接直接 404。
 */
class CastStreamServer(private val hub: TsHub) : Thread("modeck-cast-http") {
    @Volatile var port: Int = 0
        private set
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var running = false

    fun startServer(): Int {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0))
        port = ss.localPort
        serverSocket = ss
        running = true
        start()
        return port
    }

    override fun run() {
        while (running) {
            val socket = try { serverSocket?.accept() } catch (e: Exception) { break }
            if (!running || socket == null) { socket?.closeQuietly(); break }
            Thread { serve(socket) }.start()
        }
    }

    private fun serve(socket: Socket) {
        socket.use { s ->
            s.tcpNoDelay = true
            val input = s.getInputStream()
            val head = StringBuilder()
            val buf = ByteArray(1)
            while (head.length < 8192) {
                val n = try { input.read(buf) } catch (e: IOException) { return }
                if (n < 0) { return }
                head.append(buf[0].toInt().toChar())
                if (head.endsWith("\r\n\r\n")) { break }
            }
            val path = head.toString().substringBefore("\r\n").split(" ").getOrNull(1) ?: "/"
            val out = s.getOutputStream()
            if (path.startsWith("/live.ts") && !hub.busy) {
                out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n".toByteArray()
                )
                out.flush()
                hub.drainTo(out)
            } else {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
            }
        }
    }

    fun stopServer() {
        running = false
        try { serverSocket?.close() } catch (e: Exception) {}
        hub.close()
    }

    private fun Socket.closeQuietly() {
        try { close() } catch (e: Exception) {}
    }
}
