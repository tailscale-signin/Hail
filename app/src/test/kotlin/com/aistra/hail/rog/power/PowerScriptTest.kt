package com.aistra.hail.rog.power

import com.aistra.hail.rog.RogNativeMode
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** Runs the real privileged scripts with a shell against a file-backed `settings` command. */
class PowerScriptTest {
    private lateinit var root: File

    @Before fun setUp() {
        assumeTrue(File("/bin/sh").canExecute())
        root = File.createTempFile("hail-settings", "").apply { delete(); mkdirs() }
        File(root, "settings").apply {
            writeText("""
                #!/bin/sh
                shift 2
                file="${'$'}ROOT/${'$'}2.${'$'}3"
                case ${'$'}1 in
                    get) if [ -f "${'$'}file" ]; then cat "${'$'}file"; echo; else echo null; fi ;;
                    put) printf '%s' "${'$'}4" > "${'$'}file"; echo "${'$'}2 ${'$'}3 ${'$'}4" >> "${'$'}ROOT/writes"
                        if [ -f "${'$'}ROOT/hook" ]; then . "${'$'}ROOT/hook"; fi ;;
                    delete) rm -f "${'$'}file"; echo "${'$'}2 ${'$'}3 deleted" >> "${'$'}ROOT/writes"; echo "Deleted 1 rows" ;;
                esac
                true
            """.trimIndent())
            setExecutable(true)
        }
    }

    @After fun tearDown() { root.deleteRecursively() }

    private fun put(namespace: String, key: String, value: String) = File(root, "$namespace.$key").writeText(value)
    private fun select(global: String, system: String, game: String = "0") {
        put("global", "asus_sys_mode", global)
        put("system", "asus_power_saver_mode", system)
        put("global", "asus_gamemode", game)
    }
    private val writes get() = File(root, "writes").takeIf { it.isFile }?.readLines().orEmpty()

    private fun run(script: String): String {
        val process = ProcessBuilder("/bin/sh", "-c", script).redirectErrorStream(true).apply {
            environment()["PATH"] = root.path + ":/usr/bin:/bin"
            environment()["ROOT"] = root.path
        }.start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS))
        assertEquals(output, 0, process.exitValue())
        return output
    }

    private fun transition(from: Int, to: Int) = AsusSelectorScript.parse(run(AsusSelectorScript.transition(from, to))).last()

    @Test fun changesTheCompletePairInBothDirections() {
        select("9", "9")
        assertEquals(RogNativeMode.ULTRA_DURABLE, transition(9, 11).mode)
        assertEquals(listOf("global asus_sys_mode 11", "system asus_power_saver_mode 11"), writes)
        assertEquals(RogNativeMode.DYNAMIC, transition(11, 9).mode)
    }

    @Test fun repairsAPartialPairWithOneWrite() {
        select("11", "9")
        assertEquals(RogNativeMode.ULTRA_DURABLE, transition(9, 11).mode)
        assertEquals(listOf("system asus_power_saver_mode 11"), writes)
    }

    @Test fun neverWritesOverXModeAnotherProfileOrAnUnknownState() {
        for ((global, system, game) in listOf(Triple("5", "5", "1"), Triple("9", "9", "1"), Triple("12", "12", "0"),
            Triple("9", "5", "0"), Triple("9", "9", "null"), Triple("", "9", "0"))) {
            select(global, system, game)
            transition(9, 11)
            assertEquals("$global/$system/$game", emptyList<String>(), writes)
        }
    }

    @Test fun aManualChangeBetweenTheTwoWritesStopsTheTransition() {
        select("9", "9")
        File(root, "hook").writeText("printf 1 > \"\$ROOT/global.asus_gamemode\"\n")
        assertTrue(transition(9, 11).xModeSelected)
        assertEquals(listOf("global asus_sys_mode 11"), writes)
    }

    @Test fun onlyCapturedSelectorValuesAreAccepted() {
        assertThrows(IllegalArgumentException::class.java) { AsusSelectorScript.transition(9, 5) }
        assertThrows(IllegalArgumentException::class.java) { AsusSelectorScript.transition(11, 11) }
    }

    @Test fun spacedSamplesAndMalformedOutput() {
        select("11", "11")
        assertEquals(2, AsusSelectorScript.parse(run(AsusSelectorScript.samples(2))).size)
        assertEquals(emptyList<AsusSelectorPolicy.Selectors>(), AsusSelectorScript.parse("error: no service\nsample=9"))
        assertNull(AsusSelectorScript.parse("sample=null:9:0").single().mode)
    }

    @Test fun refreshLimitsAreComparedBeforeWritingAndAbsenceIsRestored() {
        put("system", "peak_refresh_rate", "165.0")
        val before = DisplayRateScript.parse(run(DisplayRateScript.read()))
        assertEquals(mapOf("min_refresh_rate" to DisplayRateScript.ABSENT, "peak_refresh_rate" to "165.0"), before)
        val limited = before.mapValues { DisplayRateScript.Change(it.value, "60.0") }
        assertEquals(setOf("60.0"), DisplayRateScript.parse(run(DisplayRateScript.write(limited))).values.toSet())
        assertEquals(before, DisplayRateScript.parse(run(DisplayRateScript.write(
            before.mapValues { DisplayRateScript.Change("60.0", it.value) }))))
        // Another app changed the value after it was read.
        put("system", "peak_refresh_rate", "120.0")
        val stale = mapOf("peak_refresh_rate" to DisplayRateScript.Change("165.0", "60.0"))
        assertEquals("120.0", DisplayRateScript.parse(run(DisplayRateScript.write(stale)))["peak_refresh_rate"])
    }

    @Test fun refreshScriptRejectsAnythingButPlainRates() {
        for (value in listOf("60; reboot", "-1", "1e9", "")) assertThrows(IllegalArgumentException::class.java) {
            DisplayRateScript.write(mapOf("peak_refresh_rate" to DisplayRateScript.Change("165.0", value)))
        }
        assertEquals(emptyMap<String, String>(),
            DisplayRateScript.parse("peak_refresh_rate=60\npeak_refresh_rate=90\nmin_refresh_rate=oops"))
    }
}
