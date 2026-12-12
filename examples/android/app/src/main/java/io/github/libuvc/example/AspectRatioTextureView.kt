package io.github.libuvc.example

import android.content.Context
import android.graphics.Matrix
import android.util.AttributeSet
import android.view.TextureView
import kotlin.math.max
import kotlin.math.min

/**
 * UVC preview transform. Rotation and mirror are display-only; the stream is
 * never modified. "Source" fits the camera image proportionally, fixed aspect
 * presets center-crop to that ratio. Center covers the viewport (cropping the
 * excess), Fill fits the whole frame inside it, Stretch distorts to fill.
 */
class AspectRatioTextureView(context: Context, attrs: AttributeSet?) : TextureView(context, attrs) {
    private var frameWidth = 0
    private var frameHeight = 0
    private var rotationDegrees = 0
    private var flipHorizontal = false
    private var flipVertical = false
    private var targetAspect: Float? = null
    private var scaleMode = "Source"

    fun setFrameSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        frameWidth = width
        frameHeight = height
        requestLayout()
        updateTransform()
    }

    fun setViewTransform(rotation: Int, horizontal: Boolean, vertical: Boolean,
                         aspect: Float?, mode: String) {
        rotationDegrees = ((rotation % 360) + 360) % 360
        flipHorizontal = horizontal
        flipVertical = vertical
        targetAspect = aspect
        scaleMode = mode
        requestLayout()
        updateTransform()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = MeasureSpec.getSize(widthMeasureSpec)
        val maxHeight = MeasureSpec.getSize(heightMeasureSpec)
        /* The full-screen modes need the whole viewport; the others size the
         * view itself to the requested aspect so letterboxing stays correct. */
        val ratio = when (scaleMode) {
            "Center", "Stretch", "Fill" -> null
            else -> targetAspect ?: if (rotationDegrees == 90 || rotationDegrees == 270) {
                if (frameWidth > 0) frameHeight.toFloat() / frameWidth else 9f / 16f
            } else {
                if (frameHeight > 0) frameWidth.toFloat() / frameHeight else 16f / 9f
            }
        }
        if (maxWidth <= 0 || maxHeight <= 0 || ratio == null || ratio <= 0f) {
            setMeasuredDimension(maxWidth, maxHeight)
            return
        }
        var measuredWidth = maxWidth
        var measuredHeight = maxHeight
        if (measuredWidth.toFloat() / measuredHeight > ratio) {
            measuredWidth = (measuredHeight * ratio).toInt()
        } else {
            measuredHeight = (measuredWidth / ratio).toInt()
        }
        setMeasuredDimension(measuredWidth, measuredHeight)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateTransform()
    }

    private fun updateTransform() {
        val vw = width.toFloat()
        val vh = height.toFloat()
        val sw = frameWidth.toFloat()
        val sh = frameHeight.toFloat()
        if (vw <= 0f || vh <= 0f || sw <= 0f || sh <= 0f) return

        /* Unrotated source with no mirror and no crop needs no GPU transform. */
        if (scaleMode == "Source" && rotationDegrees == 0 &&
            !flipHorizontal && !flipVertical && targetAspect == null) {
            setTransform(Matrix())
            return
        }

        var orientedWidth = sw
        var orientedHeight = sh
        var a = 1f
        var b = 0f
        var c = 0f
        var d = 1f
        var tx = 0f
        var ty = 0f

        when (rotationDegrees) {
            90 -> {
                orientedWidth = sh
                orientedHeight = sw
                a = 0f; b = -1f; c = 1f; d = 0f; tx = sh
            }
            180 -> {
                a = -1f; d = -1f; tx = sw; ty = sh
            }
            270 -> {
                orientedWidth = sh
                orientedHeight = sw
                a = 0f; b = 1f; c = -1f; d = 0f; ty = sw
            }
        }
        if (flipHorizontal) {
            a = -a; b = -b; tx = orientedWidth - tx
        }
        if (flipVertical) {
            c = -c; d = -d; ty = orientedHeight - ty
        }

        var cropX = 0f
        var cropY = 0f
        var cropWidth = orientedWidth
        var cropHeight = orientedHeight
        val scaleX: Float
        val scaleY: Float

        when (scaleMode) {
            "Stretch" -> {
                scaleX = vw / orientedWidth
                scaleY = vh / orientedHeight
            }
            /* Center covers the viewport and crops the excess; Fill shows the
             * whole frame inside the viewport with letterboxing. */
            "Center" -> {
                val s = max(vw / orientedWidth, vh / orientedHeight)
                scaleX = s
                scaleY = s
            }
            "Fill" -> {
                val s = min(vw / orientedWidth, vh / orientedHeight)
                scaleX = s
                scaleY = s
            }
            else -> {
                val aspect = targetAspect ?: (orientedWidth / orientedHeight)
                if (orientedWidth / orientedHeight > aspect) {
                    cropWidth = orientedHeight * aspect
                    cropX = (orientedWidth - cropWidth) / 2f
                } else if (orientedWidth / orientedHeight < aspect) {
                    cropHeight = orientedWidth / aspect
                    cropY = (orientedHeight - cropHeight) / 2f
                }
                /* "Source" fits the whole frame; fixed aspect presets have
                 * already cropped the frame to their ratio. */
                val s = min(vw / cropWidth, vh / cropHeight)
                scaleX = s
                scaleY = s
            }
        }

        val offsetX = (vw - cropWidth * scaleX) / 2f
        val offsetY = (vh - cropHeight * scaleY) / 2f
        setTransform(Matrix().apply {
            setValues(floatArrayOf(
                scaleX * a, scaleX * b, offsetX + scaleX * (tx - cropX),
                scaleY * c, scaleY * d, offsetY + scaleY * (ty - cropY),
                0f, 0f, 1f,
            ))
        })
    }
}
