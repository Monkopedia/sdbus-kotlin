/**
 *
 * (C) 2016 - 2021 KISTLER INSTRUMENTE AG, Winterthur, Switzerland
 * (C) 2016 - 2024 Stanislav Angelovic <stanislav.angelovic@protonmail.com>
 * (C) 2024 - 2025 Jason Monk <monkopedia@gmail.com>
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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import nl.adaptivity.xmlutil.EventType
import nl.adaptivity.xmlutil.ExperimentalXmlUtilApi
import nl.adaptivity.xmlutil.QName
import nl.adaptivity.xmlutil.XmlReader
import nl.adaptivity.xmlutil.serialization.DefaultXmlSerializationPolicy
import nl.adaptivity.xmlutil.serialization.InputKind
import nl.adaptivity.xmlutil.serialization.XML
import nl.adaptivity.xmlutil.serialization.XML.ParsedData
import nl.adaptivity.xmlutil.serialization.XmlElement
import nl.adaptivity.xmlutil.serialization.XmlSerialName
import nl.adaptivity.xmlutil.serialization.XmlValue
import nl.adaptivity.xmlutil.serialization.structure.XmlDescriptor
import nl.adaptivity.xmlutil.xmlStreaming

/**
 * The serialization format the [Xml2Kotlin] CLI and the tests share, so the golden fixtures assert
 * against the configuration the tool actually ships. Unknown content is dropped rather than
 * failing, so vendor extensions don't break generation. Call [parseIntrospectionXml] rather than
 * this directly — it is what applies the limits hostile XML is held to.
 *
 * `XML.compat` is deprecated in xmlutil 1.0, but its replacements deliberately change the parsing
 * defaults and xmlutil offers no non-deprecated route back to the old ones. Switching is a
 * behaviour change needing its own review, so the compat defaults stay pinned here.
 */
@OptIn(ExperimentalXmlUtilApi::class)
@Suppress("DEPRECATION")
internal val introspectionXml: XML = XML.compat {
    isUnchecked = true
    policy = object : DefaultXmlSerializationPolicy(policy) {
        override fun handleUnknownContentRecovering(
            input: XmlReader,
            inputKind: InputKind,
            descriptor: XmlDescriptor,
            name: QName?,
            candidates: Collection<Any>
        ): List<ParsedData<*>> = emptyList()
    }
}

/**
 * Parses D-Bus introspection XML into the model the generators consume. The one entry point the CLI
 * and the tests both use, so what the golden fixtures assert against and what the tool ships are
 * held to the same limit.
 *
 * Introspection XML is supplied by the service being introspected, and `:codegen` runs inside a
 * developer's build (the Gradle plugin calls it in-process), so a hostile document costs build
 * availability rather than anything at runtime.
 */
internal fun parseIntrospectionXml(xml: String): XmlRootNode {
    refusal(xml)?.let { throw IllegalArgumentException(it) }
    val root = introspectionXml.decodeFromString<XmlRootNode>(xml)
    nameRefusal(root)?.let { throw IllegalArgumentException(it) }
    return root
}

/**
 * Why an interface, method or signal name in [node] or its children is not one the D-Bus
 * specification allows, or null if every one is.
 *
 * These names go into identifier position in the generated Kotlin, and KotlinPoet backtick-wraps an
 * identifier without validating what is inside it: a method named ``Ev`il`` generated
 * ``suspend fun `ev`il`(…)``, whose inner backtick breaks out, and an empty name crashed the
 * generator with `NoSuchElementException: Char sequence is empty.`, naming nothing. The grammar
 * held to here is the specification's own ("Valid Names"), not a Kotlin one, so a name is refused
 * only when no bus could carry it anyway: sd-bus refuses to send a call naming `Probe` or `Get-Id`,
 * and `dbus-daemon` disconnects a client that sends one to a member named `1abc`.
 *
 * Property and argument names are deliberately not checked. The specification says property names
 * are "not required to follow the same naming restrictions as member names", and it places no
 * restriction on argument names at all. Error names, bus names and object paths do not reach the
 * generated code from the XML, so they are not checked either.
 */
