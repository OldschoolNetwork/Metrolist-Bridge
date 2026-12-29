package com.metrolist.android.ui.screens

import com.metrolist.shared.ui.tv.tvFocusHighlight
import android.content.Context
import com.metrolist.shared.settings.Settings
import android.os.Build
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.metrolist.shared.api.lyrics.LyricsUtils
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.repository.LyricsRepository
import com.metrolist.shared.ui.icons.MetrolistIcons
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.jetbrains.compose.resources.stringResource
import org.koin.core.context.GlobalContext

internal data class WaveLanguages(val mode: Int, val codes: Set<String>) {
    fun matches(code: String?) = when (mode) {
        1 -> code != null && code in codes
        2 -> code == null || code !in codes
        else -> true
    }

    fun instruction(): String {
        if (mode == 0 || codes.isEmpty()) return ""
        val names = codes.joinToString { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH) }
        return if (mode == 1) "Only songs sung in: $names. " else "Exclude songs sung in: $names. "
    }

    fun save(ctx: Context) {
        Settings.shared.bridgeWaveLanguageFilter = mode.toString() + ":" + codes.sorted().joinToString(",")
    }
    companion object {
        fun load(ctx: Context): WaveLanguages {
            val saved = Settings.shared.bridgeWaveLanguageFilter
            if (saved.isNotEmpty()) return WaveLanguages(saved.substringBefore(":").toIntOrNull() ?: 0,
                saved.substringAfter(":", "").split(",").filter(String::isNotBlank).toSet())
            val prefs = ctx.getSharedPreferences("wave_languages", 0)
            return WaveLanguages(prefs.getInt("mode",0), prefs.getStringSet("selected", emptySet()).orEmpty().toSet())
        }
    }
}

private val langCache = android.util.LruCache<String,String>(768)
private val fetchSlots = Semaphore(3)
private fun detected(ctx: Context, text: String): String? {
    if (text.isBlank()) return null
    val normalized = text.lowercase(Locale.ROOT)
    val cyrillic = normalized.count { it in 'а'..'я' }
    if (cyrillic >= 2 && cyrillic > normalized.count { it in 'a'..'z' }) {
        if (normalized.any { it in "їєґ" }) return "uk"
        if (normalized.any { it in "ыэёъ" }) return "ru"
    }
    if (Build.VERSION.SDK_INT >= 29) {
        val best = runCatching {
            val classifier = ctx.getSystemService(TextClassificationManager::class.java)?.textClassifier
            val result = classifier?.detectLanguage(TextLanguage.Request.Builder(text.take(1800)).build())
            if (result == null || result.localeHypothesisCount == 0) null
            else result.getLocale(0).takeIf { result.getConfidenceScore(it) >= .52f }?.language
        }.getOrNull()
        if (!best.isNullOrEmpty() && best != "und") return best
    }
    if (cyrillic >= 3) return if ('і' in normalized) "uk" else "ru"
    if (normalized.any { it in "ășțşţ" }) return "ro"
    if (normalized.any { it in '\u3040'..'\u30ff' }) return "ja"
    if (normalized.any { it in '\uac00'..'\ud7af' }) return "ko"
    if (normalized.any { it in '\u4e00'..'\u9fff' }) return "zh"
    val tokens = normalized.split(Regex("[^\\p{L}]+")).toSet()
    return when {
        tokens.any { it in setOf("the","love","christmas","my","you","your","it","new","year","snow","happy","lights","me") } -> "en"
        tokens.any { it in setOf("amore","italiano","della","sono","tutto","perché","buon","natale","ciao") } -> "it"
        else -> null
    }
}

