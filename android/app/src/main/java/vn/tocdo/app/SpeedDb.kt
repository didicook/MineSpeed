package vn.tocdo.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import vn.tocdo.app.core.GeomCodec
import vn.tocdo.app.core.Road
import vn.tocdo.app.core.RoadSource
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException

/** Read-only access to vn_speed.sqlite built by source/tools/build_speed_db.py (schema v3). */
class SpeedDb private constructor(private val db: SQLiteDatabase) : RoadSource, Closeable {

    val meta: Map<String, String> = buildMap {
        db.rawQuery("SELECT k, v FROM meta", null).use { c ->
            while (c.moveToNext()) put(c.getString(0), c.getString(1) ?: "")
        }
    }

    /** Decoded roads, most recently used last; keeps a few thousand to avoid re-decoding at cell changes. */
    private val roadCache = object : LinkedHashMap<Long, Road>(4096, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Road>?) = size > 8000
    }
    private val urbanCache = HashMap<Long, Boolean>()

    override fun roadsInCells(cells: LongArray): List<Road> {
        val ids = ArrayList<Long>()
        val placeholders = cells.joinToString(",") { "?" }
        db.rawQuery(
            "SELECT DISTINCT way_id FROM cells WHERE cell IN ($placeholders)",
            cells.map { it.toString() }.toTypedArray(),
        ).use { c -> while (c.moveToNext()) ids.add(c.getLong(0)) }

        val out = ArrayList<Road>(ids.size)
        val missing = ArrayList<Long>()
        for (id in ids) roadCache[id]?.let { out.add(it) } ?: missing.add(id)
        missing.chunked(500).forEach { chunk ->
            db.rawQuery(
                "SELECT id, highway, oneway, limit_fwd, limit_bwd, limit_src, def_urban, def_rural, name, geom " +
                    "FROM ways WHERE id IN (${chunk.joinToString(",")})",
                null,
            ).use { c ->
                while (c.moveToNext()) {
                    val (lat, lon) = GeomCodec.decode(c.getBlob(9))
                    val road = Road(
                        id = c.getLong(0), highway = c.getString(1), oneway = c.getInt(2),
                        limitFwd = c.getInt(3), limitBwd = c.getInt(4), limitSrc = c.getInt(5),
                        defUrban = c.getInt(6), defRural = c.getInt(7),
                        name = if (c.isNull(8)) null else c.getString(8), lat = lat, lon = lon,
                    )
                    roadCache[road.id] = road
                    out.add(road)
                }
            }
        }
        return out
    }

    override fun isUrbanCell(cell: Long): Boolean = urbanCache.getOrPut(cell) {
        db.rawQuery("SELECT urban FROM cell_info WHERE cell = ?", arrayOf(cell.toString())).use { c ->
            c.moveToFirst() && c.getInt(0) == 1
        }
    }

    /** "2026-11-21T21:20:51Z" -> "21/11/2026". */
    val dataDate: String?
        get() = meta["osm_timestamp"]?.takeIf { it.length >= 10 }?.let {
            "${it.substring(8, 10)}/${it.substring(5, 7)}/${it.substring(0, 4)}"
        }

    override fun close() = db.close()

    companion object {
        const val FILE_NAME = "vn_speed.sqlite"
        const val SCHEMA_VERSION = "3"

        /** /sdcard/Android/data/vn.tocdo.app/files/vn_speed.sqlite (copy it there via USB/adb or the import button). */
        fun file(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, FILE_NAME)

        /**
         * Extract assets/vn_speed.sqlite (bundled in the APK) to [file] on first run and after each app
         * install/update. A file imported by hand is kept until the next app update.
         * @return an error message, or null when nothing failed.
         */
        fun installBundled(context: Context, prefs: Prefs, onProgress: (String) -> Unit): String? {
            val stamp = try {
                context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
            } catch (_: Exception) {
                return null
            }
            val dst = file(context)
            if (dst.exists() && prefs.bundledDbStamp == stamp) return null
            val input = try {
                context.assets.open(FILE_NAME)
            } catch (_: FileNotFoundException) {
                return null // APK built without bundled data
            }
            onProgress(tr("Đang giải nén dữ liệu…", "Extracting data…"))
            val tmp = File(dst.path + ".part")
            return try {
                dst.parentFile?.mkdirs()
                var copied = 0L
                input.use { inp ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(1 shl 20)
                        while (true) {
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            copied += n
                            if (copied % (16L shl 20) < n) onProgress(tr("Đang giải nén dữ liệu… ${copied shr 20} MB", "Extracting data… ${copied shr 20} MB"))
                        }
                    }
                }
                if (!tmp.renameTo(dst)) {
                    dst.delete()
                    check(tmp.renameTo(dst)) { tr("không ghi được ${dst.path}", "cannot write ${dst.path}") }
                }
                prefs.bundledDbStamp = stamp
                null
            } catch (e: Exception) {
                tmp.delete()
                tr("Lỗi giải nén dữ liệu: ${e.message}", "Data extraction failed: ${e.message}")
            }
        }

        sealed interface OpenResult {
            class Ok(val db: SpeedDb) : OpenResult
            class Error(val message: String) : OpenResult
        }

        fun open(context: Context): OpenResult {
            val f = file(context)
            if (!f.exists()) return OpenResult.Error(tr("Chưa có dữ liệu: chép $FILE_NAME vào ${f.parent}", "No data: copy $FILE_NAME to ${f.parent}"))
            return try {
                val sq = SQLiteDatabase.openDatabase(
                    f.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                )
                val db = SpeedDb(sq)
                val v = db.meta["schema_version"]
                if (v != SCHEMA_VERSION) {
                    db.close()
                    OpenResult.Error(tr("File dữ liệu phiên bản $v, cần $SCHEMA_VERSION: build lại bằng build_speed_db.py", "Data file is version $v, need $SCHEMA_VERSION: rebuild with build_speed_db.py"))
                } else {
                    OpenResult.Ok(db)
                }
            } catch (e: Exception) {
                OpenResult.Error(tr("Không mở được dữ liệu: ${e.message}", "Cannot open data: ${e.message}"))
            }
        }
    }
}
