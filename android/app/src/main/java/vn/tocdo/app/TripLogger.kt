package vn.tocdo.app

import android.content.Context
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** CSV log of each fix + matched way, in /sdcard/Android/data/vn.tocdo.app/files/logs/. */
class TripLogger(context: Context) {
    private val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs")
    private var out: BufferedWriter? = null
    private var lines = 0

    fun log(
        timeMs: Long, lat: Double, lon: Double, accuracy: Float?, speedKmh: Double, bearing: Double?,
        wayId: Long?, highway: String?, limit: Int?, inferred: Boolean, name: String?,
    ) {
        val w = out ?: open()
        w.write(
            "${ISO.format(Date(timeMs))},${"%.6f".format(Locale.US, lat)},${"%.6f".format(Locale.US, lon)}," +
                "${accuracy?.let { "%.0f".format(Locale.US, it) } ?: ""},${"%.1f".format(Locale.US, speedKmh)}," +
                "${bearing?.let { "%.0f".format(Locale.US, it) } ?: ""},${wayId ?: ""},${highway ?: ""}," +
                "${limit ?: ""},${if (inferred) 1 else 0},\"${name?.replace("\"", "'") ?: ""}\"\n",
        )
        if (++lines % 30 == 0) w.flush()
    }

    private fun open(): BufferedWriter {
        dir.mkdirs()
        val name = "trip-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".csv"
        return File(dir, name).bufferedWriter().also {
            it.write("time,lat,lon,accuracy_m,speed_kmh,bearing,way_id,highway,limit,inferred,name\n")
            out = it
        }
    }

    fun close() {
        out?.close()
        out = null
    }

    private companion object {
        val ISO = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
    }
}
