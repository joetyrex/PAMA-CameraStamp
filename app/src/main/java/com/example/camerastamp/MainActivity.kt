package com.example.camerastamp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ScaleGestureDetector
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.Camera
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import com.example.camerastamp.databinding.ActivityMainBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private enum class CaptureMode { PHOTO, VIDEO }

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var locationHelper: LocationHelper

    private var captureMode = CaptureMode.PHOTO
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var recordingStartWallTimeMillis: Long = 0L

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashEnabled = false
    private val orientationListener by lazy {
    object : OrientationEventListener(this) {
        override fun onOrientationChanged(orientation: Int) {
            if (orientation == ORIENTATION_UNKNOWN) return

            val rotation = when (orientation) {
                in 45..134 -> Surface.ROTATION_270
                in 135..224 -> Surface.ROTATION_180
                in 225..314 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }

            imageCapture?.targetRotation = rotation

if (activeRecording == null) {
    videoCapture?.targetRotation = rotation
}

// Rotasi stamp preview mengikuti posisi HP
val stampRotation = when (rotation) {
    Surface.ROTATION_90 -> 90f
    Surface.ROTATION_270 -> -90f
    Surface.ROTATION_180 -> 180f
    else -> 0f
}

binding.stampOverlay.post {
    val stamp = binding.stampOverlay

    stamp.pivotX = stamp.width / 2f
    stamp.pivotY = stamp.height / 2f

    stamp.rotation = stampRotation

    if (stampRotation == 90f || stampRotation == -90f) {
        val availableWidth = binding.viewFinder.width.toFloat()
        val availableHeight = binding.viewFinder.height.toFloat()

        val rotatedWidth = stamp.height.toFloat()
        val rotatedHeight = stamp.width.toFloat()

        stamp.translationX =
            if (stampRotation == 90f)
                -(availableWidth - rotatedWidth) / 2f
            else
                (availableWidth - rotatedWidth) / 2f

        stamp.translationY =
            -(availableHeight - rotatedHeight) / 4f
    } else {
        stamp.translationX = 0f
        stamp.translationY = 0f
    }
}

        }
    }
}

    private var lastPhotoUri: Uri? = null
    private var lastMediaMime: String = "image/jpeg"

    private val clockHandler = Handler(Looper.getMainLooper())
    private val clockRunnable = object : Runnable {
        override fun run() {
            private fun updateStampBitmapPreview() {
    val width = binding.viewFinder.width
    val height = binding.viewFinder.height

    if (width <= 0 || height <= 0) return

    val now = Date()
    val locale = Locale("id", "ID")

    val logo = BitmapFactory.decodeResource(resources, R.drawable.logo)

    val data = StampRenderer.StampData(
        companyName = getString(R.string.company_default),
        timeText = SimpleDateFormat("HH.mm", locale).format(now),
        dateText = SimpleDateFormat("dd MMM yyyy", locale)
            .format(now).uppercase(locale),
        dayText = SimpleDateFormat("EEEE", locale)
            .format(now).uppercase(locale),
        locationText = locationHelper.lastAddressText
            .ifBlank { "Lokasi tidak tersedia" },
        logo = logo
    )

    val bitmap = StampRenderer.renderOverlayBitmap(
        width,
        height,
        data
    )

    binding.stampBitmapPreview.setImageBitmap(bitmap)
}
            updateTimeUi()
            clockHandler.postDelayed(this, 1000)
        }
    }

    private val recordingTimerHandler = Handler(Looper.getMainLooper())
    private val recordingTimerRunnable = object : Runnable {
        override fun run() {
            val elapsedSec = (System.currentTimeMillis() - recordingStartWallTimeMillis) / 1000
            binding.tvRecordingTime.text = String.format(Locale.US, "%02d:%02d", elapsedSec / 60, elapsedSec % 60)
            recordingTimerHandler.postDelayed(this, 1000)
        }
    }

    private val requestPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val cameraGranted = grants[Manifest.permission.CAMERA] == true
            val locationGranted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (cameraGranted) {
                startCamera()
            } else {
                Toast.makeText(this, R.string.permission_rationale, Toast.LENGTH_LONG).show()
            }
            if (locationGranted) {
                locationHelper.start { text, _ -> runOnUiThread { binding.tvLocation.text = text } }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.navigationBarColor = android.graphics.Color.BLACK

@Suppress("DEPRECATION")
window.decorView.systemUiVisibility =
    window.decorView.systemUiVisibility and
    View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()

if (android.os.Build.VERSION.SDK_INT >= 29) {
    window.isNavigationBarContrastEnforced = false
}
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val scaleDetector = ScaleGestureDetector(
    this,
    object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val currentCamera = camera ?: return false
            val zoomState = currentCamera.cameraInfo.zoomState.value ?: return false

            val newZoom = (
                zoomState.zoomRatio * detector.scaleFactor
            ).coerceIn(
                zoomState.minZoomRatio,
                zoomState.maxZoomRatio
            )

            currentCamera.cameraControl.setZoomRatio(newZoom)
            return true
        }
    }
)

