package app.pocketemu.core.gpu

/** 由 GL_RENDERER 字串解析出的 GPU 家族 */
sealed interface GpuFamily {
    val label: String

    /** Qualcomm Adreno。[model] 例如 640、740、830 */
    data class Adreno(val model: Int) : GpuFamily {
        /** 世代：6 = A6xx、7 = A7xx、8 = A8xx（Snapdragon 8 Elite 系列） */
        val generation: Int get() = model / 100
        override val label get() = "Adreno $model"
    }

    /** ARM Mali / Immortalis。[series] 例如 "G715"、"G57"、"T880" */
    data class Mali(val series: String, val architecture: MaliArch) : GpuFamily {
        override val label get() = "Mali-$series (${architecture.label})"
    }

    /** Samsung Xclipse（AMD RDNA 架構） */
    data class Xclipse(val model: Int) : GpuFamily {
        override val label get() = "Xclipse $model"
    }

    data class PowerVR(val name: String) : GpuFamily {
        override val label get() = "PowerVR $name"
    }

    data class Unknown(val raw: String) : GpuFamily {
        override val label get() = raw.ifBlank { "未知 GPU" }
    }

    companion object {
        private val ADRENO = Regex("""Adreno\s*(?:\(TM\)\s*)?(\d{3})""", RegexOption.IGNORE_CASE)
        private val MALI = Regex("""(?:Mali|Immortalis)-?\s*([GT]\d{2,3})""", RegexOption.IGNORE_CASE)
        private val XCLIPSE = Regex("""Xclipse\s*(\d{3})""", RegexOption.IGNORE_CASE)
        private val POWERVR = Regex("""PowerVR\s*(.+)""", RegexOption.IGNORE_CASE)

        fun parse(glRenderer: String): GpuFamily {
            ADRENO.find(glRenderer)?.let { return Adreno(it.groupValues[1].toInt()) }
            MALI.find(glRenderer)?.let {
                val s = it.groupValues[1].uppercase()
                return Mali(s, MaliArch.of(s))
            }
            XCLIPSE.find(glRenderer)?.let { return Xclipse(it.groupValues[1].toInt()) }
            POWERVR.find(glRenderer)?.let { return PowerVR(it.groupValues[1].trim()) }
            return Unknown(glRenderer)
        }
    }
}

enum class MaliArch(val label: String) {
    MIDGARD("Midgard"),
    BIFROST("Bifrost"),
    VALHALL("Valhall"),
    FIFTH_GEN("5th Gen"),
    UNKNOWN("未知");

    companion object {
        private val BIFROST_SET = setOf("G31", "G51", "G52", "G71", "G72", "G76")
        private val VALHALL_SET = setOf("G57", "G68", "G77", "G78", "G310", "G510", "G610", "G710")
        private val FIFTH_SET = setOf("G615", "G715", "G720", "G620", "G725", "G925")

        fun of(series: String): MaliArch = when {
            series.startsWith("T") -> MIDGARD
            series in BIFROST_SET -> BIFROST
            series in VALHALL_SET -> VALHALL
            series in FIFTH_SET -> FIFTH_GEN
            // 新型號（G9xx 以後）先當作最新架構
            series.drop(1).toIntOrNull()?.let { it >= 900 } == true -> FIFTH_GEN
            else -> UNKNOWN
        }
    }
}
