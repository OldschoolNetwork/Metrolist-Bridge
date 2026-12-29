package com.metrolist.android.playback

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*

/** A private display showing only our Compose presentation. Never mirrors the handset. */
internal class StageWindow(
    service: MusicService,
    display: android.view.Display,
) : Presentation(service, display), SavedStateRegistryOwner, ViewModelStoreOwner, OnBackPressedDispatcherOwner {
    private val owner = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = owner
    private val controller = SavedStateRegistryController.create(this)
    override val savedStateRegistry get() = controller.savedStateRegistry
    override val viewModelStore = ViewModelStore()
    override val onBackPressedDispatcher = OnBackPressedDispatcher()
    private val content = ComposeView(context)

    init {
        controller.performAttach()
        controller.performRestore(null)
        owner.currentState = Lifecycle.State.CREATED
        val decor = checkNotNull(window).decorView
        decor.setViewTreeLifecycleOwner(this)
        decor.setViewTreeViewModelStoreOwner(this)
        decor.setViewTreeSavedStateRegistryOwner(this)
        decor.setViewTreeOnBackPressedDispatcherOwner(this)
        content.setContent { StageScreen(service) }
        setContentView(content)
    }

    // Surface encoders are allowed to repeat a static picture only once.
    // Keep producing frames (and thus HLS keyframes) even while paused, with
    // animations disabled or before any song has been loaded.
    private val refresh = object : Runnable {
        override fun run() {
            if (!isShowing) return
            window?.decorView?.invalidate()
            content.postDelayed(this, 100L)
        }
    }

    fun present() {
        window?.let {
            it.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
            it.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(it, false)
        }
        show()
        window?.apply {
            setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            androidx.core.view.WindowCompat.getInsetsController(this, decorView)
                .hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        owner.currentState = Lifecycle.State.RESUMED
        content.post(refresh)
    }

    fun destroy() {
        if (owner.currentState == Lifecycle.State.DESTROYED) return
        content.removeCallbacks(refresh)
        content.disposeComposition()
        owner.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
        dismiss()
    }
}

internal class StageEncoder(private val service: MusicService, private val hls: StageHls, private val compact: Boolean) : Closeable {
    private var window: StageWindow? = null
    private var display: VirtualDisplay? = null
    private var surface: Surface? = null
    private var avc: MediaCodec? = null
    private var aac: MediaCodec? = null
    private var startUs = 0L

    private data class Picture(val width: Int, val height: Int, val density: Int, val bitrate: Int)

    private fun configureVideo(size: Picture): MediaCodec {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_BIT_RATE, size.bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 40_000L)
                if (Build.VERSION.SDK_INT >= 29) {
                    setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, 30f)
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
            return codec
        } catch (e: Exception) {
            runCatching { surface?.release() }
            surface = null
            runCatching { codec.release() }
            throw e
        }
    }

    suspend fun run(): Unit = coroutineScope {
        // Increase the render density as well so the 1280 x 720 dp layout is preserved.
        val hd = Picture(1280, 720, 160, 2_700_000)
        var size = if (compact) hd else Picture(1920, 1080, 240, 5_000_000)
        val video = try {
            configureVideo(size)
        } catch (e: Exception) {
            android.util.Log.w("MetrolistTV", "Full HD encoder unavailable: " + e.javaClass.simpleName)
            if (compact) throw e
            size = hd
            configureVideo(size)
        }
        hls.describe(size.width, size.height, size.bitrate)
        avc = video
        val target = checkNotNull(surface)
        android.util.Log.i("MetrolistTV", "Stream resolution " + size.width + "x" + size.height)
        val audio = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { aac = it }
        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48000, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
        }
        audio.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audio.start()
        withContext(Dispatchers.Main.immediate) {
            val manager = checkNotNull(service.getSystemService(DisplayManager::class.java))
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            val screen = checkNotNull(manager.createVirtualDisplay("Metrolist TV", size.width, size.height, size.density, target, flags))
            display = screen
            window = StageWindow(service,screen.display).also { it.present() }
        }
        startUs = System.nanoTime()/1000
        launch(Dispatchers.IO) { encodeSound(audio) }
        launch(Dispatchers.IO) { encodePicture(video) }
        awaitCancellation()
    }

    private suspend fun encodeSound(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        val frame = ShortArray(2048)
        var samples = 0L
        var lastAudio = System.nanoTime()
        while (currentCoroutineContext().isActive) {
            val pts = samples*1_000_000/48000
            val wait = startUs + pts - System.nanoTime()/1000
            if (wait > 1000) delay(wait/1000)
            val input = codec.dequeueInputBuffer(5000)
            if (input >= 0) {
                StageAudio.read(frame)
                val dest = checkNotNull(codec.getInputBuffer(input))
                dest.clear()
                dest.order(ByteOrder.nativeOrder()).asShortBuffer().put(frame)
                codec.queueInputBuffer(input,0,4096,pts,0)
                samples += 1024
            }
            while (true) {
                val slot = codec.dequeueOutputBuffer(info,0)
                if (slot < 0) break
                try {
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        hls.audio(checkNotNull(codec.getOutputBuffer(slot)).bytes(),info.presentationTimeUs)
                        lastAudio = System.nanoTime()
                    }
                } finally { codec.releaseOutputBuffer(slot,false) }
            }
            check(System.nanoTime()-lastAudio < 6_000_000_000L)
        }
    }

    private fun ByteBuffer.bytes() = ByteArray(remaining()).also { get(it) }

    private fun annex(data: ByteArray): ByteArray {
        if (data.size < 4 || data[0].toInt()==0 && data[1].toInt()==0 &&
            (data[2].toInt()==1 || data[2].toInt()==0 && data[3].toInt()==1)) return data
        val source = ByteBuffer.wrap(data)
        while (source.remaining() >= 4) {
            val size = source.int
            if (size <= 0 || size > source.remaining()) return data
            source.putInt(source.position()-4,1)
            source.position(source.position()+size)
        }
        return data
    }

    private suspend fun encodePicture(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        var config = ByteArray(0)
        var adjust: Long? = null
        var keyTime = -1L
        var lastRequest = -500_000L
        var holding = false
        var lastVideoUs = 0L
        while (currentCoroutineContext().isActive) {
            val elapsedUs = System.nanoTime() / 1000 - startUs
            check(hls.holdingPicture || elapsedUs - lastVideoUs < 6_000_000L) { "No usable AVC picture" }
            if (hls.holdingPicture && !holding) {
                holding = true
                android.util.Log.i("MetrolistTV", "Display stalled, continuing on the audio clock")
            }
            if (holding && elapsedUs - lastRequest >= 500_000L) {
                codec.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
                lastRequest = elapsedUs
            }
            when (val index = codec.dequeueOutputBuffer(info,15000)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val fmt = codec.outputFormat
                    config = listOf("csd-0","csd-1").mapNotNull { fmt.getByteBuffer(it)?.duplicate()?.bytes() }
                        .fold(ByteArray(0)) { result, nal -> result + annex(nal) }
                }
                else -> if (index >= 0) {
                    try {
                        if (info.size == 0) continue
                        val bytes = annex(checkNotNull(codec.getOutputBuffer(index)).bytes())
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            if (config.isEmpty()) config = bytes
                            continue
                        }
                        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        val now = System.nanoTime()/1000 - startUs
                        if (holding && !key) continue
                        val offset = if (holding) now - info.presentationTimeUs else adjust ?: (now - info.presentationTimeUs)
                        adjust = offset
                        val pts = info.presentationTimeUs + offset
                        if (key) keyTime = pts
                        if (pts - keyTime >= 500_000L && now - lastRequest >= 350_000L) {
                            codec.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0) })
                            lastRequest = now
                        }
                        hls.video(if (key) config+bytes else bytes,pts,key)
                        if (keyTime >= 0L) lastVideoUs = now
                        if (holding && !hls.holdingPicture) {
                            holding = false
                            android.util.Log.i("MetrolistTV", "Display resumed on a new key frame")
                        }
                    } finally { codec.releaseOutputBuffer(index,false) }
                }
            }
        }
    }

    // Called on the main thread after both codec drain jobs have terminated.
    override fun close() {
        runCatching { window?.destroy() }
        runCatching { display?.release() }
        runCatching { surface?.release() }
        runCatching { avc?.release() }
        runCatching { aac?.release() }
    }
}
