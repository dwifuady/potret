import groovy.json.JsonOutput
import groovy.json.JsonSlurper

data class CommentHit(val line: Int, val preview: String)

fun scanKotlinComments(text: String): List<CommentHit> {
    val hits = mutableListOf<CommentHit>()
    var i = 0
    val n = text.length
    var line = 1
    while (i < n) {
        val ch = text[i]
        when {
            ch == '\n' -> {
                line++
                i++
            }
            text.startsWith("\"\"\"", i) -> {
                val startStr = i + 3
                val endStr = text.indexOf("\"\"\"", startStr).let { if (it < 0) n else it }
                val chunk = text.substring(startStr, endStr)
                if (chunk.contains("#version 300 es")) {
                    var innerLine = line
                    chunk.lines().forEach { rawLine ->
                        val slashIdx = rawLine.indexOf("//")
                        if (slashIdx >= 0) {
                            hits.add(CommentHit(innerLine, rawLine.substring(slashIdx).trim().take(90)))
                        }
                        innerLine++
                    }
                }
                line += chunk.count { it == '\n' }
                i = (endStr + 3).coerceAtMost(n)
            }
            ch == '"' -> {
                i++
                while (i < n && text[i] != '"') {
                    if (text[i] == '\\') {
                        i += 2
                    } else {
                        if (text[i] == '\n') line++
                        i++
                    }
                }
                i = (i + 1).coerceAtMost(n)
            }
            ch == '\'' -> {
                i++
                while (i < n && text[i] != '\'') {
                    if (text[i] == '\\') i += 2 else i++
                }
                i = (i + 1).coerceAtMost(n)
            }
            text.startsWith("//", i) -> {
                val endIdx = text.indexOf('\n', i).let { if (it < 0) n else it }
                hits.add(CommentHit(line, text.substring(i, endIdx).trim().take(90)))
                i = endIdx
            }
            text.startsWith("/*", i) -> {
                val startLine = line
                var depth = 1
                var j = i + 2
                while (j < n && depth > 0) {
                    when {
                        text.startsWith("/*", j) -> {
                            depth++
                            j += 2
                        }
                        text.startsWith("*/", j) -> {
                            depth--
                            j += 2
                        }
                        else -> {
                            if (text[j] == '\n') line++
                            j++
                        }
                    }
                }
                val snippet = text.substring(i, j).replace('\n', ' ').trim().take(90)
                hits.add(CommentHit(startLine, snippet))
                i = j
            }
            else -> i++
        }
    }
    return hits
}

fun scanPythonComments(text: String): List<CommentHit> {
    val hits = mutableListOf<CommentHit>()
    var i = 0
    val n = text.length
    var line = 1
    while (i < n) {
        val ch = text[i]
        when {
            ch == '\n' -> {
                line++
                i++
            }
            text.startsWith("\"\"\"", i) || text.startsWith("'''", i) -> {
                val delim = text.substring(i, i + 3)
                val endIdx = text.indexOf(delim, i + 3).let { if (it < 0) n else it }
                line += text.substring(i + 3, endIdx).count { it == '\n' }
                i = (endIdx + 3).coerceAtMost(n)
            }
            ch == '"' || ch == '\'' -> {
                val q = ch
                i++
                while (i < n && text[i] != q) {
                    if (text[i] == '\\') {
                        i += 2
                    } else {
                        if (text[i] == '\n') line++
                        i++
                    }
                }
                i = (i + 1).coerceAtMost(n)
            }
            ch == '#' -> {
                val endIdx = text.indexOf('\n', i).let { if (it < 0) n else it }
                hits.add(CommentHit(line, text.substring(i, endIdx).trim().take(90)))
                i = endIdx
            }
            else -> i++
        }
    }
    return hits
}

fun scanXmlComments(text: String): List<CommentHit> {
    val hits = mutableListOf<CommentHit>()
    val regex = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    regex.findAll(text).forEach { m ->
        val line = text.substring(0, m.range.first).count { it == '\n' } + 1
        hits.add(CommentHit(line, m.value.replace('\n', ' ').trim().take(90)))
    }
    return hits
}

fun scanRepositoryComments(rootDir: java.io.File): Map<String, List<CommentHit>> {
    val skipDirs = setOf("build", ".gradle", ".idea", ".git", ".agents", "docs", "luts")
    val exts = setOf("kt", "kts", "py", "xml")
    val results = sortedMapOf<String, List<CommentHit>>()
    rootDir.walkTopDown()
        .onEnter { dir -> dir == rootDir || dir.name !in skipDirs }
        .filter { it.isFile && it.extension in exts }
        .forEach { file ->
            val rel = file.relativeTo(rootDir).path.replace('\\', '/')
            val text = file.readText(Charsets.UTF_8)
            val hits = when (file.extension) {
                "kt", "kts" -> scanKotlinComments(text)
                "py" -> scanPythonComments(text)
                "xml" -> scanXmlComments(text)
                else -> emptyList()
            }
            if (hits.isNotEmpty()) {
                results[rel] = hits
            }
        }
    return results
}

