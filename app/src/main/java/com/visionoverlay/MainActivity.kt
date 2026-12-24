package com.visionoverlay

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.visionoverlay.detector.DetectionService
import com.visionoverlay.detector.DetectionState
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var overlayPermissionText: TextView
    private lateinit var capturePermissionText: TextView
    private lateinit var playButton: Button
    private lateinit var stopButton: Button
    private lateinit var grantOverlayButton: Button
    private lateinit var performanceSpinner: Spinner

    private var captureAuthorized = false

    private val mediaProjectionManager: MediaProjectionManager by lazy {
        getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            captureAuthorized = true
            updatePermissionLabels()
            startDetection(result.resultCode, result.data!!)
        } else {
            captureAuthorized = false
            updatePermissionLabels()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* resultado tratado apenas para evitar exceção; não bloqueia o fluxo */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        overlayPermissionText = findViewById(R.id.overlayPermissionText)
        capturePermissionText = findViewById(R.id.capturePermissionText)
        playButton = findViewById(R.id.playButton)
        stopButton = findViewById(R.id.stopButton)
        grantOverlayButton = findViewById(R.id.grantOverlayButton)
        performanceSpinner = findViewById(R.id.performanceSpinner)

        setupPerformanceSpinner()
        requestNotificationPermissionIfNeeded()

        grantOverlayButton.setOnClickListener { requestOverlayPermission() }
        playButton.setOnClickListener { onPlayClicked() }
        stopButton.setOnClickListener { onStopClicked() }

        observeRunningState()
    }

    override fun onResume() {
        super.onResume()
        updatePermissionLabels()
    }

    private fun setupPerformanceSpinner() {
        val options = listOf(
            getString(R.string.performance_battery),
            getString(R.string.performance_balanced),
            getString(R.string.performance_high)
        )
        performanceSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            options
        )
        // Índice 1 = balanceado, consistente com DetectionService.PERFORMANCE_BALANCED.
        performanceSpinner.setSelection(1)
    }

    private fun observeRunningState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DetectionState.isRunning.collect { running ->
                    statusText.text = if (running) {
                        getString(R.string.status_running)
                    } else {
                        getString(R.string.status_idle)
                    }
                    statusText.setTextColor(
                        ContextCompat.getColor(
                            this@MainActivity,
                            if (running) R.color.ok else R.color.warn
                        )
                    )
                    playButton.isEnabled = !running
                    stopButton.isEnabled = running
                }
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private fun updatePermissionLabels() {
        val overlayGranted = Settings.canDrawOverlays(this)
        overlayPermissionText.text = if (overlayGranted) {
            getString(R.string.permission_overlay_ok)
        } else {
            getString(R.string.permission_overlay_missing)
        }
        overlayPermissionText.setTextColor(
            ContextCompat.getColor(this, if (overlayGranted) R.color.ok else R.color.warn)
        )
        grantOverlayButton.isEnabled = !overlayGranted

        capturePermissionText.text = if (captureAuthorized) {
            getString(R.string.permission_capture_ok)
        } else {
            getString(R.string.permission_capture_missing)
        }
        capturePermissionText.setTextColor(
            ContextCompat.getColor(this, if (captureAuthorized) R.color.ok else R.color.warn)
        )
    }

    private fun requestOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun onPlayClicked() {
        if (!Settings.canDrawOverlays(this)) {
            requestOverlayPermission()
            return
        }
        // Dispara o diálogo oficial do sistema para autorizar a captura de tela.
        screenCaptureLauncher.launch(mediaProjectionManager.createScreenCaptureIntent())
    }

    private fun onStopClicked() {
        val intent = Intent(this, DetectionService::class.java).apply {
            action = DetectionService.ACTION_STOP
        }
        startService(intent)
    }

    private fun startDetection(resultCode: Int, data: Intent) {
        val performanceMode = performanceSpinner.selectedItemPosition

        val intent = Intent(this, DetectionService::class.java).apply {
            action = DetectionService.ACTION_START
            putExtra(DetectionService.EXTRA_RESULT_CODE, resultCode)
            putExtra(DetectionService.EXTRA_RESULT_DATA, data)
            putExtra(DetectionService.EXTRA_PERFORMANCE_MODE, performanceMode)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }
}
