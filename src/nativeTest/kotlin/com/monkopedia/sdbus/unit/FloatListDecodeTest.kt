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

import com.monkopedia.sdbus.createPlainMessage
import com.monkopedia.sdbus.deserialize
import com.monkopedia.sdbus.serialize
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Decode-only half of #286: an `ad` written as `List<Double>` must read back as `List<Float>`.
 *
 * Native-only because the JVM backend currently returns the `Double`s unconverted for this read,
 * a separate defect noted on #286 and not fixed there.
 */
class FloatListDecodeTest {

    @Test
    fun doubleList_readsBackAsFloatList() {
        val msg = createPlainMessage()
        msg.serialize(listOf(1.5, -2.5))
        msg.seal()
        assertEquals(listOf(1.5f, -2.5f), msg.deserialize<List<Float>>())
    }
}
