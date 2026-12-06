
package com.smartcam

import android.app.Activity
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.*
import android.media.ImageReader
import android.provider.MediaStore
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.util.TypedValue
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Button
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import android.media.MediaActionSound

class MainActivity : Activity() {

    private lateinit var cameraManager: CameraManager
    private lateinit var preview: AutoFitSurfaceView
    private lateinit var brightnessText: TextView
    private lateinit var settingsText: TextView
    private lateinit var captureButton: Button

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var analysisReader: ImageReader? = null
    private var photoReader: ImageReader? = null

    private var openingCamera = false
    private val shutterSound = MediaActionSound()
    private var lastAnalysisTime = 0L
    private var currentBrightness = 50

    private var cameraCharacteristics: CameraCharacteristics? = null

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun accentColor(): Int {
        val value = TypedValue()
        return if (theme.resolveAttribute(
                android.R.attr.colorAccent, value, true
            )) value.data else Color.rgb(80, 170, 255)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager

        val accent = accentColor()

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)

        preview = AutoFitSurfaceView(this)

        root.addView(
            preview,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
        )

        val topBar = TextView(this)
        topBar.text = "SMARTCAM"
        topBar.textSize = 24f
        topBar.setTextColor(Color.WHITE)
        topBar.gravity = Gravity.CENTER
        topBar.letterSpacing = 0.15f

        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(65),
                Gravity.TOP
            )
        )

        val bottomPanel = LinearLayout(this)
        bottomPanel.orientation = LinearLayout.VERTICAL
        bottomPanel.setPadding(dp(18), dp(14), dp(18), dp(18))

        val panelBackground = GradientDrawable()
        panelBackground.setColor(0xEE15191F.toInt())
        panelBackground.cornerRadius = dp(22).toFloat()
        bottomPanel.background = panelBackground

        brightnessText = TextView(this)
        brightnessText.text = "Analyzing lighting..."
        brightnessText.textSize = 15f
        brightnessText.setTextColor(Color.WHITE)
        brightnessText.gravity = Gravity.CENTER

        bottomPanel.addView(
            brightnessText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(35)
            )
        )

        val heading = TextView(this)
        heading.text = "SMART SETTINGS"
        heading.textSize = 13f
        heading.setTextColor(accent)
        heading.letterSpacing = 0.12f
        heading.gravity = Gravity.CENTER

        bottomPanel.addView(
            heading,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(32)
            )
        )

        settingsText = TextView(this)
        settingsText.text =
            "S: --     ISO: --     WB: --\n" +
            "Focus: --     MF: --     EV: --"
        settingsText.textSize = 15f
        settingsText.setTextColor(Color.WHITE)
        settingsText.gravity = Gravity.CENTER
        settingsText.setPadding(0, dp(5), 0, dp(12))

        bottomPanel.addView(settingsText)

        captureButton = Button(this)
        captureButton.text = "TAKE PHOTO"
        captureButton.textSize = 16f
        captureButton.setTextColor(Color.WHITE)

        val buttonBackground = GradientDrawable()
        buttonBackground.setColor(accent)
        buttonBackground.cornerRadius = dp(30).toFloat()
        captureButton.background = buttonBackground

        captureButton.setOnClickListener {
            takePhoto()
        }

        bottomPanel.addView(
            captureButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(52)
            )
        )

        val bottomParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        bottomParams.setMargins(dp(12), 0, dp(12), dp(12))

        root.addView(bottomPanel, bottomParams)

        setContentView(root)

        preview.holder.addCallback(object : SurfaceHolder.Callback {

            override fun surfaceCreated(holder: SurfaceHolder) {
                startCameraIfReady()
            }

            override fun surfaceChanged(
                holder: SurfaceHolder,
                format: Int,
                width: Int,
                height: Int
            ) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                closeCamera()
            }
        })

        if (checkSelfPermission(Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(Manifest.permission.CAMERA), 100
            )
        }
    }

    private fun startCameraIfReady() {
        if (checkSelfPermission(Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED) return

        if (!preview.holder.surface.isValid) return
        if (cameraDevice != null || openingCamera) return

        openCamera()
    }

    private fun openCamera() {
        try {
            openingCamera = true

            val cameraId = cameraManager.cameraIdList.firstOrNull {
                cameraManager.getCameraCharacteristics(it)
                    .get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: cameraManager.cameraIdList.first()

            val characteristics =
                cameraManager.getCameraCharacteristics(cameraId)

            cameraCharacteristics = characteristics

            val map = characteristics.get(
                CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
            ) ?: throw Exception("Camera sizes unavailable")

            val previewSizes =
                map.getOutputSizes(SurfaceHolder::class.java)

            val previewSize = previewSizes.minByOrNull {
                abs(it.width.toDouble() / it.height - 4.0 / 3.0) * 1000 +
                    abs(it.width - 1280) +
                    abs(it.height - 960)
            } ?: throw Exception("No preview size found")

            val sensorOrientation = characteristics.get(
                CameraCharacteristics.SENSOR_ORIENTATION
            ) ?: 90

            val rotation = windowManager.defaultDisplay.rotation

            val displayDegrees = when (rotation) {
                1 -> 90
                2 -> 180
                3 -> 270
                else -> 0
            }

            val relativeRotation =
                (sensorOrientation - displayDegrees + 360) % 360

            val portrait = resources.configuration.orientation ==
                android.content.res.Configuration.ORIENTATION_PORTRAIT

            val swap = relativeRotation == 90 ||
                relativeRotation == 270

            if (portrait && swap) {
                preview.setAspectRatio(
                    previewSize.height, previewSize.width
                )
            } else {
                preview.setAspectRatio(
                    previewSize.width, previewSize.height
                )
            }

            val yuvSizes =
                map.getOutputSizes(ImageFormat.YUV_420_888)

            val analysisSize = yuvSizes.minByOrNull {
                abs(it.width - 320) + abs(it.height - 240)
            } ?: throw Exception("No analysis size found")

            analysisReader = ImageReader.newInstance(
                analysisSize.width,
                analysisSize.height,
                ImageFormat.YUV_420_888,
                2
            )

            analysisReader?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage()
                    ?: return@setOnImageAvailableListener

                try {
                    val now = SystemClock.elapsedRealtime()

                    if (now - lastAnalysisTime >= 500) {
                        lastAnalysisTime = now

                        val plane = image.planes[0]
                        val buffer = plane.buffer
                        val rowStride = plane.rowStride
                        val pixelStride = plane.pixelStride

                        var total = 0L
                        var samples = 0

                        for (y in 0 until image.height step 12) {
                            for (x in 0 until image.width step 12) {
                                val index =
                                    y * rowStride + x * pixelStride

                                if (index < buffer.limit()) {
                                    total += (
                                        buffer.get(index).toInt() and 0xFF
                                    ).toLong()
                                    samples++
                                }
                            }
                        }

                        if (samples > 0) {
                            currentBrightness =
                                (total.toDouble() / samples / 255.0 * 100)
                                    .toInt()

                            runOnUiThread {
                                updateRecommendations()
                            }
                        }
                    }
                } finally {
                    image.close()
                }
            }, null)

            val jpegSizes = map.getOutputSizes(ImageFormat.JPEG)

            val photoSize = jpegSizes
                .filter { it.width <= 4000 && it.height <= 3000 }
                .maxByOrNull { it.width.toLong() * it.height }
                ?: jpegSizes.first()

            photoReader = ImageReader.newInstance(
                photoSize.width,
                photoSize.height,
                ImageFormat.JPEG,
                2
            )

            photoReader?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireNextImage()
                    ?: return@setOnImageAvailableListener

                try {
                    val bytes = ByteArray(image.planes[0].buffer.remaining())
                    image.planes[0].buffer.get(bytes)
                    savePhoto(bytes)
                } finally {
                    image.close()
                }
            }, null)

            cameraManager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {

                    override fun onOpened(camera: CameraDevice) {
                        openingCamera = false
                        cameraDevice = camera
                        createPreview()
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        openingCamera = false
                        camera.close()
                        cameraDevice = null
                    }

                    override fun onError(
                        camera: CameraDevice,
                        error: Int
                    ) {
                        openingCamera = false
                        camera.close()
                        cameraDevice = null
                        runOnUiThread {
                            brightnessText.text = "Camera error: $error"
                        }
                    }
                },
                null
            )

        } catch (e: Exception) {
            openingCamera = false
            brightnessText.text = "Camera error: ${e.message}"
        }
    }

    private fun updateRecommendations() {
        val brightness = currentBrightness

        val description = when {
            brightness < 30 -> "Low light"
            brightness < 70 -> "Balanced lighting"
            else -> "Bright lighting"
        }

        brightnessText.text =
            "Brightness: $brightness%  •  $description"

        val suggestions = when {
            brightness < 20 ->
                "1/30     800     Auto\nAF     MF: Optional     +0.7"

            brightness < 45 ->
                "1/60     400     Auto\nAF     MF: Optional     +0.3"

            brightness < 70 ->
                "1/120    200     Daylight\nAF     MF: Optional     0.0"

            else ->
                "1/250    100     Daylight\nAF     MF: Optional     -0.3"
        }

        settingsText.text =
            "S          ISO          WB\n" +
            suggestions.replace("     ", "     ")
    }

    private fun takePhoto() {
        val camera = cameraDevice ?: return
        val session = captureSession ?: return
        val reader = photoReader ?: return

        try {
            captureButton.isEnabled = false
            shutterSound.play(MediaActionSound.SHUTTER_CLICK)

            val request = camera.createCaptureRequest(
                CameraDevice.TEMPLATE_STILL_CAPTURE
            )

            request.addTarget(reader.surface)

            request.set(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )

            val sensorOrientation = cameraCharacteristics?.get(
                CameraCharacteristics.SENSOR_ORIENTATION
            ) ?: 90

            val rotation = windowManager.defaultDisplay.rotation

            val degrees = when (rotation) {
                1 -> 90
                2 -> 180
                3 -> 270
                else -> 0
            }

            request.set(
                CaptureRequest.JPEG_ORIENTATION,
                (sensorOrientation + degrees) % 360
            )

            session.capture(
                request.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        runOnUiThread {
                            captureButton.isEnabled = true
                        }
                    }

                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: CaptureFailure
                    ) {
                        runOnUiThread {
                            captureButton.isEnabled = true
                            brightnessText.text = "Photo capture failed"
                        }
                    }
                },
                null
            )

        } catch (e: Exception) {
            captureButton.isEnabled = true
            brightnessText.text = "Capture error: ${e.message}"
        }
    }

    private fun savePhoto(bytes: ByteArray) {
        try {
            val filename = "SmartCam_" +
                SimpleDateFormat(
                    "yyyyMMdd_HHmmss",
                    Locale.US
                ).format(Date()) + ".jpg"

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/SmartCam"
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val uri = contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values
            ) ?: throw Exception("Could not create photo")

            contentResolver.openOutputStream(uri)?.use {
                it.write(bytes)
            } ?: throw Exception("Could not save photo")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val completed = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                contentResolver.update(uri, completed, null, null)
            }

            runOnUiThread {
                brightnessText.text = "Photo saved to Pictures/SmartCam!"
                captureButton.isEnabled = true
            }

        } catch (e: Exception) {
            runOnUiThread {
                brightnessText.text = "Save error: ${e.message}"
                captureButton.isEnabled = true
            }
        }
    }

    private fun createPreview() {
        val camera = cameraDevice ?: return
        val surface = preview.holder.surface
        val analysisSurface = analysisReader?.surface ?: return
        val photoSurface = photoReader?.surface ?: return

        try {
            val request = camera.createCaptureRequest(
                CameraDevice.TEMPLATE_PREVIEW
            )

            request.addTarget(surface)
            request.addTarget(analysisSurface)

            camera.createCaptureSession(
                listOf(surface, analysisSurface, photoSurface),
                object : CameraCaptureSession.StateCallback() {

                    override fun onConfigured(
                        session: CameraCaptureSession
                    ) {
                        captureSession = session

                        try {
                            session.setRepeatingRequest(
                                request.build(), null, null
                            )
                        } catch (e: Exception) {
                            brightnessText.text = "Preview error"
                        }
                    }

                    override fun onConfigureFailed(
                        session: CameraCaptureSession
                    ) {
                        brightnessText.text =
                            "Camera configuration failed"
                    }
                },
                null
            )
        } catch (e: Exception) {
            brightnessText.text = "Preview error: ${e.message}"
        }
    }

    private fun closeCamera() {
        captureSession?.close()
        captureSession = null

        cameraDevice?.close()
        cameraDevice = null

        analysisReader?.setOnImageAvailableListener(null, null)
        analysisReader?.close()
        analysisReader = null

        photoReader?.setOnImageAvailableListener(null, null)
        photoReader?.close()
        photoReader = null

        openingCamera = false
    }

    override fun onResume() {
        super.onResume()
        startCameraIfReady()
    }

    override fun onPause(
) {
    closeCamera()
    super.onPause()
}

override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<out String>,
    grantResults: IntArray
) {
    super.onRequestPermissionsResult(
        requestCode, permissions, grantResults
    )

    if (requestCode == 100 &&
        grantResults.isNotEmpty() &&
        grantResults[0] == PackageManager.PERMISSION_GRANTED
    ) {
        startCameraIfReady()
    }
}

class AutoFitSurfaceView(
    context: android.content.Context
) : SurfaceView(context) {

    private var ratioWidth = 0
    private var ratioHeight = 0

    fun setAspectRatio(width: Int, height: Int) {
        require(width > 0 && height > 0)
        ratioWidth = width
        ratioHeight = height
        requestLayout()
    }

    override fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int
    ) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)

        val width = View.MeasureSpec.getSize(widthMeasureSpec)
        val height = View.MeasureSpec.getSize(heightMeasureSpec)

        if (ratioWidth == 0 || ratioHeight == 0) return

        val viewRatio = width.toDouble() / height
        val targetRatio = ratioWidth.toDouble() / ratioHeight

        if (viewRatio > targetRatio) {
            setMeasuredDimension(
                (height * targetRatio).toInt(),
                height
            )
        } else {
            setMeasuredDimension(
                width,
                (width / targetRatio).toInt()
            )
        }
    }
}
}
