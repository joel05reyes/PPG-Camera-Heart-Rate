package com.ppg.heartrate.processing

import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object VideoFrameExtractor {

    private const val TAG = "VideoFrameExtractor"
    // Aumentado a 3000 para soportar hasta 50 segundos de video a 60fps
    private const val MAX_FRAMES = 3000

    // Guarda el tiempo exacto en milisegundos junto con los colores
    data class FrameData(
        val timestampMs: Long,
        val rgb: Triple<Float, Float, Float>
    )

    data class ExtractionResult(
        val frames: List<FrameData>, // Fotogramas con su marca de tiempo
        val fpsTarget: Float,
        val durationMs: Long
    )

    suspend fun extract(context: Context, videoUri: Uri): ExtractionResult =
        withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            retriever.setDataSource(context, videoUri)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 5000L
            val fpsReported = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)
                ?.toFloatOrNull()
            retriever.release()

            Log.d(TAG, "duration=${durationMs}ms reportedFps=$fpsReported")

            try {
                decodeWithMediaCodec(context, videoUri, durationMs, fpsReported ?: 30f)
            } catch (e: Exception) {
                Log.e(TAG, "MediaCodec failed, using fallback: ${e.message}")
                fallbackExtract(context, videoUri, durationMs, fpsReported ?: 30f)
            }
        }

    private fun decodeWithMediaCodec(
        context: Context,
        uri: Uri,
        durationMs: Long,
        hintFps: Float
    ): ExtractionResult {
        val extractor = MediaExtractor()
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("Cannot open video")
        extractor.setDataSource(pfd.fileDescriptor)
        pfd.close()

        var videoTrack = -1
        var mediaFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            if (fmt.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                videoTrack = i; mediaFormat = fmt; break
            }
        }
        if (videoTrack < 0) throw IllegalStateException("No video track")
        extractor.selectTrack(videoTrack)

        val fps = when {
            mediaFormat!!.containsKey(MediaFormat.KEY_FRAME_RATE) ->
                mediaFormat.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat()
            hintFps > 0 -> hintFps
            else -> 30f
        }

        val mime = mediaFormat.getString(MediaFormat.KEY_MIME)!!
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(mediaFormat, null, null, 0)
        codec.start()

        val frames = mutableListOf<FrameData>()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        var decodedFrameCount = 0

        while (!outputDone && decodedFrameCount < MAX_FRAMES) {
            if (!inputDone) {
                val idx = codec.dequeueInputBuffer(20_000)
                if (idx >= 0) {
                    val buf = codec.getInputBuffer(idx)!!
                    val size = extractor.readSampleData(buf, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(idx, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }

            val outIdx = codec.dequeueOutputBuffer(info, 20_000)
            if (outIdx >= 0) {
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true

                if (info.size > 0) {
                    val image: Image? = codec.getOutputImage(outIdx)
                    if (image != null) {
                        // Marca de tiempo real del fotograma, en milisegundos
                        val ptsMs = info.presentationTimeUs / 1000L
                        frames.add(FrameData(ptsMs, meanRGBFromImage(image)))
                        image.close()
                        decodedFrameCount++
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
            }
        }

        codec.stop(); codec.release(); extractor.release()
        Log.d(TAG, "MediaCodec: extracted $decodedFrameCount frames. Total duration=${durationMs}ms")

        // FPS reales según las marcas de tiempo: siguen siendo correctos aunque
        // el video se recorte al llegar a MAX_FRAMES
        val spanMs = if (frames.size > 10) frames.last().timestampMs - frames.first().timestampMs else 0L
        val actualFps = if (spanMs > 0L) (frames.size - 1) * 1000f / spanMs else fps
        Log.d(TAG, "Extraction finished: $decodedFrameCount frames, calculatedFps=$actualFps")
        return ExtractionResult(frames, actualFps, durationMs)
    }

    private fun fallbackExtract(
        context: Context, uri: Uri, durationMs: Long, fps: Float
    ): ExtractionResult {
        Log.d(TAG, "Fallback MMR extraction")
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(context, uri)
        val frames = mutableListOf<FrameData>()
        val total = (durationMs / 1000f * fps).toInt().coerceIn(10, MAX_FRAMES)
        val stepUs = durationMs * 1000L / total

        for (i in 0 until total) {
            try {
                val timeUs = i * stepUs
                val bmp = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: continue

                // Guardamos el tiempo estimado en caso de usar el fallback
                frames.add(FrameData(timeUs / 1000L, meanRGBFromBitmap(bmp)))
                bmp.recycle()
            } catch (e: Exception) { /* skip */ }
        }
        retriever.release()
        Log.d(TAG, "Fallback: extracted ${frames.size} frames")
        return ExtractionResult(frames, fps, durationMs)
    }

    fun meanRGBFromImage(image: Image): Triple<Float, Float, Float> {
        val w = image.width; val h = image.height
        val planes = image.planes
        val yBuf = planes[0].buffer
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer

        val yRowStride = planes[0].rowStride
        val uvRowStride = planes[1].rowStride
        val uvPixStride = planes[1].pixelStride

        var sumR = 0.0; var sumG = 0.0; var sumB = 0.0; var count = 0

        val step = 4
        for (row in 0 until h step step) {
            for (col in 0 until w step step) {
                val y = (yBuf[row * yRowStride + col].toInt() and 0xFF).toFloat()

                val uvR = row / 2; val uvC = col / 2
                val uvIdx = uvR * uvRowStride + uvC * uvPixStride

                if (uvIdx >= uBuf.capacity() || uvIdx >= vBuf.capacity()) continue

                val u = (uBuf[uvIdx].toInt() and 0xFF) - 128f
                val v = (vBuf[uvIdx].toInt() and 0xFF) - 128f

                val r = (y + 1.402f * v).coerceIn(0f, 255f)
                val g = (y - 0.344136f * u - 0.714136f * v).coerceIn(0f, 255f)
                val b = (y + 1.772f * u).coerceIn(0f, 255f)

                sumR += r; sumG += g; sumB += b
                count++
            }
        }
        return if (count > 0)
            Triple((sumR / count).toFloat(), (sumG / count).toFloat(), (sumB / count).toFloat())
        else Triple(0f, 0f, 0f)
    }

    private fun meanRGBFromBitmap(source: Bitmap): Triple<Float, Float, Float> {
        val thumb = Bitmap.createScaledBitmap(source, 32, 32, false)
        val pixels = IntArray(32 * 32)
        thumb.getPixels(pixels, 0, 32, 0, 0, 32, 32)
        if (thumb != source) thumb.recycle()
        var sR = 0L; var sG = 0L; var sB = 0L
        for (px in pixels) {
            sR += (px shr 16) and 0xFF; sG += (px shr 8) and 0xFF; sB += px and 0xFF
        }
        val t = pixels.size.toFloat()
        return Triple(sR / t, sG / t, sB / t)
    }
}