private fun nameRefusal(node: XmlRootNode): String? =
    node.interfaces.firstNotNullOfOrNull(::interfaceRefusal)
        ?: node.nodes.firstNotNullOfOrNull(::nameRefusal)

private fun interfaceRefusal(intf: Interface): String? {
    interfaceNameProblem(intf.name)?.let {
        return "Interface name ${intf.name.quoted} is not a valid D-Bus interface name: $it."
    }
    val members =
        intf.methods.map { "Method" to it.name } + intf.signals.map { "Signal" to it.name }
    return members.firstNotNullOfOrNull { (kind, name) ->
        memberNameProblem(name)?.let {
            "$kind name ${name.quoted} in interface ${intf.name} is not a valid D-Bus member " +
                "name: $it."
        }
    }
}

/**
 * The specification's interface name rules: "composed of 2 or more elements separated by a
 * period ('.') character. All elements must contain at least one character. Each element must only
 * contain the ASCII characters "[A-Z][a-z][0-9]_" and must not begin with a digit. Interface names
 * must not exceed the maximum name length" (255).
 */
private fun interfaceNameProblem(name: String): String? {
    lengthProblem(name)?.let { return it }
    val elements = name.split('.')
    if (elements.size < 2) {
        return "it has one element, and an interface name needs at least two, separated by '.'"
    }
    return elements.firstNotNullOfOrNull { element ->
        if (element.isEmpty()) "it has an empty element" else elementProblem(element)
    }
}

/**
 * The specification's member (method or signal) name rules: "Must only contain the ASCII
 * characters "[A-Z][a-z][0-9]_" and may not begin with a digit. Must not contain the '.' (period)
 * character. Must not exceed the maximum name length. Must be at least 1 byte in length." A period
 * is not in the character set, so the one check covers both of the rules about characters.
 */
private fun memberNameProblem(name: String): String? = lengthProblem(name) ?: elementProblem(name)

/**
 * "There is a maximum name length of 255 which applies to bus names, interfaces, and members." The
 * specification counts bytes; a name that passes [elementProblem] is ASCII, so that is its length.
 */
private fun lengthProblem(name: String): String? = when {
    name.isEmpty() -> "it is empty"
    name.length > MAX_NAME_LENGTH ->
        "it is ${name.length} characters long, over the maximum name length of $MAX_NAME_LENGTH"
    else -> null
}

private fun elementProblem(element: String): String? {
    val invalid = element.firstOrNull {
        it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it != '_'
    }
    return when {
        invalid != null ->
            "it contains '${invalid.escaped}', and a name may only contain the ASCII characters " +
                "[A-Za-z0-9_]"
        element[0] in '0'..'9' -> "${element.quoted} begins with a digit"
        else -> null
    }
}

/** [this] in double quotes, escaped so a control character in it is visible in a message. */
private val String.quoted: String get() = "\"" + map { it.escaped }.joinToString("") + "\""

private val Char.escaped: String
    get() = when {
        this == '"' || this == '\\' -> "\\$this"
        isISOControl() -> "\\u" + code.toString(16).uppercase().padStart(4, '0')
        else -> toString()
    }

private const val MAX_NAME_LENGTH = 255

/**
 * Why [xml] must not be handed to the decoder, or null to go ahead. Both checks read the document
 * before it is decoded and answer the same way, so what is bounded is one list rather than two
 * mechanisms: the prolog may not declare entities, and the elements may not nest past
 * [MAX_NESTING_DEPTH]. The prolog goes first — the nesting scan parses, and parsing is what an
 * entity declaration makes unbounded.
 */
private fun refusal(xml: String): String? = prologRefusal(xml) ?: nestingRefusal(xml)

