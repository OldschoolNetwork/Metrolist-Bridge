@file:Suppress("DEPRECATION")
package com.metrolist.android.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.os.Bundle
import android.view.TextureView
import android.widget.Toast
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.metrolist.android.R
import java.util.concurrent.Executors

class BridgeScannerActivity : Activity(), TextureView.SurfaceTextureListener {
    private lateinit var view: TextureView
    private val worker = Executors.newSingleThreadExecutor()
    private var camera: Camera? = null
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        view = TextureView(this)
        view.surfaceTextureListener = this
        setContentView(view)
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) startPreview() else fail()
    }

    private fun fail() {
        Toast.makeText(this, R.string.bridge_camera_error, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun startPreview() {
        val surface = view.surfaceTexture ?: return
        if (!resumed || camera != null || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val cam = Camera.open()
            camera = cam
            val p = cam.parameters
            val resolution = p.supportedPreviewSizes.minByOrNull { kotlin.math.abs(it.width - 1280) }
            if (resolution != null) p.setPreviewSize(resolution.width, resolution.height)
            if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in p.supportedFocusModes)
                p.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            cam.parameters = p
            cam.setDisplayOrientation(90)
            cam.setPreviewTexture(surface)
            cam.startPreview()
            frame(cam)
        } catch (_: Exception) { releaseCamera(); fail() }
    }

    private fun frame(cam: Camera) {
        if (camera !== cam) return
        cam.setOneShotPreviewCallback { data, source ->
            if (camera !== source || data == null) return@setOneShotPreviewCallback
            val size = source.parameters.previewSize
            worker.execute {
                val result = runCatching {
                    val y = PlanarYUVLuminanceSource(data, size.width, size.height, 0, 0, size.width, size.height, false)
                    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(y))).text
                }.getOrNull()
                view.post {
                    if (camera !== cam) return@post
                    if (result != null && result.length <= 600 && result.startsWith(if (intent.getBooleanExtra("move", false)) "metrolist-bridge://move?" else "metrolist-bridge://pair?")) {
                        setResult(RESULT_OK, Intent().putExtra("code", result))
                        finish()
                    } else view.postDelayed({ frame(cam) }, 120)
                }
            }
        }
    }

    override fun onResume() { super.onResume(); resumed = true; startPreview() }
    override fun onPause() { resumed = false; releaseCamera(); super.onPause() }
    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }
    private fun releaseCamera() { camera?.release(); camera = null }
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) = startPreview()
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { releaseCamera(); return true }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
}
