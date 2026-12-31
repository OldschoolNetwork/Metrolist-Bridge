package music.bridge.tunnel

import android.app.Application
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.shared.generated.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8
import org.jetbrains.compose.resources.StringResource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

private const val MAX_DOWNLOAD = 1024L * 1024
private const val MAX_STORAGE = 4 * 1024 * 1024

internal class Subscription(
    val name: String,
    val url: String,
    val servers: List<TunnelServer>,
) {
    val id = if (url.isEmpty()) servers.first().key else url.encodeUtf8().sha256().hex()

    fun selection(server: TunnelServer) = "$id:" + server.key
}

internal data class Subscriptions(
    val groups: List<Subscription> = emptyList(),
    val selected: String = "",
    val vpn: Boolean = false,
) {
    val group = groups.find { it.id == selected.substringBefore(':') }
    val server = group?.servers?.find { group.selection(it) == selected }

    fun replace(groups: List<Subscription>): Subscriptions {
        val next = copy(groups = groups)
        if (next.server != null) return next
        val first = next.group ?: groups.firstOrNull() ?: return next.copy(selected = "")
        return next.copy(selected = first.selection(first.servers.first()))
    }
}

private class SubscriptionError(
    val reason: StringResource,
) : Exception()

internal class SubscriptionStore(app: android.content.Context) {
    private val file = AtomicFile(File(app.noBackupFilesDir, "bridge_subscriptions_v1.json"))
    private val client =
        OkHttpClient
            .Builder()
            .proxy(Proxy.NO_PROXY)
            .followSslRedirects(false)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()

    private fun download(url: String): String {
        val request =
            Request
                .Builder()
                .url(url)
                .header("User-Agent", "MetrolistBridge/1.0 (Xray)")
                .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException()
            val source = response.body.source()
            if (source.request(MAX_DOWNLOAD + 1)) throw SubscriptionError(Res.string.bridge_subscription_size)
            return source.readUtf8()
        }
    }

    fun import(
        name: String,
        link: String,
    ): Subscription {
        if (link.length > MAX_LINK) throw SubscriptionError(Res.string.bridge_subscription_size)
        val url = link.toHttpUrlOrNull()
        val servers =
            if (url != null) {
                if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) {
                    throw SubscriptionError(Res.string.bridge_subscription_invalid)
                }
                val text =
                    try {
                        download(url.toString())
                    } catch (_: IOException) {
                        throw SubscriptionError(Res.string.bridge_subscription_unavailable)
                    }
                SubscriptionProfiles.parseList(text)
            } else {
                listOfNotNull(SubscriptionProfiles.parse(link))
            }
        if (servers.isEmpty()) throw SubscriptionError(Res.string.bridge_subscription_invalid)
        if (servers.size > MAX_SERVERS) throw SubscriptionError(Res.string.bridge_subscription_size)
        val title = SubscriptionProfiles.display(name).ifBlank { url?.host ?: servers.first().title }
        return Subscription(title, url?.toString().orEmpty(), servers)
    }

    fun read(): Subscriptions {
        val data =
            try {
                file.readFully()
            } catch (e: FileNotFoundException) {
                if (file.baseFile.exists()) throw e
                return Subscriptions()
            }
        return decode(data)
    }

    fun exportProfile(): ByteArray? =
        if (file.baseFile.exists()) file.readFully().also { decode(it) } else null

    fun decode(data: ByteArray): Subscriptions {
        require(data.size <= MAX_STORAGE)
        val json = JSONObject(data.toString(Charsets.UTF_8))
        val entries = json.getJSONArray("groups")
        val groups =
            List(entries.length()) { index ->
                val group = entries.getJSONObject(index)
                val links = group.getJSONArray("links")
                require(links.length() in 1..MAX_SERVERS)
                val source = group.getString("url")
                require(source.isEmpty() || source.startsWith("https://", ignoreCase = true))
                val servers = List(links.length()) { requireNotNull(SubscriptionProfiles.parse(links.getString(it))) }
                require(servers.isNotEmpty())
                Subscription(group.getString("title"), group.getString("url"), servers)
            }
        return Subscriptions(groups, json.getString("selected"), json.getBoolean("vpn"))
    }

    fun write(subscriptions: Subscriptions) {
        val groups = JSONArray()
        for (group in subscriptions.groups) {
            val entry = JSONObject().put("title", group.name).put("url", group.url)
            groups.put(entry.put("links", JSONArray(group.servers.map { it.link })))
        }
        val bytes =
            JSONObject()
                .put("selected", subscriptions.selected)
                .put("vpn", subscriptions.vpn)
                .put("groups", groups)
                .toString()
                .toByteArray()
        if (bytes.size > MAX_STORAGE) throw SubscriptionError(Res.string.bridge_subscription_size)
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }
}