/**
 * Why [xml]'s prolog must not be handed to the parser, or null to go ahead.
 *
 * A `<!DOCTYPE ... [ ... ]>` internal subset is the only place introspection XML can declare XML
 * entities, and xmlutil's parser expands them with no limit of any kind: measured against xmlutil
 * 1.0.1, a 421-byte document nesting six ten-fold entities decodes to a 1,000,000-character
 * attribute value in 30ms — each further level multiplies by ten — and `<!ENTITY a "&a;">` never
 * terminates at all. There is no configuration knob for that (the JVM path is xmlutil's own
 * `KtXmlReader`, not JAXP, so the `jdk.xml.entityExpansionLimit` default does not apply), and
 * `expandEntities = false` would not help either because attribute values are expanded
 * unconditionally.
 *
 * Refusing the subset outright covers that whole class and is the narrowest thing that does: it is
 * the only route to a declared entity, external entities the parser already rejects on its own, and
 * what a real service emits is at most the external `introspect.dtd` doctype, which still parses.
 * The cover is only as good as this scan's reading of the prolog, which is why what it cannot read
 * is refused rather than passed on.
 *
 * Only the prolog is read — the byte order mark, XML declaration, comments and processing
 * instructions that may precede the doctype are stepped over — so a literal `<!DOCTYPE` in a
 * comment or in element content is not mistaken for a declaration. **A prolog this cannot read is
 * refused rather than assumed to declare nothing**: the scan is what decides whether entities are
 * possible, so treating what it does not model as safe is how a leading byte order mark got past an
 * earlier version of it.
 *
 * The one thing that legitimately ends the scan is the root element — a `<` opening neither a
 * markup declaration nor a processing instruction — and that is the only branch this returns null
 * from. A doctype without an internal subset is read *past* rather than stopped at, because the
 * parser honours a second `<!DOCTYPE` later in the prolog even though two of them is not
 * well-formed; stopping at the first one's `>` let a subset behind the doctype every real service
 * sends declare entities freely. Stopping at the root element is safe for the reason a second
 * doctype is not: measured against xmlutil 1.0.1, a declaration after the root element is never
 * applied, and an entity referenced inside the root fails with `Unknown entity` instead.
 */
private fun prologRefusal(xml: String): String? {
    var i = if (xml.startsWith(BYTE_ORDER_MARK)) 1 else 0
    while (i < xml.length) {
        when {
            xml[i].isWhitespace() -> i++
            xml.startsWith("<!--", i) -> i = xml.endOf("-->", i + 4) ?: return UNREADABLE_PROLOG
            xml.startsWith("<?", i) -> i = xml.endOf("?>", i + 2) ?: return UNREADABLE_PROLOG
            xml.startsWith(DOCTYPE, i) -> {
                val end = endOfDoctypeBody(xml, i + DOCTYPE.length) ?: return UNREADABLE_PROLOG
                if (xml[end] == '[') return INTERNAL_SUBSET
                i = end + 1
            }
            xml[i] == '<' && !xml.startsWith("<!", i) -> return null // The root element.
            else -> return UNREADABLE_PROLOG
        }
    }
    return UNREADABLE_PROLOG
}

/**
 * The index of the character ending the doctype declaration whose body starts at [start] in [xml] —
 * either the `[` opening an internal subset or the `>` closing the declaration — or null if it is
 * unterminated. Quoted public and system literals are stepped over, since neither character means
 * either of those things inside one.
 */
private fun endOfDoctypeBody(xml: String, start: Int): Int? {
    var i = start
    while (i < xml.length) {
        when (val c = xml[i]) {
            '[', '>' -> return i
            '\'', '"' -> i = xml.endOf(c.toString(), i + 1) ?: return null
            else -> i++
        }
    }
    return null
}

/** The index just past the next [token] at or after [from], or null if there isn't one. */
private fun String.endOf(token: String, from: Int): Int? =
    indexOf(token, from).takeIf { it >= 0 }?.plus(token.length)

