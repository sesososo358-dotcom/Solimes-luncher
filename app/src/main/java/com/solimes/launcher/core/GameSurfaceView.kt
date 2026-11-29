package com.solimes.launcher.core

import android.content.Context
import android.graphics.PixelFormat
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView

class GameSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : SurfaceView(context, attrs), SurfaceHolder.Callback {

    var currentSurface: Surface? = null
        private set

    var surfaceWidth: Int = 0
        private set

    var surfaceHeight: Int = 0
        private set

    var onSurfaceReady: ((surface: Surface, width: Int, height: Int) -> Unit)? = null
    var onSurfaceSizeChanged: ((surface: Surface, width: Int, height: Int) -> Unit)? = null
    var onSurfaceDestroyedCallback: (() -> Unit)? = null
    var onTouchEventCallback: ((event: MotionEvent) -> Boolean)? = null

    init {
        holder.addCallback(this)
        holder.setFormat(PixelFormat.RGBA_8888)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        currentSurface = holder.surface
        val frame = holder.surfaceFrame
        surfaceWidth = if (frame.width() > 0) frame.width() else width
        surfaceHeight = if (frame.height() > 0) frame.height() else height
        if (currentSurface != null && currentSurface!!.isValid) {
            onSurfaceReady?.invoke(currentSurface!!, surfaceWidth, surfaceHeight)
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        currentSurface = holder.surface
        surfaceWidth = width
        surfaceHeight = height
        if (currentSurface != null && currentSurface!!.isValid) {
            onSurfaceSizeChanged?.invoke(currentSurface!!, width, height)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        currentSurface = null
        surfaceWidth = 0
        surfaceHeight = 0
        onSurfaceDestroyedCallback?.invoke()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = onTouchEventCallback?.invoke(event) ?: false
        return if (handled) true else super.onTouchEvent(event)
    }

    fun releaseSurfaceReference() {
        currentSurface = null
    }
}
