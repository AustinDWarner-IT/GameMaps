package dev.austin.gamemaps.offline

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/** Saved map squares and areas, in one database left out of Android's cloud backup (it's big and re-downloadable). */
class OfflineStore(ctx: Context) :
    SQLiteOpenHelper(ctx, File(ctx.noBackupFilesDir, "offline-map.db").absolutePath, null, 2) {

    init { setWriteAheadLoggingEnabled(true) } // the map keeps reading while a download writes

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE tiles(z INTEGER, x INTEGER, y INTEGER, body BLOB NOT NULL, PRIMARY KEY(z,x,y)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE files(k TEXT PRIMARY KEY, body BLOB NOT NULL, type TEXT)")
        db.execSQL("CREATE TABLE areas(id INTEGER PRIMARY KEY, name TEXT, lat REAL, lon REAL, radius REAL, saved INTEGER, tiles INTEGER, bytes INTEGER, complete INTEGER)")
        trip(db)
    }

    /** Squares along routes you've driven: kept apart from saved areas and cleared out by age and size. */
    private fun trip(db: SQLiteDatabase) =
        db.execSQL("CREATE TABLE trip(z INTEGER, x INTEGER, y INTEGER, body BLOB NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(z,x,y)) WITHOUT ROWID")

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) { if (from < 2) trip(db) }

    private fun args(t: TileId) = arrayOf("${t.z}", "${t.x}", "${t.y}")

    /** The square as downloaded (gzipped); empty = nothing there (open water). Null = not saved. */
    fun tile(t: TileId): ByteArray? = body("tiles", t)

    /** The same, from a saved area or a route driven lately. */
    fun anyTile(t: TileId): ByteArray? = tile(t) ?: body("trip", t)

    private fun body(table: String, t: TileId): ByteArray? =
        readableDatabase.rawQuery("SELECT body FROM $table WHERE z=? AND x=? AND y=?", args(t)).use { if (it.moveToFirst()) it.getBlob(0) else null }

    fun putTripTile(t: TileId, body: ByteArray) {
        writableDatabase.insertWithOnConflict("trip", null, ContentValues().apply {
            put("z", t.z); put("x", t.x); put("y", t.y); put("body", body); put("at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Drops route squares older than [days], then the oldest until they fit in [maxBytes]. */
    fun trimTrips(days: Int, maxBytes: Long) {
        val db = writableDatabase
        db.delete("trip", "at<?", arrayOf("${System.currentTimeMillis() - days * 86_400_000L}"))
        var over = db.rawQuery("SELECT COALESCE(SUM(LENGTH(body)),0) FROM trip", null).use { it.moveToFirst(); it.getLong(0) } - maxBytes
        if (over <= 0) return
        val old = ArrayList<TileId>()
        db.rawQuery("SELECT z,x,y,LENGTH(body) FROM trip ORDER BY at", null).use { c ->
            while (over > 0 && c.moveToNext()) { old += TileId(c.getInt(0), c.getInt(1), c.getInt(2)); over -= c.getLong(3) }
        }
        old.forEach { db.delete("trip", "z=? AND x=? AND y=?", args(it)) }
    }

    fun hasTile(t: TileId): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM tiles WHERE z=? AND x=? AND y=?", args(t)).use { it.moveToFirst() }

    fun putTile(t: TileId, body: ByteArray) {
        writableDatabase.insertWithOnConflict("tiles", null, ContentValues().apply {
            put("z", t.z); put("x", t.x); put("y", t.y); put("body", body)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun file(key: String): Pair<ByteArray, String?>? =
        readableDatabase.rawQuery("SELECT body, type FROM files WHERE k=?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getBlob(0) to it.getString(1) else null
        }

    fun putFile(key: String, body: ByteArray, type: String?) {
        writableDatabase.insertWithOnConflict("files", null, ContentValues().apply {
            put("k", key); put("body", body); put("type", type)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun areas(): List<OfflineArea> =
        readableDatabase.rawQuery("SELECT id,name,lat,lon,radius,saved,tiles,bytes,complete FROM areas ORDER BY saved DESC", null).use { c ->
            generateSequence { if (c.moveToNext()) c else null }.map {
                OfflineArea(it.getLong(0), it.getString(1), it.getDouble(2), it.getDouble(3), it.getDouble(4),
                    it.getLong(5), it.getInt(6), it.getLong(7), it.getInt(8) == 1)
            }.toList()
        }

    fun putArea(a: OfflineArea) {
        writableDatabase.insertWithOnConflict("areas", null, ContentValues().apply {
            put("id", a.id); put("name", a.name); put("lat", a.lat); put("lon", a.lon); put("radius", a.radiusM)
            put("saved", a.savedAt); put("tiles", a.tiles); put("bytes", a.bytes); put("complete", if (a.complete) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Removes an area and its squares, except ones another saved area also needs. */
    fun delete(a: OfflineArea) {
        val keep = areas().filter { it.id != a.id }.flatMapTo(HashSet()) { it.cover() }
        val db = writableDatabase
        db.beginTransaction()
        try {
            a.cover().filter { it !in keep }.forEach { db.delete("tiles", "z=? AND x=? AND y=?", args(it)) }
            db.delete("areas", "id=?", arrayOf("${a.id}"))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        db.execSQL("VACUUM") // hand the space back to the phone
    }
}
