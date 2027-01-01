package com.vdelaar.mylibby.ui.reader.readium

/**
 * An EPUB CFI reduced to what the reader needs: the spine step (even, `(spineIndex + 1) * 2`),
 * the steps after `!`, and the character offset on the last step.
 */
data class Cfi(
    val spineStep: Int,
    val path: List<Int>,
    val offset: Int?,
)

val Cfi.spineIndex: Int get() = spineStep / 2 - 1

private val ASSERTION = Regex("\\[[^\\]]*]")
private val STEPS = Regex("(/\\d+)+")

private fun steps(s: String): List<Int>? {
    if (s.isEmpty()) return emptyList()
    if (!STEPS.matches(s)) return null
    return s.split('/').drop(1).map { it.toIntOrNull() ?: return null }
}

private fun parts(s: String): List<String>? =
    s.removePrefix("epubcfi(").takeIf { it != s && it.endsWith(")") }?.dropLast(1)?.replace(ASSERTION, "")?.split(',')

/** Returns null for anything unparseable; assertions, spatial/temporal suffixes and range ends are dropped. */
fun parseCfi(s: String): Cfi? {
    val parts = parts(s) ?: return null
    // range: parent + start; the end part is irrelevant for a position
    return when (parts.size) {
        3 -> parsePoint(parts[0] + parts[1])
        1 -> parsePoint(parts[0])
        else -> null
    }
}

/** Where a range CFI starts and ends; null when [s] is not a range. */
fun parseCfiRange(s: String): Pair<Cfi, Cfi>? {
    val parts = parts(s)?.takeIf { it.size == 3 } ?: return null
    return (parsePoint(parts[0] + parts[1]) ?: return null) to (parsePoint(parts[0] + parts[2]) ?: return null)
}

private fun parsePoint(point: String): Cfi? {
    val bare = point.substringBefore('~').substringBefore('@')
    val offset = bare.substringAfter(':', "").takeIf { it.isNotEmpty() }?.toIntOrNull()
    if (':' in bare && offset == null) return null
    val halves = bare.substringBefore(':').split('!')
    if (halves.size > 2) return null
    val spine = steps(halves[0]) ?: return null
    if (spine.size != 2 || spine[0] != 6 || spine[1] % 2 != 0 || spine[1] < 2) return null
    val path = if (halves.size == 2) steps(halves[1]) ?: return null else emptyList()
    return Cfi(spine[1], path, offset)
}

/** The range CFI from [start] to [end] (in the same chapter), split where the two part, as foliate-js writes it. */
fun formatRange(start: Cfi, end: Cfi): String {
    val shared = start.path.dropLast(1).zip(end.path.dropLast(1)).takeWhile { (a, b) -> a == b }.size
    fun tail(point: Cfi) = point.path.drop(shared).joinToString("") { "/$it" } + point.offset?.let { ":$it" }.orEmpty()
    return "epubcfi(/6/${start.spineStep}!${start.path.take(shared).joinToString("") { "/$it" }},${tail(start)},${tail(end)})"
}

fun Cfi.format(): String =
    buildString {
        append("epubcfi(/6/").append(spineStep)
        if (path.isNotEmpty()) append('!').append(path.joinToString("") { "/$it" })
        if (offset != null) append(':').append(offset)
        append(')')
    }
