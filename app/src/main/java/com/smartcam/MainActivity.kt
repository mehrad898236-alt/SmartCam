package com.smartcam

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.*
import android.media.ImageReader
import android.media.MediaActionSound
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : Activity(), SensorEventListener {

    private lateinit var cameraManager: CameraManager
    private lateinit var preview: AutoFitSurfaceView
    private lateinit var brightnessText: TextView
    private lateinit var settingsText: TextView
    private lateinit var coachTitle: TextView
    private lateinit var coachText: TextView
    private lateinit var levelText: TextView
    private lateinit var captureButton: Button
    private lateinit var subjectSpinner: Spinner
    private lateinit var sensorManager: SensorManager
    private var levelOverlay: LevelOverlay? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var analysisReader: ImageReader? = null
    private var photoReader: ImageReader? = null
    private var cameraCharacteristics: CameraCharacteristics? = null
    private var openingCamera = false
    private var lastAnalysisTime = 0L
    private var currentBrightness = 50
    private var currentRoll = 0f
    private var currentPitch = 0f
    private val shutterSound = MediaActionSound()

    private val subjects = arrayOf(
        "Person", "Car", "Food", "Building", "Landscape", "Pet"
    )

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    private fun themeColor(attribute: Int, fallback: Int): Int {
        val value = TypedValue()
        return if (theme.resolveAttribute(attribute, value, true)) {
            if (value.resourceId != 0) {
                try {
                    getColor(value.resourceId)
                } catch (_: Exception) {
                    value.data
                }
            } else value.data
        } else fallback
    }

    private val accent: Int
        get() = themeColor(android.R.attr.colorAccent, Color.rgb(88, 166, 255))

    private val primaryText: Int
        get() = themeColor(android.R.attr.textColorPrimary, Color.WHITE)

    private val secondaryText: Int
        get() = themeColor(android.R.attr.textColorSecondary, 0xFFB8C0CC.toInt())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.BLACK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            window.decorView.systemUiVisibility = 0
        }

        buildInterface()

        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                startCameraIfReady()
            }

            override fun surfaceChanged(
                holder: SurfaceHolder,
                format: Int,
                width: Int,
                height: Int
            ) = Unit

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                closeCamera()
            }
        })

        if (checkSelfPermission(Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 100)
        }
    }

    private fun buildInterface() {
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

        val overlay = LevelOverlay(this).apply {
            alpha = 0.8f
        }
        levelOverlay = overlay
        root.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = rounded(0xAA10141B.toInt(), 0)
        }

        val logo = TextView(this).apply {
            text = "◉"
            textSize = 30f
            setTextColor(accent)
            gravity = Gravity.CENTER
        }
        topBar.addView(logo, LinearLayout.LayoutParams(dp(42), dp(48)))

        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandName = TextView(this).apply {
            text = "SMARTCAM"
            textSize = 18f
            letterSpacing = 0.16f
            setTextColor(Color.WHITE)
        }
        val brandSub = TextView(this).apply {
            text = "COMPOSITION CAMERA"
            textSize = 9f
            letterSpacing = 0.15f
            setTextColor(0xFFB7C2D0.toInt())
        }
        brand.addView(brandName)
        brand.addView(brandSub)
        topBar.addView(
            brand,
            LinearLayout.LayoutParams(0, dp(48), 1f)
        )

        val liveTag = TextView(this).apply {
            text = "● LIVE"
            textSize = 10f
            letterSpacing = 0.08f
            setTextColor(0xFF8FE0B0.toInt())
            gravity = Gravity.CENTER
        }
        topBar.addView(liveTag)

        val topParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(64),
            Gravity.TOP
        ).apply {
            setMargins(dp(12), dp(10), dp(12), 0)
        }
        root.addView(topBar, topParams)

        val bottomScroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            setPadding(0, dp(8), 0, dp(4))
            overScrollMode = View.OVER_SCROLL_NEVER
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(16))
            background = rounded(0xF0181E28.toInt(), 26)
        }

        val panelHeader = TextView(this).apply {
            text = "SMARTCAM CONTROLS   ⌄"
            textSize = 13f
            letterSpacing = 0.1f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(accent)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(12))
            isClickable = true
        }
        val panelContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        var panelExpanded = false
        panelHeader.setOnClickListener {
            panelExpanded = !panelExpanded
            panelContent.visibility = if (panelExpanded) View.VISIBLE else View.GONE
            panelHeader.text = if (panelExpanded) "SMARTCAM CONTROLS   ⌃" else "SMARTCAM CONTROLS   ⌄"
        }
        panel.addView(panelHeader)

        brightnessText = TextView(this).apply {
            text = "Analyzing lighting..."
            textSize = 13f
            setTextColor(0xFFE5EAF1.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        }
        panelContent.addView(
            brightnessText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        addSectionTitle(panel, "SMART SETTINGS")
        settingsText = TextView(this).apply {
            text = "SHUTTER       ISO          WHITE BALANCE\n--                 --             --"
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(12))
            background = rounded(0xFF222B38.toInt(), 16)
        }
        panelContent.addView(
            settingsText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        )

        addSectionTitle(panel, "COMPOSITION COACH")

        val subjectLabel = TextView(this).apply {
            text = "WHAT ARE YOU PHOTOGRAPHING?"
            textSize = 10f
            letterSpacing = 0.08f
            setTextColor(secondaryText)
            setPadding(dp(2), dp(2), 0, dp(6))
        }
        panelContent.addView(subjectLabel)

        subjectSpinner = Spinner(this)
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            subjects
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        subjectSpinner.adapter = adapter
        subjectSpinner.setSelection(0)
        subjectSpinner.background = rounded(0xFF222B38.toInt(), 12)
        panelContent.addView(
            subjectSpinner,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(48)
            ).apply { bottomMargin = dp(10) }
        )
        subjectSpinner.onItemSelectedListener =
            object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: android.widget.AdapterView<*>,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    updateCoach()
                }

                override fun onNothingSelected(parent: android.widget.AdapterView<*>) = Unit
            }

        coachTitle = TextView(this).apply {
            text = "Suggested angle"
            textSize = 15f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        panelContent.addView(coachTitle)

        coachText = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFD2D9E3.toInt())
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(5), 0, dp(8))
        }
        panelContent.addView(coachText)

        levelText = TextView(this).apply {
            text = "LEVEL  •  Hold your phone steady"
            textSize = 12f
            setTextColor(accent)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(9), dp(8), dp(9))
            background = rounded(0xFF222B38.toInt(), 12)
        }
        panelContent.addView(
            levelText,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        )

        captureButton = Button(this).apply {
            text = "TAKE PHOTO"
            textSize = 15f
            letterSpacing = 0.08f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(accent, 30)
            setOnClickListener { takePhoto() }
        }
        panel.addView(
            captureButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(54)
            )
        )

        val hint = TextView(this).apply {
            text = "Suggestions are guides — choose the framing you like."
            textSize = 10f
            setTextColor(0xFF9AA6B5.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(9), 0, 0)
        }
        panelContent.addView(hint)
        panel.addView(panelContent)

        bottomScroll.addView(panel)
        val bottomParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply {
            setMargins(dp(12), 0, dp(12), dp(10))
        }
        root.addView(bottomScroll, bottomParams)

        setContentView(root)
        updateCoach()
    }

    private fun addSectionTitle(parent: LinearLayout, title: String) {
        val label = TextView(this).apply {
            text = title
            textSize = 11f
            letterSpacing = 0.14f
            setTextColor(accent)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(dp(2), dp(4), 0, dp(9))
        }
        parent.addView(label)
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun updateCoach() {
        if (!::subjectSpinner.isInitialized) return
        val subject = subjectSpinner.selectedItem?.toString() ?: "Person"
        val advice = when (subject) {
            "Person" -> Pair(
                "EYE LEVEL • Slightly above",
                "Keep the camera near eye level for a natural portrait. Try turning the person slightly toward the light, leave a little space above the head, and keep the eyes near the upper grid line."
            )
            "Car" -> Pair(
                "LOW 3/4 ANGLE",
                "Try a low camera position from the front corner so you can see the front and side together. Leave space in the direction the car is facing and avoid cutting off the wheels."
            )
            "Food" -> Pair(
                "45° OR TOP-DOWN",
                "Use a 45° angle for food with height, such as burgers or layered dishes. Try directly overhead for flat layouts. Keep the main dish clear and remove distracting objects near the edges."
            )
            "Building" -> Pair(
                "LOW ANGLE • STRAIGHT LINES",
                "Step back and keep the phone level to reduce leaning vertical lines. A low angle can make a building feel taller; include a little surrounding space for context."
            )
            "Landscape" -> Pair(
                "EYE LEVEL • WIDE VIEW",
                "Keep the horizon level and place it near the upper or lower third instead of cutting the image in half. Add something interesting in the foreground for depth."
            )
            else -> Pair(
                "EYE LEVEL • NATURAL MOMENT",
                "Get close to the pet's eye level and wait for a relaxed moment. Focus on the eyes, keep the background simple, and leave room in the direction it is looking."
            )
        }
        coachTitle.text = advice.first
        coachText.text = advice.second
    }

    private fun startCameraIfReady() {
        if (checkSelfPermission(Manifest.permission.CAMERA) !=
            PackageManager.PERMISSION_GRANTED
        ) return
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

            val characteristics = cameraManager.getCameraCharacteristics(cameraId)
            cameraCharacteristics = characteristics
            val map = characteristics.get(
                CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
            ) ?: throw Exception("Camera sizes unavailable")

            val previewSizes = map.getOutputSizes(SurfaceHolder::class.java)
            val previewSize = previewSizes.minByOrNull {
                abs(it.width.toDouble() / it.height - 4.0 / 3.0) * 1000 +
                    abs(it.width - 1280) + abs(it.height - 960)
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
            val swap = relativeRotation == 90 || relativeRotation == 270

            if (portrait && swap) {
                preview.setAspectRatio(previewSize.height, previewSize.width)
            } else {
                preview.setAspectRatio(previewSize.width, previewSize.height)
            }

            val yuvSizes = map.getOutputSizes(android.graphics.ImageFormat.YUV_420_888)
            val analysisSize = yuvSizes.minByOrNull {
                abs(it.width - 320) + abs(it.height - 240)
            } ?: throw Exception("No analysis size found")

            analysisReader = ImageReader.newInstance(
                analysisSize.width,
                analysisSize.height,
                android.graphics.ImageFormat.YUV_420_888,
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
                                val index = y * rowStride + x * pixelStride
                                if (index < buffer.limit()) {
                                    total += (buffer.get(index).toInt() and 0xFF).toLong()
                                    samples++
                                }
                            }
                        }
                        if (samples > 0) {
                            currentBrightness =
                                (total.toDouble() / samples / 255.0 * 100).toInt()
                            runOnUiThread { updateRecommendations() }
                        }
                    }
                } finally {
                    image.close()
                }
            }, null)

            val jpegSizes = map.getOutputSizes(android.graphics.ImageFormat.JPEG)
            val photoSize = jpegSizes
                .filter { it.width <= 4000 && it.height <= 3000 }
                .maxByOrNull { it.width.toLong() * it.height }
                ?: jpegSizes.first()

            photoReader = ImageReader.newInstance(
                photoSize.width,
                photoSize.height,
                android.graphics.ImageFormat.JPEG,
                2
            )
            photoReader?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireNextImage()
                    ?: return@setOnImageAvailableListener
                try {
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    savePhoto(bytes)
                } finally {
                    image.close()
                }
            }, null)

            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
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

                override fun onError(camera: CameraDevice, error: Int) {
                    openingCamera = false
                    camera.close()
                    cameraDevice = null
                    runOnUiThread {
                        brightnessText.text = "Camera error: $error"
                    }
                }
            }, null)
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
        brightnessText.text = "LIGHT  $brightness%   •   $description"

        val values = when {
            brightness < 20 -> "1/30           800          Auto"
            brightness < 45 -> "1/60           400          Auto"
            brightness < 70 -> "1/120          200          Daylight"
            else -> "1/250          100          Daylight"
        }
        settingsText.text = "SHUTTER       ISO          WHITE BALANCE\n$values"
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
                        runOnUiThread { captureButton.isEnabled = true }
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
                SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) +
                ".jpg"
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

            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw Exception("Could not save photo")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val completed = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                contentResolver.update(uri, completed, null, null)
            }

            runOnUiThread {
                brightnessText.text = "PHOTO SAVED  •  Pictures/SmartCam"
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
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        try {
                            session.setRepeatingRequest(request.build(), null, null)
                        } catch (e: Exception) {
                            brightnessText.text = "Preview error"
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        brightnessText.text = "Camera configuration failed"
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
        val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (rotationSensor != null) {
            sensorManager.registerListener(
                this,
                rotationSensor,
                SensorManager.SENSOR_DELAY_UI
            )
        }
        startCameraIfReady()
    }

    override fun onPause() {
        sensorManager.unregisterListener(this)
        closeCamera()
        super.onPause()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        val matrix = FloatArray(9)
        val orientation = FloatArray(3)
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        SensorManager.getOrientation(matrix, orientation)

        currentRoll = Math.toDegrees(orientation[2].toDouble()).toFloat()
        currentPitch = Math.toDegrees(orientation[1].toDouble()).toFloat()
        val roll = currentRoll
        val absRoll = abs(roll)
        val levelMessage = when {
            absRoll < 2.0f -> "LEVEL  •  Phone is nearly straight"
            roll > 0 -> "TILT  •  Raise the left side slightly"
            else -> "TILT  •  Raise the right side slightly"
        }
        runOnUiThread {
            if (::levelText.isInitialized) levelText.text = levelMessage
            levelOverlay?.rollDegrees = roll
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            startCameraIfReady()
        }
    }

    private inner class LevelOverlay(context: android.content.Context) : View(context) {
        var rollDegrees: Float = 0f
            set(value) {
                field = value
                invalidate()
            }

        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = dp(1).toFloat()
            alpha = 105
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val thirdW = width / 3f
            val thirdH = height / 3f
            for (i in 1..2) {
                canvas.drawLine(thirdW * i, 0f, thirdW * i, height.toFloat(), linePaint)
                canvas.drawLine(0f, thirdH * i, width.toFloat(), thirdH * i, linePaint)
            }

            val centerX = width / 2f
            val centerY = height / 2f
            val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (abs(rollDegrees) < 2f) 0xFF8FE0B0.toInt()
                else 0xFFFFD166.toInt()
                strokeWidth = dp(2).toFloat()
                alpha = 190
            }
            canvas.save()
            canvas.rotate(-rollDegrees, centerX, centerY)
            canvas.drawLine(
                centerX - dp(48), centerY,
                centerX + dp(48), centerY,
                horizonPaint
            )
            canvas.restore()
        }
    }

    class AutoFitSurfaceView(context: android.content.Context) : SurfaceView(context) {
        private var ratioWidth = 0
        private var ratioHeight = 0

        fun setAspectRatio(width: Int, height: Int) {
            require(width > 0 && height > 0)
            ratioWidth = width
            ratioHeight = height
            requestLayout()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val width = View.MeasureSpec.getSize(widthMeasureSpec)
            val height = View.MeasureSpec.getSize(heightMeasureSpec)
            if (ratioWidth == 0 || ratioHeight == 0) return

            val viewRatio = width.toDouble() / height
            val targetRatio = ratioWidth.toDouble() / ratioHeight
            if (viewRatio > targetRatio) {
                setMeasuredDimension((height * targetRatio).toInt(), height)
            } else {
                setMeasuredDimension(width, (width / targetRatio).toInt())
            }
        }
    }
}
