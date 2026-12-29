package dev.austin.gamemaps.nav

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Recorded drives. They stay on the phone: this folder is left out of Android's cloud backup too. */
object Replays {
    private const val KEEP = 30
    private lateinit var dir: File
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** The drive that just finished, until the next one (null when it was too short). */
    @Volatile var latest: Replay? = null
        private set

    fun init(ctx: Context) { dir = File(ctx.noBackupFilesDir, "trips").apply { mkdirs() } }

    private fun file(endedAt: Long) = File(dir, "$endedAt.json")
    private fun files() = dir.listFiles { f -> f.extension == "json" }.orEmpty().sortedByDescending { it.name }

    fun save(r: Replay?) {
        latest = r ?: return
        io.launch {
            runCatching { file(r.endedAt).writeText(r.toJson()) }
            files().drop(KEEP).forEach { it.delete() }
        }
    }

    fun has(endedAt: Long) = file(endedAt).exists()

    suspend fun load(endedAt: Long): Replay? = latest?.takeIf { it.endedAt == endedAt } ?: withContext(Dispatchers.IO) {
        runCatching { Replay.fromJson(file(endedAt).readText()) }.getOrNull()
    }

    fun clear() {
        latest = null
        io.launch { files().forEach { it.delete() } }
    }
}