binding.viewFinder.setOnTouchListener { _, event ->
    scaleDetector.onTouchEvent(event)
    true
}

        cameraExecutor = Executors.newSingleThreadExecutor()
        locationHelper = LocationHelper(this)

        binding.tvCompany.text = getString(R.string.company_default)

        binding.btnCapture.setOnClickListener {
            when (captureMode) {
                CaptureMode.PHOTO -> takePhoto()
                CaptureMode.VIDEO -> if (activeRecording == null) startRecording() else stopRecording()
            }
        }
        binding.btnSwitchCamera.setOnClickListener { switchCamera() }
        binding.btnFlash.setOnClickListener { toggleFlash() }
        binding.ivLastPhoto.setOnClickListener { openPreview() }
        binding.tvModePhoto.setOnClickListener { setCaptureMode(CaptureMode.PHOTO) }
        binding.tvModeVideo.setOnClickListener { setCaptureMode(CaptureMode.VIDEO) }

        loadInitialThumbnail()

        requestNeededPermissions()
    }

    private fun setCaptureMode(mode: CaptureMode) {
        if (activeRecording != null) return // don't switch mid-recording
        if (captureMode == mode) return
        captureMode = mode

        val yellow = ContextCompat.getColor(this, R.color.brand_yellow)
        val white = ContextCompat.getColor(this, R.color.stamp_white)
        binding.tvModePhoto.setTextColor(if (mode == CaptureMode.PHOTO) yellow else white)
        binding.tvModePhoto.alpha = if (mode == CaptureMode.PHOTO) 1f else 0.6f
        binding.tvModeVideo.setTextColor(if (mode == CaptureMode.VIDEO) yellow else white)
        binding.tvModeVideo.alpha = if (mode == CaptureMode.VIDEO) 1f else 0.6f

        bindCameraUseCases()
    }

    private fun loadInitialThumbnail() {
        Thread {
            val latest = MediaStoreUtils.queryLatestPhoto(this)
            if (latest != null) {
                lastPhotoUri = latest.uri
                lastMediaMime = "image/jpeg"
                val thumb = try {
                    contentResolver.openInputStream(latest.uri)?.use { BitmapFactory.decodeStream(it) }
                } catch (e: Exception) {
                    null
                }
                if (thumb != null) {
                    runOnUiThread { binding.ivLastPhoto.setImageBitmap(thumb) }
                }
            }
        }.start()
    }

    private fun openPreview() {
        val uri = lastPhotoUri ?: return
        val intent = Intent(this, PreviewActivity::class.java).apply {
            putExtra(PreviewActivity.EXTRA_URI, uri.toString())
            putExtra(PreviewActivity.EXTRA_MIME, lastMediaMime)
        }
        startActivity(intent)
    }

    private fun requestNeededPermissions() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (needed.isEmpty()) {
            startCamera()
            locationHelper.start { text, _ -> runOnUiThread { binding.tvLocation.text = text } }
        } else {
            requestPermissionsLauncher.launch(needed.toTypedArray())
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            cameraProvider = providerFuture.get()
            bindCameraUseCases()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return

        val currentRotation = binding.viewFinder.display?.rotation
    ?: android.view.Surface.ROTATION_0

val preview = Preview.Builder()
    .setTargetRotation(currentRotation)
    .build().also {
        it.setSurfaceProvider(binding.viewFinder.surfaceProvider)
    }

        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

        try {
            provider.unbindAll()
            when (captureMode) {
                CaptureMode.PHOTO -> {
                    imageCapture = ImageCapture.Builder()
                        .setTargetRotation(currentRotation)
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setFlashMode(if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                        .build()
                    camera = provider.bindToLifecycle(
    this, selector, preview, imageCapture
)
                }
                CaptureMode.VIDEO -> {
                    val recorder = Recorder.Builder()
                        .setQualitySelector(
                            QualitySelector.from(
                                Quality.FHD,
                                FallbackStrategy.higherQualityOrLowerThan(Quality.SD)
                            )
                        )
                        .build()
                    videoCapture = VideoCapture.withOutput(recorder)
                    videoCapture?.targetRotation = currentRotation
                    camera = provider.bindToLifecycle(
    this, selector, preview, videoCapture
)
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "Camera bind failed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun switchCamera() {
        if (activeRecording != null) return
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        bindCameraUseCases()
    }

    private fun toggleFlash() {
        flashEnabled = !flashEnabled
        imageCapture?.flashMode = if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        Toast.makeText(this, if (flashEnabled) "Flash ON" else "Flash OFF", Toast.LENGTH_SHORT).show()
    }

    private fun updateTimeUi() {
        val now = Date()
        val timeFmt = SimpleDateFormat("HH.mm", Locale("id", "ID"))
        val dateFmt = SimpleDateFormat("dd MMM yyyy", Locale("id", "ID"))
        val dayFmt = SimpleDateFormat("EEEE", Locale("id", "ID"))

        binding.tvTime.text = timeFmt.format(now)
        binding.tvDate.text = dateFmt.format(now).uppercase(Locale("id", "ID"))
        binding.tvDay.text = dayFmt.format(now).uppercase(Locale("id", "ID"))
        updateStampBitmapPreview()
    }

    // ---------------------------------------------------------------------
    // Photo capture
    // ---------------------------------------------------------------------

    private fun takePhoto() {
        val capture = imageCapture ?: return

        capture.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bitmap = imageProxyToBitmap(image)
                image.close()
                if (bitmap == null) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, R.string.failed_toast, Toast.LENGTH_SHORT).show()
                    }
                    return
                }

                val now = Date()
                val timeFmt = SimpleDateFormat("HH.mm", Locale("in", "ID"))
                val dateFmt = SimpleDateFormat("dd MMMM", Locale("in", "ID"))
                val dayFmt = SimpleDateFormat("EEEE", Locale("in", "ID"))

                val logoBitmap = try {
                    BitmapFactory.decodeResource(resources, R.drawable.logo)
                } catch (e: Exception) {
                    null
                }

                val stampData = StampRenderer.StampData(
                    companyName = getString(R.string.company_default),
                    timeText = timeFmt.format(now),
                    dateText = dateFmt.format(now).uppercase(Locale("in", "ID")),
                    dayText = dayFmt.format(now).uppercase(Locale("in", "ID")),
                    locationText = locationHelper.lastAddressText.ifBlank { "Lokasi tidak tersedia" },
                    logo = logoBitmap
                )

                val stamped = StampRenderer.applyStamp(bitmap, stampData)
                val fileName = "IMG_${System.currentTimeMillis()}.jpg"
                val saved = MediaStoreUtils.saveJpeg(this@MainActivity, stamped, fileName)

                val thumbBitmap = Bitmap.createScaledBitmap(stamped, 200, 200 * stamped.height / stamped.width, true)

                runOnUiThread {
                    if (saved != null) {
                        lastPhotoUri = saved.uri
                        lastMediaMime = "image/jpeg"
                        binding.ivLastPhoto.setImageBitmap(thumbBitmap)
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.saved_toast, saved.displayName),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(this@MainActivity, R.string.failed_toast, Toast.LENGTH_SHORT).show()
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, exception.message, Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
        return try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val rotation = image.imageInfo.rotationDegrees
            if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            } else {
                bitmap
            }
        } catch (e: Exception) {
            null
        }
    }

    // ---------------------------------------------------------------------
    // Video capture
    // ---------------------------------------------------------------------

    @android.annotation.SuppressLint("MissingPermission")
    private fun startRecording() {
        val capture = videoCapture ?: return

        val file = File(cacheDir, "raw_${System.currentTimeMillis()}.mp4")
        recordingStartWallTimeMillis = System.currentTimeMillis()

        val outputOptions = FileOutputOptions.Builder(file).build()
        val hasAudioPermission =
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        var pending = capture.output.prepareRecording(this, outputOptions)
        if (hasAudioPermission) pending = pending.withAudioEnabled()

        activeRecording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            if (event is VideoRecordEvent.Finalize) {
                onRecordingFinalized(event, file)
            }
        }

        binding.recordingIndicator.visibility = View.VISIBLE
        binding.tvRecordingTime.text = "00:00"
        recordingTimerHandler.post(recordingTimerRunnable)
        binding.tvModePhoto.isEnabled = false
        binding.tvModeVideo.isEnabled = false
    }

    private fun stopRecording() {
        activeRecording?.stop()
        activeRecording = null
        recordingTimerHandler.removeCallbacks(recordingTimerRunnable)
        binding.recordingIndicator.visibility = View.GONE
        binding.tvModePhoto.isEnabled = true
        binding.tvModeVideo.isEnabled = true
    }

    private fun onRecordingFinalized(event: VideoRecordEvent.Finalize, file: File) {
        if (event.hasError()) {
            Toast.makeText(this, "Rekam gagal (kode ${event.error})", Toast.LENGTH_SHORT).show()
            file.delete()
            return
        }
        processRecordedVideo(file)
    }

    private fun processRecordedVideo(rawFile: File) {
        binding.processingOverlay.visibility = View.VISIBLE
        binding.tvProcessingStatus.text = getString(R.string.processing_video)

        val startWallTime = recordingStartWallTimeMillis
        val locationSnapshot = locationHelper.lastAddressText.ifBlank { "Lokasi tidak tersedia" }
        val logoBitmap = try {
            BitmapFactory.decodeResource(resources, R.drawable.logo)
        } catch (e: Exception) {
            null
        }

        Thread {
            val result = VideoOverlayProcessor.process(
                context = this,
                rawVideoFile = rawFile,
                recordingStartWallTimeMillis = startWallTime,
                companyName = getString(R.string.company_default),
                locationText = locationSnapshot,
                logo = logoBitmap,
                onProgress = { status -> runOnUiThread { binding.tvProcessingStatus.text = status } }
            )

            runOnUiThread { binding.processingOverlay.visibility = View.GONE }

            if (result.outputFile != null) {
                val outFileName = "VID_${System.currentTimeMillis()}.mp4"
                val saved = MediaStoreUtils.saveMp4(this, result.outputFile, outFileName)
                result.outputFile.parentFile?.let { VideoOverlayProcessor.cleanup(it, null) }
                rawFile.delete()

                runOnUiThread {
                    if (saved != null) {
                        lastPhotoUri = saved.uri
                        lastMediaMime = "video/mp4"
                        updateThumbnailFromVideo(saved.uri)
                        Toast.makeText(
                            this,
                            getString(R.string.video_saved_toast, saved.displayName),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(this, R.string.video_failed_toast, Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                rawFile.delete()
                runOnUiThread {
                    Toast.makeText(this, R.string.video_failed_toast, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun updateThumbnailFromVideo(uri: Uri) {
        Thread {
            val retriever = MediaMetadataRetriever()
            val frame = try {
                retriever.setDataSource(this, uri)
                retriever.frameAtTime
            } catch (e: Exception) {
                null
            } finally {
                retriever.release()
            }
            if (frame != null) {
                val scaled = Bitmap.createScaledBitmap(frame, 200, 200 * frame.height / frame.width, true)
                runOnUiThread { binding.ivLastPhoto.setImageBitmap(scaled) }
            }
        }.start()
    }

    override fun onResume() {
    super.onResume()
    clockHandler.post(clockRunnable)

    if (orientationListener.canDetectOrientation()) {
        orientationListener.enable()
    }
}

    override fun onPause() {
    super.onPause()
    clockHandler.removeCallbacks(clockRunnable)
    orientationListener.disable()
}

    override fun onDestroy() {
        super.onDestroy()
        locationHelper.stop()
        cameraExecutor.shutdown()
    }
}
