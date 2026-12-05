package com.aistra.hail.utils

import java.util.UUID

/** A bounded shell script with unambiguous per-target receipts; incomplete output is never success. */
internal class RootPackageBatch private constructor(
    val script: String,
    private val marker: String,
    private val count: Int,
    private val inventoryRequired: Boolean
) {
    data class Receipt(val exitCode: Int, val output: String)
    data class Result(val receipts: Map<Int, Receipt>, val inventory: Set<String>?, val complete: Boolean)

    fun parse(output: String): Result {
        val receipts = linkedMapOf<Int, Receipt>()
        val body = StringBuilder()
        val inventory = linkedSetOf<String>()
        var current = -1
        var readingInventory = false
        var done = false
        var invalid = false
        for (line in output.lineSequence()) {
            if (!line.startsWith(marker + ":")) {
                if (readingInventory && line.startsWith("package:")) inventory += line.removePrefix("package:").trim()
                else if (current >= 0) body.appendLine(line)
                continue
            }
            val fields = line.removePrefix(marker + ":").split(':')
            when (fields.firstOrNull()) {
                "begin" -> {
                    val index = fields.getOrNull(1)?.toIntOrNull()
                    if (fields.size != 2 || index == null || index !in 0 until count ||
                        current >= 0 || readingInventory || done || index in receipts) { invalid = true; continue }
                    current = index
                    body.setLength(0)
                }
                "end" -> {
                    val index = fields.getOrNull(1)?.toIntOrNull()
                    val code = fields.getOrNull(2)?.toIntOrNull()
                    if (fields.size != 3 || index != current || current < 0 || code == null || done) {
                        invalid = true; continue
                    }
                    receipts[current] = Receipt(code, body.toString().trim())
                    current = -1
                }
                "inventory" -> {
                    if (fields.size != 1 || current >= 0 || readingInventory || done || !inventoryRequired) invalid = true
                    readingInventory = true
                }
                "done" -> {
                    if (fields.size != 2 || fields[1] != "0" || current >= 0 || done ||
                        readingInventory != inventoryRequired || receipts.size != count) invalid = true
                    done = true
                }
                else -> invalid = true
            }
        }
        return Result(if (invalid) emptyMap() else receipts,
            inventory.takeIf { inventoryRequired && done && !invalid }, done && !invalid)
    }

    companion object {
        private val packagePattern = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*")
        fun create(packages: List<String>, user: Int, action: String, inventoryFilter: String? = null,
                   cancellationPath: String? = null): RootPackageBatch {
            require(user >= 0 && packages.size in 1..64)
            require(action in setOf("disable", "enable", "hide", "unhide", "suspend", "unsuspend", "force-stop"))
            require(inventoryFilter == null || inventoryFilter in setOf("-d", "-e"))
            require(cancellationPath == null || (cancellationPath.startsWith('/') &&
                cancellationPath.none { it == '\u0000' || it == '\n' || it == '\r' }))
            require(packages.distinct().size == packages.size && packages.all {
                it.length in 1..255 && packagePattern.matches(it)
            }) { "Invalid batch package identity" }
            val marker = "HAIL_BATCH_" + UUID.randomUUID().toString().replace("-", "")
            val active = cancellationPath?.let { "[ -f '" + it.replace("'", "'\\''") + "' ] || exit 130\n" }.orEmpty()
            val script = buildString {
                append("set +e\n")
                packages.forEachIndexed { index, pkg ->
                    append(active)
                    append("printf '\\n$marker:begin:$index\\n'\n")
                    append(if (action == "force-stop") "am " else "pm ")
                    append("$action --user $user '$pkg'\n")
                    append("hail_batch_status=\$?\n")
                    append("printf '\\n$marker:end:$index:%s\\n' \"\$hail_batch_status\"\n")
                }
                if (inventoryFilter != null) {
                    append(active)
                    append("printf '\\n$marker:inventory\\n'\n")
                    append("pm list packages $inventoryFilter --user $user\n")
                    append("hail_batch_status=\$?\n")
                } else append("hail_batch_status=0\n")
                append("printf '\\n$marker:done:%s\\n' \"\$hail_batch_status\"\n")
            }
            return RootPackageBatch(script, marker, packages.size, inventoryFilter != null)
        }
    }
}
