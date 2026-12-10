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
package com.monkopedia.sdbus.unit

import com.monkopedia.sdbus.ObjectPath
import com.monkopedia.sdbus.PeekedType
import com.monkopedia.sdbus.SdbusException
import com.monkopedia.sdbus.Signature
import com.monkopedia.sdbus.UnixFd
import com.monkopedia.sdbus.Variant
import com.monkopedia.sdbus.createPlainMessage
import com.monkopedia.sdbus.deserialize
import com.monkopedia.sdbus.serialize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.Serializable

private typealias CommonMessageComplexType =
    Map<ULong, MessageCommonTest.ComplexTypeForMessageValue>

class MessageCommonTest {
    @Test
    fun aMessage_CanBeDefaultConstructed() {
        createPlainMessage()
    }

    @Test
    fun aMessage_IsEmptyWhenContainsNoValue() {
        val msg = createPlainMessage()
        assertTrue(msg.isEmpty)
    }

    @Test
    fun aMessage_IsNotEmptyWhenContainsAValue() {
        val msg = createPlainMessage()
        msg.serialize("I am a string")
        assertFalse(msg.isEmpty)
    }

    @Test
    fun aMessage_CanCarryASimpleInteger() {
        val msg = createPlainMessage()
        val dataWritten = 5
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<Int>()
        assertEquals(dataWritten, dataRead)
    }

    @Test
    fun aMessage_CanCarryAString() {
        val msg = createPlainMessage()
        val dataWritten = "Hello"
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<String>()
        assertEquals(dataWritten, dataRead)
    }

    @Test
    fun aMessage_CanCarryADictionary() {
        val msg = createPlainMessage()
        val dataWritten = mapOf(1 to "one", 2 to "two")
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<Map<Int, String>>()
        assertEquals(dataWritten, dataRead)
    }

    @Test
    fun aMessage_CanCarryArrayOfIntegersAsList() {
        val msg = createPlainMessage()
        val dataWritten = listOf(3545342, 43643532, 324325)
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<List<Int>>()
        assertEquals(dataWritten, dataRead)
    }

    @Test
    fun aMessage_CanCarryArrayOfIntegersAsArray() {
        val msg = createPlainMessage()
        val dataWritten = arrayOf(3545342, 43643532, 324325)
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<Array<Int>>()
        assertEquals(dataWritten.toList(), dataRead.toList())
    }

    @Test
    fun aMessage_CanCarryArrayOfLongsAsList() {
        val msg = createPlainMessage()
        val dataWritten = listOf(3545342L, 43643532L, 324325L)
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<List<Long>>()
        assertEquals(dataWritten, dataRead)
    }

    @Test
    fun aMessage_CanCarrySignature() {
        val msg = createPlainMessage()
        val dataWritten = Signature("s")
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<Signature>()
        assertEquals(dataWritten, dataRead)
    }

    @Test
    fun aMessage_CanCarryArrayOfSignaturesAsList() {
        val msg = createPlainMessage()
        val dataWritten = listOf(Signature("s"), Signature("u"), Signature("b"))
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<List<Signature>>()
        assertEquals(dataWritten, dataRead)
    }

    @Test
    fun aMessage_CanCarryArrayOfSignaturesAsArray() {
        val msg = createPlainMessage()
        val dataWritten = arrayOf(Signature("s"), Signature("u"), Signature("b"))
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<Array<Signature>>()
        assertEquals(dataWritten.toList(), dataRead.toList())
    }

    @Test
    fun aMessage_CanCarryUnixFd() {
        FdTestSupport.requireFdOwnershipSemantics()
        val msg = createPlainMessage()
        val dataWritten = UnixFd(0)
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<UnixFd>()
        assertTrue(dataRead.fd != dataWritten.fd)
    }

    @Test
    fun aMessage_CanCarryAVariant() {
        val msg = createPlainMessage()
        val dataWritten = Variant(3.14)
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<Variant>()
        assertEquals(dataWritten.get<Double>(), dataRead.get<Double>())
    }

    @Test
    fun aMessage_CreatesDeepCopyWhenExplicitlyCopied() {
        val msg = createPlainMessage()
        msg.serialize("I am a string")
        msg.seal()

        val msgCopy = createPlainMessage()
        msg.copyTo(msgCopy, true)
        msgCopy.seal()
        msg.rewind(true)

        assertEquals("I am a string", msg.deserialize<String>())
        assertEquals("I am a string", msgCopy.deserialize<String>())
    }

    @Test
    fun aMessage_CreatesShallowCopyWhenCopyConstructed() {
        val msg = createPlainMessage()
        msg.serialize("I am a string")
        msg.seal()

        val msgCopy = msg

        assertEquals("I am a string", msg.deserialize<String>())
        try {
            msgCopy.deserialize<String>()
            fail("Expected read failure from shallow copy")
        } catch (_: SdbusException) {
            // Expected: both references share cursor state.
        }
    }

