package m16.core

/**
 * Working out whether a newer release exists, from what GitHub says the latest one is. The app
 * fetches the answer; everything that can be got wrong is here, where it can be tested.
 */
object Updates {
    /** How often the app asks. Releases are rare and nobody needs to hear within the hour. */
    const val CHECK_EVERY_MS = 24L * 60 * 60 * 1000

    /** The numbers in a version or tag: "v0.10.1" gives 0, 10, 1. Null when it is not a version at all. */
    fun parse(version: String): List<Int>? {
        val m = Regex("""^[vV]?(\d+(?:\.\d+)*)""").find(version.trim()) ?: return null
        return m.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
    }

    /** True when [latest] is a later version than [current]. Anything unreadable is never newer. */
    fun isNewer(latest: String, current: String): Boolean {
        val a = parse(latest) ?: return false
        val b = parse(current) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** The tag of the release in GitHub's "latest release" answer, or null if there is none in it. */
    fun tagIn(json: String): String? =
        Regex(""""tag_name"\s*:\s*"([^"\\]{1,40})"""").find(json)?.groupValues?.get(1)

    /** The version to offer, without any leading v, or null when [json] holds nothing newer than [current]. */
    fun newerIn(json: String, current: String): String? {
        val tag = tagIn(json) ?: return null
        if (!isNewer(tag, current)) return null
        return parse(tag)!!.joinToString(".")
    }
}
