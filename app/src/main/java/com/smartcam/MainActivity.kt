
package com.smartcam

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.ImageReader
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs

class MainActivity : Activity() {

    private lateinit var cameraManager: CameraManager
    private lateinit var preview: AutoFitSurfaceView
    private lateinit var brightnessText: TextView

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    private var openingCamera = false
    private var lastAnalysisTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        cameraManager = getSystemService(CAMERA_SERVICE) as CameraManager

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

        val title = TextView(this)
        title.text = "SMARTCAM"
        title.textSize = 25f
        title.setTextColor(Color.WHITE)
        title.gravity = Gravity.CENTER

        root.addView(
            title,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                90,
                Gravity.TOP
            )
        )

        brightnessText = TextView(this)
        brightnessText.text = "Analyzing lighting..."
        brightnessText.textSize = 17f
        brightnessText.setTextColor(Color.WHITE)
        brightnessText.setPadding(20, 16, 20, 16)
        brightnessText.setBackgroundColor(0x99000000.toInt())

        root.addView(
            brightnessText,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
        )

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
                arrayOf(Manifest.permission.CAMERA),
                100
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
                Configuration.ORIENTATION_PORTRAIT

            val swap = relativeRotation == 90 ||
                relativeRotation == 270

            if (portrait && swap) {
                preview.setAspectRatio(
                    previewSize.height,
                    previewSize.width
                )
            } else {
                preview.setAspectRatio(
                    previewSize.width,
                    previewSize.height
                )
            }

            val yuvSizes = map.getOutputSizes(
                ImageFormat.YUV_420_888
            )

            val analysisSize = yuvSizes.minByOrNull {
                abs(it.width - 320) + abs(it.height - 240)
            } ?: throw Exception("No analysis size found")

            imageReader = ImageReader.newInstance(
                analysisSize.width,
                analysisSize.height,
                ImageFormat.YUV_420_888,
                2
            )

            imageReader?.setOnImageAvailableListener({ reader ->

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
                            val average = total.toDouble() / samples
                            val percent = (average / 255.0 * 100).toInt()

                            val description = when {
                                percent < 30 -> "Low light"
                                percent < 70 -> "Balanced lighting"
                                else -> "Bright lighting"
                            }

                            brightnessText.text =
                                "Brightness: $percent%  •  $description"
                        }
                    }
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
                    }
                },
                null
            )

        } catch (e: Exception) {
            openingCamera = false
            e.printStackTrace()
            brightnessText.text = "Camera error: ${e.message}"
        }
    }

    private fun createPreview() {
        val camera = cameraDevice ?: return
        val surface = preview.holder.surface
        val readerSurface = imageReader?.surface ?: return

        try {
            val request = camera.createCaptureRequest(
                CameraDevice.TEMPLATE_PREVIEW
            )

            request.addTarget(surface)
            request.addTarget(readerSurface)

            camera.createCaptureSession(
                listOf(surface, readerSurface),
                object : CameraCaptureSession.StateCallback() {

                    override fun onConfigured(
                        session: CameraCaptureSession
                    ) {
                        captureSession = session

                        try {
                            session.setRepeatingRequest(
                                request.build(),
                                null,
                                null
                            )
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }

                    override fun onConfigureFailed(
                        session: CameraCaptureSession
                    ) {
                        brightnessText.text =
                            "Could not configure camera"
                    }
                },
                null
            )

        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun closeCamera() {
        captureSession?.close()
        captureSession = null

        cameraDevice?.close()
        cameraDevice = null

        imageReader?.setOnImageAvailableListener(null, null)
        imageReader?.close()
        imageReader = null

        openingCamera = false
    }

    override fun onResume() {
        super.onResume()
        startCameraIfReady()
    }

    override fun onPause() {
        closeCamera()
        super.onPause()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        )

        if (requestCode == 100 &&
            grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED) {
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

            if (ratioWidth == 0 || ratioHeight == 0) {
                return
            }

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