    @Test
    fun aMessage_CanCarryCollectionOfEmbeddedVariants() {
        val msg = createPlainMessage()
        val value = listOf(Variant("hello"), Variant(3.14))
        val dataWritten = Variant(value)
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<Variant>()
        assertEquals(value[0].get<String>(), dataRead.get<List<Variant>>()[0].get<String>())
        assertEquals(value[1].get<Double>(), dataRead.get<List<Variant>>()[1].get<Double>())
    }

    @Test
    fun aMessage_CanCarryComplexType() {
        val msg = createPlainMessage()
        val dataWritten = mapOf(
            1.toULong() to
                ComplexTypeForMessageValue(
                    mapOf(
                        5.toUByte() to listOf(
                            InnerComplexType(
                                ObjectPath("/some/object"),
                                true,
                                45,
                                mapOf(6 to "hello", 7 to "world")
                            )
                        )
                    ),
                    Signature("av"),
                    3.14
                )
        )
        msg.serialize(dataWritten)
        msg.seal()
        val dataRead = msg.deserialize<CommonMessageComplexType>()
        assertEquals(dataWritten, dataRead)
    }

    @Test
    fun aMessage_CanPeekSimpleType() {
        val msg = createPlainMessage()
        msg.serialize(123)
        msg.seal()

        val peeked = msg.peekType()

        assertEquals('i', peeked.type)
        assertNull(peeked.contents)
    }

    @Test
    fun aMessage_CanPeekContainerContents() {
        val msg = createPlainMessage()
        msg.serialize(mapOf(1 to "one", 2 to "two"))
        msg.seal()

        val peeked = msg.peekType()

        assertEquals('a', peeked.type)
        assertEquals("{is}", peeked.contents)
    }

    // #320: peekType reports the argument under the read cursor, not only the first one.
    @Test
    fun aMessage_PeeksEachArgumentAfterPartialReads() {
        val msg = createPlainMessage()
        msg.serialize(1)
        msg.serialize("x")
        msg.serialize(listOf("a"))
        msg.serialize(mapOf("k" to Variant(1)))
        msg.seal()

        assertPeek('i', null, msg.peekType())
        msg.deserialize<Int>()
        assertPeek('s', null, msg.peekType())
        msg.deserialize<String>()
        assertPeek('a', "s", msg.peekType())
        msg.deserialize<List<String>>()
        assertPeek('a', "{sv}", msg.peekType())
        msg.deserialize<Map<String, Variant>>()
        assertPeek(null, null, msg.peekType())
    }

    // sd-bus reports a struct as `r` with its field types, without the parentheses.
    @Test
    fun aMessage_PeeksAStructAsNativeDoes() {
        val msg = createPlainMessage()
        msg.serialize(PeekStruct(1, "one"))
        msg.seal()

        assertPeek('r', "is", msg.peekType())
    }

    // A variant reports its contained type; inside it, peekType reports that type itself, then
    // the end of the variant once its value has been read.
    @Test
    fun aMessage_PeeksInsideAVariant() {
        val msg = createPlainMessage()
        msg.serialize(Variant(emptyMap<String, Variant>()))
        msg.serialize(5)
        msg.seal()

        assertPeek('v', "a{sv}", msg.peekType())
        msg.enterVariant("a{sv}")
        assertPeek('a', "{sv}", msg.peekType())
        assertEquals(emptyMap(), msg.deserialize<Map<String, Variant>>())
        assertPeek(null, null, msg.peekType())
        msg.exitVariant()
        assertPeek('i', null, msg.peekType())
    }

    private fun assertPeek(type: Char?, contents: String?, peeked: PeekedType) {
        assertEquals(type to contents, peeked.type to peeked.contents, "peeked $peeked")
    }

    @Test
    fun aMessage_ThrowsWhenVariantIsReadAsWrongType() {
        val msg = createPlainMessage()
        msg.serialize(Variant(5))
        msg.seal()

        val variant = msg.deserialize<Variant>()
        try {
            variant.get<Boolean>()
            fail("Expected variant type mismatch error")
        } catch (_: SdbusException) {
            // Expected mismatch.
        }
    }

    @Serializable
    data class PeekStruct(val i: Int, val s: String)

    @Serializable
    data class InnerComplexType(
        val path: ObjectPath,
        val b: Boolean,
        val s: Short,
        val map: Map<Int, String>
    )

    @Serializable
    data class ComplexTypeForMessageValue(
        val map: Map<UByte, List<InnerComplexType>>,
        val signature: Signature,
        val d: Double
    )
}
