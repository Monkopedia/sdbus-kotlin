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
package com.monkopedia.sdbus.internal.jvmdbus

import com.monkopedia.sdbus.Message
import com.monkopedia.sdbus.MethodReply
import java.util.concurrent.ConcurrentHashMap

/**
 * JVM-side static dispatch table for method calls.
 *
 * This is intentionally reflection-free in backend code. Call sites can register
 * concrete typed bindings (typically generated code) keyed by D-Bus interface/member
 * and argument count.
 */
internal object JvmStaticDispatch {
    data class DispatchResult(val reply: MethodReply)

    data class MethodKey(
        val destination: String,
        val objectPath: String,
        val interfaceName: String,
        val methodName: String,
        val argCount: Int
    )

    // Concurrent: mutated on user threads (addVTable/release) while dispatch reads run on
    // serve-worker/reader/caller threads. ConcurrentHashMap gives atomic put/remove and
    // weakly-consistent iteration (the resolve/hasMember scans), matching the synchronized
    // wrapping the sibling registries use. #141.
    private val handlers = ConcurrentHashMap<MethodKey, (List<Any?>) -> Any?>()

    fun register(
        objectPath: String,
        interfaceName: String,
        methodName: String,
        argCount: Int,
        destination: String = "",
        handler: (List<Any?>) -> Any?
    ) {
        handlers[MethodKey(destination, objectPath, interfaceName, methodName, argCount)] = handler
    }

    fun unregister(
        objectPath: String,
        interfaceName: String,
        methodName: String,
        argCount: Int,
        destination: String = ""
    ) {
        handlers.remove(MethodKey(destination, objectPath, interfaceName, methodName, argCount))
    }

    /**
     * Invokes the handler for [args], with [inbound] -- the call as its receiver sees it -- as the
     * current message for the whole dispatch. Every dispatch path goes through here, so a handler
     * always finds its own call in [JvmCurrentMessageContext] (for its sender, its wire types,
     * `currentlyProcessedMessage`), never an unrelated message that was current on the thread.
     */
    fun invokeOrNull(
        objectPath: String,
        interfaceName: String,
        methodName: String,
        args: List<Any?>,
        inbound: Message,
        destination: String? = null
    ): Any? = resolveHandler(
        objectPath = objectPath,
        interfaceName = interfaceName,
        methodName = methodName,
        argCount = args.size,
        destination = destination
    )?.let { handler -> JvmCurrentMessageContext.withMessage(inbound) { handler(args) } }

    /**
     * The body signature of the reply a dispatch [result] stands for: a handler's reply carries
     * its declared signature; a standard interface method served by the backend itself returns a
     * bare value whose signature is fixed by the spec (#320).
     */
    fun replySignatureOf(result: Any?, interfaceName: String?, methodName: String): String? =
        when (result) {
            is DispatchResult -> result.reply.declaredBodySignature.toString()
            Unit, null -> null
            else -> WireServe.standardReplySignature(interfaceName, methodName)
        }

    // True if a member of this name is registered for the path/interface at ANY argument count
    // reachable from [destination]. Used to distinguish a wrong-argument-COUNT call (member exists,
    // no handler for this arity → InvalidArgs, matching native) from a truly-missing member
    // (→ UnknownMethod). #141.
    fun hasMember(
        objectPath: String,
        interfaceName: String,
        methodName: String,
        destination: String? = null
    ): Boolean = handlers.keys.any { key ->
        key.objectPath == objectPath &&
            key.interfaceName == interfaceName &&
            key.methodName == methodName &&
            (destination.isNullOrEmpty() || key.destination == destination || key.destination == "")
    }

    fun hasHandler(
        objectPath: String,
        interfaceName: String,
        methodName: String,
        args: List<Any?>,
        destination: String? = null
    ): Boolean = resolveHandler(
        objectPath = objectPath,
        interfaceName = interfaceName,
        methodName = methodName,
        argCount = args.size,
        destination = destination
    ) != null

    private fun resolveHandler(
        objectPath: String,
        interfaceName: String,
        methodName: String,
        argCount: Int,
        destination: String?
    ): ((List<Any?>) -> Any?)? {
        if (!destination.isNullOrEmpty()) {
            val exactKey = MethodKey(destination, objectPath, interfaceName, methodName, argCount)
            handlers[exactKey]?.let { return it }
        }
        val wildcardKey = MethodKey("", objectPath, interfaceName, methodName, argCount)
        handlers[wildcardKey]?.let { return it }
        if (!destination.isNullOrEmpty()) {
            val candidates = handlers.filterKeys { key ->
                key.objectPath == objectPath &&
                    key.interfaceName == interfaceName &&
                    key.methodName == methodName &&
                    key.argCount == argCount
            }.values
            if (candidates.size == 1) {
                return candidates.first()
            }
        }
        return null
    }
}