internal suspend fun WaveLanguages.filterSongs(ctx: Context, songs: List<SongItem>, offline: Boolean = false): List<SongItem> = coroutineScope {
    if (mode == 0 || codes.isEmpty()) return@coroutineScope songs
    val repo = GlobalContext.get().get<LyricsRepository>()
    val until = android.os.SystemClock.elapsedRealtime() + 6500L
    songs.map { song -> async(Dispatchers.IO) {
        val known = langCache.get(song.id)
        if (known != null) return@async song.takeIf { matches(known) }
        val text = try {
            val saved = repo.getCachedLyrics(song.id)
            val result = if (offline) saved else saved ?: fetchSlots.withPermit {
                val left = until - android.os.SystemClock.elapsedRealtime()
                if (left < 250) null else withTimeoutOrNull(minOf(2100L, left)) {
                    repo.getLyrics(song.id, song.title, song.artists.joinToString { it.name },
                        song.duration?.times(1000L), song.album?.name)
                }
            }
            result?.lyrics?.let { raw -> LyricsUtils.parseLyrics(raw).take(48).joinToString(" ") { it.text }.trim() }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val lang = text?.takeIf { it.length > 25 }?.let { detected(ctx, it) }
        if (lang != null) langCache.put(song.id, lang)
        val title = song.title.substringBefore(" (").substringBefore(" [").substringAfter(" - ")
        song.takeIf { matches(lang ?: detected(ctx, title)) }
    } }.awaitAll().filterNotNull()
}

private val chipInks = listOf(0xff065e57,0xff874109,0xff1f4c91,0xff81378a,0xffa22b52,0xff5143a6,
    0xff116536,0xff036483,0xff893634,0xff3f571b,0xff86346b,0xff41516e)
private val chipSurfaces = listOf(0xffbdf6ec,0xffffe0b6,0xffd8e7ff,0xfff5d9ff,0xffffd9e4,0xffe4deff,
    0xffc4f4cf,0xffc1efff,0xffffdad5,0xffe1efb8,0xffffd8f3,0xffdfe7fa)

@Composable
internal fun WaveSymbol(symbol: String, ink: Color) {
    if (symbol == "tree" || symbol == "pumpkin" || symbol == "bolt") {
        Canvas(Modifier.size(20.dp)) {
            val u = size.width / 24
            if (symbol == "tree") {
                val path = Path().apply {
                    moveTo(12*u,1*u)
                    for ((x,y) in listOf(19 to 10,16 to 10,21 to 16,18 to 16,23 to 21,
                        1 to 21,6 to 16,3 to 16,8 to 10,5 to 10)) lineTo(x*u,y*u)
                    close()
                }
                drawPath(path,ink)
                drawLine(ink,Offset(12*u,20*u),Offset(12*u,23*u),3*u)
                drawCircle(Color(0xffffb62a),1.9f*u,Offset(12*u,2*u))
                drawCircle(Color(0xffff5964),1.4f*u,Offset(9*u,13*u))
                drawCircle(Color(0xffffde72),1.4f*u,Offset(15*u,17*u))
            } else if (symbol == "bolt") {
                drawPath(Path().apply {
                    moveTo(14*u,u); lineTo(4*u,14*u); lineTo(11*u,14*u)
                    lineTo(9*u,23*u); lineTo(21*u,9*u); lineTo(13*u,9*u); close()
                }, ink)
            } else {
                drawLine(ink,Offset(12*u,7*u),Offset(15*u,2*u),3*u,StrokeCap.Round)
                for (x in listOf(8,16)) drawCircle(Color(0xffef7e1b),7.6f*u,Offset(x*u,14*u))
                for (x in listOf(8,16)) drawCircle(Color(0xff462213),1.5f*u,Offset(x*u,13*u))
                drawLine(Color(0xff462213),Offset(9*u,17*u),Offset(15*u,17*u),2*u,StrokeCap.Round)
            }
        }
    } else {
        val icon: ImageVector = with(MetrolistIcons.Outlined) {
            when (symbol) {
                "mood" -> Palette
                "activity" -> Headphones
                "event","party" -> Star
                "ai" -> AutoAwesome
                "artist" -> Person
                "drive" -> DirectionsCar
                "summer","joy" -> LightMode
                "sleep" -> Bedtime
                "relax" -> DarkMode
                "sad" -> MusicNote
                "love","date" -> FavoriteBorder
                "focus" -> Sensors
                "workout" -> Equalizer
                "walk" -> Watch
                "trip","language" -> Language
                "birthday" -> NewReleases
                "deny" -> Block
                "allow" -> LibraryAddCheck
                "limit" -> History
                else -> Radio
            }
        }
        Icon(icon,null,Modifier.size(18.dp),tint=ink)
    }
}

@Composable
internal fun WaveChoice(label: String, selected: Boolean, symbol: String, index: Int, onClick: () -> Unit) {
    val i = when (symbol) { "tree" -> 6; "pumpkin" -> 8; "summer" -> 7; "ai" -> 10; else -> index.mod(chipInks.size) }
    val ink = Color(chipInks[i])
    val content = if (selected) Color.White else ink
    FilterChip(selected, onClick, label = { Text(label) },
        modifier = if (com.metrolist.shared.ui.LocalIsTv.current) Modifier.heightIn(min = 44.dp)
            .tvFocusHighlight(RoundedCornerShape(18.dp)) else Modifier, shape = RoundedCornerShape(18.dp),
        leadingIcon = { WaveSymbol(symbol, content) },
        border = null, colors = FilterChipDefaults.filterChipColors(
            containerColor = Color(chipSurfaces[i]), labelColor = ink, selectedContainerColor = ink,
            selectedLabelColor = Color.White,
        ))
}

@Composable
internal fun LanguagePicker(value: WaveLanguages, update: (WaveLanguages) -> Unit) {
    val locale = Locale.getDefault()
    val languages = remember(locale) {
        val first = listOf("ru","en","ro","uk","it","es","fr","de","pt","ko","ja","zh","tr","pl")
        (first + Locale.getISOLanguages().toList()).distinct().map { code ->
            code to Locale.forLanguageTag(code).getDisplayLanguage(locale).replaceFirstChar { it.uppercase() }
        }
    }
    var query by remember { mutableStateOf("") }
    Text(stringResource(Res.string.bridge_languages), style = MaterialTheme.typography.titleMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        listOf(Res.string.bridge_all_lang,Res.string.bridge_only_lang,Res.string.bridge_except_lang).forEachIndexed { i, res ->
            WaveChoice(stringResource(res), value.mode == i, listOf("language","allow","deny")[i],
                listOf(2,6,8)[i]) { update(value.copy(mode=i)) }
        }
    }
    if (value.mode != 0) {
        OutlinedTextField(query,{query=it}, modifier=Modifier.fillMaxWidth(), singleLine=true,
            shape=MaterialTheme.shapes.large,label={ Text(stringResource(Res.string.bridge_lang_search)) })
        val visible = languages.filter { (code,name) ->
            name.contains(query.trim(),true) || code.equals(query.trim(),true) ||
                Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).contains(query.trim(),true)
        }
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(visible.size, key = { visible[it].first }) { i ->
                val (code, name) = visible[i]
                val selected = code in value.codes
                WaveChoice(name,selected,"language",languages.indexOf(visible[i])) {
                    update(value.copy(codes=if(selected) value.codes-code else value.codes+code))
                }
            }
        }
        if (value.codes.isNotEmpty()) Text(languages.filter { it.first in value.codes }.joinToString(" · ") { it.second },
            style = MaterialTheme.typography.labelLarge)
        Text(stringResource(Res.string.bridge_unknown_lang), style = MaterialTheme.typography.bodySmall)
    }
}
