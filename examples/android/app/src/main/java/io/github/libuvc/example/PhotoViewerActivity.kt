package io.github.libuvc.example

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowInsets
import android.widget.ImageView
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Full-screen viewer for a JPEG on the camera's SD card. The bytes are
 * fetched with HttpURLConnection while MainActivity keeps the process bound
 * to the camera's local-only Wi-Fi network. */
class PhotoViewerActivity : Activity() {
    private lateinit var imageView: ImageView
    private lateinit var caption: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val matrix = Matrix()
    private var scaleGesture: ScaleGestureDetector? = null
    private var lastX = 0f
    private var lastY = 0f
    private var fitScale = 1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_photo_viewer)
        window.setDecorFitsSystemWindows(false)
        val root = findViewById<View>(R.id.viewer_root)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        imageView = findViewById(R.id.viewer_image)
        caption = findViewById(R.id.viewer_caption)
        imageView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (loadedBitmap != null) fitBitmap()
        }
        imageView.scaleType = ImageView.ScaleType.MATRIX
        imageView.imageMatrix = matrix
        caption.text = intent.getStringExtra("name") ?: "Camera image"

        scaleGesture = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                matrix.postScale(factor, factor, detector.focusX, detector.focusY)
                imageView.imageMatrix = matrix
                return true
            }
        })
        imageView.setOnTouchListener { v, event ->
            scaleGesture!!.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = event.x; lastY = event.y }
                MotionEvent.ACTION_MOVE -> {
                    if (!scaleGesture!!.isInProgress) {
                        matrix.postTranslate(event.x - lastX, event.y - lastY)
                        imageView.imageMatrix = matrix
                    }
                    lastX = event.x; lastY = event.y
                }
                MotionEvent.ACTION_UP -> {
                    /* No tap-to-zoom: the tap that opened this activity can be
                     * delivered to the new view and would zoom/pan it. Pinch
                     * (handled by ScaleGestureDetector) and drag still work. */
                }
            }
            true
        }

        val url = intent.getStringExtra("url")
        if (url == null) {
            caption.text = "No image URL"
            return
        }
        caption.text = "${intent.getStringExtra("name") ?: "Camera image"} · loading…"
        executor.execute {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 20000
                val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                conn.disconnect()
                if (bmp == null) error("Could not decode image")
                handler.post {
                    bitmapWidth = bmp.width.toFloat()
                    bitmapHeight = bmp.height.toFloat()
                    loadedBitmap = bmp
                    imageView.setImageBitmap(bmp)
                    caption.text = "${intent.getStringExtra("name") ?: "Camera image"} · ${bmp.width}×${bmp.height}"
                    loadedAt = android.os.SystemClock.elapsedRealtime()
                    imageView.post { fitBitmap() }
                }
            } catch (e: Exception) {
                handler.post { caption.text = "Failed to load: ${e.message}" }
            }
        }
    }

    private var bitmapWidth = 1f
    private var bitmapHeight = 1f
    private var loadedAt = 0L
    private var loadedBitmap: Bitmap? = null

    /** Center the bitmap at the largest scale that fits. Called after layout
     * so the ImageView reports its real size, not its intrinsic size. */
    private fun fitBitmap() {
        val bmp = loadedBitmap ?: return
        val w = imageView.width
        val h = imageView.height
        if (w <= 0 || h <= 0) {
            imageView.post { fitBitmap() }
            return
        }
        fitScale = minOf(w.toFloat() / bmp.width, h.toFloat() / bmp.height)
        matrix.reset()
        matrix.postScale(fitScale, fitScale, w / 2f, h / 2f)
        matrix.postTranslate((w - bmp.width * fitScale) / 2f, (h - bmp.height * fitScale) / 2f)
        imageView.imageMatrix = matrix
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
