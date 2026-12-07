package com.aistra.hail.firewall.trackers

/** A bounded reader for binary Android manifests. No XML entities, reflection or APK code executes. */
internal object ManifestTrackerReader {
    data class Outcome(
        val complete: Boolean,
        val packageName: String = "",
        val components: List<InspectedComponent> = emptyList(),
        val permissions: List<String> = emptyList(),
    )

    private const val ANDROID = "http://schemas.android.com/apk/res/android"
    private const val MAX_STRINGS = 100_000
    private const val MAX_COMPONENTS = 20_000
    private val componentTypes = setOf("activity", "activity-alias", "service", "receiver", "provider")
    private val bootActions = setOf(
        "android.intent.action.BOOT_COMPLETED", "android.intent.action.LOCKED_BOOT_COMPLETED",
        "android.intent.action.QUICKBOOT_POWERON", "com.htc.intent.action.QUICKBOOT_POWERON",
    )

    private data class Component(
        val name: String, val type: String, val exported: Boolean?, val enabled: Boolean,
        val permission: String?, var hasFilter: Boolean = false, var boot: Boolean = false,
    )

    fun scan(bytes: ByteArray, expectedPackage: String, targetSdk: Int): Outcome {
        val components = mutableListOf<Component>()
        val permissions = linkedSetOf<String>()
        var pkg = expectedPackage
        try {
            require(bytes.size >= 8 && u16(bytes, 0) == 0x0003)
            require(u32(bytes, 4) == bytes.size)
            var strings: List<String>? = null
            var cursor = u16(bytes, 2)
            require(cursor in 8..bytes.size)
            val stack = mutableListOf<String>()
            var component: Component? = null
            var appEnabled = true
            var appPermission: String? = null
            var sawManifest = false
            while (cursor < bytes.size) {
                require(cursor.toLong() + 8 <= bytes.size)
                val type = u16(bytes, cursor)
                val header = u16(bytes, cursor + 2)
                val size = u32(bytes, cursor + 4)
                require(header >= 8 && size >= header && cursor.toLong() + size <= bytes.size)
                val end = cursor + size
                when (type) {
                    0x0001 -> {
                        require(strings == null)
                        strings = stringPool(bytes, cursor, header, end)
                    }
                    0x0102 -> {
                        val pool = requireNotNull(strings)
                        require(header >= 16 && cursor.toLong() + 36 <= end)
                        val name = pool.at(u32(bytes, cursor + 20))
                        val attrStart = u16(bytes, cursor + 24)
                        val attrSize = u16(bytes, cursor + 26)
                        val count = u16(bytes, cursor + 28)
                        require(attrSize >= 20 && attrStart >= 20)
                        val first = cursor + 16 + attrStart
                        require(first.toLong() + count.toLong() * attrSize <= end)
                        val attrs = HashMap<String, String>()
                        repeat(count) { i ->
                            val at = first + i * attrSize
                            val namespace = u32(bytes, at)
                            val key = pool.at(u32(bytes, at + 4))
                            val raw = u32(bytes, at + 8)
                            require(u16(bytes, at + 12) == 8)
                            val valueType = bytes[at + 15].toInt() and 0xff
                            val data = u32(bytes, at + 16)
                            val value = when {
                                raw != -1 -> pool.at(raw)
                                valueType == 3 -> pool.at(data)
                                valueType == 18 -> if (data == 0) "false" else "true"
                                valueType in 16..17 -> data.toString()
                                else -> ""
                            }
                            if (namespace == -1 && name == "manifest" && key == "package" ||
                                namespace != -1 && pool.at(namespace) == ANDROID
                            ) attrs[key] = value
                        }
                        when {
                            name == "manifest" -> {
                                require(!sawManifest && stack.isEmpty())
                                sawManifest = true
                                pkg = attrs["package"]?.takeIf { it.isNotBlank() } ?: expectedPackage
                                require(pkg == expectedPackage)
                            }
                            name == "application" -> {
                                appEnabled = attrs["enabled"] != "false" && attrs["enabled"] != "0"
                                appPermission = attrs["permission"]?.takeIf { it.isNotBlank() }
                            }
                            name in componentTypes && stack.lastOrNull() == "application" -> {
                                require(components.size < MAX_COMPONENTS)
                                val raw = requireNotNull(attrs["name"]).also { require(it.isNotBlank()) }
                                val fullName = when {
                                    raw.startsWith('.') -> pkg + raw
                                    '.' !in raw -> "$pkg.$raw"
                                    else -> raw
                                }
                                component = Component(
                                    fullName, if (name == "activity-alias") "activity" else name,
                                    attrs["exported"]?.let { it == "true" || it == "1" },
                                    appEnabled && attrs["enabled"] != "false" && attrs["enabled"] != "0",
                                    attrs["permission"]?.takeIf { it.isNotBlank() } ?: appPermission,
                                ).also(components::add)
                            }
                            name == "intent-filter" && component != null -> component.hasFilter = true
                            name == "action" && stack.lastOrNull() == "intent-filter" &&
                                component?.type == "receiver" && attrs["name"] in bootActions -> component.boot = true
                            name.startsWith("uses-permission") -> attrs["name"]?.takeIf { it.isNotBlank() }?.let(permissions::add)
                        }
                        require(stack.size < 100)
                        stack.add(name)
                    }
                    0x0103 -> {
                        require(header >= 16 && cursor.toLong() + 24 <= end)
                        val name = requireNotNull(strings).at(u32(bytes, cursor + 20))
                        require(stack.isNotEmpty() && stack.removeAt(stack.lastIndex) == name)
                        if (name in componentTypes) component = null
                    }
                }
                cursor = end
            }
            require(sawManifest && stack.isEmpty())
            return Outcome(true, pkg, finish(components, targetSdk), permissions.toList())
        } catch (_: IllegalArgumentException) {
            return Outcome(false, pkg, finish(components, targetSdk), permissions.toList())
        } catch (_: IndexOutOfBoundsException) {
            return Outcome(false, pkg, finish(components, targetSdk), permissions.toList())
        }
    }

