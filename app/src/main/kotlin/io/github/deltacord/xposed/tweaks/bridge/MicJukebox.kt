package io.github.deltacord.xposed.tweaks.bridge

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import de.robv.android.xposed.XposedBridge
import io.github.deltacord.bridge.asDelegate
import io.github.deltacord.xposed.api.registerNativeAsyncMethod
import io.github.deltacord.xposed.api.registerNativeMethod
import io.github.deltacord.xposed.methodHook
import io.github.deltacord.xposed.tweak
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Jukebox: plays a sound or song through your microphone, so everyone in a voice call hears it.
 *
 * Discord's voice engine reads the microphone through Android's AudioRecord (WebRTC's
 * WebRtcAudioRecord). Right after each read, the music is mixed into the samples Discord just
 * got, before they're encoded and sent. Nothing changes when nothing is playing.
 *
 * The song is decoded on its own thread into a short buffer at 48 kHz mono, and taken out of it
 * as fast as Discord reads the mic. So it only moves forward while you're in a call (with your
 * mic open); pressing play outside a call makes it start when you join one.
 *
 * - `deltacord.jukebox.play(path, loop)` starts a file (replacing what's playing)
 * - `deltacord.jukebox.stop()`, `deltacord.jukebox.pause(paused)`
 * - `deltacord.jukebox.queue(json, start, shuffle, repeat)`: plays a list of songs in turn
 * - `deltacord.jukebox.next()`, `deltacord.jukebox.previous()`, `deltacord.jukebox.seek(seconds, relative)`
 * - `deltacord.jukebox.mode(repeat, shuffle)`: repeat "off", "all" or "one"
 * - `deltacord.jukebox.set(volume, voice, hear)`: music loudness (0-2), your voice (0-1, 0 is
 *   "music only"), and whether you hear it yourself
 * - `deltacord.jukebox.state()`: what's playing, how far in, and whether Discord's mic is open
 * - `deltacord.jukebox.remove(path)`: deletes an imported file
 * - `deltacord.jukebox.effect(path)`: plays a short sound effect on top (several can overlap)
 * - `deltacord.jukebox.stopEffects()`: stops the sound effects that are playing
 */
val micJukebox by tweak {
    // Discord's voice engine (WebRTC) records the mic through Android's AudioRecord only when the
    // phone says it has no low-latency input; otherwise it uses OpenSL ES in native code, which
    // nothing here can reach (that's what Pixel phones do). Saying no keeps the mic on AudioRecord,
    // where the Jukebox mixes in. Sound you hear keeps the fast native path.
    try {
        val manager = classLoader.loadClass("org.webrtc.audio.WebRtcAudioManager")
        XposedBridge.hookAllMethods(manager, "isLowLatencyInputSupported", methodHook {
            after {
                if (result == true) Jukebox.lowLatencyAvoided = true
                result = false
            }
        }.build())
    } catch (e: Throwable) {
        Log.w("DeltacordJukebox", "Couldn't keep Discord's mic on AudioRecord", e)
    }

    // Every way AudioRecord can be read. The music goes in after Discord's read fills the buffer.
    // Android's read(buffer, size) calls read(buffer, size, mode) inside, so both are hooked
    // for one read; mixing in both took the music twice as fast (sped up, and doubled). Only the
    // outermost call of each read mixes.
    val depth = ThreadLocal.withInitial { 0 }
    XposedBridge.hookAllMethods(AudioRecord::class.java, "read", methodHook {
        before {
            depth.set(depth.get() + 1)
        }
        after {
            val level = depth.get() - 1
            depth.set(level)
            if (level != 0) return@after
            try {
                val count = (result as? Int) ?: return@after
                if (count <= 0) return@after
                Jukebox.onMicRead(thisObject as AudioRecord, args[0], count)
            } catch (e: Throwable) {
                Jukebox.error(e)
            }
        }
    }.build())

    registerNativeMethod("deltacord.jukebox.play") { args ->
        val argv = args.asDelegate()
        val raw by argv.string()
        val loop by argv.boolean(false)
        val path = raw.removePrefix("file://")
        if (!File(path).isFile) throw Error("That file isn't there any more")
        Jukebox.play(path, loop)
        Jukebox.state()
    }
    // A list of songs played one after another: paths as a JSON array, where to start, shuffle,
    // and repeat ("off", "all" or "one").
    registerNativeMethod("deltacord.jukebox.queue") { args ->
        val argv = args.asDelegate()
        val json by argv.string()
        val start by argv.double(0.0)
        val shuffle by argv.boolean(false)
        val repeat by argv.string("off")
        val list = org.json.JSONArray(json)
        val paths = (0 until list.length()).map { list.getString(it).removePrefix("file://") }.filter { File(it).isFile }
        if (paths.isEmpty()) throw Error("Those songs aren't there any more")
        Jukebox.queue(paths, start.toInt(), shuffle, repeat)
        Jukebox.state()
    }
    registerNativeMethod("deltacord.jukebox.next") { _ ->
        Jukebox.next(byUser = true)
        Jukebox.state()
    }
    registerNativeMethod("deltacord.jukebox.previous") { _ ->
        Jukebox.previous()
        Jukebox.state()
    }
    // Jumps to [seconds] into the song, or by [seconds] from where it is when relative.
    registerNativeMethod("deltacord.jukebox.seek") { args ->
        val argv = args.asDelegate()
        val seconds by argv.double(0.0)
        val relative by argv.boolean(false)
        Jukebox.seek(seconds, relative)
        Jukebox.state()
    }
    registerNativeMethod("deltacord.jukebox.mode") { args ->
        val argv = args.asDelegate()
        val repeat by argv.string("off")
        val shuffle by argv.boolean(false)
        Jukebox.setMode(repeat, shuffle)
        Jukebox.state()
    }
    // The fun stuff: speed, backwards, and sound effects on the music (and your voice if wanted).
    registerNativeMethod("deltacord.jukebox.fx") { args ->
        val argv = args.asDelegate()
        val json by argv.string()
        Jukebox.setFx(org.json.JSONObject(json))
        Jukebox.state()
    }
    // Winds the song down like a record player losing power, then stops.
    registerNativeMethod("deltacord.jukebox.brake") { _ ->
        Jukebox.brake()
        Jukebox.state()
    }
    registerNativeMethod("deltacord.jukebox.stop") { _ ->
        Jukebox.stop()
        Jukebox.state()
    }
    registerNativeMethod("deltacord.jukebox.pause") { args ->
        val argv = args.asDelegate()
        val paused by argv.boolean(true)
        Jukebox.paused = paused
        Jukebox.state()
    }
    registerNativeMethod("deltacord.jukebox.set") { args ->
        val argv = args.asDelegate()
        val volume by argv.double(1.0)
        val voice by argv.double(1.0)
        val hear by argv.boolean(true)
        val effects by argv.double(1.0)
        val duck by argv.boolean(false)
        val fade by argv.boolean(true)
        val hearVolume by argv.double(0.6)
        Jukebox.duck = duck
        Jukebox.fade = fade
        Jukebox.hearVolume = hearVolume.toFloat().coerceIn(0f, 1.5f)
        Jukebox.effectsVolume = effects.toFloat().coerceIn(0f, 2f)
        Jukebox.volume = volume.toFloat().coerceIn(0f, 2f)
        Jukebox.voice = voice.toFloat().coerceIn(0f, 1f)
        Jukebox.hear = hear
        Jukebox.state()
    }
    registerNativeMethod("deltacord.jukebox.state") { _ -> Jukebox.state() }
    registerNativeMethod("deltacord.jukebox.effect") { args ->
        val argv = args.asDelegate()
        val raw by argv.string()
        val path = raw.removePrefix("file://")
        if (!File(path).isFile) throw Error("That sound isn't there any more")
        Jukebox.effect(path)
        Jukebox.state()
    }
    // Plays a test tone as a song and as an effect, records from the mic for two seconds the way
    // Discord's voice engine does, and says what happened. Used to check the jukebox works.
    registerNativeAsyncMethod("deltacord.jukebox.selfTest") { _ -> Jukebox.selfTest() }
    registerNativeMethod("deltacord.jukebox.stopEffects") { _ ->
        Jukebox.stopEffects()
        Jukebox.state()
    }
    registerNativeMethod("deltacord.jukebox.remove") { args ->
        val argv = args.asDelegate()
        val raw by argv.string()
        val file = File(raw.removePrefix("file://"))
        // Only files Deltacord imported into its own jukebox folder.
        if (file.parentFile?.name != "jukebox" || !file.path.contains("/pyoncord/")) throw Error("Not a jukebox file")
        if (Jukebox.state()["path"] == file.path) Jukebox.stopNow()
        file.delete()
    }
}

private object Jukebox {
    private const val TAG = "DeltacordJukebox"
    const val RATE = 48_000

    @Volatile var volume = 1f
    @Volatile var voice = 1f
    @Volatile var hear = true
    @Volatile var paused = false
    @Volatile var effectsVolume = 1f
    /** Lower the music while you talk. */
    @Volatile var duck = false
    /** Fade songs in when they start and out when stopped. */
    @Volatile var fade = true
    /** How loud you hear it yourself. */
    @Volatile var hearVolume = 0.6f

    // The list being played.
    @Volatile private var queue: List<String> = emptyList()
    /** Play order: indexes into [queue] (shuffled or not). */
    @Volatile private var order: List<Int> = emptyList()
    @Volatile private var at = 0
    @Volatile var repeat = "off"
    @Volatile var shuffle = false

    /** Record-stop: 1 normally, winding down to 0. */
    @Volatile var brakeLevel = 1f
    @Volatile private var braking = false

    fun brake() {
        if (track == null || paused) return
        braking = true
    }

    @Synchronized
    fun setFx(o: org.json.JSONObject) {
        val wasReverse = Fx.reverse
        Fx.speed = o.optDouble("speed", 1.0).coerceIn(0.25, 3.0)
        Fx.reverse = o.optBoolean("reverse", false)
        Fx.echo = o.optBoolean("echo", false)
        Fx.crush = o.optBoolean("crush", false)
        Fx.robot = o.optBoolean("robot", false)
        Fx.radio = o.optBoolean("radio", false)
        Fx.underwater = o.optBoolean("underwater", false)
        Fx.bass = o.optBoolean("bass", false)
        Fx.wobble = o.optBoolean("wobble", false)
        Fx.voiceToo = o.optBoolean("voiceToo", false)
        // Turning the song around starts it again the other way.
        if (wasReverse != Fx.reverse && track != null && track?.done == false) startSong(0.0)
    }

    /** How far the music is ducked under your voice right now (1 = not at all). */
    private var duckGain = 1f
    /** Samples left of a fade-out before stopping; -1 when not fading out. */
    @Volatile private var fadeOutLeft = -1
    private const val FADE_SAMPLES = RATE * 3 / 10
    /** Discord would have used native (OpenSL ES) mic input here, and was steered to AudioRecord. */
    @Volatile var lowLatencyAvoided = false

    /** A sound effect playing: its samples (48 kHz mono) and how far in it is. */
    private class Playing(val samples: FloatArray) {
        var at = 0.0
    }
    private val effects = java.util.concurrent.CopyOnWriteArrayList<Playing>()
    /** Effects decoded already, so tapping one again plays straight away. */
    private val decoded = object : LinkedHashMap<String, FloatArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?) = size > 12
    }
    private var effectBuffer = FloatArray(0)

    @Volatile private var track: Track? = null
    @Volatile private var lastError: String? = null

    // What Discord's mic looks like, for the status line.
    @Volatile private var micRate = 0
    @Volatile private var micChannels = 0
    @Volatile private var micFormat = 0
    @Volatile private var lastRead = 0L
    @Volatile private var reads = 0L

    private var monitor: AudioTrack? = null
    private var monitorBuffer = ShortArray(0)
    private var mixBuffer = FloatArray(0)

    fun error(e: Throwable) {
        if (lastError == null) Log.e(TAG, "Couldn't mix into the mic", e)
        lastError = e.message ?: e.javaClass.simpleName
    }

    /** Plays one song (a list of just that song). */
    @Synchronized
    fun play(path: String, loop: Boolean) {
        queue(listOf(path), 0, false, if (loop) "one" else "off")
    }

    @Synchronized
    fun queue(paths: List<String>, start: Int, shuffle: Boolean, repeat: String) {
        queue = paths
        this.repeat = repeat
        this.shuffle = shuffle
        val first = start.coerceIn(0, paths.size - 1)
        order = makeOrder(paths.size, shuffle, first)
        at = 0
        startSong(0.0)
    }

    private fun makeOrder(size: Int, shuffle: Boolean, first: Int): List<Int> {
        if (!shuffle) return (0 until size).let { all -> all.drop(first) + all.take(first) }
        // The song you picked first, the rest mixed up.
        return listOf(first) + (0 until size).filter { it != first }.shuffled()
    }

    @Synchronized
    fun setMode(repeat: String, shuffle: Boolean) {
        this.repeat = repeat
        if (shuffle != this.shuffle && queue.isNotEmpty()) {
            val current = order.getOrNull(at) ?: 0
            order = makeOrder(queue.size, shuffle, current)
            at = 0
        }
        this.shuffle = shuffle
    }

    private fun startSong(startAt: Double) {
        track?.finish()
        lastError = null
        paused = false
        fadeOutLeft = -1
        braking = false
        brakeLevel = 1f
        val path = queue.getOrNull(order.getOrNull(at) ?: -1) ?: run { track = null; return }
        track = Track(path, repeat == "one", startAt).also { it.start() }
    }

    /** The next song: after the last one, the first again with repeat all, otherwise stop. */
    @Synchronized
    fun next(byUser: Boolean) {
        if (queue.isEmpty()) return
        if (!byUser && repeat == "one") { startSong(0.0); return }
        if (at + 1 < order.size) at++
        else if (repeat == "all" || byUser) {
            at = 0
            if (shuffle) order = makeOrder(queue.size, true, order.random())
        } else { stopNow(); return }
        startSong(0.0)
    }

    /** Back to the start of the song, or (in its first few seconds) to the one before. */
    @Synchronized
    fun previous() {
        if (queue.isEmpty()) return
        val position = (track?.played ?: 0L).toDouble() / RATE
        if (position < 3 && at > 0) at--
        else if (position < 3 && repeat == "all") at = order.size - 1
        startSong(0.0)
    }

    @Synchronized
    fun seek(seconds: Double, relative: Boolean) {
        val t = track ?: return
        val now = t.played.toDouble() / RATE
        val target = (if (relative) now + seconds else seconds).coerceAtLeast(0.0)
        if (t.durationSec > 0 && target >= t.durationSec - 0.5) { next(byUser = true); return }
        val wasPaused = paused
        startSong(target)
        paused = wasPaused
    }

    /** Stops, fading out first when that's on and something is playing. */
    @Synchronized
    fun stop() {
        if (fade && track?.done == false && !paused && micIsOpen()) fadeOutLeft = FADE_SAMPLES
        else stopNow()
    }

    @Synchronized
    fun stopNow() {
        track?.finish()
        track = null
        queue = emptyList()
        order = emptyList()
        paused = false
        fadeOutLeft = -1
        monitor?.let { runCatching { it.pause(); it.flush() } }
    }

    private fun micIsOpen() = lastRead != 0L && SystemClock.elapsedRealtime() - lastRead < 1000

    /** Plays a short sound on top of whatever's going (decoded once, then kept for a while). */
    fun effect(path: String) {
        // Backwards sound effects too, when that's on.
        if (Fx.reverse) {
            val key = "$path#reversed"
            val cachedReversed = synchronized(decoded) { decoded[key] }
            if (cachedReversed != null) {
                if (effects.size < 8) effects.add(Playing(cachedReversed))
                return
            }
            Thread({
                try {
                    val forward = synchronized(decoded) { decoded[path] } ?: decodeWhole(path, maxSeconds = 20)
                    val reversed = forward.reversedArray()
                    synchronized(decoded) { decoded[key] = reversed }
                    if (effects.size < 8) effects.add(Playing(reversed))
                } catch (e: Throwable) {
                    lastError = e.message ?: "Couldn't play that sound"
                }
            }, "DeltacordJukeboxEffect").apply { isDaemon = true }.start()
            return
        }
        val cached = synchronized(decoded) { decoded[path] }
        if (cached != null) {
            if (effects.size < 8) effects.add(Playing(cached))
            return
        }
        Thread({
            try {
                val samples = decodeWhole(path, maxSeconds = 20)
                synchronized(decoded) { decoded[path] = samples }
                if (effects.size < 8) effects.add(Playing(samples))
            } catch (e: Throwable) {
                lastError = e.message ?: "Couldn't play that sound"
                Log.e(TAG, "Couldn't play the effect $path", e)
            }
        }, "DeltacordJukeboxEffect").apply { isDaemon = true }.start()
    }

    fun stopEffects() = effects.clear()

    /** Adds the effects that are playing into [out], moving them on; drops the ones that finished. */
    private fun mixEffects(out: FloatArray, frames: Int, rate: Int): Boolean {
        if (effects.isEmpty()) return false
        val step = RATE.toDouble() / rate * Fx.speed
        val v = effectsVolume
        for (e in effects) {
            val s = e.samples
            for (f in 0 until frames) {
                val i = e.at.toInt()
                if (i >= s.size - 1) break
                val frac = (e.at - i).toFloat()
                out[f] += (s[i] + (s[i + 1] - s[i]) * frac) * v
                e.at += step
            }
            if (e.at.toInt() >= s.size - 1) effects.remove(e)
        }
        return true
    }

    fun selfTest(): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        val app = android.app.AndroidAppHelper.currentApplication() ?: return mapOf("error" to "no app")
        // A second and a half of a 440 Hz tone, as a WAV file.
        val wav = File(app.cacheDir, "jukebox-test.wav")
        val rate = 44_100
        val n = rate * 3 / 2
        val pcm = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) pcm.putShort((kotlin.math.sin(2 * Math.PI * 440 * i / rate) * 12_000).toInt().toShort())
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + n * 2); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(n * 2)
        }
        wav.outputStream().use { it.write(header.array()); it.write(pcm.array()) }

        val steps = mutableListOf<String>()
        fun step(name: String, block: () -> Unit) {
            try {
                block(); steps.add("$name: ok")
            } catch (e: Throwable) {
                steps.add("$name: ${e.javaClass.simpleName}: ${e.message}")
                Log.e(TAG, "Self-test step $name failed", e)
            }
        }
        step("play") { play(wav.path, loop = true) }
        step("effect") { effect(wav.path) }

        var record: AudioRecord? = null
        var reads = 0
        var peak = 0
        step("record") {
            val size = max(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 3840)
            @Suppress("MissingPermission")
            record = AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size * 2)
            val r = record!!
            if (r.state != AudioRecord.STATE_INITIALIZED) throw Error("mic not available (state ${r.state})")
            r.startRecording()
            // Like WebRTC: 10 ms reads into a direct buffer.
            val buffer = ByteBuffer.allocateDirect(960)
            val end = SystemClock.elapsedRealtime() + 2_000
            while (SystemClock.elapsedRealtime() < end) {
                val got = r.read(buffer, buffer.capacity())
                if (got <= 0) continue
                reads++
                val b = buffer.duplicate().order(ByteOrder.nativeOrder())
                for (i in 0 until got / 2) peak = max(peak, kotlin.math.abs(b.getShort(i * 2).toInt()))
            }
        }
        runCatching { record?.stop() }
        runCatching { record?.release() }
        step("seek") { seek(10.0, relative = false) }
        step("next") { queue(listOf(wav.path, wav.path), 0, false, "off"); next(byUser = true) }
        out["afterControls"] = state()
        out["afterReads"] = state()
        // About 2 when the music keeps time with the mic (it was about 4 when it ran double speed).
        out["songSecondsPer2sRecorded"] = state()["position"]
        step("stop") { stopNow(); stopEffects() }

        // The fun stuff: backwards at double speed, with effects on the music and the voice.
        var funPeak = 0
        var funReads = 0
        step("fun") {
            setFx(org.json.JSONObject("""{"reverse":true,"speed":2,"echo":true,"robot":true,"crush":true,"bass":true,"radio":true,"underwater":true,"wobble":true,"voiceToo":true}"""))
            play(wav.path, loop = true)
            val wait = SystemClock.elapsedRealtime() + 3_000
            while (track?.ready != true && SystemClock.elapsedRealtime() < wait) Thread.sleep(50)
            if (track?.ready != true) throw Error("backwards song never got ready")
            val size = max(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 3840)
            @Suppress("MissingPermission")
            val r = AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size * 2)
            try {
                r.startRecording()
                val buffer = ShortArray(480)
                val end = SystemClock.elapsedRealtime() + 1_000
                while (SystemClock.elapsedRealtime() < end) {
                    val got = r.read(buffer, 0, buffer.size)
                    if (got <= 0) continue
                    funReads++
                    for (i in 0 until got) funPeak = max(funPeak, kotlin.math.abs(buffer[i].toInt()))
                }
            } finally {
                runCatching { r.stop() }
                runCatching { r.release() }
            }
        }
        out["funState"] = state()
        step("brake") { brake(); Thread.sleep(1_800) }
        out["afterBrake"] = state()
        step("fun off") { stopNow(); setFx(org.json.JSONObject("{}")) }
        out["funReads"] = funReads
        out["funPeak"] = funPeak
        out["steps"] = steps
        out["reads"] = reads
        // Above a quiet mic's level means the tone was mixed in.
        out["peak"] = peak
        out["mixedIn"] = peak > 4_000
        return out
    }

    fun state(): Map<String, Any?> {
        val t = track
        val sinceRead = if (lastRead == 0L) -1.0 else (SystemClock.elapsedRealtime() - lastRead).toDouble()
        return mapOf(
            "path" to t?.path,
            "playing" to (t != null && !t.done),
            "paused" to paused,
            "loop" to (t?.loop ?: false),
            "position" to (t?.played?.toDouble()?.div(RATE) ?: 0.0),
            "duration" to (t?.durationSec ?: 0.0),
            "error" to (t?.error ?: lastError),
            "volume" to volume.toDouble(),
            "voice" to voice.toDouble(),
            "hear" to hear,
            // The mic counts as open if Discord read it in the last second.
            "micOpen" to (sinceRead in 0.0..1000.0),
            "micRate" to micRate,
            "micChannels" to micChannels,
            "micFormat" to micFormat,
            "micReads" to reads.toDouble(),
            "effectsPlaying" to effects.size,
            "lowLatencyAvoided" to lowLatencyAvoided,
            "effectsVolume" to effectsVolume.toDouble(),
            "queueLength" to queue.size,
            "queueIndex" to at,
            "queuePosition" to (order.getOrNull(at) ?: -1),
            "repeat" to repeat,
            "shuffle" to shuffle,
            "duck" to duck,
            "ducking" to (duckGain < 0.9f),
            "fade" to fade,
            "hearVolume" to hearVolume.toDouble(),
            "reverse" to (t?.reverse ?: Fx.reverse),
            // Getting a song ready to play backwards (it has to be read all the way through first).
            "preparing" to (t != null && t.reverse && !t.ready && t.error == null),
            "speed" to Fx.speed,
            "voiceFx" to (Fx.voiceToo && Fx.any()),
        )
    }

    /** Called right after Discord reads [count] samples (or bytes) from the mic into [buffer]. */
    fun onMicRead(record: AudioRecord, buffer: Any?, count: Int) {
        lastRead = SystemClock.elapsedRealtime()
        reads++
        val rate = record.sampleRate
        val channels = max(1, record.channelCount)
        val format = record.audioFormat
        micRate = rate; micChannels = channels; micFormat = format

        val t = track
        // A song that's finished: on to the next (off this thread, so the mic never waits).
        if (t != null && t.done && t.available() == 0 && fadeOutLeft < 0 && !advancing) {
            advancing = true
            Thread({
                try {
                    if (track === t) next(byUser = false)
                } finally {
                    advancing = false
                }
            }, "DeltacordJukeboxNext").apply { isDaemon = true }.start()
        }
        val music = t != null && !paused && !(t.done && t.available() == 0)
        val voiceFx = Fx.voiceToo && Fx.any()
        if (!music && effects.isEmpty() && !voiceFx) return

        // How many samples per channel this read holds.
        val frames = when (buffer) {
            is ByteBuffer -> if (format == AudioFormat.ENCODING_PCM_FLOAT) count / 4 / channels else count / 2 / channels
            is ByteArray -> count / 2 / channels
            is ShortArray -> count / channels
            is FloatArray -> count / channels
            else -> return
        }
        if (frames <= 0) return
        if (buffer is ByteArray && format != AudioFormat.ENCODING_PCM_16BIT) return

        // The music for this stretch of time, at the mic's own rate, already at its volume; then
        // any sound effects on top.
        if (mixBuffer.size < frames) mixBuffer = FloatArray(frames)
        if (music) {
            t!!.take(mixBuffer, frames, rate)
            // Lower the music while you talk: how loud your voice is in this read.
            if (duck) {
                val loud = voiceLevel(buffer, frames, channels, format)
                val target = if (loud > 0.04f) 0.3f else 1f
                // Down quickly, back up slowly.
                duckGain += (target - duckGain) * (if (target < duckGain) 0.35f else 0.04f)
            } else duckGain = 1f
            // Record stop: slows to a halt (the song's own take() slows by brakeLevel), then stops.
            if (braking) {
                brakeLevel = max(0f, brakeLevel - frames.toFloat() / (rate * 1.4f))
                if (brakeLevel <= 0f) {
                    braking = false
                    Thread({ stopNow(); brakeLevel = 1f }, "DeltacordJukeboxStop").apply { isDaemon = true }.start()
                }
            }
            val mv = volume * duckGain * (if (brakeLevel < 1f) kotlin.math.sqrt(brakeLevel) else 1f)
            val step = RATE.toFloat() / rate
            for (f in 0 until frames) {
                var g = mv
                // Fade in over the first moments of a song.
                if (fade && t.startedFresh) {
                    val into = (t.played - t.startSample).toFloat()
                    if (into < FADE_SAMPLES) g *= (into / FADE_SAMPLES).coerceIn(0f, 1f)
                }
                // Fade out before stopping.
                if (fadeOutLeft >= 0) g *= (fadeOutLeft.toFloat() / FADE_SAMPLES).coerceIn(0f, 1f)
                mixBuffer[f] *= g
                if (fadeOutLeft > 0) fadeOutLeft = max(0, fadeOutLeft - step.roundToInt())
            }
            if (fadeOutLeft == 0) {
                fadeOutLeft = -1
                Thread({ stopNow() }, "DeltacordJukeboxStop").apply { isDaemon = true }.start()
            }
        } else java.util.Arrays.fill(mixBuffer, 0, frames, 0f)
        mixEffects(mixBuffer, frames, rate)

        // Your voice: as set while something plays, as it is when only the voice changer is on.
        val keep = if (music || effects.isNotEmpty()) voice else 1f
        val fxOn = Fx.any()
        // Effects on the music only, unless they're on your voice too.
        if (fxOn && !voiceFx) for (f in 0 until frames) mixBuffer[f] = Fx.process(mixBuffer[f], rate)
        val io = Samples(buffer, format, channels)
        for (f in 0 until frames) {
            if (voiceFx) {
                val y = Fx.process(io.get(f, 0) * keep + mixBuffer[f], rate).coerceIn(-1f, 1f)
                for (c in 0 until channels) io.set(f, c, y)
            } else {
                for (c in 0 until channels) io.set(f, c, (io.get(f, c) * keep + mixBuffer[f]).coerceIn(-1f, 1f))
            }
        }

        if (hear) hearIt(frames, rate)
    }

    private fun clamp16(x: Float): Short = x.roundToInt().coerceIn(-32768, 32767).toShort()

    @Volatile private var advancing = false

    /** How loud the mic itself is in this read (0-1, roughly), before the music goes in. */
    private fun voiceLevel(buffer: Any?, frames: Int, channels: Int, format: Int): Float {
        var sum = 0.0
        val n = min(frames, 480)
        when (buffer) {
            is ByteBuffer -> {
                val b = buffer.duplicate().order(ByteOrder.nativeOrder())
                for (f in 0 until n) {
                    val v = if (format == AudioFormat.ENCODING_PCM_FLOAT) b.getFloat(f * channels * 4) else b.getShort(f * channels * 2) / 32768f
                    sum += v * v
                }
            }
            is ShortArray -> for (f in 0 until n) { val v = buffer[f * channels] / 32768f; sum += v * v }
            is FloatArray -> for (f in 0 until n) { val v = buffer[f * channels]; sum += v * v }
            is ByteArray -> for (f in 0 until n) {
                val i = f * channels * 2
                val v = ((buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)).toShort() / 32768f
                sum += v * v
            }
        }
        return if (n == 0) 0f else kotlin.math.sqrt(sum / n).toFloat()
    }

    /** Lets you hear the music too, quietly, without ever holding up Discord's mic thread. */
    private fun hearIt(frames: Int, rate: Int) {
        try {
            val out = monitor?.takeIf { it.sampleRate == rate } ?: run {
                monitor?.release()
                val size = max(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 5 * 2)
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                    .setAudioFormat(AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                    .setBufferSizeInBytes(size)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                    .also { monitor = it }
            }
            if (out.playState != AudioTrack.PLAYSTATE_PLAYING) out.play()
            if (monitorBuffer.size < frames) monitorBuffer = ShortArray(frames)
            // Quieter than what you send, so it doesn't drown out the call.
            val quiet = hearVolume
            for (f in 0 until frames) monitorBuffer[f] = clamp16(mixBuffer[f] * quiet * 32767f)
            out.write(monitorBuffer, 0, frames, AudioTrack.WRITE_NON_BLOCKING)
        } catch (e: Throwable) {
            hear = false
            Log.e(TAG, "Couldn't play the music to you; turned that off", e)
        }
    }

    /** Decodes a short file completely, to 48 kHz mono. */
    fun decodeWhole(path: String, maxSeconds: Int): FloatArray {
        val limit = RATE * maxSeconds
        var out = FloatArray(RATE)
        var n = 0
        decode(path, loop = false, stop = { n >= limit }) { samples, count ->
            val take = min(count, limit - n)
            if (n + take > out.size) out = out.copyOf(max(out.size * 2, n + take))
            System.arraycopy(samples, 0, out, n, take)
            n += take
        }
        return out.copyOf(n)
    }

    /**
     * Decodes [path] to 48 kHz mono, handing it over in pieces to [put], until the end (or, with
     * [loop], forever) or until [stop] says so. Returns the file's length in seconds.
     */
    fun decode(path: String, loop: Boolean, stop: () -> Boolean, onDuration: (Double) -> Unit = {}, startAt: Double = 0.0, put: (FloatArray, Int) -> Unit) {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            extractor = MediaExtractor().apply { setDataSource(path) }
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw Error("That file has no sound in it")
            extractor.selectTrack(index)
            if (startAt > 0) extractor.seekTo((startAt * 1_000_000).toLong(), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val format = extractor.getTrackFormat(index)
            if (format.containsKey(MediaFormat.KEY_DURATION)) onDuration(format.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            var srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floats = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var mono = FloatArray(8192)
            var resampled = FloatArray(8192)
            var pos = 0.0
            var prev = 0f

            while (!stop()) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val input = codec.getInputBuffer(i)!!
                        val size = extractor.readSampleData(input, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    srcRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    srcChannels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floats = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    continue
                }
                if (o < 0) continue
                val out = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                out.position(info.offset)
                val frames = info.size / (if (floats) 4 else 2) / max(1, srcChannels)
                if (mono.size < frames) mono = FloatArray(frames)
                // Down to one channel.
                for (f in 0 until frames) {
                    var sum = 0f
                    for (c in 0 until srcChannels) sum += if (floats) out.float else out.short / 32768f
                    mono[f] = sum / srcChannels
                }
                codec.releaseOutputBuffer(o, false)

                // To 48 kHz.
                val step = srcRate.toDouble() / RATE
                var n = 0
                val need = (frames / step).toInt() + 2
                if (resampled.size < need) resampled = FloatArray(need)
                while (pos < frames) {
                    val k = pos.toInt()
                    val a = if (k == 0) prev else mono[k - 1]
                    val b = mono[min(k, frames - 1)]
                    resampled[n++] = a + (b - a) * (pos - k).toFloat()
                    pos += step
                }
                pos -= frames
                if (frames > 0) prev = mono[frames - 1]
                put(resampled, n)

                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    if (!loop) break
                    extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    codec.flush()
                    inputDone = false
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
        }
    }

    /**
     * One song: decoded on its own thread into a small buffer of 48 kHz mono samples. Discord's
     * mic reads take from it; when it's full, decoding waits.
     */
    class Track(val path: String, val loop: Boolean, startAt: Double = 0.0) : Thread("DeltacordJukebox") {
        /** Plays backwards: the whole song is read first (up to four minutes), then played end to start. */
        val reverse = Fx.reverse
        @Volatile private var all: ShortArray? = null
        val ready get() = all != null
        /** Where (in 48 kHz samples) it started, so the time shown is right after a jump. */
        val startSample = (startAt * RATE).toLong()
        /** Started from the top (fades in) rather than jumped into. */
        val startedFresh = startAt <= 0.0
        private val seekTo = startAt
        private val ring = FloatArray(RATE * 2)
        private var readAt = 0
        private var writeAt = 0
        private var filled = 0
        private val lock = Object()
        @Volatile private var stopped = false
        @Volatile var done = false
        @Volatile var error: String? = null
        @Volatile var durationSec = 0.0
        /** Samples (at 48 kHz) taken so far, for the position shown. */
        @Volatile var played = startSample
        /** Where between two 48 kHz samples the last read ended (for other mic rates). */
        private var phase = 0.0
        private var last = 0f

        init {
            isDaemon = true
        }

        fun finish() {
            stopped = true
            synchronized(lock) { lock.notifyAll() }
            interrupt()
        }

        fun available(): Int {
            if (reverse) {
                val a = all ?: return if (done) 0 else 1
                return max(0L, a.size.toLong() - played).toInt()
            }
            return synchronized(lock) { filled }
        }

        /** Fills [out] with [frames] samples at [rate], silence where the song has nothing yet. */
        fun take(out: FloatArray, frames: Int, rate: Int) {
            val step = RATE.toDouble() / rate * Fx.speed * brakeLevel
            if (reverse) return takeBackwards(out, frames, step)
            synchronized(lock) {
                for (f in 0 until frames) {
                    phase += step
                    while (phase >= 1.0 && filled > 0) {
                        last = ring[readAt]
                        readAt = (readAt + 1) % ring.size
                        filled--
                        played++
                        phase -= 1.0
                    }
                    if (phase >= 1.0) phase = 0.0 // ran dry: wait for more
                    val next = if (filled > 0) ring[readAt] else last
                    out[f] = last + (next - last) * phase.toFloat()
                }
                lock.notifyAll()
            }
        }

        private fun takeBackwards(out: FloatArray, frames: Int, step: Double) {
            val a = all
            if (a == null || a.size < 2) {
                java.util.Arrays.fill(out, 0, frames, 0f)
                return
            }
            for (f in 0 until frames) {
                phase += step
                while (phase >= 1.0) {
                    played++
                    phase -= 1.0
                }
                var i = a.size - 1 - played.toInt()
                if (i < 1) {
                    if (loop) {
                        played = 0
                        i = a.size - 1
                    } else {
                        done = true
                        java.util.Arrays.fill(out, f, frames, 0f)
                        return
                    }
                }
                val x = a[i] / 32768f
                val y = a[i - 1] / 32768f
                out[f] = x + (y - x) * phase.toFloat()
            }
        }

        private fun put(samples: FloatArray, count: Int) {
            var i = 0
            synchronized(lock) {
                while (i < count && !stopped) {
                    if (filled == ring.size) {
                        lock.wait(200)
                        continue
                    }
                    ring[writeAt] = samples[i++]
                    writeAt = (writeAt + 1) % ring.size
                    filled++
                }
            }
        }

        override fun run() {
            try {
                if (reverse) {
                    // The whole song (up to four minutes), kept as 16-bit to save memory.
                    val limit = RATE * 240
                    var buf = ShortArray(RATE * 10)
                    var n = 0
                    decode(path, loop = false, stop = { stopped || n >= limit }) { samples, count ->
                        val take = min(count, limit - n)
                        if (n + take > buf.size) buf = buf.copyOf(min(limit, max(buf.size * 2, n + take)))
                        for (k in 0 until take) buf[n + k] = (samples[k] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                        n += take
                    }
                    if (stopped) return
                    durationSec = n.toDouble() / RATE
                    all = buf.copyOf(n)
                    // Played by take(); this thread just waits until it's over.
                    while (!stopped && !done) Thread.sleep(100)
                    return
                }
                decode(path, loop, stop = { stopped }, onDuration = { durationSec = it }, startAt = seekTo) { samples, count -> put(samples, count) }
            } catch (_: InterruptedException) {
            } catch (e: Throwable) {
                if (!stopped) {
                    error = e.message ?: "Couldn't play that file"
                    Log.e(TAG, "Couldn't play $path", e)
                }
            } finally {
                // Let what's left in the buffer play out, then it's done.
                while (!stopped && available() > 0) runCatching { sleep(100) }
                done = true
            }
        }
    }
}

/** Reads and writes a mic buffer's samples as -1..1, whatever form Discord read them in. */
private class Samples(val buffer: Any?, val format: Int, val channels: Int) {
    private val bytes = (buffer as? ByteBuffer)?.duplicate()?.order(ByteOrder.nativeOrder())
    private val floats = format == AudioFormat.ENCODING_PCM_FLOAT

    fun get(frame: Int, channel: Int): Float {
        val i = frame * channels + channel
        return when (buffer) {
            is ByteBuffer -> if (floats) bytes!!.getFloat(i * 4) else bytes!!.getShort(i * 2) / 32768f
            is ShortArray -> buffer[i] / 32768f
            is FloatArray -> buffer[i]
            is ByteArray -> ((buffer[i * 2].toInt() and 0xFF) or (buffer[i * 2 + 1].toInt() shl 8)).toShort() / 32768f
            else -> 0f
        }
    }

    fun set(frame: Int, channel: Int, v: Float) {
        val i = frame * channels + channel
        val s = (v * 32767f).roundToInt().coerceIn(-32768, 32767)
        when (buffer) {
            is ByteBuffer -> if (floats) bytes!!.putFloat(i * 4, v) else bytes!!.putShort(i * 2, s.toShort())
            is ShortArray -> buffer[i] = s.toShort()
            is FloatArray -> buffer[i] = v
            is ByteArray -> {
                buffer[i * 2] = (s and 0xFF).toByte()
                buffer[i * 2 + 1] = (s shr 8).toByte()
            }
        }
    }
}

/**
 * The Jukebox's fun effects. Speed and backwards change how songs are played; the rest change
 * the sound, one sample at a time, on the music (or on the music and your voice).
 */
private object Fx {
    @Volatile var speed = 1.0
    @Volatile var reverse = false
    @Volatile var echo = false
    @Volatile var crush = false
    @Volatile var robot = false
    @Volatile var radio = false
    @Volatile var underwater = false
    @Volatile var bass = false
    @Volatile var wobble = false
    @Volatile var voiceToo = false

    fun any() = echo || crush || robot || radio || underwater || bass || wobble

    private val echoLine = FloatArray(48_000)
    private var echoAt = 0
    private var bassLow = 0f
    private var radioLow = 0f
    private var radioHigh = 0f
    private var water1 = 0f
    private var water2 = 0f
    private var held = 0f
    private var holdLeft = 0
    private var t = 0.0

    /** How much a one-pole low-pass moves towards the input at cutoff [hz]. */
    private fun pole(hz: Float, rate: Int) = 1f - kotlin.math.exp(-2f * Math.PI.toFloat() * hz / rate)

    fun process(input: Float, rate: Int): Float {
        var x = input
        t += 1.0 / rate
        if (t > 1000) t -= 1000
        if (bass) {
            bassLow += (x - bassLow) * pole(160f, rate)
            x += bassLow * 1.6f
        }
        if (radio) {
            radioHigh += (x - radioHigh) * pole(320f, rate)
            val band = x - radioHigh
            radioLow += (band - radioLow) * pole(2800f, rate)
            x = radioLow * 1.8f
        }
        if (underwater) {
            water1 += (x - water1) * pole(420f, rate)
            water2 += (water1 - water2) * pole(420f, rate)
            x = water2 * 1.3f
        }
        if (crush) {
            // 8-bit: an eighth of the samples, in 16 steps.
            if (holdLeft-- <= 0) {
                held = kotlin.math.round(x * 8f) / 8f
                holdLeft = rate / 8000
            }
            x = held
        }
        if (robot) x *= kotlin.math.sin(2.0 * Math.PI * 70.0 * t).toFloat() * 1.5f
        if (wobble) x *= 0.6f + 0.4f * kotlin.math.sin(2.0 * Math.PI * 5.5 * t).toFloat()
        if (echo) {
            val delay = rate * 28 / 100
            val back = echoLine[(echoAt - delay + echoLine.size) % echoLine.size]
            echoLine[echoAt] = x + back * 0.42f
            echoAt = (echoAt + 1) % echoLine.size
            x += back * 0.55f
        }
        return x
    }
}
