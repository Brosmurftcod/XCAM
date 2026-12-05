package com.xcam.camera.gpu

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.view.Surface
import com.xcam.camera.stabilization.WarpParameters
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.sin

/**
 * OpenGL ES 3.0 GPU Warp Renderer for XCAM Horizon Lock 360°.
 *
 * Consumes frames from the physical Ultra-Wide camera via an external OES SurfaceTexture,
 * applies real-time 360° roll rotation, pitch/yaw pan compensation, rolling-shutter row skew,
 * and strict inscribed-rectangle UV scaling (zero black borders), then presents to:
 *  1) Preview EGLSurface (screen)
 *  2) Optional Encoder EGLSurface (MediaCodec 1920x1080 Extreme Lock video recording)
 */
class HorizonWarpRenderer(
    private val sourceWidth: Int,
    private val sourceHeight: Int
) {
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var previewEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoderEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var programId: Int = 0
    private var oesTextureId: Int = 0
    private var cameraSurfaceTexture: SurfaceTexture? = null
    private var cameraInputSurface: Surface? = null

    private var uTexMatrixLoc = -1
    private var uSrcAspectLoc = -1
    private var uUvScaleLoc = -1
    private var uPanLoc = -1
    private var uCosSinLoc = -1
    private var uSkewLoc = -1
    private var uMirrorLoc = -1

    private val stMatrix = FloatArray(16)
    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(FULLSCREEN_QUAD.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(FULLSCREEN_QUAD)
        .apply { position(0) }

    fun initialize(previewSurface: Surface): Surface {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            "EGL14 initialization failed."
        }

        val attribList = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)) {
            "Unable to select recordable OpenGL ES 3.0 EGLConfig."
        }
        eglConfig = configs[0]

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        previewEglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay, eglConfig, previewSurface, intArrayOf(EGL14.EGL_NONE), 0
        )
        makeCurrent(previewEglSurface)

        programId = compileProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        uTexMatrixLoc = GLES30.glGetUniformLocation(programId, "uTexMatrix")
        uSrcAspectLoc = GLES30.glGetUniformLocation(programId, "uSrcAspect")
        uUvScaleLoc = GLES30.glGetUniformLocation(programId, "uUvScale")
        uPanLoc = GLES30.glGetUniformLocation(programId, "uPan")
        uCosSinLoc = GLES30.glGetUniformLocation(programId, "uCosSin")
        uSkewLoc = GLES30.glGetUniformLocation(programId, "uSkew")
        uMirrorLoc = GLES30.glGetUniformLocation(programId, "uMirror")

        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        oesTextureId = texIds[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(oesTextureId).apply {
            setDefaultBufferSize(sourceWidth, sourceHeight)
        }
        cameraSurfaceTexture = st
        return Surface(st).also { cameraInputSurface = it }
    }

    fun getSurfaceTexture(): SurfaceTexture? = cameraSurfaceTexture

    fun attachEncoderSurface(surface: Surface?) {
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            encoderEglSurface = EGL14.EGL_NO_SURFACE
        }
        if (surface != null && eglConfig != null) {
            encoderEglSurface = EGL14.eglCreateWindowSurface(
                eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0
            )
        }
    }

    /**
     * Pulls latest Ultra-Wide OES frame and renders warped output to preview and optional 1080p encoder.
     */
    fun drawFrame(
        warp: WarpParameters,
        previewWidth: Int,
        previewHeight: Int,
        encoderWidth: Int = 1920,
        encoderHeight: Int = 1080
    ): Long {
        val st = cameraSurfaceTexture ?: return 0L
        makeCurrent(previewEglSurface)
        st.updateTexImage()
        st.getTransformMatrix(stMatrix)
        val tsNs = st.timestamp

        renderPass(previewWidth, previewHeight, warp)
        EGL14.eglSwapBuffers(eglDisplay, previewEglSurface)

        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            makeCurrent(encoderEglSurface)
            renderPass(encoderWidth, encoderHeight, warp)
            EGLExt.eglPresentationTimeANDROID(eglDisplay, encoderEglSurface, tsNs)
            EGL14.eglSwapBuffers(eglDisplay, encoderEglSurface)
        }
        return tsNs
    }

    private fun renderPass(viewportW: Int, viewportH: Int, warp: WarpParameters) {
        GLES30.glViewport(0, 0, viewportW, viewportH)
        GLES30.glUseProgram(programId)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)

        GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, stMatrix, 0)
        GLES30.glUniform1f(uSrcAspectLoc, sourceWidth.toFloat() / sourceHeight.toFloat().coerceAtLeast(1f))
        GLES30.glUniform2f(uUvScaleLoc, warp.uvScaleX, warp.uvScaleY)
        GLES30.glUniform2f(uPanLoc, warp.panX, warp.panY)
        GLES30.glUniform2f(uCosSinLoc, cos(warp.rollRad), sin(warp.rollRad))
        GLES30.glUniform2f(uSkewLoc, warp.rollingShutterSkewX, warp.rollingShutterSkewY)
        GLES30.glUniform1f(uMirrorLoc, if (warp.mirrorHorizontal) 1f else 0f)

        quadBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        quadBuffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun makeCurrent(surface: EGLSurface) {
        EGL14.eglMakeCurrent(eglDisplay, surface, surface, eglContext)
    }

    fun release() {
        cameraInputSurface?.release()
        cameraInputSurface = null
        cameraSurfaceTexture?.release()
        cameraSurfaceTexture = null
        if (programId != 0) {
            GLES30.glDeleteProgram(programId)
            programId = 0
        }
        if (oesTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
        if (encoderEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, encoderEglSurface)
            encoderEglSurface = EGL14.EGL_NO_SURFACE
        }
        if (previewEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, previewEglSurface)
            previewEglSurface = EGL14.EGL_NO_SURFACE
        }
        if (eglContext != EGL14.EGL_NO_CONTEXT) {
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            eglContext = EGL14.EGL_NO_CONTEXT
        }
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglTerminate(eglDisplay)
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
    }

    private fun compileProgram(vs: String, fs: String): Int {
        val vShader = compileShader(GLES30.GL_VERTEX_SHADER, vs)
        val fShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fs)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vShader)
        GLES30.glAttachShader(prog, fShader)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vShader)
        GLES30.glDeleteShader(fShader)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        check(status[0] == GLES30.GL_TRUE) {
            "GLES30 program link failed: ${GLES30.glGetProgramInfoLog(prog)}"
        }
        return prog
    }

    private fun compileShader(type: Int, source: String): Int {
        val id = GLES30.glCreateShader(type)
        GLES30.glShaderSource(id, source)
        GLES30.glCompileShader(id)
        val status = IntArray(1)
        GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, status, 0)
        check(status[0] == GLES30.GL_TRUE) {
            "GLES30 shader compile failed: ${GLES30.glGetShaderInfoLog(id)}"
        }
        return id
    }

    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private val FULLSCREEN_QUAD = floatArrayOf(
            // x, y, u, v
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f
        )

        private const val VERTEX_SHADER = """
            #version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            out vec2 vUv;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vUv = aUv;
            }
        """

        private const val FRAGMENT_SHADER = """
            #version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;

            uniform samplerExternalOES sTexture;
            uniform mat4 uTexMatrix;
            uniform float uSrcAspect;
            uniform vec2 uUvScale;
            uniform vec2 uPan;
            uniform vec2 uCosSin;
            uniform vec2 uSkew;
            uniform float uMirror;

            in vec2 vUv;
            out vec4 fragColor;

            void main() {
                vec2 uv = vUv;
                if (uMirror > 0.5) {
                    uv.x = 1.0 - uv.x;
                }

                // Centered coordinates scaled to the inscribed zero-border rectangle
                vec2 centered = (uv - 0.5) * uUvScale;

                // Row-wise rolling shutter skew compensation
                float rowNorm = uv.y - 0.5;
                centered += uSkew * rowNorm;

                // Aspect-correct rotation around optical center for exact 360° horizon leveling
                vec2 metric = vec2(centered.x * uSrcAspect, centered.y);
                vec2 rotated = vec2(
                    metric.x * uCosSin.x - metric.y * uCosSin.y,
                    metric.x * uCosSin.y + metric.y * uCosSin.x
                );
                vec2 srcUv = vec2(rotated.x / uSrcAspect, rotated.y) + 0.5 + uPan;

                // Strict safety clamp inside valid sensor texels (never expose black borders)
                srcUv = clamp(srcUv, vec2(0.001), vec2(0.999));

                vec2 finalUv = (uTexMatrix * vec4(srcUv, 0.0, 1.0)).xy;
                fragColor = texture(sTexture, finalUv);
            }
        """
    }
}
