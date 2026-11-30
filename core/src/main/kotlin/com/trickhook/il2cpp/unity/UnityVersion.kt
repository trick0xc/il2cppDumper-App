package com.trickhook.il2cpp.unity

/** `2021.3.5f1` as numbers; build type letters are dropped. */
data class UnityVersion(val major: Int, val minor: Int, val patch: Int, val text: String) : Comparable<UnityVersion> {

    val isKnown: Boolean get() = major > 0

    fun atLeast(major: Int, minor: Int = 0, patch: Int = 0): Boolean = compareTo(UnityVersion(major, minor, patch, "")) >= 0

    override fun compareTo(other: UnityVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })

    override fun toString(): String = text

    companion object {
        val UNKNOWN = UnityVersion(0, 0, 0, "0.0.0")
        private val pattern = Regex("""^(\d+)\.(\d+)\.(\d+)""")
        private val short = Regex("""^(\d+)\.(\d+)""")

        fun parse(text: String?): UnityVersion {
            if (text.isNullOrBlank()) return UNKNOWN
            pattern.find(text)?.let {
                return UnityVersion(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt(), text)
            }
            short.find(text)?.let {
                return UnityVersion(it.groupValues[1].toInt(), it.groupValues[2].toInt(), 0, text)
            }
            return UNKNOWN.copy(text = text)
        }
    }
}
