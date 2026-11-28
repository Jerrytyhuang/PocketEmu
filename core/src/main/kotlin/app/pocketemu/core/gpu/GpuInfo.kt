package app.pocketemu.core.gpu

/**
 * 由 Android 端（AndroidGpuProbe）收集的原始裝置資訊。核心模組只做判斷，不碰 Android API。
 */
data class GpuInfo(
    /** GLES 的 GL_RENDERER，例如 "Adreno (TM) 740"、"Mali-G715-Immortalis MC11" */
    val glRenderer: String,
    val glVendor: String = "",
    val glVersion: String = "",
    /** PackageManager.FEATURE_VULKAN_HARDWARE_VERSION 的值（VK_MAKE_API_VERSION 打包格式），沒有 Vulkan 為 null */
    val vulkanApiVersion: Int? = null,
    val socManufacturer: String? = null,
    val socModel: String? = null,
    val androidApi: Int,
    val totalRamMb: Long,
    val cpuCores: Int,
    val deviceModel: String = "",
) {
    val vulkanVersionString: String?
        get() = vulkanApiVersion?.let { "${VkVersion.major(it)}.${VkVersion.minor(it)}.${VkVersion.patch(it)}" }

    fun hasVulkanAtLeast(major: Int, minor: Int): Boolean {
        val v = vulkanApiVersion ?: return false
        val maj = VkVersion.major(v)
        return maj > major || (maj == major && VkVersion.minor(v) >= minor)
    }
}

object VkVersion {
    fun make(major: Int, minor: Int, patch: Int = 0): Int = (major shl 22) or (minor shl 12) or patch
    fun major(v: Int): Int = (v ushr 22) and 0x7F
    fun minor(v: Int): Int = (v ushr 12) and 0x3FF
    fun patch(v: Int): Int = v and 0xFFF
}
