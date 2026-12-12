package com.nduct.chessbot

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.Intent
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : AppCompatActivity() {

    private val prefsName = "chess_bot_prefs"
    private var playAsWhite = true
    private var autoPlay = true
    private var humanLike = true
    private var moveMode = "swipe"
    private var targetElo = 3200
    private var movetimeMs = 1000

    private lateinit var tvStatusOverlay: TextView
    private lateinit var tvStatusAcc: TextView
    private lateinit var tvStatusSf: TextView
    private lateinit var adBlockStatus: TextView
    private lateinit var adBlockButton: Button

    private val adBlockChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshAdBlockStatus()
        }
    }

    private val vpnLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            DuolingoAdBlockService.start(this)
        } else {
            Toast.makeText(this, R.string.ad_block_vpn_permission, Toast.LENGTH_SHORT).show()
        }
        refreshAdBlockStatus()
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            savePrefs()
            val svcIntent = Intent(this, OverlayService::class.java).apply {
                putExtra(OverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(OverlayService.EXTRA_RESULT_DATA, result.data)
                putExtra(OverlayService.EXTRA_PLAY_WHITE, playAsWhite)
                putExtra(OverlayService.EXTRA_AUTO_PLAY, autoPlay)
                putExtra(OverlayService.EXTRA_HUMAN_LIKE, humanLike)
                putExtra(OverlayService.EXTRA_MOVE_MODE, moveMode)
                putExtra(OverlayService.EXTRA_ELO, targetElo)
                putExtra(OverlayService.EXTRA_MOVETIME, movetimeMs)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Cần cấp quyền chụp màn hình để đọc bàn cờ", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadPrefs()

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 36, 40, 40)
        }
        scroll.addView(root)

        val title = TextView(this).apply {
            text = "ChessBot 3200 Pro (Stockfish 16)"
            textSize = 22f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 16)
        }
        root.addView(title)

        // Khung trạng thái hệ thống
        val statusBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 20, 24, 20)
            setBackgroundColor(Color.rgb(32, 36, 46))
        }
        tvStatusOverlay = TextView(this).apply { textSize = 14f }
        tvStatusAcc = TextView(this).apply { textSize = 14f }
        tvStatusSf = TextView(this).apply { textSize = 14f }
        statusBox.addView(tvStatusOverlay)
        statusBox.addView(tvStatusAcc)
        statusBox.addView(tvStatusSf)
        root.addView(statusBox)

        // Chọn phe
        val tvSide = TextView(this).apply {
            text = "Chọn phe bạn cầm:"
            textSize = 15f
            setPadding(0, 24, 0, 6)
        }
        root.addView(tvSide)

        val sideGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbWhite = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Cầm Trắng  "
            isChecked = playAsWhite
        }
        val rbBlack = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Cầm Đen"
            isChecked = !playAsWhite
        }
        sideGroup.addView(rbWhite)
        sideGroup.addView(rbBlack)
        sideGroup.setOnCheckedChangeListener { _, checkedId ->
            playAsWhite = (checkedId == rbWhite.id)
            savePrefs()
        }
        root.addView(sideGroup)

        // Chọn chế độ đi quân
        val tvMode = TextView(this).apply {
            text = "Chế độ hoạt động:"
            textSize = 15f
            setPadding(0, 20, 0, 6)
        }
        root.addView(tvMode)

        val modeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val rbSwipe = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Tự động Kéo quân (Swipe - khuyên dùng)"
            isChecked = autoPlay && moveMode == "swipe"
        }
        val rbTap = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Tự động Chạm 2 lần (Tap)"
            isChecked = autoPlay && moveMode == "tap"
        }
        val rbHint = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Chỉ hiện mũi tên gợi ý (Top 2 nước mạnh nhất)"
            isChecked = !autoPlay
        }
        modeGroup.addView(rbSwipe)
        modeGroup.addView(rbTap)
        modeGroup.addView(rbHint)
        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            when (checkedId) {
                rbSwipe.id -> {
                    autoPlay = true
                    moveMode = "swipe"
                }
                rbTap.id -> {
                    autoPlay = true
                    moveMode = "tap"
                }
                else -> {
                    autoPlay = false
                }
            }
            savePrefs()
        }
        root.addView(modeGroup)

        val cbHumanLike = CheckBox(this).apply {
            text = "Đi như người: thời gian nghĩ và thao tác biến thiên"
            isChecked = humanLike
            setOnCheckedChangeListener { _, checked ->
                humanLike = checked
                savePrefs()
            }
        }
        root.addView(cbHumanLike)

        // Thanh Elo
        val tvElo = TextView(this).apply {
            text = formatEloLabel(targetElo)
            setPadding(0, 20, 0, 4)
        }
        root.addView(tvElo)
        val sbElo = SeekBar(this).apply {
            max = 1880 // 1320 .. 3200+
            progress = (targetElo - 1320).coerceIn(0, 1880)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    targetElo = 1320 + p
                    tvElo.text = formatEloLabel(targetElo)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) { savePrefs() }
            })
        }
        root.addView(sbElo)

        // Thanh thời gian nghĩ
        val tvTime = TextView(this).apply {
            text = "Thời gian tính mỗi nước: $movetimeMs ms"
            setPadding(0, 16, 0, 4)
        }
        root.addView(tvTime)
        val sbTime = SeekBar(this).apply {
            max = 4800 // 200 .. 5000ms
            progress = (movetimeMs - 200).coerceIn(0, 4800)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    movetimeMs = 200 + p
                    tvTime.text = "Thời gian tính mỗi nước: $movetimeMs ms"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) { savePrefs() }
            })
        }
        root.addView(sbTime)

        // Nút cấp quyền Overlay
        val btnOverlayPerm = Button(this).apply {
            text = "1. Cấp quyền hiển thị trên ứng dụng khác"
            setOnClickListener {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }
        root.addView(btnOverlayPerm)

        // Nút cấp quyền Accessibility
        val btnAccPerm = Button(this).apply {
            text = "2. Bật Trợ năng (ChessBot 3200)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        root.addView(btnAccPerm)

        // Nút Khởi chạy
        val btnLaunch = Button(this).apply {
            text = "3. Bật Bong Bóng Nổi & Chơi"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Hãy cấp quyền hiển thị trên ứng dụng khác trước!", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (autoPlay && !isAccessibilityEnabled()) {
                    Toast.makeText(this@MainActivity, "Hãy bật Trợ năng để bot tự động kéo/chạm quân!", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                projectionLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }
        root.addView(btnLaunch)

        root.addView(TextView(this).apply {
            setText(R.string.ad_block_title)
            textSize = 17f
            setPadding(0, 24, 0, 4)
        })
        root.addView(TextView(this).apply { setText(R.string.ad_block_caption) })
        adBlockStatus = TextView(this).apply { setPadding(0, 8, 0, 0) }
        root.addView(adBlockStatus)
        adBlockButton = Button(this).apply {
            setOnClickListener { toggleAdBlock() }
        }
        root.addView(adBlockButton)

        setContentView(scroll)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this, adBlockChanges, IntentFilter(DuolingoAdBlockService.STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        refreshAdBlockStatus()
    }

    override fun onStop() {
        unregisterReceiver(adBlockChanges)
        super.onStop()
    }

    private fun refreshAdBlockStatus() {
        val state = DuolingoAdBlockService.state
        val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        adBlockStatus.setText(if (supported) state.statusText else R.string.ad_block_unsupported)
        adBlockButton.setText(
            if (state == DuolingoAdBlockService.State.ON) R.string.ad_block_disable else R.string.ad_block_enable
        )
        adBlockButton.isEnabled = supported && state != DuolingoAdBlockService.State.STARTING
    }

    private fun toggleAdBlock() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (DuolingoAdBlockService.state == DuolingoAdBlockService.State.ON) {
            DuolingoAdBlockService.stop(this)
            return
        }
        try {
            packageManager.getApplicationInfo(DuolingoAdBlockService.APP_PACKAGE, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            Toast.makeText(this, R.string.ad_block_missing_app, Toast.LENGTH_SHORT).show()
            return
        }
        val connectivity = getSystemService(ConnectivityManager::class.java)
        connectivity.activeNetwork?.let { network ->
            if (connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                Toast.makeText(this, R.string.ad_block_other_vpn, Toast.LENGTH_LONG).show()
                return
            }
            if (connectivity.getLinkProperties(network)?.privateDnsServerName != null) {
                Toast.makeText(this, R.string.ad_block_private_dns, Toast.LENGTH_LONG).show()
                return
            }
        }
        val permission = VpnService.prepare(this)
        if (permission != null) vpnLauncher.launch(permission)
        else {
            DuolingoAdBlockService.start(this)
            refreshAdBlockStatus()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshSystemStatus()
    }

    private fun refreshSystemStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        val accOk = isAccessibilityEnabled()
        val sfBin = File(applicationInfo.nativeLibraryDir, "libstockfish.so")
        val sfOk = sfBin.exists()

        tvStatusOverlay.text = if (overlayOk) "✅ Quyền Overlay: Đã bật" else "❌ Quyền Overlay: Chưa bật"
        tvStatusOverlay.setTextColor(if (overlayOk) Color.rgb(0, 230, 118) else Color.rgb(255, 82, 82))

        tvStatusAcc.text = if (accOk) "✅ Quyền Trợ năng: Đang hoạt động" else "❌ Quyền Trợ năng: Chưa bật"
        tvStatusAcc.setTextColor(if (accOk) Color.rgb(0, 230, 118) else Color.rgb(255, 82, 82))

        val cores = Runtime.getRuntime().availableProcessors()
        tvStatusSf.text = if (sfOk) "✅ Stockfish 16 ARM64: Sẵn sàng ($cores nhân)" else "❌ Thiếu libstockfish.so"
        tvStatusSf.setTextColor(if (sfOk) Color.rgb(0, 230, 118) else Color.rgb(255, 82, 82))
    }

    private fun isAccessibilityEnabled(): Boolean {
        if (ChessAccessibilityService.instance != null) return true
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.contains(packageName)
    }

    private fun formatEloLabel(elo: Int): String {
        return if (elo >= 3200) "Elo: 3200+ (Max Strength ~3500)" else "Elo mục tiêu: $elo"
    }

    private fun savePrefs() {
        getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
            .putBoolean("play_white", playAsWhite)
            .putBoolean("auto_play", autoPlay)
            .putBoolean("human_like", humanLike)
            .putString("move_mode", moveMode)
            .putInt("elo", targetElo)
            .putInt("movetime", movetimeMs)
            .apply()
    }

    private fun loadPrefs() {
        val sp = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        playAsWhite = sp.getBoolean("play_white", true)
        autoPlay = sp.getBoolean("auto_play", true)
        humanLike = sp.getBoolean("human_like", true)
        moveMode = sp.getString("move_mode", "swipe") ?: "swipe"
        targetElo = sp.getInt("elo", 3200)
        movetimeMs = sp.getInt("movetime", 1000)
    }
}
