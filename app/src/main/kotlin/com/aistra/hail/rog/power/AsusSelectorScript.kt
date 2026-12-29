package com.aistra.hail.rog.power

/**
 * One privileged command per step. Every Shizuku command starts a new process, so reading and
 * writing the pair separately took many seconds and left it half-applied in between.
 * Only the captured selector values can be written, and never over X Mode or another profile.
 */
internal object AsusSelectorScript {
    const val SAMPLES_PER_CONFIRMATION = 4
    private val selectable = setOf(9, 11)
    private val sampleLine = Regex("sample=(.*):(.*):(.*)")

    private val functions = """
        set -e
        snap() {
            g=${'$'}(settings --user 0 get global asus_sys_mode)
            s=${'$'}(settings --user 0 get system asus_power_saver_mode)
            x=${'$'}(settings --user 0 get global asus_gamemode)
            printf 'sample=%s:%s:%s\n' "${'$'}g" "${'$'}s" "${'$'}x"
        }
    """.trimIndent()

    private fun guard(from: Int, to: Int): String {
        require(from in selectable && to in selectable && from != to)
        return """
            permitted() {
                [ "${'$'}x" = 0 ] || return 1
                case "${'$'}g" in $from|$to) ;; *) return 1 ;; esac
                case "${'$'}s" in $from|$to) ;; *) return 1 ;; esac
            }
        """.trimIndent()
    }

    fun read(): String = "$functions\nsnap"

    /** Re-read before each write. A manual change between the two writes stops the transition. */
    fun transition(from: Int, to: Int): String = listOf(functions, guard(from, to), """
        snap
        permitted || exit 0
        if [ "${'$'}g" != $to ]; then
            settings --user 0 put global asus_sys_mode $to
            snap
            permitted || exit 0
        fi
        if [ "${'$'}s" != $to ]; then
            settings --user 0 put system asus_power_saver_mode $to
            snap
        fi
    """.trimIndent()).joinToString("\n")

    /** Several spaced samples in one process. The caller decides whether they are conclusive. */
    fun samples(count: Int = SAMPLES_PER_CONFIRMATION): String {
        require(count in 1..6)
        return "$functions\n" + List(count) { "snap" }.joinToString("\nsleep 0.5\n")
    }

    /** Malformed output is never treated as a reading. */
    fun parse(output: String): List<AsusSelectorPolicy.Selectors> = output.lineSequence()
        .mapNotNull { sampleLine.matchEntire(it.trim()) }
        .map { match ->
            val (global, system, game) = match.destructured
            AsusSelectorPolicy.Selectors(global.trim().toIntOrNull(), system.trim().toIntOrNull(), game.trim().toIntOrNull())
        }.toList()
}
