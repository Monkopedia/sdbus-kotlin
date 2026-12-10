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

actual sealed class TypeSignature actual constructor() {
    @PublishedApi
    internal actual abstract val value: String

    @PublishedApi
    internal actual abstract val valid: Boolean

    @PublishedApi
    internal actual abstract val isTrivial: Boolean
}

private data class PrimitiveSig(
    override val value: String,
    override val valid: Boolean,
    override val isTrivial: Boolean
) : TypeSignature()

internal actual val VoidSig: TypeSignature = PrimitiveSig("", valid = true, isTrivial = false)
internal actual val BoolSig: TypeSignature = PrimitiveSig("b", valid = true, isTrivial = true)
internal actual val UByteSig: TypeSignature = PrimitiveSig("y", valid = true, isTrivial = true)
internal actual val ShortSig: TypeSignature = PrimitiveSig("n", valid = true, isTrivial = true)
internal actual val UShortSig: TypeSignature = PrimitiveSig("q", valid = true, isTrivial = true)
internal actual val IntSig: TypeSignature = PrimitiveSig("i", valid = true, isTrivial = true)
internal actual val UIntSig: TypeSignature = PrimitiveSig("u", valid = true, isTrivial = true)
internal actual val LongSig: TypeSignature = PrimitiveSig("x", valid = true, isTrivial = true)
internal actual val ULongSig: TypeSignature = PrimitiveSig("t", valid = true, isTrivial = true)
internal actual val DoubleSig: TypeSignature = PrimitiveSig("d", valid = true, isTrivial = true)
internal actual val StringSig: TypeSignature = PrimitiveSig("s", valid = true, isTrivial = false)
internal actual val ObjectPathSig: TypeSignature =
    PrimitiveSig("o", valid = true, isTrivial = false)
internal actual val SignatureSig: TypeSignature = PrimitiveSig("g", valid = true, isTrivial = false)
internal actual val UnixFdSig: TypeSignature = PrimitiveSig("h", valid = true, isTrivial = false)
internal actual val VariantSig: TypeSignature = PrimitiveSig("v", valid = true, isTrivial = false)