/**
 * Why [xml] nests too deeply to decode, or null to go ahead.
 *
 * [XmlRootNode] holds `nodes: List<XmlRootNode>` and the serialization decoder descends a stack
 * frame or more per level, so element nesting is the one thing that bounds that recursion — no
 * other property of the document does. `"<node>".repeat(n)` aborts the decode with
 * `StackOverflowError` at 60,000 bytes with no entity declaration anywhere in it, so nothing
 * [prologRefusal] covers is engaged.
 *
 * The n it does that at is not a fixed depth, and reporting one would be misleading. Measured
 * against xmlutil 1.0.1 on JDK 21 with a 256KB stack, one thread per attempt: a cold decode
 * overflowed from 68 levels, a warm one (after 3,000 decodes) only from 545. The cliff tracks how
 * much of the decoder has been compiled rather than anything about the document, which is why
 * [MAX_NESTING_DEPTH] is argued from what introspection XML legitimately needs instead.
 *
 * The depth is counted with the parser's own reader rather than a second hand-rolled reading of the
 * markup. `introspectionXml` leaves `defaultToGenericParser` false, so this is the same
 * `xmlStreaming.newReader` call `decodeFromString` goes on to make: the scan is not a model of the
 * parse, it is the parse — and it has to stay that same call for that to keep holding. It does not
 * itself recurse, since the reader keeps an explicit element stack, so 50,000 levels cost it time
 * and no stack at all. It stops at the first element over the limit rather than reading to the end,
 * so a document built to be deep is refused in milliseconds. A document the reader cannot read at
 * all throws here rather than at the decoder, with the parser's own message; either way it does not
 * reach the decoder.
 */
private fun nestingRefusal(xml: String): String? = xmlStreaming.newReader(xml).use { reader ->
    while (reader.hasNext()) {
        if (reader.next() == EventType.START_ELEMENT && reader.depth > MAX_NESTING_DEPTH) {
            return TOO_DEEPLY_NESTED
        }
    }
    null
}

private const val BYTE_ORDER_MARK = '\uFEFF'

private const val DOCTYPE = "<!DOCTYPE"

private const val INTERNAL_SUBSET =
    "Introspection XML declares a DTD internal subset (<!DOCTYPE ... [ ... ]>). Introspection " +
        "XML has no use for one, and the entities it can declare are expanded without any limit, " +
        "so the declaration is refused rather than parsed."

/**
 * How deeply introspection XML may nest its elements. This project's number rather than the
 * specification's — D-Bus bounds names and signatures but says nothing about introspection nesting
 * — and it is argued from the legitimate side, because the other side does not hold still: the
 * depth the decoder overflows at moves with JIT state, from 68 levels to 545 on the same stack
 * (see [nestingRefusal]), so no constant can be called a safe fraction of it.
 *
 * Where legitimate documents sit can be said exactly. A real `Introspect` reply is
 * `node > interface > method > arg`, the deepest of the 23 checked-in fixtures is 6 elements, and a
 * document that assembled a whole BlueZ object tree with its documentation would still be under 20.
 * 64 is an order of magnitude above that, and it decodes reliably — at 64 and at 65, on cold 256KB
 * threads, zero overflows in five attempts each. Raising it is not free: 128, or 255 for symmetry
 * with the signature limit, is back inside the range that overflowed cold.
 */
private const val MAX_NESTING_DEPTH = 64

private const val TOO_DEEPLY_NESTED =
    "Introspection XML nests elements deeper than the maximum nesting depth of " +
        "$MAX_NESTING_DEPTH. The parser recurses once per level and runs out of stack in the low " +
        "hundreds, while a real introspection reply nests a handful of elements, so the document " +
        "is refused rather than decoded."

private const val UNREADABLE_PROLOG =
    "The XML prolog of the introspection XML could not be read as far as the root element, so " +
        "whether it may declare entities is unknown. It is refused rather than guessed at; the " +
        "parser would reject it in any case."

@Serializable
@XmlSerialName("node")
data class XmlRootNode(
    val name: String? = null,
    val interfaces: List<Interface>,
    @SerialName("node")
    val nodes: List<XmlRootNode>,
    val doc: Doc? = null
)

@Serializable
@XmlSerialName("interface")
data class Interface(
    val name: String,
    @SerialName("method")
    val methods: List<Method>,
    @SerialName("signal")
    val signals: List<Signal>,
    @SerialName("property")
    val properties: List<Property>,
    @SerialName("annotation")
    val annotations: List<Annotation>
)

