package io.github.deltacord.xposed.tweaks.bridge

import android.graphics.BitmapFactory
import android.graphics.Color
import io.github.deltacord.bridge.asDelegate
import io.github.deltacord.xposed.api.registerNativeAsyncMethod
import io.github.deltacord.xposed.tweak
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * `deltacord.image.colors(path)` (async): the main colours of a picture on the phone, for
 * building a theme around a background. Returns up to 12 as
 * `{ hex, share, light, sat, hue }`, most common first. The picture is shrunk to about
 * 96 px first, so it takes a few milliseconds whatever its size.
 */
val imageColors by tweak {
    registerNativeAsyncMethod("deltacord.image.colors") { args ->
        val argv = args.asDelegate()
        val path by argv.string()
        mainColors(File(path.removePrefix("file://")))
    }
}

private fun mainColors(file: File): List<Map<String, Any>> {
    if (!file.isFile) throw Error("That picture isn't on the phone any more")
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 96) sample *= 2
    val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: throw Error("Couldn't read that picture")
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    bitmap.recycle()

    // Buckets by hue (24), saturation (3) and lightness (5); each keeps its average colour.
    class Bucket { var n = 0; var r = 0L; var g = 0L; var b = 0L }
    val buckets = HashMap<Int, Bucket>()
    val hsl = FloatArray(3)
    var counted = 0
    for (p in pixels) {
        if (Color.alpha(p) < 128) continue
        val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
        androidx.core.graphics.ColorUtils.RGBToHSL(r, g, b, hsl)
        val sat = hsl[1]; val light = hsl[2]
        val greyish = sat < 0.12f || light < 0.06f || light > 0.95f
        val key = if (greyish) 1000 + (light * 4.99f).toInt()
        else ((hsl[0] / 15f).toInt() % 24) * 100 + (sat * 2.99f).toInt() * 10 + (light * 4.99f).toInt()
        val bucket = buckets.getOrPut(key) { Bucket() }
        bucket.n++; bucket.r += r; bucket.g += g; bucket.b += b
        counted++
    }
    if (counted == 0) return emptyList()
    return buckets.values.sortedByDescending { it.n }.take(12).map { k ->
        val r = (k.r / k.n).toInt(); val g = (k.g / k.n).toInt(); val b = (k.b / k.n).toInt()
        androidx.core.graphics.ColorUtils.RGBToHSL(r, g, b, hsl)
        mapOf(
            "hex" to String.format("#%02X%02X%02X", r, g, b),
            "share" to ((k.n * 1000.0 / counted).roundToInt() / 1000.0),
            "hue" to hsl[0].toDouble(),
            "sat" to hsl[1].toDouble(),
            "light" to hsl[2].toDouble(),
        )
    }
}
