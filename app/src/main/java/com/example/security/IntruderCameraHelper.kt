package com.example.security

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.Display
import android.view.Surface
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reliable owner-authorized front-camera capture using Android Camera2 API.
 * - Picks a sensor-supported JPEG resolution and proper orientation.
 * - Runs a brief auto-exposure warmup (multi-frame) so images aren't black.
 * - Saves JPEG BOTH to app-private storage (for Security Logs) AND to the
 *   public Gallery album "Pictures/VxxLock" via MediaStore (API 29+ zero-permission)
 *   or MediaScannerConnection (API 24–28).
 *
 * Requires explicit CAMERA permission granted by the device owner; Android 12+
 * always displays the OS green camera indicator dot while active.
 */
object IntruderCameraHelper {

    data class CaptureResult(
        val privateFile: File?,
        val savedToGallery: Boolean,
        val error: String? = null
    )

    private val isCapturing = AtomicBoolean(false)

    fun hasCameraPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun captureFrontPhotoAsync(context: Context, onComplete: (CaptureResult) -> Unit) {
        val appCtx = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())

        if (!hasCameraPermission(appCtx)) {
            mainHandler.post { onComplete(CaptureResult(null, false, "Camera permission not granted")) }
            return
        }
        if (!isCapturing.compareAndSet(false, true)) {
            mainHandler.post { onComplete(CaptureResult(null, false, "Camera already busy")) }
            return
        }

        val cameraManager = appCtx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (cameraManager == null) {
            isCapturing.set(false)
            mainHandler.post { onComplete(CaptureResult(null, false, "Camera service unavailable")) }
            return
        }

        val cameraId = findFrontCameraId(cameraManager)
        if (cameraId == null) {
            isCapturing.set(false)
            mainHandler.post { onComplete(CaptureResult(null, false, "No camera found")) }
            return
        }

        val chars = try {
            cameraManager.getCameraCharacteristics(cameraId)
        } catch (e: Exception) {
            isCapturing.set(false)
            mainHandler.post { onComplete(CaptureResult(null, false, e.message ?: "Camera error")) }
            return
        }

        val targetSize = chooseBestJpegSize(chars)
        val jpegOrientation = computeJpegOrientation(appCtx, chars)

        val thread = HandlerThread("vxx_intruder_cam").apply { start() }
        val bgHandler = Handler(thread.looper)

        val finished = AtomicBoolean(false)
        var cameraDevice: CameraDevice? = null
        var session: CameraCaptureSession? = null
        val imageReader = ImageReader.newInstance(targetSize.width, targetSize.height, ImageFormat.JPEG, 4)

        var lastBytes: ByteArray? = null
        var frameCount = 0

        fun cleanup() {
            try { session?.stopRepeating() } catch (_: Exception) {}
            try { session?.close() } catch (_: Exception) {}
            try { cameraDevice?.close() } catch (_: Exception) {}
            try { imageReader.close() } catch (_: Exception) {}
            session = null
            cameraDevice = null
        }

        fun finishWith(result: CaptureResult) {
            if (!finished.compareAndSet(false, true)) return
            bgHandler.removeCallbacksAndMessages(null)
            cleanup()
            isCapturing.set(false)
            mainHandler.post { onComplete(result) }
            try { thread.quitSafely() } catch (_: Exception) {}
        }

        fun persistBytesAndFinish(bytes: ByteArray) {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val fileName = "VxxLock_$stamp.jpg"

            val privateFile: File? = try {
                val dir = File(appCtx.filesDir, "intruders")
                if (!dir.exists()) dir.mkdirs()
                val out = File(dir, fileName)
                FileOutputStream(out).use { it.write(bytes) }
                pruneOldPhotos(dir, 25)
                out
            } catch (_: Exception) {
                null
            }

            val savedGallery = saveToGallery(appCtx, bytes, fileName)
            finishWith(
                CaptureResult(
                    privateFile = privateFile,
                    savedToGallery = savedGallery,
                    error = if (privateFile == null && !savedGallery) "Failed to write photo" else null
                )
            )
        }

        // Timeout fallback: if we already received at least 1 warmup frame, save it!
        bgHandler.postDelayed({
            val fallback = lastBytes
            if (fallback != null && fallback.isNotEmpty()) {
                persistBytesAndFinish(fallback)
            } else {
                finishWith(CaptureResult(null, false, "Camera capture timed out"))
            }
        }, 7000L)

