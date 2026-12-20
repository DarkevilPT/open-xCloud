package com.openxcloud.video

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.ArrayDeque

/**
 * The Vulkan path: WebRTC's hardware decoder hands its frames to a GL renderer that draws them into
 * an [ImageReader] whose images are GPU-shareable hardware buffers, and each buffer goes to the
 * native compositor as its one full-screen window. That is what makes frame generation possible —
 * the compositor can interpolate between real frames, which nothing on the GL path can.
 *
 * The standard [org.webrtc.SurfaceViewRenderer] path stays available and is what this falls back
 * to when the device has no usable Vulkan driver.
 */
class VulkanVideoSink(
    eglBase: EglBase,
    private val log: (String) -> Unit,
) : VideoSink {

    companion object {
        init {
            System.loadLibrary("vulkan_renderer")
        }

        const val FG_OFF = "OFF"
        const val FG_X2 = "X2"
        private const val ENGINE_WINFG = 1
        private const val FLOW_SCALE = 0.75f

        fun isSupported(): Boolean = runCatching {
            System.loadLibrary("vulkan_renderer")
            true
        }.getOrDefault(false)
    }

    private external fun nativeCreate(surface: Surface, videoW: Int, videoH: Int): Long
    private external fun nativeResize(handle: Long, w: Int, h: Int)
    private external fun nativeSetTransform(handle: Long, ox: Float, oy: Float, sx: Float, sy: Float)
    private external fun nativeFrame(handle: Long, buffer: HardwareBuffer, w: Int, h: Int)
    private external fun nativeFrameGen(
        handle: Long,
        engine: Int,
        multiplier: Int,
        flowScale: Float,
        refreshHz: Float,
        model: Int,
        preset: Int,
        lsfgCache: String?,
    )
    private external fun nativeSetSwapRB(handle: Long, swap: Boolean)
    private external fun nativeEffects(
        handle: Long,
        brightness: Float,
        contrast: Float,
        gamma: Float,
        saturation: Float,
        cas: Int,
        deband: Int,
        fxaa: Boolean,
        toon: Boolean,
        crt: Boolean,
        ntsc: Boolean,
    )
    private external fun nativeSetPresentMode(handle: Long, mode: Int)
    private external fun nativeStats(handle: Long): FloatArray
    private external fun nativeDestroy(handle: Long)

    private val lock = Any()
    private val egl = EglRenderer("openxcloud-vulkan").apply {
        init(eglBase.eglBaseContext, EglBase.CONFIG_RGBA, GlRectDrawer())
    }
    private val readerThread = HandlerThread("openxcloud-frames").apply { start() }
    private val readerHandler = Handler(readerThread.looper)
    private var reader: ImageReader? = null
    private var readerW = 0
    private var readerH = 0

    /** Images still being composited: the oldest goes back to the reader once two newer arrived. */
    private val held = ArrayDeque<Image>()
    private var handle = 0L
    private var surface: Surface? = null
    private var surfaceW = 0
    private var surfaceH = 0
    private var videoW = 0
    private var videoH = 0

    @Volatile private var frameGen = FG_OFF
    @Volatile private var refreshHz = 60f
    @Volatile private var fit = "fit"

    /** Colour grade and sharpening, as the compositor's own shader passes take them. */
    @Volatile private var sharpness = 0
    @Volatile private var saturation = 100
    @Volatile private var contrast = 0

    var frames = 0L
        private set

    /** False once a surface was offered and the driver could not build a compositor for it. */
    @Volatile var failed = false
        private set

    /** Called once, on the frame thread, if the driver refuses to build a compositor. */
    @Volatile var onUnavailable: (() -> Unit)? = null

    fun setSurface(target: Surface?, width: Int, height: Int, displayRefreshHz: Float) = synchronized(lock) {
        refreshHz = displayRefreshHz
        if (target == null) {
            destroyRenderer()
            surface = null
            return@synchronized
        }
        val changed = target !== surface
        surface = target
        surfaceW = width
        surfaceH = height
        if (changed) destroyRenderer()
        if (handle != 0L) {
            nativeResize(handle, width, height)
            applyTransform()
        }
    }

    fun setFit(mode: String) {
        fit = mode
        synchronized(lock) { applyTransform() }
    }

    fun setEffects(sharpnessPercent: Int, saturationPercent: Int, contrastPercent: Int) {
        sharpness = sharpnessPercent.coerceIn(0, 100)
        saturation = saturationPercent.coerceIn(0, 200)
        contrast = contrastPercent.coerceIn(-100, 100)
        synchronized(lock) { if (handle != 0L) applyEffects() }
    }

    private fun applyEffects() {
        // CAS takes 0-100; the grade is brightness/contrast -100..100, gamma 0.5-3, saturation 0-200%.
        nativeEffects(
            handle,
            0f,
            contrast.toFloat(),
            1f,
            saturation.toFloat(),
            sharpness,
            0,
            false,
            false,
            false,
            false,
        )
    }

    fun setFrameGeneration(mode: String) {
        // Re-applying the same mode on every surface change only floods the log.
        if (mode == frameGen) return
        frameGen = mode
        synchronized(lock) { if (handle != 0L) applyFrameGen() }
    }

    override fun onFrame(frame: VideoFrame) {
        val w = frame.rotatedWidth
        val h = frame.rotatedHeight
        synchronized(lock) { if (w != readerW || h != readerH) startReader(w, h) }
        egl.onFrame(frame)
    }

    private fun startReader(w: Int, h: Int) {
        val old = reader
        if (old != null) egl.releaseEglSurface { }
        held.forEach { runCatching { it.close() } }
        held.clear()
        old?.close()
        readerW = w
        readerH = h
        val next = ImageReader.newInstance(
            w,
            h,
            PixelFormat.RGBA_8888,
            4,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        next.setOnImageAvailableListener({ r -> onImage(r) }, readerHandler)
        reader = next
        egl.createEglSurface(next.surface)
        log("vulkan frames ${w}x$h")
    }

    private fun onImage(r: ImageReader) {
        val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return
        synchronized(lock) {
            if (r !== reader) {
                image.close()
                return
            }
            if (image.width != videoW || image.height != videoH || handle == 0L) {
                startRenderer(image.width, image.height)
            }
            val buffer = image.hardwareBuffer
            if (handle != 0L && buffer != null) {
                nativeFrame(handle, buffer, image.width, image.height)
                frames++
            }
            buffer?.close()
            held.addLast(image)
            while (held.size > 2) held.removeFirst().close()
        }
    }

    private fun startRenderer(w: Int, h: Int) {
        destroyRenderer()
        val target = surface ?: return
        handle = nativeCreate(target, w, h)
        if (handle == 0L) {
            failed = true
            log("vulkan renderer could not start (${w}x$h on ${surfaceW}x$surfaceH)")
            onUnavailable?.let { callback ->
                onUnavailable = null
                readerHandler.post(callback)
            }
            return
        }
        videoW = w
        videoH = h
        nativeSetSwapRB(handle, true)
        nativeResize(handle, surfaceW, surfaceH)
        applyTransform()
        applyFrameGen()
        applyEffects()
        log("vulkan renderer ${w}x$h on ${surfaceW}x$surfaceH")
    }

    private fun applyTransform() {
        if (handle == 0L || videoW == 0 || surfaceW == 0) return
        val sx = surfaceW.toFloat() / videoW
        val sy = surfaceH.toFloat() / videoH
        val (scaleX, scaleY) = when (fit) {
            "stretch" -> sx to sy
            "fill" -> maxOf(sx, sy).let { it to it }
            else -> minOf(sx, sy).let { it to it }
        }
        val viewW = videoW * scaleX
        val viewH = videoH * scaleY
        val offX = (surfaceW - viewW) / 2f
        val offY = (surfaceH - viewH) / 2f
        nativeSetTransform(handle, videoW * offX / surfaceW, videoH * offY / surfaceH, viewW / surfaceW, viewH / surfaceH)
    }

    private fun applyFrameGen() {
        val cap = refreshHz
        if (frameGen == FG_X2) {
            nativeFrameGen(handle, ENGINE_WINFG, 2, FLOW_SCALE, cap, 0, 2, null)
            // Generated frames are paced through FIFO, as the compositor expects while multiplying.
            nativeSetPresentMode(handle, 2)
            log("frame generation on, target ${cap.toInt()} fps")
        } else {
            nativeFrameGen(handle, ENGINE_WINFG, 0, FLOW_SCALE, cap, 0, 2, null)
            log("frame generation off")
        }
    }

    /** {accepted, planned, sourceFps, presentedFps, thermal, chainMsPerGen}; null without a renderer. */
    fun stats(): FloatArray? = synchronized(lock) { if (handle != 0L) nativeStats(handle) else null }

    fun isActive(): Boolean = synchronized(lock) { handle != 0L }

    /**
     * What the compositor is actually doing, for the diagnostics: a created compositor is not the
     * same as one that is presenting frames.
     */
    fun summary(): String = synchronized(lock) {
        if (handle == 0L) {
            return when {
                failed -> "vulkan: driver refused the compositor"
                surface == null -> "vulkan: no surface yet"
                frames == 0L -> "vulkan: waiting for the first frame"
                else -> "vulkan: frames but no compositor"
            }
        }
        val stats = runCatching { nativeStats(handle) }.getOrNull()
            ?: return "vulkan: no stats"
        if (stats.size < 4) return "vulkan: no stats"
        String.format(
            java.util.Locale.US,
            "vulkan accepted=%d planned=%d source=%.1ffps presented=%.1ffps fg=%s",
            stats[0].toInt(),
            stats[1].toInt(),
            stats[2],
            stats[3],
            if (frameGen == FG_X2) "x2" else "off",
        )
    }

    /** True only when the compositor has taken frames and put at least one on screen. */
    fun isPresenting(): Boolean = synchronized(lock) {
        if (handle == 0L) return false
        val stats = runCatching { nativeStats(handle) }.getOrNull() ?: return false
        stats.size >= 4 && stats[0] > 0f && stats[3] > 0f
    }

    private fun destroyRenderer() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
        videoW = 0
        videoH = 0
    }

    fun release() {
        runCatching { egl.release() }
        synchronized(lock) {
            held.forEach { runCatching { it.close() } }
            held.clear()
            runCatching { reader?.close() }
            reader = null
            readerW = 0
            readerH = 0
            destroyRenderer()
        }
        readerThread.quitSafely()
    }
}
