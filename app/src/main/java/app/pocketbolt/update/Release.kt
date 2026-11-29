package app.pocketbolt.update

import app.pocketbolt.engine.a
import app.pocketbolt.engine.s
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** One published version of this app. */
data class Release(val version: String, val url: String, val size: Long, val sha256: String) {
    companion object {
        const val MAX_SIZE = 200L shl 20
        private val VERSION = Regex("""v?(\d{1,4}\.\d{1,2}\.\d{1,2})""")
        private val SHA256 = Regex("sha256:([0-9a-f]{64})")

        /** GitHub's `releases/latest`. Null unless everything needed to verify the file is there. */
        fun parse(o: JsonObject, repo: String): Release? {
            fun flag(k: String) = (o[k] as? JsonPrimitive)?.booleanOrNull ?: false
            if (flag("draft") || flag("prerelease")) return null
            val version = VERSION.matchEntire(o.s("tag_name").orEmpty())?.groupValues?.get(1) ?: return null
            val asset = o.a("assets").filterIsInstance<JsonObject>().firstOrNull { it.s("name") == "pocketbolt-$version.apk" } ?: return null
            val url = asset.s("browser_download_url").orEmpty()
            if (!url.startsWith("https://github.com/$repo/releases/download/", ignoreCase = true)) return null
            val sha = SHA256.matchEntire(asset.s("digest").orEmpty())?.groupValues?.get(1) ?: return null
            val size = (asset["size"] as? JsonPrimitive)?.longOrNull?.takeIf { it in 1..MAX_SIZE } ?: return null
            return Release(version, url, size, sha)
        }

        fun newer(a: String, than: String): Boolean {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val (x, y) = parts(a) to parts(than)
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
                if (d != 0) return d > 0
            }
            return false
        }
    }
}
