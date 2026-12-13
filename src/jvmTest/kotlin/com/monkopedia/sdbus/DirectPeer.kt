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
import java.io.PrintStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.HexFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * A minimal brokerless D-Bus peer for direct-connection tests: an AF_UNIX listener that completes
 * the SASL EXTERNAL handshake (`NUL` / `AUTH` / `NEGOTIATE_UNIX_FD` / `BEGIN`) and can then push
 * arbitrary frames down the socket with [emit]. Anything the client sends after `BEGIN` is read and
 * discarded. Enough for [createDirectBusConnection] to establish a direct connection, which —
 * unlike a bus connection — never sends `Hello`.
 *
 * Runs in this JVM; [DirectPeerProcess] runs the same peer in a child process, for tests that
 * must tell the peer's identity apart from this process's.
 *
 * The socket is driven through [SocketChannel.read]/[SocketChannel.write] directly, NEVER through
 * `Channels.newInputStream`/`newOutputStream`: on JDK 17 those streams hold the channel's
 * `blockingLock()` for the whole of a blocking read, so a write from another thread waits until
 * the read returns. With a drain loop parked in `read` that is forever -- which is how this
 * harness deadlocked CI (JDK 17) while passing on JDK 21, whose streams no longer take that lock.
 */
internal class DirectPeer : Closeable {
    private val directory: Path = Files.createTempDirectory("sdbus-direct")
    private val socketPath: Path = directory.resolve("peer")
    private val listener: ServerSocketChannel =
        ServerSocketChannel.open(StandardProtocolFamily.UNIX)
            .apply { bind(UnixDomainSocketAddress.of(socketPath)) }
    private val connected = CountDownLatch(1)
    private val client = AtomicReference<SocketChannel?>(null)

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
                runCatching { channel.close() }
            }
        }
    }

    /** Blocks until a client has completed the handshake, so [emit] has somewhere to write. */
    fun awaitConnected() {
        check(connected.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            "peer handshake did not complete within ${TIMEOUT_SECONDS}s"
        }
    }

    /** Writes [message] to the most recently connected client. */
    fun emit(message: WireMessage) = emitBytes(WireMessageCodec.encode(message))

    /**
     * Writes [frame] to the client, failing (and closing the socket) if the write has not
     * completed within [TIMEOUT_SECONDS] -- a write must never be able to hang a test.
     */
    fun emitBytes(frame: ByteArray) {
        val channel = checkNotNull(client.get()) { "peer is not connected" }
        val failure = AtomicReference<Throwable?>(null)
        val writer = thread(start = true, isDaemon = true, name = "sdbus-test-direct-peer-emit") {
            runCatching { synchronized(this) { channel.writeFully(frame) } }
                .onFailure(failure::set)
        }
        writer.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS))
        if (writer.isAlive) {
            runCatching { channel.close() } // unblocks the stuck write
            error("peer write of ${frame.size} bytes did not complete within ${TIMEOUT_SECONDS}s")
        }
        failure.get()?.let { throw IOException("peer write failed: $it", it) }
    }

    private fun serve(channel: SocketChannel) {
        val one = ByteBuffer.allocate(1)
        fun readByte(): Int {
            one.clear()
            return if (channel.read(one) < 0) -1 else one.get(0).toInt() and 0xff
        }
        fun readLine(): String = buildString {
            while (!endsWith("\r\n")) {
                val c = readByte()
                if (c < 0) return@buildString
                append(c.toChar())
            }
        }.removeSuffix("\r\n")
        fun writeLine(line: String) =
            channel.writeFully("$line\r\n".toByteArray(StandardCharsets.US_ASCII))

        readByte() // the mandatory leading NUL
        readLine() // AUTH EXTERNAL <uid>
        writeLine("OK 0123456789abcdef0123456789abcdef")
        readLine() // NEGOTIATE_UNIX_FD
        writeLine("AGREE_UNIX_FD")
        readLine() // BEGIN
        client.set(channel)
        connected.countDown()
        // Drain (and ignore) whatever the client sends -- e.g. replies to calls [emit]ted at it --
        // so it never blocks on a full socket buffer. SocketChannel reads and writes take separate
        // locks, so this parked read does not stop [emitBytes] from writing.
        val sink = ByteBuffer.allocate(4096)
        while (channel.read(sink.clear()) >= 0) Unit
    }

    private fun SocketChannel.writeFully(bytes: ByteArray) {
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) write(buffer)
    }

    override fun close() {
        runCatching { listener.close() }
        runCatching { client.get()?.close() }
        acceptor.join(1_000)
        runCatching { Files.deleteIfExists(socketPath) }
        runCatching { Files.deleteIfExists(directory) }
    }

    companion object {
        const val TIMEOUT_SECONDS = 10L
    }
}

/**
 * [DirectPeer] running in a CHILD JVM, driven over its stdin/stdout. Its socket credentials
 * (`SO_PEERCRED`) therefore name a different process, [pid], than this one — the only way a
 * single-process test can tell "the peer's credentials" from "ours".
 *
 * Every wait is bounded, and every failure message carries the child's stderr: the child's own
 * watchdog ([DirectPeerMain]) dumps its threads there and exits if a command wedges, so a CI
 * failure says where the child was stuck instead of only that it was.
 */