@Serializable
@XmlSerialName("doc", "http://www.freedesktop.org/dbus/1.0/doc.dtd")
data class Doc(val summary: Summary? = null, val description: Description? = null)

@Serializable
@XmlSerialName("summary", "http://www.freedesktop.org/dbus/1.0/doc.dtd")
data class Summary(
    @XmlValue
    val summaryText: String? = null
)

@Serializable
@XmlSerialName("description", "http://www.freedesktop.org/dbus/1.0/doc.dtd")
data class Description(val para: Para? = null)

@Serializable
@XmlSerialName("para", "http://www.freedesktop.org/dbus/1.0/doc.dtd")
data class Para(
    @XmlValue
    val paraContent: String? = null
)

@Serializable
@XmlSerialName("method")
data class Method(
    val name: String,
    val args: List<Arg>,
    @SerialName("annotation")
    val annotations: List<Annotation>,
    val doc: Doc? = null
)

@Serializable
@XmlSerialName("signal")
data class Signal(
    val name: String,
    val args: List<Arg>,
    @SerialName("annotation")
    val annotations: List<Annotation>,
    val doc: Doc? = null
)

@Serializable
@XmlSerialName("direction")
enum class Direction {
    @SerialName("in")
    IN,

    @SerialName("out")
    OUT
}

@Serializable
@XmlSerialName("arg")
data class Arg(
    val name: String? = null,
    val type: String,
    @XmlElement(false)
    val direction: Direction? = null,
    val annotations: List<Annotation> = emptyList(),
    val doc: Doc? = null
)

@Serializable
enum class Access {
    @SerialName("readwrite")
    READWRITE,

    @SerialName("write")
    WRITE,

    @SerialName("read")
    READ
}

@Serializable
@XmlSerialName("property")
data class Property(
    val name: String,
    val type: String,
    @XmlElement(false)
    val access: Access,
    val annotations: List<Annotation>,
    val doc: Doc? = null
)

@Serializable
@XmlSerialName("annotation")
data class Annotation(val name: String, val value: String, val doc: Doc? = null)

/** Names of the standard D-Bus annotations the generators act on. See the table below. */
internal object Annotations {
    const val DEPRECATED = "org.freedesktop.DBus.Deprecated"
    const val METHOD_NO_REPLY = "org.freedesktop.DBus.Method.NoReply"
    const val EMITS_CHANGED_SIGNAL = "org.freedesktop.DBus.Property.EmitsChangedSignal"
}

/**
 * Whether the boolean annotation [name] is present on [this] and set. Both `Deprecated` and
 * `Method.NoReply` default to `false` when absent, so anything other than `true` means unset.
 */
internal fun List<Annotation>.isSet(name: String): Boolean =
    firstOrNull { it.name == name }?.value == "true"

/**
 * Name	Values (separated by ,)	Description
 * org.freedesktop.DBus.Deprecated	true,false	Whether or not the entity is deprecated; defaults to false
 * org.freedesktop.DBus.GLib.CSymbol	(string)	The C symbol; may be used for methods and interfaces
 * org.freedesktop.DBus.Method.NoReply	true,false	If set, don't expect a reply to the method call; defaults to false.
 * org.freedesktop.DBus.Property.EmitsChangedSignal	true,invalidates,const,false
 * If set to false, the org.freedesktop.DBus.Properties.PropertiesChanged signal, see the section called “org.freedesktop.DBus.Properties” is not guaranteed to be emitted if the property changes.
 *
 * If set to const the property never changes value during the lifetime of the object it belongs to, and hence the signal is never emitted for it.
 *
 * If set to invalidates the signal is emitted but the value is not included in the signal.
 *
 * If set to true the signal is emitted with the value included.
 *
 * The value for the annotation defaults to true if the enclosing interface element does not specify the annotation. Otherwise it defaults to the value specified in the enclosing interface element.
 *
 * This annotation is intended to be used by code generators to implement client-side caching of property values. For all properties for which the annotation is set to const, invalidates or true the client may unconditionally cache the values as the properties don't change or notifications are generated for them if they do.
 *
 *
 */