@Suppress("UNCHECKED_CAST")
fun loadCommentRatchet(file: java.io.File): Pair<Int, Map<String, Int>> {
    if (!file.exists()) return 0 to emptyMap()
    val parsed = JsonSlurper().parse(file) as Map<String, Any?>
    val maxTotal = (parsed["maxTotalComments"] as? Number)?.toInt() ?: 0
    val rawFiles = (parsed["files"] as? Map<String, Any?>).orEmpty()
    val perFile = rawFiles.mapValues { (_, v) -> (v as? Number)?.toInt() ?: 0 }
    return maxTotal to perFile
}

tasks.register("checkNoComments") {
    group = "verification"
    description = "Enforces the no-comments lint rule with a per-file and total comment ratchet."

    doLast {
        val ratchetFile = rootProject.file("config/comment-ratchet.json")
        val (maxTotal, allowedByFile) = loadCommentRatchet(ratchetFile)
        val actualByFile = scanRepositoryComments(rootProject.projectDir)
        val totalActual = actualByFile.values.sumOf { it.size }

        val violations = mutableListOf<String>()
        actualByFile.forEach { (rel, hits) ->
            val allowed = allowedByFile[rel] ?: 0
            if (hits.size > allowed) {
                violations.add("  $rel: found ${hits.size} comment(s), ratchet allows $allowed")
                hits.forEach { hit ->
                    violations.add("    - line ${hit.line}: ${hit.preview}")
                }
            }
        }

        if (totalActual > maxTotal) {
            violations.add("  TOTAL: found $totalActual comment(s), ratchet allows $maxTotal")
        }

        val canTighten = mutableListOf<String>()
        allowedByFile.forEach { (rel, allowed) ->
            val actual = actualByFile[rel]?.size ?: 0
            if (actual < allowed) {
                canTighten.add("  $rel: $allowed -> $actual")
            }
        }

        if (violations.isNotEmpty()) {
            val message = buildString {
                appendLine("No-Comments Lint Rule failed (ratchet exceeded):")
                violations.forEach { appendLine(it) }
                appendLine()
                appendLine("Action: delete tautology/stale comments, file a GitHub issue for excuses, or move decision records to docs/adr/.")
            }
            throw org.gradle.api.GradleException(message)
        }

        if (canTighten.isNotEmpty() || totalActual < maxTotal) {
            logger.lifecycle("Comment ratchet can be tightened ($maxTotal -> $totalActual). Run `./gradlew updateCommentRatchet` to lock in progress:")
            canTighten.forEach { logger.lifecycle(it) }
        } else {
            logger.lifecycle("checkNoComments PASSED ($totalActual/$maxTotal comments across repository).")
        }
    }
}

tasks.register("updateCommentRatchet") {
    group = "verification"
    description = "Tightens config/comment-ratchet.json to current comment counts (never raises without -PallowRatchetIncrease=true)."

    doLast {
        val ratchetFile = rootProject.file("config/comment-ratchet.json")
        val allowIncrease = (findProperty("allowRatchetIncrease")?.toString() == "true")
        val (prevMaxTotal, prevByFile) = loadCommentRatchet(ratchetFile)
        val actualByFile = scanRepositoryComments(rootProject.projectDir)
        val totalActual = actualByFile.values.sumOf { it.size }

        if (!allowIncrease && ratchetFile.exists()) {
            val regressions = mutableListOf<String>()
            actualByFile.forEach { (rel, hits) ->
                val prev = prevByFile[rel] ?: 0
                if (hits.size > prev) {
                    regressions.add("  $rel: $prev -> ${hits.size}")
                }
            }
            if (totalActual > prevMaxTotal) {
                regressions.add("  TOTAL: $prevMaxTotal -> $totalActual")
            }
            if (regressions.isNotEmpty()) {
                throw org.gradle.api.GradleException(
                    "Refusing to raise comment ratchet:\n" + regressions.joinToString("\n") +
                        "\nPass -PallowRatchetIncrease=true only if intentionally initializing a legacy baseline."
                )
            }
        }

        val sortedCounts = sortedMapOf<String, Int>()
        actualByFile.forEach { (rel, hits) ->
            if (hits.isNotEmpty()) sortedCounts[rel] = hits.size
        }
        val payload = linkedMapOf(
            "maxTotalComments" to totalActual,
            "files" to sortedCounts
        )
        ratchetFile.parentFile.mkdirs()
        ratchetFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(payload)) + "\n", Charsets.UTF_8)
        logger.lifecycle("Updated config/comment-ratchet.json (maxTotalComments=$totalActual, files=${sortedCounts.size}).")
    }
}