internal class DirectPeerProcess : Closeable {
    private val process: Process = ProcessBuilder(
        File(System.getProperty("java.home"), "bin/java").path,
        "-cp",
        System.getProperty("java.class.path"),
        DirectPeerMain::class.java.name
    ).start()
    private val commands = PrintStream(process.outputStream, true, StandardCharsets.US_ASCII)

    // The child's stdout, pumped onto a queue by a daemon thread so [expect] can wait with a
    // deadline: a wedged child then FAILS the test in bounded time instead of hanging the build.
    private val replies = LinkedBlockingQueue<String>()
    private val stdoutPump = thread(start = true, isDaemon = true, name = "sdbus-test-peer-out") {
        runCatching {
            BufferedReader(InputStreamReader(process.inputStream)).useLines { lines ->
                lines.forEach(replies::put)
            }
        }
        replies.put(EOF)
    }

    // The child's stderr, kept (tail only) for failure messages.
    private val stderr = StringBuffer()
    private val stderrPump = thread(start = true, isDaemon = true, name = "sdbus-test-peer-err") {
        runCatching {
            BufferedReader(InputStreamReader(process.errorStream)).useLines { lines ->
                lines.forEach { line ->
                    stderr.append(line).append('\n')
                    if (stderr.length > STDERR_KEEP_CHARS) {
                        stderr.delete(0, stderr.length - STDERR_KEEP_CHARS)
                    }
                }
            }
        }
    }

    val pid: Long = process.pid()
    val address: String = try {
        expect("ADDRESS ")
    } catch (t: Throwable) {
        close()
        throw t
    }

    fun awaitConnected() {
        commands.println("AWAIT")
        expect("CONNECTED")
    }

    fun emit(message: WireMessage) {
        commands.println("EMIT " + HexFormat.of().formatHex(WireMessageCodec.encode(message)))
        expect("EMITTED")
    }

    private fun expect(prefix: String): String {
        val line = replies.poll(REPLY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            ?: fail("sent no '$prefix' within ${REPLY_TIMEOUT_SECONDS}s")
        if (line == EOF) fail("closed its output before '$prefix'")
        if (!line.startsWith(prefix)) fail("said '$line', expected '$prefix'")
        return line.removePrefix(prefix)
    }

    private fun fail(what: String): Nothing {
        val status = if (process.waitFor(EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            "exit ${process.exitValue()}"
        } else {
            process.destroyForcibly()
            process.waitFor(EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            "killed"
        }
        stderrPump.join(TimeUnit.SECONDS.toMillis(EXIT_TIMEOUT_SECONDS))
        error("direct peer process $pid $what ($status); its stderr:\n$stderr")
    }

    override fun close() {
        runCatching { commands.close() } // EOF on stdin: the child closes its peer and exits
        if (!process.waitFor(EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor(EXIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }
        stdoutPump.join(TimeUnit.SECONDS.toMillis(EXIT_TIMEOUT_SECONDS))
        stderrPump.join(TimeUnit.SECONDS.toMillis(EXIT_TIMEOUT_SECONDS))
    }

    private companion object {
        // Generous: it covers a cold child-JVM start on a loaded CI runner, and is longer than
        // the child's own per-command watchdog so the child's thread dump arrives first.
        const val REPLY_TIMEOUT_SECONDS = 30L
        const val EXIT_TIMEOUT_SECONDS = 5L
        const val STDERR_KEEP_CHARS = 32_768

        // Not a line the child can print (its lines carry no NUL), so it marks end-of-stream.
        const val EOF = "\u0000EOF"
    }
}

/** Child-process entry point of [DirectPeerProcess]. */
internal object DirectPeerMain {
    // Shorter than DirectPeerProcess's reply timeout, so a wedged command is reported from here.
    private const val COMMAND_TIMEOUT_SECONDS = 20L

    @JvmStatic
    fun main(args: Array<String>) {
        DirectPeer().use { peer ->
            println("ADDRESS ${peer.address}")
            System.out.flush()
            val commands = BufferedReader(InputStreamReader(System.`in`))
            while (true) {
                val command = commands.readLine() ?: break
                runWithWatchdog(command) {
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

    private fun runWithWatchdog(command: String, block: () -> Unit) {
        val failure = AtomicReference<Throwable?>(null)
        val worker = thread(start = true, isDaemon = true, name = "direct-peer-command") {
            runCatching(block).onFailure(failure::set)
        }
        worker.join(TimeUnit.SECONDS.toMillis(COMMAND_TIMEOUT_SECONDS))
        val error = failure.get()
        if (!worker.isAlive && error == null) return
        System.err.println(
            if (error != null) {
                "direct peer: '${command.take(40)}' failed: ${error.stackTraceToString()}"
            } else {
                "direct peer: '${command.take(40)}' still running after " +
                    "${COMMAND_TIMEOUT_SECONDS}s; threads:\n" + threadDump()
            }
        )
        System.err.flush()
        exitProcess(if (error != null) 2 else 3)
    }

    private fun threadDump(): String =
        Thread.getAllStackTraces().entries.joinToString("\n") { (thread, stack) ->
            "\"${thread.name}\" ${thread.state}\n" + stack.joinToString("\n") { "\tat $it" }
        }
}