        imageReader.setOnImageAvailableListener({ reader ->
            if (finished.get()) return@setOnImageAvailableListener
            val image = try {
                reader.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener

            val bytes: ByteArray? = try {
                val buffer = image.planes[0].buffer
                ByteArray(buffer.remaining()).also { buffer.get(it) }
            } catch (_: Exception) {
                null
            } finally {
                try { image.close() } catch (_: Exception) {}
            }

            if (bytes != null && bytes.isNotEmpty()) {
                lastBytes = bytes
                frameCount++
                // Warm up AE for 2 frames before keeping the final frame so photo isn't dark/black
                if (frameCount >= 3) {
                    persistBytesAndFinish(bytes)
                }
            }
        }, bgHandler)

        val sessionStateCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(captureSession: CameraCaptureSession) {
                session = captureSession
                if (finished.get()) {
                    cleanup()
                    return
                }
                val dev = cameraDevice ?: return
                try {
                    val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                        addTarget(imageReader.surface)
                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                        set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
                        set(CaptureRequest.JPEG_QUALITY, 85.toByte())
                    }.build()

                    // Capture a short burst of 3 frames so AE settles cleanly before saving frame #3
                    captureSession.captureBurst(listOf(req, req, req), null, bgHandler)
                } catch (e: Exception) {
                    finishWith(CaptureResult(null, false, e.message ?: "Capture failed"))
                }
            }

            override fun onConfigureFailed(captureSession: CameraCaptureSession) {
                finishWith(CaptureResult(null, false, "Camera session configuration failed"))
            }
        }

        try {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    if (finished.get()) {
                        cleanup()
                        return
                    }
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            val config = SessionConfiguration(
                                SessionConfiguration.SESSION_REGULAR,
                                listOf(OutputConfiguration(imageReader.surface)),
                                { runnable -> bgHandler.post(runnable) },
                                sessionStateCallback
                            )
                            camera.createCaptureSession(config)
                        } else {
                            @Suppress("DEPRECATION")
                            camera.createCaptureSession(
                                listOf(imageReader.surface),
                                sessionStateCallback,
                                bgHandler
                            )
                        }
                    } catch (e: Exception) {
                        finishWith(CaptureResult(null, false, e.message ?: "Session error"))
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    finishWith(CaptureResult(null, false, "Camera disconnected"))
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    finishWith(CaptureResult(null, false, "Camera error ($error)"))
                }
            }, bgHandler)
        } catch (e: Exception) {
            finishWith(CaptureResult(null, false, e.message ?: "Could not open camera"))
        }
    }

    private fun saveToGallery(context: Context, bytes: ByteArray, fileName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/VxxLock")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                try {
                    val out = resolver.openOutputStream(uri)
                    if (out == null) {
                        resolver.delete(uri, null, null)
                        return false
                    }
                    out.use { stream -> stream.write(bytes) }
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    true
                } catch (_: Exception) {
                    try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                    false
                }
            } else {
                val hasLegacyPerm = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasLegacyPerm) return false
                @Suppress("DEPRECATION")
                val picsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                val albumDir = File(picsDir, "VxxLock")
                if (!albumDir.exists() && !albumDir.mkdirs()) return false
                val galleryFile = File(albumDir, fileName)
                FileOutputStream(galleryFile).use { it.write(bytes) }
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(galleryFile.absolutePath),
                    arrayOf("image/jpeg"),
                    null
                )
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun findFrontCameraId(manager: CameraManager): String? {
        return try {
            val ids = manager.cameraIdList
            for (id in ids) {
                val chars = manager.getCameraCharacteristics(id)
                if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT) {
                    return id
                }
            }
            ids.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    private fun chooseBestJpegSize(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.JPEG)
        if (sizes.isNullOrEmpty()) return Size(640, 480)
        // Prefer crisp compact resolution around 720p/1080p max so capture stays fast
        val preferred = sizes
            .filter { it.width in 480..1600 && it.height in 480..1600 }
            .minByOrNull { kotlin.math.abs(it.width * it.height - 1280 * 720) }
        return preferred ?: sizes.minByOrNull { it.width * it.height } ?: Size(640, 480)
    }

    private fun computeJpegOrientation(context: Context, chars: CameraCharacteristics): Int {
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val facing = chars.get(CameraCharacteristics.LENS_FACING)
        val dm = context.getSystemService(DisplayManager::class.java)
        val rotation = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val deviceDegrees = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
            (sensorOrientation + deviceDegrees) % 360
        } else {
            (sensorOrientation - deviceDegrees + 360) % 360
        }
    }

    private fun pruneOldPhotos(dir: File, maxKeep: Int) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        if (files.size > maxKeep) {
            files.drop(maxKeep).forEach { try { it.delete() } catch (_: Exception) {} }
        }
    }

    fun clearAllPhotos(context: Context) {
        val dir = File(context.applicationContext.filesDir, "intruders")
        dir.listFiles()?.forEach { try { it.delete() } catch (_: Exception) {} }
    }
}
