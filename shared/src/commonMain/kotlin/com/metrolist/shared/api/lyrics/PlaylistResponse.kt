package com.metrolist.shared.api.lyrics

import kotlinx.serialization.json.*

class PlaylistProviderException : IllegalStateException()

fun playlistFailure(error: Throwable): LyricsTranslationFailure = error.lyricsTranslationFailure()

/** Accept structured model replies and the plain text returned by local chat templates. */
internal fun parsePlaylistResponse(response: String, count: Int): List<String> {
    val body = response.take(65536).replace(Regex("(?is)<think>.*?</think>"), "").trim()
    val tracks = linkedMapOf<String, String>()
    val prefix = Regex("""^\s*(?:(?:[-•–*#]+|\d{1,3}[.)\]:])\s+)+""")
    val divider = Regex("""\s+[-–—−|:]\s+|\s*[–—]\s*|\s*:\s+""")
    val comments = Regex("""(?i)\s+(?:[(\[](?:\d{4}|\d{1,2}:\d\d|\d+ bpm)[)\]]|//.*|#.*)$""")
    fun clean(text: String) = text.trim().trim('"', '\'', '«', '»', '“', '”', '‘', '’', '*', '_').trim()
    fun add(artist: String, title: String) {
        val a = clean(artist)
        val t = clean(title.replace(comments, ""))
        if (a.length !in 1..90 || t.length !in 1..130 || a.contains("://") || t.contains("://")) return
        if (a.lowercase() in setOf("artist", "исполнитель", "playlist", "плейлист", "note", "примечание")) return
        val item = "$a - $t"
        tracks.getOrPut(item.lowercase()) { item }
    }
    fun line(raw: String) {
        val value = raw.replace("**", "").replace("__", "").replace("`", "").trim().replace(prefix, "")
            .replace(Regex("""\[([^]]+)]\(https?://[^)]*\)"""), "$1")
        val parts = value.split(divider, limit = 3)
        if (parts.size > 1) add(parts[0], parts[1])
        else {
            val by = value.split(Regex("""(?i)\s+by\s+"""), limit = 2)
            if (by.size == 2) add(by[1], by[0])
        }
    }
    fun visit(item: JsonElement, depth: Int) {
        if (depth > 5 || tracks.size >= count) return
        when (item) {
            is JsonArray -> item.forEach { visit(it, depth + 1) }
            is JsonObject -> {
                fun field(vararg names: String) = names.firstNotNullOfOrNull { (item[it] as? JsonPrimitive)?.contentOrNull }
                val artist = field("artist", "performer", "artist_name", "artistName")
                val title = field("title", "song", "track", "name", "song_title", "songTitle")
                if (artist != null && title != null) add(artist, title)
                else listOf("lines","tracks","songs","playlist","items","results").forEach { key ->
                    item[key]?.let { visit(it, depth + 1) }
                }
            }
            is JsonPrimitive -> if (item.isString) item.content.lines().forEach(::line)
        }
    }
    for ((left,right) in listOf('{' to '}', '[' to ']')) {
        val lo = body.indexOf(left)
        val hi = body.lastIndexOf(right)
        if (lo < 0 || hi <= lo) continue
        val json = runCatching { Json.parseToJsonElement(body.substring(lo,hi+1)) }.getOrNull() ?: continue
        visit(json, 0)
        if (tracks.isNotEmpty()) break
    }
    if (tracks.isEmpty()) {
        val text = body.substringAfterLast("</think>").substringAfterLast("<channel|>")
        // A token limit may cut off the closing JSON bracket. Keep complete strings only.
        if (text.trimStart().startsWith("{") || text.trimStart().startsWith("[")) {
            Regex(""""([^"\n]+)"""").findAll(text).forEach { line(it.groupValues[1]) }
        } else text.lineSequence().forEach(::line)
    }
    return tracks.values.take(count)
}
