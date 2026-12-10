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
package com.monkopedia.sdbus.plugin

import javax.inject.Inject
import org.gradle.api.file.SourceDirectorySet
import org.gradle.api.model.ObjectFactory
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Optional

open class SdbusExtension(
    @Inject
    open val objectFactory: ObjectFactory,
    @Input
    open val outputs: MutableList<String> = mutableListOf()
) {
    @Input
    open var generateProxies: Boolean = false

    @Input
    open var generateAdapters: Boolean = false

    @get:Input
    @get:Optional
    open var outputPackage: String? = null

    /**
     * Name generated types from `org.qtproject.QtDBus.QtTypeName` annotations in the XML rather
     * than deriving every name from the member names. Off by default because a hint replaces a
     * derived name, which would rename types that already-compiled code refers to.
     */
    @Input
    open var honorNamingAnnotations: Boolean = false

    @get:InputDirectory
    open val sources: SourceDirectorySet by lazy {
        objectFactory.sourceDirectorySet("sdbusXml", "XML Inputs for Sdbus Kotlin import")
    }
}