    private fun finish(components: List<Component>, targetSdk: Int) = components.map {
        InspectedComponent(it.name, it.type, it.exported ?: if (it.type == "provider") targetSdk <= 16 else it.hasFilter,
            it.enabled, it.permission, it.boot)
    }

    private fun stringPool(bytes: ByteArray, start: Int, header: Int, end: Int): List<String> {
        require(header >= 28)
        val count = u32(bytes, start + 8)
        val flags = u32(bytes, start + 16)
        val dataStart = u32(bytes, start + 20)
        require(count in 0..MAX_STRINGS && dataStart >= header)
        require(start.toLong() + header + count.toLong() * 4 <= end)
        val utf8 = flags and 0x100 != 0
        return List(count) { i ->
            val offset = u32(bytes, start + header + i * 4)
            val absolute = start.toLong() + dataStart + offset
            require(offset >= 0 && absolute in start.toLong() until end.toLong())
            var p = absolute.toInt()
            fun length8(): Int {
                require(p < end)
                val first = bytes[p++].toInt() and 0xff
                if (first and 0x80 == 0) return first
                require(p < end)
                return ((first and 0x7f) shl 8) or (bytes[p++].toInt() and 0xff)
            }
            if (utf8) {
                length8() // UTF-16 code unit length; UTF-8 byte length follows.
                val length = length8()
                require(p.toLong() + length < end && bytes[p + length] == 0.toByte())
                String(bytes, p, length, Charsets.UTF_8)
            } else {
                require(p + 2 <= end)
                var length = u16(bytes, p).toLong()
                p += 2
                if (length and 0x8000 != 0L) {
                    require(p + 2 <= end)
                    length = ((length and 0x7fff) shl 16) or u16(bytes, p).toLong()
                    p += 2
                }
                require(length <= 32768 && p + length * 2 + 2 <= end)
                require(u16(bytes, p + length.toInt() * 2) == 0)
                String(bytes, p, length.toInt() * 2, Charsets.UTF_16LE)
            }
        }
    }

    private fun List<String>.at(index: Int): String { require(index in indices); return this[index] }
    private fun u16(bytes: ByteArray, at: Int): Int {
        require(at >= 0 && at.toLong() + 2 <= bytes.size)
        return (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)
    }
    private fun u32(bytes: ByteArray, at: Int): Int {
        require(at >= 0 && at.toLong() + 4 <= bytes.size)
        return DexTrackerReader.u32(bytes, at).toInt()
    }
}
