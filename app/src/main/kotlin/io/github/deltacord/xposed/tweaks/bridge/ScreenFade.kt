package io.github.deltacord.xposed.tweaks.bridge

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import de.robv.android.xposed.XposedBridge
import io.github.deltacord.bridge.asDelegate
import io.github.deltacord.xposed.api.registerNativeAsyncMethod
import io.github.deltacord.xposed.api.registerNativeMethod
import io.github.deltacord.xposed.methodHook
import io.github.deltacord.xposed.tweak
import kotlinx.coroutines.CompletableDeferred
import java.lang.ref.WeakReference

@Volatile
private var shownActivity: WeakReference<Activity>? = null

/** The picture of the old screen while it fades away, if one is up. */
private var cover: WeakReference<ImageView>? = null

private val main = Handler(Looper.getMainLooper())

/**
 * Cross-fades between two looks of Discord, like switching themes.
 *
 * `deltacord.screen.hold()` covers the screen with a picture of itself (taken from the screen's
 * own pixels with PixelCopy, so everything Discord drew is in it). Deltacord then changes the
 * look underneath and calls `deltacord.screen.release(ms)`, which fades the picture away. If
 * release never comes, the picture fades on its own after two seconds, so it can't get stuck.
 */
val screenFade by tweak {
    XposedBridge.hookAllMethods(Activity::class.java, "onResume", methodHook {
        after { shownActivity = WeakReference(thisObject as Activity) }
    }.build())

    registerNativeAsyncMethod("deltacord.screen.hold") { _ ->
        if (Build.VERSION.SDK_INT < 26) return@registerNativeAsyncMethod false
        val activity = shownActivity?.get()?.takeIf { !it.isFinishing } ?: return@registerNativeAsyncMethod false
        val done = CompletableDeferred<Boolean>()
        main.post {
            try {
                val decor = activity.window.decorView as? ViewGroup
                if (decor == null || decor.width <= 0 || decor.height <= 0) {
                    done.complete(false)
                    return@post
                }
                removeCover()
                val picture = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                PixelCopy.request(activity.window, picture, { result ->
                    if (result != PixelCopy.SUCCESS) {
                        picture.recycle()
                        done.complete(false)
                        return@request
                    }
                    try {
                        val view = ImageView(activity).apply {
                            setImageBitmap(picture)
                            scaleType = ImageView.ScaleType.FIT_XY
                            // Taps go to Discord underneath, never to the picture.
                            isClickable = false
                            isFocusable = false
                        }
                        decor.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                        cover = WeakReference(view)
                        // Never left up: fades by itself if Deltacord doesn't say so.
                        main.postDelayed({ if (cover?.get() === view) fadeCover(400) }, 2_000)
                        done.complete(true)
                    } catch (_: Throwable) {
                        picture.recycle()
                        done.complete(false)
                    }
                }, main)
            } catch (_: Throwable) {
                done.complete(false)
            }
        }
        done.await()
    }

    registerNativeMethod("deltacord.screen.release") { args ->
        val argv = args.asDelegate()
        val ms by argv.double(450.0)
        main.post { fadeCover(ms.toLong().coerceIn(0, 2_000)) }
        true
    }
}

private fun fadeCover(ms: Long) {
    val view = cover?.get() ?: return
    cover = null
    view.animate().cancel()
    view.animate()
        .alpha(0f)
        .setDuration(ms)
        .setInterpolator(DecelerateInterpolator(1.5f))
        .setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) = drop(view)
            override fun onAnimationCancel(animation: Animator) = drop(view)
        })
        .start()
}

private fun drop(view: ImageView) {
    (view.parent as? ViewGroup)?.removeView(view)
    view.setImageDrawable(null)
}

private fun removeCover() {
    val view = cover?.get() ?: return
    cover = null
    view.animate().cancel()
    drop(view)
}
