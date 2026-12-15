package com.ppg.heartrate.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.CountDownTimer
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.core.content.ContextCompat
import com.ppg.heartrate.R
import com.ppg.heartrate.databinding.ActivityMainBinding
import com.ppg.heartrate.processing.VideoFrameExtractor
import java.io.File
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    private var videoCapture: VideoCapture<Recorder>? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var activeRecording: Recording? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: androidx.camera.core.Camera? = null

    private var isRecording = false
    private var countDownTimer: CountDownTimer? = null
    private var heartAnimator: ValueAnimator? = null

    // Live frame collection
    private val collectedFrames = Collections.synchronizedList(mutableListOf<Triple<Float, Float, Float>>())

    private var currentVideoFile: File? = null

    companion object {
        const val EXTRA_VIDEO_PATH = "video_path"
        private const val RECORDING_DURATION_MS = 7000L
    }

    // ----- Permission launcher -----
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { perms ->
            if (perms[Manifest.permission.CAMERA] == true) {
                startCamera()
            } else {
                showPermissionDialog()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        cameraExecutor = Executors.newSingleThreadExecutor()

        binding.btnCapture.setOnClickListener {
            if (!isRecording) startCaptureFlow()
        }

        binding.btnUpload.setOnClickListener {
            pickVideoLauncher.launch("video/*")
        }

        checkPermissionsAndStart()
        startHeartPulseAnimation()
    }

    // ----- Video picker -----
    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            uri?.let { processPickedVideo(it) }
        }

    private fun processPickedVideo(uri: android.net.Uri) {
        val tempFile = File(cacheDir, "uploaded_ppg_video.mp4")
        contentResolver.openInputStream(uri)?.use { input ->
            tempFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }

        // Simplemente llama a la función con el archivo
        launchResults(tempFile)
    }

    // ----- Permissions -----

    private fun checkPermissionsAndStart() {
        val permissions = arrayOf(Manifest.permission.CAMERA)
        val allGranted = permissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        if (allGranted) startCamera()
        else permissionLauncher.launch(permissions)
    }

    private fun showPermissionDialog() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_permission_title))
            .setMessage(getString(R.string.dialog_permission_msg))
            .setPositiveButton(getString(R.string.dialog_ok)) { _, _ ->
                permissionLauncher.launch(
                    arrayOf(Manifest.permission.CAMERA)
                )
            }
            .setCancelable(false)
            .show()
    }

    // ----- Camera setup -----

    @OptIn(ExperimentalGetImage::class, androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()

            binding.previewContainer.visibility = View.VISIBLE

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }

            // Quality: UHD (4K) - To get 60fps if available
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.UHD, FallbackStrategy.higherQualityOrLowerThan(Quality.UHD)))
                .build()
            
            // Try to force 60 FPS and lock exposure/focus using Camera2Interop
            val videoBuilder = VideoCapture.Builder(recorder)
            val camera2VideoConfig = Camera2Interop.Extender(videoBuilder)
            
            camera2VideoConfig.setCaptureRequestOption(
                android.hardware.camera2.CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                Range(60, 60)
            )
            // For Front Camera, we might want to keep AE ON or set different values
            // because front cameras are usually less sensitive. 
            // Keeping settings for now but removing forced ISO/Exposure to allow adaptation
            camera2VideoConfig.setCaptureRequestOption(
                android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE,
                android.hardware.camera2.CaptureRequest.CONTROL_AE_MODE_ON
            )
            camera2VideoConfig.setCaptureRequestOption(
                android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE,
                android.hardware.camera2.CaptureRequest.CONTROL_AF_MODE_OFF
            )
            
            videoCapture = videoBuilder.build()

            // Analysis for live PPG (visual only now)
            val analysisBuilder = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            
            Camera2Interop.Extender(analysisBuilder).setCaptureRequestOption(
                android.hardware.camera2.CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                Range(60, 60)
            )
            imageAnalysis = analysisBuilder.build()

            imageAnalysis?.setAnalyzer(analysisExecutor) { imageProxy ->
                // No longer collecting live data for processing, just for preview/sanity
                imageProxy.close()
            }

            // Always use FRONT camera
            val cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA

            try {
                cameraProvider?.unbindAll()
                camera = cameraProvider?.bindToLifecycle(
                    this, cameraSelector, preview, videoCapture!!, imageAnalysis
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // ----- Capture flow -----

    private fun startCaptureFlow() {
        // --- CLEANUP: Delete previous video if exists ---
        currentVideoFile?.let {
            if (it.exists()) {
                it.delete()
                android.util.Log.d("MainActivity", "Previous video deleted to save space")
            }
        }

        isRecording = true
        collectedFrames.clear()
        binding.btnCapture.isEnabled = false
        binding.layoutInstructions.visibility = View.GONE
        binding.layoutRecording.visibility = View.VISIBLE
        binding.tvStatus.text = getString(R.string.status_recording)

        // Force Torch for PPG if needed (uncomment if you want flash)
        // camera?.cameraControl?.enableTorch(true)

        val outputFile = File(cacheDir, "ppg_capture_current.mp4")
        currentVideoFile = outputFile
        val outputOptions = FileOutputOptions.Builder(outputFile).build()

        activeRecording = videoCapture?.output
            ?.prepareRecording(this, outputOptions)
            ?.start(ContextCompat.getMainExecutor(this)) { event ->
                // Recording event callbacks
            }

        // Countdown 7 → 0
        var secondsLeft = 7
        binding.tvCountdown.text = secondsLeft.toString()

        countDownTimer = object : CountDownTimer(RECORDING_DURATION_MS, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                secondsLeft = ((millisUntilFinished + 999L) / 1000L).toInt()
                binding.tvCountdown.text = secondsLeft.toString()
            }

            override fun onFinish() {
                stopRecordingAndProcess(outputFile)
            }
        }.start()
    }

    private fun stopRecordingAndProcess(outputFile: File) {
        activeRecording?.stop()
        activeRecording = null

        // Flash is disabled
        // camera?.cameraControl?.enableTorch(false)

        binding.layoutRecording.visibility = View.GONE
        binding.layoutInstructions.visibility = View.VISIBLE
        binding.tvStatus.text = getString(R.string.status_processing)

        // Small delay to let CameraX flush the file, then launch results
        binding.root.postDelayed({
            launchResults(outputFile)
        }, 600)
    }

    private fun launchResults(outputFile: File) {
        isRecording = false
        binding.btnCapture.isEnabled = true
        binding.tvStatus.text = getString(R.string.status_ready)

        if (!outputFile.exists() || outputFile.length() < 1024) {
            showRetryDialog()
            return
        }

        val intent = Intent(this, ResultsActivity::class.java).apply {
            putExtra(EXTRA_VIDEO_PATH, outputFile.absolutePath)
        }
        startActivity(intent)
    }

    // ----- UI helpers -----

    fun showRetryDialog() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_retry_title))
            .setMessage(getString(R.string.dialog_retry_msg))
            .setPositiveButton(getString(R.string.dialog_retry_btn)) { dialog, _ ->
                dialog.dismiss()
            }
            .setCancelable(true)
            .show()
    }

    private fun startHeartPulseAnimation() {
        heartAnimator = ValueAnimator.ofFloat(1f, 1.18f, 1f).apply {
            duration = 800
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val scale = anim.animatedValue as Float
                binding.ivHeart.scaleX = scale
                binding.ivHeart.scaleY = scale
            }
            start()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        countDownTimer?.cancel()
        heartAnimator?.cancel()
        cameraExecutor.shutdown()
        analysisExecutor.shutdown()
        camera?.cameraControl?.enableTorch(false)
    }
}
