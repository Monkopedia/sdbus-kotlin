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

import java.util.concurrent.atomic.AtomicBoolean

internal object NoOpResource : Resource {
    override fun release() = Unit
}

internal class CloseableResource(private val closeable: AutoCloseable) : Resource {
    override fun release() {
        runCatching { closeable.close() }
    }
}

internal class ActionResource(private val action: () -> Unit) : Resource {
    private val released = AtomicBoolean(false)

    override fun release() {
        if (released.compareAndSet(false, true)) {
            action()
        }
    }
}
