package com.ppg.heartrate.ui

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.ppg.heartrate.R
import com.ppg.heartrate.databinding.ActivityResultsBinding
import com.ppg.heartrate.processing.PPGProcessor
import com.ppg.heartrate.processing.VideoFrameExtractor
import com.ppg.heartrate.utils.ChartHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

class ResultsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityResultsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityResultsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Style charts before loading data
        ChartHelper.styleChart(binding.chartRaw)
        ChartHelper.styleChart(binding.chartFiltered)
        ChartHelper.styleChart(binding.chartRChannel)

        val videoPath = intent.getStringExtra(MainActivity.EXTRA_VIDEO_PATH)
        if (videoPath.isNullOrEmpty()) {
            showRetryAndFinish("No se encontró el video grabado.")
            return
        }

        val videoFile = File(videoPath)
        if (!videoFile.exists()) {
            showRetryAndFinish("El archivo de video no existe.")
            return
        }

        processVideo(Uri.fromFile(videoFile))

        binding.btnBack.setOnClickListener { finish() }
    }

    // -------------------------------------------------------------------------
    // Processing pipeline
    // -------------------------------------------------------------------------

    private fun processVideo(uri: Uri) {
        lifecycleScope.launch {
            binding.tvBpm.text = "…"
            binding.tvPeaks.text = "…"
            binding.tvDuration.text = "…"

            try {
                val extraction = withContext(Dispatchers.IO) {
                    VideoFrameExtractor.extract(applicationContext, uri)
                }

                android.util.Log.d("ResultsActivity",
                    "Extracted ${extraction.frames.size} frames, duration=${extraction.durationMs}ms, fpsTarget=${extraction.fpsTarget}")

                if (extraction.frames.isEmpty()) {
                    showRetryAndFinish("No se pudieron extraer fotogramas del video.")
                    return@launch
                }

                val result = withContext(Dispatchers.Default) {
                    PPGProcessor.process(extraction.frames.map { it.rgb }, extraction.fpsTarget)
                }

                android.util.Log.d("ResultsActivity",
                    "PPG: bpm=${result.bpm} peaks=${result.peakIndices.size} valid=${result.isValid}")

                if (!result.isValid) {
                    showRetryDialog()
                    return@launch
                }

                displayResults(result)

            } catch (e: Exception) {
                android.util.Log.e("ResultsActivity", "Processing error", e)
                showRetryAndFinish("Error al procesar: ${e.message}")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Display
    // -------------------------------------------------------------------------

    private fun displayResults(result: PPGProcessor.PPGResult) {
        val bpmInt = result.bpm.roundToInt()

        // BPM value
        binding.tvBpm.text = bpmInt.toString()
        binding.tvBpmCategory.text = bpmCategory(bpmInt)

        // Stats
        binding.tvPeaks.text = result.peakIndices.size.toString()
        binding.tvDuration.text = String.format(Locale.US, "%.1f s", result.durationSeconds)

        // Charts
        ChartHelper.plotRawRGB(
            binding.chartRaw,
            result.rawR, result.rawG, result.rawB, result.fps
        )
        ChartHelper.plotFilteredRGB(
            binding.chartFiltered,
            result.filtR, result.filtG, result.filtB, result.fps
        )
        ChartHelper.plotRChannelWithPeaks(
            binding.chartRChannel,
            result.filtR, result.peakIndices, result.fps
        )
    }

    private fun bpmCategory(bpm: Int): String = when {
        bpm < 60  -> "Bradicardia  (< 60 lpm)"
        bpm < 100 -> "Normal  (60–100 lpm)"
        bpm < 150 -> "Taquicardia leve  (100–150 lpm)"
        else      -> "Taquicardia alta  (> 150 lpm)"
    }

    // -------------------------------------------------------------------------
    // Error handling
    // -------------------------------------------------------------------------

    private fun showRetryDialog() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_retry_title))
            .setMessage(getString(R.string.dialog_retry_msg))
            .setPositiveButton(getString(R.string.dialog_retry_btn)) { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    private fun showRetryAndFinish(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        showRetryDialog()
    }
}
