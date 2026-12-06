package com.xcam.camera.gpu

import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.xcam.camera.stabilization.HorizonLockEngine
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Threaded OpenGL ES 3.0 Horizon Lock pipeline (Stage 4 fix).
 *
 * Bridges Camera2 Ultra-Wide output directly into [HorizonWarpRenderer] on a dedicated
 * GL thread (`XCAM-GLWarpThread`), computes timestamp-synchronized warp parameters via
 * [HorizonLockEngine] for every frame, and swaps leveled frames to BOTH:
 *  1) Live Preview Surface (TextureView)
 *  2) Optional MediaRecorder Encoder Surface (recorded video is genuinely horizon-leveled!)
 */
class HorizonWarpPipeline(
    private val horizonLockEngine: HorizonLockEngine
) {
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null
    private var renderer: HorizonWarpRenderer? = null

    @Volatile
    private var previewWidth = 1080
    @Volatile
    private var previewHeight = 1920
    @Volatile
    private var encoderWidth = 1920
    @Volatile
    private var encoderHeight = 1080
    @Volatile
    private var isRunning = false

    /**
     * Initializes the EGL context on the GL thread and returns the Camera2 input [Surface]
     * backed by the renderer's external OES SurfaceTexture.
     */
    fun start(
        previewSurface: Surface,
        sourceWidth: Int,
        sourceHeight: Int,
        previewW: Int,
        previewH: Int,
        encoderSurface: Surface? = null,
        encW: Int = 1920,
        encH: Int = 1080
    ): Surface {
        stop()
        previewWidth = previewW.coerceAtLeast(1)
        previewHeight = previewH.coerceAtLeast(1)
        encoderWidth = encW.coerceAtLeast(1)
        encoderHeight = encH.coerceAtLeast(1)

        val thread = HandlerThread("XCAM-GLWarpThread", Thread.MAX_PRIORITY).apply { start() }
        val handler = Handler(thread.looper)
        glThread = thread
        glHandler = handler

        var inputSurface: Surface? = null
        var initError: Throwable? = null
        val latch = CountDownLatch(1)

        handler.post {
            try {
                val r = HorizonWarpRenderer(sourceWidth, sourceHeight)
                val surf = r.initialize(previewSurface)
                if (encoderSurface != null) {
                    r.attachEncoderSurface(encoderSurface)
                }
                r.getSurfaceTexture()?.setOnFrameAvailableListener({ st ->
                    if (!isRunning) return@setOnFrameAvailableListener
                    val warp = horizonLockEngine.computeWarpForFrame(st.timestamp)
                    r.drawFrame(
                        warp = warp,
                        previewWidth = previewWidth,
                        previewHeight = previewHeight,
                        encoderWidth = encoderWidth,
                        encoderHeight = encoderHeight
                    )
                }, handler)
                renderer = r
                inputSurface = surf
                isRunning = true
            } catch (t: Throwable) {
                initError = t
            } finally {
                latch.countDown()
            }
        }

        latch.await(2500, TimeUnit.MILLISECONDS)
        initError?.let { throw it }
        return inputSurface ?: error("Failed to initialize HorizonWarpPipeline input Surface.")
    }

    fun updatePreviewViewport(width: Int, height: Int) {
        previewWidth = width.coerceAtLeast(1)
        previewHeight = height.coerceAtLeast(1)
    }

    fun setEncoderSurface(surface: Surface?, encW: Int = 1920, encH: Int = 1080) {
        encoderWidth = encW.coerceAtLeast(1)
        encoderHeight = encH.coerceAtLeast(1)
        glHandler?.post {
            renderer?.attachEncoderSurface(surface)
        }
    }

    fun stop() {
        isRunning = false
        val handler = glHandler
        val latch = CountDownLatch(1)
        if (handler != null) {
            handler.post {
                runCatching { renderer?.release() }
                renderer = null
                latch.countDown()
            }
            latch.await(1500, TimeUnit.MILLISECONDS)
        }
        glThread?.quitSafely()
        runCatching { glThread?.join(1000) }
        glThread = null
        glHandler = null
    }
}
