package com.swordfish.libretrodroid

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.util.Log
import android.view.Surface

/**
 * PocketEmu：用同一個 GL context 把遊戲畫面再畫到另一個螢幕的 surface。
 * 所有方法都只能在 GLSurfaceView 的 GL 執行緒呼叫。
 */
internal class SecondaryScreen {
    private var target: Surface? = null
    private var width = 0
    private var height = 0
    private var egl: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT

    fun attach(surface: Surface, width: Int, height: Int) {
        if (surface !== target) detach()
        target = surface
        this.width = width
        this.height = height
    }

    fun detach() {
        if (egl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, egl)
        egl = EGL14.EGL_NO_SURFACE
        target = null
    }

    fun render() {
        val surface = target ?: return
        if (!surface.isValid) { detach(); return }
        val display = EGL14.eglGetCurrentDisplay()
        val context = EGL14.eglGetCurrentContext()
        val draw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val read = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        if (context == EGL14.EGL_NO_CONTEXT) return

        if (egl == EGL14.EGL_NO_SURFACE || context != eglContext) {
            if (egl != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, egl)
            eglDisplay = display
            eglContext = context
            egl = create(display, context, surface)
            if (egl == EGL14.EGL_NO_SURFACE) {
                Log.e(TAG, "無法建立第二螢幕 surface：0x${Integer.toHexString(EGL14.eglGetError())}")
                target = null
                return
            }
        }
        if (!EGL14.eglMakeCurrent(display, egl, egl, context)) { detach(); return }
        try {
            // 節奏由主螢幕的垂直同步控制，這裡不再等一次，否則幀率會減半
            EGL14.eglSwapInterval(display, 0)
            LibretroDroid.renderSecondary(width, height)
            if (!EGL14.eglSwapBuffers(display, egl)) Log.w(TAG, "第二螢幕 swap 失敗：0x${Integer.toHexString(EGL14.eglGetError())}")
        } finally {
            EGL14.eglMakeCurrent(display, draw, read, context)
        }
    }

    private fun create(display: EGLDisplay, context: EGLContext, surface: Surface): EGLSurface {
        val id = IntArray(1)
        EGL14.eglQueryContext(display, context, EGL14.EGL_CONFIG_ID, id, 0)
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_CONFIG_ID, id[0], EGL14.EGL_NONE), 0, configs, 0, 1, n, 0)
        val config = configs[0] ?: return EGL14.EGL_NO_SURFACE
        return runCatching { EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0) }
            .getOrDefault(EGL14.EGL_NO_SURFACE) ?: EGL14.EGL_NO_SURFACE
    }

    private companion object { const val TAG = "PocketEmu" }
}
