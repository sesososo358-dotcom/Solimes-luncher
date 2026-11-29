package com.solimes.launcher.core

import android.content.Context
import android.graphics.PixelFormat
import android.util.AttributeSet
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView

class GameSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : SurfaceView(context, attrs), SurfaceHolder.Callback {

    var onSurfaceReady: ((Surface, Int, Int) -> Unit)? = null
    var onSurfaceSizeChanged: ((Surface, Int, Int) -> Unit)? = null
    var onSurfaceDestroyedCallback: (() -> Unit)? = null

    init {
        holder.addCallback(this)
        holder.setFormat(PixelFormat.RGBA_8888)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val rect = holder.surfaceFrame
        val w = if (rect.width() > 0) rect.width() else width
        val h = if (rect.height() > 0) rect.height() else height
        if (holder.surface.isValid) {
            onSurfaceReady?.invoke(holder.surface, w, h)
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (holder.surface.isValid) {
            onSurfaceSizeChanged?.invoke(holder.surface, width, height)
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        onSurfaceDestroyedCallback?.invoke()
    }
}
