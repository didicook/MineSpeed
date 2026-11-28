package vn.tocdo.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.tocdo.app.core.GpsStatus
import vn.tocdo.app.core.SpeedRepository
import vn.tocdo.app.ui.SpeedScreen
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private var importStatus by mutableStateOf<String?>(null)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { startIfPermitted() }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importDb(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val state by SpeedRepository.state.collectAsStateWithLifecycle()
                var showSettings by remember { mutableStateOf(false) }
                SpeedScreen(state, onSettings = { showSettings = true })
                if (showSettings) SettingsDialog(onDismiss = { showSettings = false })
            }
        }
        requestPermissionsOrStart()
    }

    override fun onStart() {
        super.onStart()
        SpeedOverlay.activityVisible.value = true
    }

    override fun onStop() {
        SpeedOverlay.activityVisible.value = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        // Coming back from system settings (e.g. GPS turned on) -> make sure the service runs.
        if (hasLocation() && !SpeedRepository.state.value.serviceRunning) startIfPermitted()
    }

    private fun hasLocation() = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsOrStart() {
        val wanted = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isEmpty()) startIfPermitted() else permissionLauncher.launch(wanted.toTypedArray())
    }

    private fun startIfPermitted() {
        if (hasLocation()) {
            try {
                SpeedService.start(this)
            } catch (e: Exception) {
                importStatus = tr("Không khởi động được dịch vụ: ${e.message}", "Could not start the service: ${e.message}")
            }
        } else {
            SpeedRepository.update { it.copy(gps = GpsStatus.NO_PERMISSION) }
        }
    }

    /** Copy a vn_speed.sqlite picked from USB / Downloads into the app folder, then reload. */
    private fun importDb(uri: Uri) {
        importStatus = tr("Đang chép dữ liệu…", "Copying data…")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val dst = SpeedDb.file(this@MainActivity)
                    dst.parentFile?.mkdirs()
                    val tmp = File(dst.path + ".part")
                    var copied = 0L
                    contentResolver.openInputStream(uri).use { input ->
                        requireNotNull(input) { tr("không đọc được file", "cannot read the file") }
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(1 shl 20)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                copied += n
                                if (copied % (16L shl 20) < n) {
                                    val mb = copied shr 20
                                    withContext(Dispatchers.Main) { importStatus = tr("Đang chép dữ liệu… $mb MB", "Copying data… $mb MB") }
                                }
                            }
                        }
                    }
                    if (!tmp.renameTo(dst)) {
                        dst.delete()
                        check(tmp.renameTo(dst)) { tr("không ghi được ${dst.path}", "cannot write ${dst.path}") }
                    }
                    tr("Đã chép ${copied shr 20} MB", "Copied ${copied shr 20} MB")
                } catch (e: Exception) {
                    tr("Lỗi chép dữ liệu: ${e.message}", "Data copy failed: ${e.message}")
                }
            }
            importStatus = result
            if (hasLocation()) SpeedService.start(this@MainActivity, SpeedService.ACTION_RELOAD_DB)
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (Build.VERSION.SDK_INT >= 23 && !pm.isIgnoringBatteryOptimizations(packageName)) {
            tryStart(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } else {
            importStatus = tr("Đã tắt tối ưu pin cho app", "Battery optimization is off for this app")
        }
    }

    private fun tryStart(i: Intent) = try {
        startActivity(i)
    } catch (_: Exception) {
        importStatus = tr("Máy này không hỗ trợ mục cài đặt đó", "This device does not support that setting")
    }

    @Composable
    private fun SettingsDialog(onDismiss: () -> Unit) {
        var tolerance by remember { mutableIntStateOf(prefs.toleranceKmh) }
        var repeat by remember { mutableIntStateOf(prefs.beepRepeatSec) }
        var sound by remember { mutableStateOf(prefs.soundOn) }
        var log by remember { mutableStateOf(prefs.tripLog) }
        var autoStart by remember { mutableStateOf(prefs.autoStart) }
        var overlay by remember { mutableStateOf(prefs.overlay) }
        var overlayScale by remember { mutableStateOf(prefs.overlayScale) }
        AlertDialog(
            onDismissRequest = onDismiss,
            confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Đóng", "Close")) } },
            title = { Text(tr("Cài đặt", "Settings")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Ngôn ngữ / Language", Modifier.weight(1f))
                        listOf(Lang.VI to "Tiếng Việt", Lang.EN to "English").forEach { (l, label) ->
                            val pick = { I18n.lang = l; prefs.language = l }
                            if (I18n.lang == l) Button(onClick = pick) { Text(label) }
                            else TextButton(onClick = pick) { Text(label) }
                        }
                    }
                    Stepper(tr("Báo đỏ + bíp khi vượt quá (km/h)", "Red + beep when over the limit by (km/h)"), tolerance, 0..20) {
                        tolerance = it; prefs.toleranceKmh = it
                    }
                    Stepper(tr("Lặp lại tiếng bíp mỗi (giây)", "Repeat beep every (seconds)"), repeat, 3..60) { repeat = it; prefs.beepRepeatSec = it }
                    Toggle(tr("Âm thanh", "Sound"), sound) { sound = it; prefs.soundOn = it }
                    Toggle(tr("Ghi log chuyến đi (CSV)", "Trip log (CSV)"), log) { log = it; prefs.tripLog = it }
                    Toggle(tr("Tự mở khi khởi động máy", "Open on device boot"), autoStart) { autoStart = it; prefs.autoStart = it }
                    Toggle(tr("Bong bóng tốc độ nổi trên app khác", "Floating speed bubble over other apps"), overlay) {
                        overlay = it
                        prefs.overlay = it
                        if (it && !SpeedOverlay.canDraw(this@MainActivity)) {
                            importStatus = tr("Bật \"Hiển thị trên các ứng dụng khác\" cho Minespeed rồi quay lại", "Enable \"Display over other apps\" for Minespeed, then come back")
                            tryStart(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        }
                    }
                    if (overlay) {
                        Text(tr("Cỡ bong bóng", "Bubble size"))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            Prefs.OVERLAY_SCALES.forEach { s ->
                                val label = (if (s % 1f == 0f) s.toInt().toString() else s.toString()) + "x"
                                val pick = { overlayScale = s; prefs.overlayScale = s }
                                if (s == overlayScale) Button(onClick = pick) { Text(label) }
                                else TextButton(onClick = pick) { Text(label) }
                            }
                        }
                    }
                    OutlinedButton(onClick = { importLauncher.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) {
                        Text(tr("Nhập file vn_speed.sqlite", "Import vn_speed.sqlite file"))
                    }
                    OutlinedButton(onClick = { requestIgnoreBatteryOptimizations() }, Modifier.fillMaxWidth()) {
                        Text(tr("Tắt tối ưu pin cho app", "Disable battery optimization"))
                    }
                    if (Build.VERSION.SDK_INT >= 23) {
                        OutlinedButton(
                            onClick = {
                                tryStart(
                                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                                )
                            },
                            Modifier.fillMaxWidth(),
                        ) { Text(tr("Cho phép tự mở màn hình khi khởi động", "Allow opening the screen on boot")) }
                    }
                    OutlinedButton(
                        onClick = { SpeedService.stop(this@MainActivity); finishAndRemoveTask() },
                        Modifier.fillMaxWidth(),
                    ) { Text(tr("Thoát hẳn (dừng theo dõi)", "Quit (stop monitoring)")) }
                    importStatus?.let { Text(it) }
                    Text(tr("Dữ liệu: ${SpeedDb.file(this@MainActivity).path}", "Data: ${SpeedDb.file(this@MainActivity).path}"), style = MaterialTheme.typography.bodySmall)
                    Text(
                        tr("Giới hạn hiển thị chỉ để tham khảo — biển báo thực tế trên đường luôn được ưu tiên.", "Displayed limits are for reference only — real road signs always take priority."),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
        )
    }

    @Composable
    private fun Stepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            TextButton(onClick = { onChange((value - 1).coerceIn(range)) }) { Text("−") }
            Text(value.toString())
            TextButton(onClick = { onChange((value + 1).coerceIn(range)) }) { Text("+") }
        }
    }

    @Composable
    private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            Switch(checked = value, onCheckedChange = onChange)
        }
    }
}
