package com.example.camerastamp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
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
import androidx.camera.view.PreviewView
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
    private var recordingStartWallTimeMillis = 0L

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashEnabled = false

    private var lastPhotoUri: Uri? = null
    private var lastMediaMime = "image/jpeg"

    private var currentDeviceRotation = Surface.ROTATION_0
    @Volatile
private var currentMapBitmap: Bitmap? = null

private var lastMapLatitude: Double? = null
private var lastMapLongitude: Double? = null
private var mapLoading = false
    private var previewOverlayRotation = Surface.ROTATION_0

    private val locale = Locale("id", "ID")

    private val clockHandler = Handler(Looper.getMainLooper())

    private val clockRunnable = object : Runnable {
        override fun run() {
            updateTimeUi()
            clockHandler.postDelayed(this, 1000)
        }
    }

    private val recordingTimerHandler = Handler(Looper.getMainLooper())

    private val recordingTimerRunnable = object : Runnable {
        override fun run() {
            val elapsedSec =
                (System.currentTimeMillis() - recordingStartWallTimeMillis) / 1000

            binding.tvRecordingTime.text = String.format(
                Locale.US,
                "%02d:%02d",
                elapsedSec / 60,
                elapsedSec % 60
            )

            recordingTimerHandler.postDelayed(this, 1000)
        }
    }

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

                if (currentDeviceRotation == rotation) return

                currentDeviceRotation = rotation
                previewOverlayRotation = rotation

                val uiRotation = when (rotation) {
                    Surface.ROTATION_90 -> 90f
                    Surface.ROTATION_270 -> -90f
                    Surface.ROTATION_180 -> 180f
                    else -> 0f
                }

                binding.btnFlash.rotation = uiRotation
                binding.btnSwitchCamera.rotation = uiRotation
                binding.ivLastPhoto.rotation = uiRotation

                imageCapture?.targetRotation = rotation

                if (activeRecording == null) {
                    videoCapture?.targetRotation = rotation
                }

                updateStampBitmapPreview()
            }
        }
    }

    private val requestPermissionsLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { grants ->

            val cameraGranted =
                grants[Manifest.permission.CAMERA] == true

            val locationGranted =
                grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true

            if (cameraGranted) {
                startCamera()
            } else {
                Toast.makeText(
                    this,
                    R.string.permission_rationale,
                    Toast.LENGTH_LONG
                ).show()
            }

            if (locationGranted) {
                locationHelper.start { text, _ ->
                    runOnUiThread {
                        binding.tvLocation.text = text
                        updateStampBitmapPreview()
                    }
                }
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

        cameraExecutor = Executors.newSingleThreadExecutor()
        locationHelper = LocationHelper(this)

        binding.tvCompany.text =
            getString(R.string.company_default)

        binding.viewFinder.scaleType =
            PreviewView.ScaleType.FIT_CENTER

        setupZoom()
        setupButtons()
        loadInitialThumbnail()
        requestNeededPermissions()

        binding.stampBitmapPreview.post {
            updateStampBitmapPreview()
        }
    }

    private fun setupZoom() {
        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {

                override fun onScale(
                    detector: ScaleGestureDetector
                ): Boolean {

                    val currentCamera = camera ?: return false

                    val zoomState =
                        currentCamera.cameraInfo.zoomState.value
                            ?: return false

                    val newZoom =
                        (zoomState.zoomRatio * detector.scaleFactor)
                            .coerceIn(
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
    }

    private fun setupButtons() {
        binding.btnCapture.setOnClickListener {
            when (captureMode) {
                CaptureMode.PHOTO -> takePhoto()

                CaptureMode.VIDEO -> {
                    if (activeRecording == null) {
                        startRecording()
                    } else {
                        stopRecording()
                    }
                }
            }
        }

        binding.btnSwitchCamera.setOnClickListener {
            switchCamera()
        }

        binding.btnFlash.setOnClickListener {
            toggleFlash()
        }

        binding.ivLastPhoto.setOnClickListener {
            openPreview()
        }

        binding.tvModePhoto.setOnClickListener {
            setCaptureMode(CaptureMode.PHOTO)
        }

        binding.tvModeVideo.setOnClickListener {
            setCaptureMode(CaptureMode.VIDEO)
        }
    }

    private fun setCaptureMode(mode: CaptureMode) {
        if (activeRecording != null) return
        if (captureMode == mode) return

        captureMode = mode

        val yellow =
            ContextCompat.getColor(this, R.color.brand_yellow)

        val white =
            ContextCompat.getColor(this, R.color.stamp_white)

        binding.tvModePhoto.setTextColor(
            if (mode == CaptureMode.PHOTO) yellow else white
        )

        binding.tvModePhoto.alpha =
            if (mode == CaptureMode.PHOTO) 1f else 0.6f

        binding.tvModeVideo.setTextColor(
            if (mode == CaptureMode.VIDEO) yellow else white
        )

        binding.tvModeVideo.alpha =
            if (mode == CaptureMode.VIDEO) 1f else 0.6f

        bindCameraUseCases()

        binding.stampBitmapPreview.post {
            updateStampBitmapPreview()
        }
    }

    private fun loadInitialThumbnail() {
        Thread {
            val latest = MediaStoreUtils.queryLatestPhoto(this)

            if (latest != null) {
                lastPhotoUri = latest.uri
                lastMediaMime = "image/jpeg"

                val thumb = try {
                    contentResolver.openInputStream(latest.uri)?.use {
                        BitmapFactory.decodeStream(it)
                    }
                } catch (e: Exception) {
                    null
                }

                if (thumb != null) {
                    runOnUiThread {
                        binding.ivLastPhoto.setImageBitmap(thumb)
                    }
                }
            }
        }.start()
    }

    private fun openPreview() {
        val uri = lastPhotoUri ?: return

        val intent = Intent(
            this,
            PreviewActivity::class.java
        ).apply {
            putExtra(PreviewActivity.EXTRA_URI, uri.toString())
            putExtra(PreviewActivity.EXTRA_MIME, lastMediaMime)
        }

        startActivity(intent)
    }

    private fun requestNeededPermissions() {
        val needed = mutableListOf<String>()

        if (
            checkSelfPermission(Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.CAMERA)
        }

        if (
            checkSelfPermission(
                Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }

        if (
            checkSelfPermission(
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }

        if (needed.isEmpty()) {
            startCamera()

            locationHelper.start { text, _ ->
                runOnUiThread {
                    binding.tvLocation.text = text
                    updateStampBitmapPreview()
                }
            }
        } else {
            requestPermissionsLauncher.launch(
                needed.toTypedArray()
            )
        }
    }

    private fun startCamera() {
        val providerFuture =
            ProcessCameraProvider.getInstance(this)

        providerFuture.addListener({
            cameraProvider = providerFuture.get()
            bindCameraUseCases()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return

        binding.viewFinder.scaleType =
            PreviewView.ScaleType.FIT_CENTER

        val previewBuilder = Preview.Builder()
            .setTargetRotation(currentDeviceRotation)

        // Foto menggunakan rasio 4:3.
        // Video menggunakan rasio 16:9.
        when (captureMode) {
            CaptureMode.PHOTO -> {
                previewBuilder.setTargetAspectRatio(
                    AspectRatio.RATIO_4_3
                )
            }

            CaptureMode.VIDEO -> {
                previewBuilder.setTargetAspectRatio(
                    AspectRatio.RATIO_16_9
                )
            }
        }

        val preview = previewBuilder.build().also {
            it.setSurfaceProvider(
                binding.viewFinder.surfaceProvider
            )
        }

        val selector = CameraSelector.Builder()
            .requireLensFacing(lensFacing)
            .build()

        try {
            provider.unbindAll()

            when (captureMode) {
                CaptureMode.PHOTO -> {
                    imageCapture = ImageCapture.Builder()
                        .setTargetRotation(currentDeviceRotation)
                        .setTargetAspectRatio(
                            AspectRatio.RATIO_4_3
                        )
                        .setCaptureMode(
                            ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                        )
                        .setFlashMode(
                            if (flashEnabled)
                                ImageCapture.FLASH_MODE_ON
                            else
                                ImageCapture.FLASH_MODE_OFF
                        )
                        .build()

                    videoCapture = null

                    camera = provider.bindToLifecycle(
                        this,
                        selector,
                        preview,
                        imageCapture
                    )
                }

                CaptureMode.VIDEO -> {
                    val recorder = Recorder.Builder()
                        .setQualitySelector(
                            QualitySelector.from(
                                Quality.FHD,
                                FallbackStrategy.higherQualityOrLowerThan(
                                    Quality.SD
                                )
                            )
                        )
                        .build()

                    videoCapture = VideoCapture.withOutput(recorder)
                    videoCapture?.targetRotation =
                        currentDeviceRotation

                    imageCapture = null

                    camera = provider.bindToLifecycle(
                        this,
                        selector,
                        preview,
                        videoCapture
                    )
                }
            }

            binding.stampBitmapPreview.post {
                updateStampBitmapPreview()
            }

        } catch (e: Exception) {
            Toast.makeText(
                this,
                e.message ?: "Camera bind failed",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun switchCamera() {
        if (activeRecording != null) return

        lensFacing =
            if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }

        bindCameraUseCases()
    }

    private fun toggleFlash() {
        flashEnabled = !flashEnabled

        imageCapture?.flashMode =
            if (flashEnabled)
                ImageCapture.FLASH_MODE_ON
            else
                ImageCapture.FLASH_MODE_OFF

        Toast.makeText(
            this,
            if (flashEnabled) "Flash ON" else "Flash OFF",
            Toast.LENGTH_SHORT
        ).show()
    }
private fun updateGpsMap() {
    val location = locationHelper.lastLocation ?: return

    if (mapLoading) return

    val latitude = location.latitude
    val longitude = location.longitude

    val previousLat = lastMapLatitude
    val previousLon = lastMapLongitude

    if (previousLat != null && previousLon != null) {
        val distance = FloatArray(1)

        android.location.Location.distanceBetween(
            previousLat,
            previousLon,
            latitude,
            longitude,
            distance
        )

        if (distance[0] < 50f) return
    }

    mapLoading = true

    MapSnapshotHelper.createSnapshot(
        context = this,
        latitude = latitude,
        longitude = longitude,
        sizePx = 512
    ) { bitmap ->

        runOnUiThread {
            mapLoading = false

            if (bitmap != null) {
                currentMapBitmap = bitmap
                lastMapLatitude = latitude
                lastMapLongitude = longitude
                updateStampBitmapPreview()
            }
        }
    }
}

    
    private fun updateTimeUi() {
        val now = Date()

        binding.tvTime.text =
            SimpleDateFormat("HH.mm", locale).format(now)

        binding.tvDate.text =
            SimpleDateFormat("dd MMM yyyy", locale)
                .format(now).uppercase(locale)

        binding.tvDay.text =
            SimpleDateFormat("EEEE", locale)
                .format(now).uppercase(locale)

        updateGpsMap()
updateStampBitmapPreview()
    }

    /**
     * Menggambar stamp berdasarkan area gambar FIT_CENTER.
     *
     * Foto  : 3:4 pada layar portrait.
     * Video : 9:16 pada layar portrait.
     *
     * Saat HP landscape, bitmap stamp dibuat dalam
     * koordinat landscape lalu diputar ke layar portrait.
     */
    private fun updateStampBitmapPreview() {
    val viewW = binding.stampBitmapPreview.width
    val viewH = binding.stampBitmapPreview.height

    if (viewW <= 0 || viewH <= 0) return

    val imageAspect = when (captureMode) {
        CaptureMode.PHOTO -> 3f / 4f
        CaptureMode.VIDEO -> 9f / 16f
    }

    val imageW: Float
    val imageH: Float

    if (viewW.toFloat() / viewH.toFloat() > imageAspect) {
        imageH = viewH.toFloat()
        imageW = imageH * imageAspect
    } else {
        imageW = viewW.toFloat()
        imageH = imageW / imageAspect
    }

    val imageLeft = (viewW - imageW) / 2f
    val imageTop = (viewH - imageH) / 2f

    val landscape =
        currentDeviceRotation == Surface.ROTATION_90 ||
        currentDeviceRotation == Surface.ROTATION_270

    val canvasW = if (landscape) imageH.toInt() else imageW.toInt()
    val canvasH = if (landscape) imageW.toInt() else imageH.toInt()

    if (canvasW <= 0 || canvasH <= 0) return

    val now = Date()

    val logo = try {
        BitmapFactory.decodeResource(resources, R.drawable.logo)
    } catch (e: Exception) {
        null
    }

    val data = StampRenderer.StampData(
        companyName = getString(R.string.company_default),
        timeText = SimpleDateFormat("HH.mm", locale).format(now),
        dateText = SimpleDateFormat("dd MMM yyyy", locale)
            .format(now).uppercase(locale),
        dayText = SimpleDateFormat("EEEE", locale)
            .format(now).uppercase(locale),
        locationText = locationHelper.lastAddressText
            .ifBlank { "Lokasi tidak tersedia" },
        logo = logo,
        mapBitmap = currentMapBitmap
    )

    val overlay = StampRenderer.renderOverlayBitmap(
        canvasW,
        canvasH,
        data
    )

    val result = Bitmap.createBitmap(
        viewW,
        viewH,
        Bitmap.Config.ARGB_8888
    )

    val canvas = Canvas(result)

    // Rotasi khusus preview, tidak mengubah video/foto.
    val angle = when (currentDeviceRotation) {
        Surface.ROTATION_90 -> 90f
        Surface.ROTATION_270 -> -90f
        Surface.ROTATION_180 -> 180f
        else -> 0f
    }

    canvas.save()

    canvas.translate(
        imageLeft + imageW / 2f,
        imageTop + imageH / 2f
    )

    canvas.rotate(angle)

    val destination = RectF(
        -canvasW / 2f,
        -canvasH / 2f,
        canvasW / 2f,
        canvasH / 2f
    )

    canvas.drawBitmap(
        overlay,
        null,
        destination,
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    )

    canvas.restore()

    binding.stampBitmapPreview.setImageBitmap(result)

    overlay.recycle()
}

    private fun takePhoto() {
        val capture = imageCapture ?: return

        capture.takePicture(
            cameraExecutor,
            object : ImageCapture.OnImageCapturedCallback() {

                override fun onCaptureSuccess(image: ImageProxy) {
                    val bitmap = imageProxyToBitmap(image)
                    image.close()

                    if (bitmap == null) {
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                R.string.failed_toast,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        return
                    }

                    val now = Date()

                    val logoBitmap = try {
                        BitmapFactory.decodeResource(
                            resources,
                            R.drawable.logo
                        )
                    } catch (e: Exception) {
                        null
                    }

                    val stampData = StampRenderer.StampData(
                        companyName = getString(
                            R.string.company_default
                        ),
                        timeText = SimpleDateFormat(
                            "HH.mm",
                            locale
                        ).format(now),
                        dateText = SimpleDateFormat(
                            "dd MMM yyyy",
                            locale
                        ).format(now).uppercase(locale),
                        dayText = SimpleDateFormat(
                            "EEEE",
                            locale
                        ).format(now).uppercase(locale),
                        locationText =
                            locationHelper.lastAddressText.ifBlank {
                                "Lokasi tidak tersedia"
                            },
                        logo = logoBitmap,
                        mapBitmap = currentMapBitmap
                    )

                    val stamped =
                        StampRenderer.applyStamp(bitmap, stampData)

                    val fileName =
                        "IMG_${System.currentTimeMillis()}.jpg"

                    val saved = MediaStoreUtils.saveJpeg(
                        this@MainActivity,
                        stamped,
                        fileName
                    )

                    val thumbBitmap = Bitmap.createScaledBitmap(
                        stamped,
                        200,
                        200 * stamped.height / stamped.width,
                        true
                    )

                    runOnUiThread {
                        if (saved != null) {
                            lastPhotoUri = saved.uri
                            lastMediaMime = "image/jpeg"

                            binding.ivLastPhoto.setImageBitmap(
                                thumbBitmap
                            )

                            Toast.makeText(
                                this@MainActivity,
                                getString(
                                    R.string.saved_toast,
                                    saved.displayName
                                ),
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(
                                this@MainActivity,
                                R.string.failed_toast,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }

                override fun onError(
                    exception: ImageCaptureException
                ) {
                    runOnUiThread {
                        Toast.makeText(
                            this@MainActivity,
                            exception.message,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        )
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
        return try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())

            buffer.get(bytes)

            val bitmap = BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size
            ) ?: return null

            val rotation = image.imageInfo.rotationDegrees

            if (rotation != 0) {
                val matrix = Matrix().apply {
                    postRotate(rotation.toFloat())
                }

                Bitmap.createBitmap(
                    bitmap,
                    0,
                    0,
                    bitmap.width,
                    bitmap.height,
                    matrix,
                    true
                )
            } else {
                bitmap
            }
        } catch (e: Exception) {
            null
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun startRecording() {
        val capture = videoCapture ?: return

        val file = File(
            cacheDir,
            "raw_${System.currentTimeMillis()}.mp4"
        )

        recordingStartWallTimeMillis =
            System.currentTimeMillis()

        val outputOptions =
            FileOutputOptions.Builder(file).build()

        val hasAudioPermission =
            checkSelfPermission(
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

        var pending =
            capture.output.prepareRecording(
                this,
                outputOptions
            )

        if (hasAudioPermission) {
            pending = pending.withAudioEnabled()
        }

        activeRecording = pending.start(
            ContextCompat.getMainExecutor(this)
        ) { event ->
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

        recordingTimerHandler.removeCallbacks(
            recordingTimerRunnable
        )

        binding.recordingIndicator.visibility = View.GONE
        binding.tvModePhoto.isEnabled = true
        binding.tvModeVideo.isEnabled = true
    }

    private fun onRecordingFinalized(
        event: VideoRecordEvent.Finalize,
        file: File
    ) {
        if (event.hasError()) {
            Toast.makeText(
                this,
                "Rekam gagal (kode ${event.error})",
                Toast.LENGTH_SHORT
            ).show()

            file.delete()
            return
        }

        processRecordedVideo(file)
    }

    private fun processRecordedVideo(rawFile: File) {
        binding.processingOverlay.visibility = View.VISIBLE
        binding.tvProcessingStatus.text =
            getString(R.string.processing_video)

        val startWallTime = recordingStartWallTimeMillis

        val locationSnapshot =
            locationHelper.lastAddressText.ifBlank {
                "Lokasi tidak tersedia"
            }

        val logoBitmap = try {
            BitmapFactory.decodeResource(
                resources,
                R.drawable.logo
            )
        } catch (e: Exception) {
            null
        }

        Thread {
            val result = VideoOverlayProcessor.process(
                context = this,
                rawVideoFile = rawFile,
                recordingStartWallTimeMillis = startWallTime,
                companyName = getString(
                    R.string.company_default
                ),
                locationText = locationSnapshot,
                logo = logoBitmap,
                onProgress = { status ->
                    runOnUiThread {
                        binding.tvProcessingStatus.text = status
                    }
                }
            )

            if (result.outputFile != null) {
                val outFileName =
                    "VID_${System.currentTimeMillis()}.mp4"

                val saved = MediaStoreUtils.saveMp4(
                    this,
                    result.outputFile,
                    outFileName
                )

                result.outputFile.delete()
                rawFile.delete()

                runOnUiThread {
                    binding.processingOverlay.visibility = View.GONE

                    if (saved != null) {
                        lastPhotoUri = saved.uri
                        lastMediaMime = "video/mp4"

                        updateThumbnailFromVideo(saved.uri)

                        Toast.makeText(
                            this,
                            getString(
                                R.string.video_saved_toast,
                                saved.displayName
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(
                            this,
                            R.string.video_failed_toast,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } else {
                rawFile.delete()

                runOnUiThread {
                    binding.processingOverlay.visibility = View.GONE

                    Toast.makeText(
                        this,
                        result.errorMessage
                            ?: getString(R.string.video_failed_toast),
                        Toast.LENGTH_LONG
                    ).show()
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
                val scaled = Bitmap.createScaledBitmap(
                    frame,
                    200,
                    200 * frame.height / frame.width,
                    true
                )

                runOnUiThread {
                    binding.ivLastPhoto.setImageBitmap(scaled)
                }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()

        clockHandler.removeCallbacks(clockRunnable)
        clockHandler.post(clockRunnable)

        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable()
        }
    }

    override fun onPause() {
        super.onPause()

        clockHandler.removeCallbacks(clockRunnable)
        recordingTimerHandler.removeCallbacks(
            recordingTimerRunnable
        )

        orientationListener.disable()
    }

    override fun onDestroy() {
        super.onDestroy()

        locationHelper.stop()
        cameraExecutor.shutdown()
    }
}