internal class SubscriptionsModel(
    private val app: Application,
) : AndroidViewModel(app) {
    private val store = SubscriptionStore(app)
    var proxyAutoStart by mutableStateOf(TunnelEngine.autoStartEnabled(app))
        private set

    fun toggleProxyAutoStart(enabled: Boolean) {
        TunnelEngine.setAutoStart(app, enabled)
        proxyAutoStart = enabled
    }

    var state by mutableStateOf(Subscriptions())
        private set
    var loaded by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var message by mutableStateOf<StringResource?>(null)
    var adding by mutableStateOf(false)
    var importError by mutableStateOf<StringResource?>(null)
    var pendingVpn: String? = null
    private val measurements = app.getSharedPreferences("bridge_server_latency", android.content.Context.MODE_PRIVATE)
    val latency = mutableStateMapOf<String, Long>()
    var testing by mutableStateOf(emptySet<String>())
        private set
    var completed by mutableStateOf(0)
        private set
    private var tests: Job? = null
    val busy get() = saving || testing.isNotEmpty() || !loaded

    init {
        viewModelScope.launch {
            try {
                val (saved, cached) = withContext(Dispatchers.IO) { store.read() to measurements.all }
                state = saved
                saved.groups.forEach { group ->
                    group.servers.forEach { server ->
                        (cached[server.key] as? Long)?.let { latency[server.key] = it }
                    }
                }
                loaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = Res.string.bridge_subscription_storage
            }
        }
    }

    private fun update(
        success: () -> Unit = {},
        persistOnExit: Boolean = false,
        change: (Subscriptions) -> Subscriptions,
    ) {
        if (busy) return
        saving = true
        importError = null
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val localChange = if (persistOnExit) NonCancellable else kotlin.coroutines.EmptyCoroutineContext
            withContext(localChange) {
                try {
                    val current = state
                    // A local mode switch must finish saving even if the user immediately leaves.
                    // Downloads and server tests remain cancellable.
                    state =
                        withContext(Dispatchers.IO) {
                            val next = change(current)
                            ensureActive()
                            store.write(next)
                            if (next.groups != current.groups) {
                                val keys = next.groups.flatMap { group -> group.servers.map { it.key } }.toSet()
                                val editor = measurements.edit()
                                measurements.all.keys.filterNot { it in keys }.forEach { editor.remove(it) }
                                editor.apply()
                            }
                            next
                        }
                    success()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = (e as? SubscriptionError)?.reason ?: Res.string.bridge_subscription_storage
                    if (adding) importError = reason else message = reason
                } finally {
                    saving = false
                }
            }
        }
    }

    fun add(
        name: String,
        link: String,
    ) = update(success = { adding = false }) { current ->
        val group = store.import(name, link.trim())
        if (current.groups.any { it.id == group.id }) throw SubscriptionError(Res.string.bridge_subscription_duplicate)
        current.replace(current.groups + group)
    }

    fun refresh(group: Subscription) =
        update(success = { message = Res.string.bridge_subscription_updated }) { current ->
            val replacement = store.import(group.name, group.url)
            current.replace(current.groups.map { if (it.id == group.id) replacement else it })
        }

    fun remove(group: Subscription) = update { it.replace(it.groups - group) }

    fun select(id: String) {
        if (busy || id == state.selected || TunnelEngine.status.value == "starting") return
        val next = state.copy(selected = id)
        val server = next.server ?: return
        val active = TunnelEngine.request
        update(
            persistOnExit = true,
            success = {
                // A disconnect during the disk write must take priority over this selection.
                if (active != null && active.outbound != server.outbound) {
                    TunnelEngine.switchServer(app, active, server.outbound)
                }
            },
        ) { next }
    }

    fun mode(vpn: Boolean) {
        if (state.vpn != vpn && TunnelEngine.request == null) {
            update(persistOnExit = true) { it.copy(vpn = vpn) }
        }
    }

    fun connect() {
        val server = state.server ?: return
        if (busy) return
        try {
            TunnelEngine.start(app, server.outbound, state.vpn)
        } catch (_: Exception) {
            message = Res.string.bridge_tunnel_error
        }
    }

    fun stop() {
        TunnelEngine.stop(app)
    }

    fun test(servers: List<TunnelServer>) {
        if (busy || servers.isEmpty()) return
        val queue = servers.distinctBy { it.key }.iterator()
        completed = 0
        testing = servers.mapTo(mutableSetOf()) { it.key }
        val previous = testing.associateWith { latency.remove(it) }
        tests =
            viewModelScope.launch {
                try {
                    // Workers take the next server on Main. Only the network operation runs on IO.
                    coroutineScope {
                        repeat(3) {
                            launch {
                                while (queue.hasNext()) {
                                    ensureActive()
                                    val server = queue.next()
                                    latency[server.key] =
                                        try {
                                            withContext(Dispatchers.IO) { TunnelEngine.test(app, server.outbound) }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            -1L
                                        }
                                    completed++
                                    if (completed % 16 == 0) saveMeasurements()
                                }
                            }
                        }
                    }
                } finally {
                    // Preserve prior results for probes cancelled before completion.
                    previous.forEach { (key, value) ->
                        if (key !in latency && value != null) latency[key] = value
                    }
                    saveMeasurements()
                    testing = emptySet()
                }
            }
    }

    private fun saveMeasurements() {
        val editor = measurements.edit()
        testing.forEach { key -> latency[key]?.let { editor.putLong(key, it) } }
        editor.apply()
    }

    fun cancelTests() {
        tests?.cancel()
    }
}
