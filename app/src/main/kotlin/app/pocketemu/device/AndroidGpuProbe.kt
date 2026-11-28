package app.pocketemu.device

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import app.pocketemu.core.gpu.GpuInfo

/**
 * 收集 GPU / SoC 資訊。
 *  - GL_RENDERER：建立 1x1 的 EGL pbuffer 取得（不需要畫面）
 *  - Vulkan 版本：PackageManager.FEATURE_VULKAN_HARDWARE_VERSION（不需 JNI）
 *  - 驅動版本號（VkPhysicalDeviceProperties.driverVersion）需要 JNI，待原生層完成後補上
 */
object AndroidGpuProbe {

    data class GlStrings(val renderer: String, val vendor: String, val version: String)

    fun probe(context: Context): GpuInfo {
        val gl = runCatching { queryGl() }.getOrElse { GlStrings("unknown", "", "") }
        val vk = context.packageManager.systemAvailableFeatures
            .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
            ?.version?.takeIf { it > 0 }
        val mem = ActivityManager.MemoryInfo().also {
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(it)
        }
        val (socMfr, socModel) =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MANUFACTURER to Build.SOC_MODEL
            else null to null

        return GpuInfo(
            glRenderer = gl.renderer,
            glVendor = gl.vendor,
            glVersion = gl.version,
            vulkanApiVersion = vk,
            socManufacturer = socMfr,
            socModel = socModel,
            androidApi = Build.VERSION.SDK_INT,
            totalRamMb = mem.totalMem / (1024 * 1024),
            cpuCores = Runtime.getRuntime().availableProcessors(),
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
        )
    }

    val isSamsung: Boolean get() = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    private fun queryGl(): GlStrings {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize 失敗" }
        try {
            val attribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) { "找不到 EGL config" }
            val ctx = EGL14.eglCreateContext(
                display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            val surface = EGL14.eglCreatePbufferSurface(
                display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
            )
            try {
                EGL14.eglMakeCurrent(display, surface, surface, ctx)
                return GlStrings(
                    GLES20.glGetString(GLES20.GL_RENDERER).orEmpty(),
                    GLES20.glGetString(GLES20.GL_VENDOR).orEmpty(),
                    GLES20.glGetString(GLES20.GL_VERSION).orEmpty(),
                )
            } finally {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, surface)
                EGL14.eglDestroyContext(display, ctx)
            }
        } finally {
            EGL14.eglTerminate(display)
        }
    }
}
