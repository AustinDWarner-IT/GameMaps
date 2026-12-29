package dev.austin.gamemaps.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream

/**
 * Saved map areas. Every map request goes through [saved] first, so inside a saved area the streets
 * come straight off the phone: no signal needed, no data used, whatever theme is picked.
 */
object OfflineMaps {
    private const val TAG = "OfflineMaps"
    private const val USER_AGENT = "GameMapsPersonal/0.2 (personal sideload)"
    private lateinit var store: OfflineStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    /** A download that's running. */
    data class Progress(val area: OfflineArea, val done: Int, val total: Int, val bytes: Long)

    private val _areas = MutableStateFlow<List<OfflineArea>>(emptyList())
    val areas: StateFlow<List<OfflineArea>> = _areas
    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress
    /** How the last download ended, for the screen to say once. */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    fun messageShown() { _message.value = null }

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .build()

    /** What the map loads through. */
    internal val mapHttp by lazy { http.newBuilder().addInterceptor(saved).build() }

    fun init(ctx: Context) {
        store = OfflineStore(ctx.applicationContext)
        HttpRequestUtil.setOkHttpClient(mapHttp)
        // Keep asking even when the phone says it's offline: saved squares can still answer.
        MapLibre.setConnected(true)
        // That also stops the map noticing when signal comes back, so tell it: it retries what it's missing right away.
        runCatching {
            ctx.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { scope.launch { MapLibre.setConnected(true) } }
            })
        }
        scope.launch { refresh() }
    }

    private suspend fun refresh() { _areas.value = withContext(Dispatchers.IO) { store.areas() } }

    /** Answers map requests from the phone when it can. */
    private val saved = Interceptor { chain ->
        val req = chain.request()
        when (val ask = MapRequest.of(req.url.host, req.url.encodedPath)) {
            null -> chain.proceed(req)
            is MapRequest.Tile -> {
                val body = quietly { store.tile(ask.id) }
                if (body == null) chain.proceed(req)
                else if (body.isEmpty()) answer(req, 204, ByteArray(0), null)
                else answer(req, 200, unzip(body), "application/vnd.mapbox-vector-tile")
            }
            is MapRequest.File -> {
                val have = quietly { store.file(ask.key) }
                if (ask.savedFirst && have != null) answer(req, 200, have.first, have.second)
                else try {
                    keep(ask.key, chain.proceed(req))
                } catch (e: IOException) {
                    if (have != null) answer(req, 200, have.first, have.second) else throw e
                }
            }
        }
    }

    private fun answer(req: Request, code: Int, body: ByteArray, type: String?): Response = Response.Builder()
        .request(req).protocol(Protocol.HTTP_1_1).code(code).message("Saved on this phone")
        // Short, so a map drawn from the old squares picks up an update the same day.
        .header("Cache-Control", "max-age=3600")
        .body(body.toResponseBody(type?.toMediaTypeOrNull()))
        .build()

    /** Small files the map can't start without are kept every time they're fetched. */
    private fun keep(key: String, r: Response): Response {
        if (r.code != 200) return r
        val type = r.body?.contentType()
        val bytes = r.body?.bytes() ?: return r
        quietly { store.putFile(key, bytes, type?.toString()) }
        return r.newBuilder().body(bytes.toResponseBody(type)).build()
    }

    /** The map must keep working even if the saved copy can't be read. */
    private fun <T> quietly(f: () -> T): T? = try { f() } catch (e: Exception) { Log.w(TAG, "Saved map: $e"); null }

    private fun unzip(b: ByteArray): ByteArray =
        if (b.size > 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()) GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() } else b

    // --- Saving an area ---

    /** Starts saving [area] (one at a time). [fresh] downloads squares that are already there again. */
    fun download(ctx: Context, area: OfflineArea, fresh: Boolean) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        val tiles = area.cover().take(OfflineArea.MAX_TILES)
        _progress.value = Progress(area, 0, tiles.size, 0)
        OfflineDownloadService.start(app)
        job = scope.launch {
            val done = AtomicInteger(); val bytes = AtomicLong(); val failed = AtomicInteger()
            var stopped = false
            try {
                withContext(Dispatchers.IO) {
                    val template = prepare()
                    val next = AtomicInteger()
                    List(OfflineArea.PARALLEL) {
                        launch {
                            while (isActive && bytes.get() < OfflineArea.MAX_BYTES && failed.get() < 25) {
                                val t = tiles.getOrNull(next.getAndIncrement()) ?: break
                                val size = if (!fresh && store.hasTile(t)) 0 else fetchTile(template, t)
                                if (size == null) failed.incrementAndGet() else { done.incrementAndGet(); bytes.addAndGet(size.toLong()) }
                                _progress.value = Progress(area, done.get(), tiles.size, bytes.get())
                            }
                        }
                    }.joinAll()
                }
            } catch (e: CancellationException) {
                stopped = true
            } catch (e: Exception) {
                Log.w(TAG, "Download: $e")
                failed.incrementAndGet()
            }
            withContext(kotlinx.coroutines.NonCancellable) {
                val complete = done.get() == tiles.size
                if (done.get() > 0) withContext(Dispatchers.IO) {
                    val size = tiles.sumOf { store.tile(it)?.size?.toLong() ?: 0L }
                    store.putArea(area.copy(savedAt = System.currentTimeMillis(), tiles = tiles.count { store.hasTile(it) }, bytes = size, complete = complete))
                }
                refresh()
                _message.value = when {
                    complete -> "${area.name} is saved"
                    done.get() == 0 -> if (stopped) "Download stopped" else "Couldn't download the map. Check your connection"
                    stopped -> "Stopped. What's downloaded so far is kept"
                    bytes.get() >= OfflineArea.MAX_BYTES -> "Reached the 50 MB limit per download. Tap Finish to get the rest"
                    else -> "Lost the connection partway. Tap Finish to get the rest"
                }
                _progress.value = null
                OfflineDownloadService.stop(app)
            }
        }
    }

    fun cancel() { job?.cancel() }

    suspend fun delete(area: OfflineArea) {
        withContext(Dispatchers.IO) { store.delete(area) }
        refresh()
    }

    /** Fetches what every area needs (square locations, letter shapes) and returns the address pattern for squares. */
    private fun prepare(): String {
        val (json, type) = get("https://${MapRequest.HOST}/planet") ?: throw IOException("No map server")
        store.putFile("/planet", json, type)
        // Plain letters, accents, and the punctuation street names use, in the three styles the themes draw with.
        for (font in listOf("Noto Sans Regular", "Noto Sans Bold", "Noto Sans Italic")) for (range in listOf("0-255", "256-511", "8192-8447")) {
            val path = "/fonts/${font.replace(" ", "%20")}/$range.pbf"
            if (store.file(path) == null) get("https://${MapRequest.HOST}$path")?.let { (b, t) -> store.putFile(path, b, t) }
        }
        return JSONObject(String(json)).getJSONArray("tiles").getString(0)
    }

    private fun get(url: String): Pair<ByteArray, String?>? =
        http.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build()).execute().use { r ->
            if (r.code != 200) null else r.body?.let { it.bytes() to it.contentType()?.toString() }
        }

    /** Downloads and keeps one square, still zipped. Returns its size, or null if it couldn't be had after three tries. */
    private suspend fun fetchTile(template: String, t: TileId): Int? {
        val url = template.replace("{z}", "${t.z}").replace("{x}", "${t.x}").replace("{y}", "${t.y}")
        repeat(3) { attempt ->
            if (attempt > 0) delay(1_500L * attempt)
            val body = try {
                // Asking for gzip ourselves makes OkHttp hand over the bytes still zipped.
                http.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept-Encoding", "gzip").build())
                    .execute().use { r ->
                        when (r.code) {
                            200 -> r.body?.bytes()
                            204, 404 -> ByteArray(0) // nothing there
                            else -> null
                        }
                    }
            } catch (_: IOException) { null }
            if (body != null) { store.putTile(t, body); return body.size }
        }
        return null
    }
}
