/**
 *
 * (C) 2024 - 2026 Jason Monk <monkopedia@gmail.com>
 *
 * Project: sdbus-kotlin
 * Description: High-level D-Bus IPC kotlin library based on sd-bus
 *
 * This file is part of sdbus-kotlin.
 *
 * sdbus-kotlin is free software: you can redistribute it and/or modify it under the terms of the
 * GNU Lesser General Public License as published by the Free Software Foundation, either
 * version 3 of the License, or (at your option) any later version.
 *
 * sdbus-kotlin is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License along with
 * sdbus-kotlin. If not, see <https://www.gnu.org/licenses/>.
 */
package com.monkopedia.sdbus

import com.monkopedia.sdbus.internal.jvmdbus.WireMessage
import com.monkopedia.sdbus.internal.jvmdbus.WireMessageCodec
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.PrintStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.HexFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * A minimal brokerless D-Bus peer for direct-connection tests: an AF_UNIX listener that completes
 * the SASL EXTERNAL handshake (`NUL` / `AUTH` / `NEGOTIATE_UNIX_FD` / `BEGIN`) and can then push
 * arbitrary frames down the socket with [emit]. Anything the client sends after `BEGIN` is read and
 * discarded. Enough for [createDirectBusConnection] to establish a direct connection, which —
 * unlike a bus connection — never sends `Hello`.
 *
 * Runs in this JVM; [DirectPeerProcess] runs the same peer in a child process, for tests that
 * must tell the peer's identity apart from this process's.
 */
internal class DirectPeer : Closeable {
    private val directory: Path = Files.createTempDirectory("sdbus-direct")
    private val socketPath: Path = directory.resolve("peer")
    private val listener: ServerSocketChannel =
        ServerSocketChannel.open(StandardProtocolFamily.UNIX)
            .apply { bind(UnixDomainSocketAddress.of(socketPath)) }
    private val connected = CountDownLatch(1)
    private val stream = AtomicReference<OutputStream?>(null)

    val address: String = "unix:path=$socketPath"

    private val acceptor = thread(start = true, isDaemon = true, name = "sdbus-test-direct-peer") {
        while (true) {
            val channel = try {
                listener.accept()
            } catch (_: IOException) {
                return@thread
            }
            thread(start = true, isDaemon = true, name = "sdbus-test-direct-peer-sasl") {
                runCatching { serve(channel) }
            }
        }
    }

    /** Blocks until a client has completed the handshake, so [emit] has somewhere to write. */
    fun awaitConnected() {
        check(connected.await(10, TimeUnit.SECONDS)) { "peer handshake did not complete" }
    }

    /** Writes [message] to the most recently connected client. */
    fun emit(message: WireMessage) = emitBytes(WireMessageCodec.encode(message))

    fun emitBytes(frame: ByteArray) {
        val output = checkNotNull(stream.get()) { "peer is not connected" }
        synchronized(this) {
            output.write(frame)
            output.flush()
        }
    }

    private fun serve(channel: SocketChannel) {
        val input = Channels.newInputStream(channel)
        val output = Channels.newOutputStream(channel)
        fun readLine(): String = buildString {
            while (!endsWith("\r\n")) {
                val c = input.read()
                if (c < 0) return@buildString
                append(c.toChar())
            }
        }.removeSuffix("\r\n")
        fun writeLine(line: String) {
            output.write("$line\r\n".toByteArray(StandardCharsets.US_ASCII))
            output.flush()
        }

        input.read() // the mandatory leading NUL
        readLine() // AUTH EXTERNAL <uid>
        writeLine("OK 0123456789abcdef0123456789abcdef")
        readLine() // NEGOTIATE_UNIX_FD
        writeLine("AGREE_UNIX_FD")
        readLine() // BEGIN
        stream.set(output)
        connected.countDown()
        // Drain (and ignore) whatever the client sends -- e.g. replies to calls [emit]ted at it --
        // so it never blocks on a full socket buffer.
        val sink = ByteArray(4096)
        while (input.read(sink) >= 0) Unit
    }

    override fun close() {
        runCatching { listener.close() }
        acceptor.join(1_000)
        runCatching { Files.deleteIfExists(socketPath) }
        runCatching { Files.deleteIfExists(directory) }
    }
}

/**
 * [DirectPeer] running in a CHILD JVM, driven over its stdin/stdout. Its socket credentials
 * (`SO_PEERCRED`) therefore name a different process, [pid], than this one — the only way a
 * single-process test can tell "the peer's credentials" from "ours".
 */
internal class DirectPeerProcess : Closeable {
    private val process: Process = ProcessBuilder(
        File(System.getProperty("java.home"), "bin/java").path,
        "-cp",
        System.getProperty("java.class.path"),
        DirectPeerMain::class.java.name
    ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    private val replies = BufferedReader(InputStreamReader(process.inputStream))
    private val commands = PrintStream(process.outputStream, true, StandardCharsets.US_ASCII)

    val pid: Long = process.pid()
    val address: String = expect("ADDRESS ")

    fun awaitConnected() {
        commands.println("AWAIT")
        expect("CONNECTED")
    }

    fun emit(message: WireMessage) {
        commands.println("EMIT " + HexFormat.of().formatHex(WireMessageCodec.encode(message)))
        expect("EMITTED")
    }

    private fun expect(prefix: String): String {
        val line = replies.readLine()
            ?: error("direct peer process $pid exited (status ${process.waitFor()})")
        check(line.startsWith(prefix)) { "direct peer process said '$line', expected '$prefix'" }
        return line.removePrefix(prefix)
    }

    override fun close() {
        runCatching { commands.close() }
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
    }
}

/** Child-process entry point of [DirectPeerProcess]. */
internal object DirectPeerMain {
    @JvmStatic
    fun main(args: Array<String>) {
        DirectPeer().use { peer ->
            println("ADDRESS ${peer.address}")
            System.out.flush()
            val commands = BufferedReader(InputStreamReader(System.`in`))
            while (true) {
                val command = commands.readLine() ?: break
                when {
                    command == "AWAIT" -> {
                        peer.awaitConnected()
                        println("CONNECTED")
                    }

                    command.startsWith("EMIT ") -> {
                        peer.emitBytes(HexFormat.of().parseHex(command.removePrefix("EMIT ")))
                        println("EMITTED")
                    }
                }
                System.out.flush()
            }
        }
    }
}
