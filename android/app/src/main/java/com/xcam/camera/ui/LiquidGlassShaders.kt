package com.xcam.camera.ui

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Optical Liquid Glass AGSL RuntimeShader (Android 13+ / API 33–36, Adreno 750 GPU).
 *
 * Implements:
 * - Signed-distance rounded-rect lens bezel normal field
 * - Snell-inspired edge refraction UV bending
 * - Subtle RGB chromatic dispersion near curved rims
 * - Dynamic Fresnel specular highlight driven by a virtual directional light
 * - Chained Gaussian RenderEffect blur for realistic frosted optical depth
 */
object LiquidGlassShaders {

    const val LIQUID_GLASS_AGSL = """
        uniform shader content;
        uniform float2 resolution;
        uniform float cornerRadius;
        uniform float refractionStrength;
        uniform float chromaticAberration;
        uniform float tiltX;
        uniform float tiltY;

        float sdRoundedRect(float2 p, float2 b, float r) {
            float2 q = abs(p) - b + float2(r);
            return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
        }

        half4 main(float2 fragCoord) {
            float2 halfSize = max(resolution * 0.5, float2(1.0));
            float r = min(cornerRadius, min(halfSize.x, halfSize.y));
            float2 p = fragCoord - halfSize;
            float dist = sdRoundedRect(p, halfSize, r);

            // Normalized edge band [0 = interior, 1 = rim]
            float bezelWidth = max(min(halfSize.x, halfSize.y) * 0.42, 6.0);
            float rimFactor = clamp(1.0 + dist / bezelWidth, 0.0, 1.0);
            float lensCurve = rimFactor * rimFactor * (3.0 - 2.0 * rimFactor);

            // Finite-difference normal along rounded bezel
            float eps = 1.5;
            float gx = sdRoundedRect(p + float2(eps, 0.0), halfSize, r) - sdRoundedRect(p - float2(eps, 0.0), halfSize, r);
            float gy = sdRoundedRect(p + float2(0.0, eps), halfSize, r) - sdRoundedRect(p - float2(0.0, eps), halfSize, r);
            float2 normal2 = normalize(float2(gx, gy) + float2(1e-4));

            // Chromatic edge refraction displacement
            float2 refractOffset = -normal2 * lensCurve * refractionStrength;
            float2 caShift = normal2 * lensCurve * chromaticAberration;

            half4 cR = content.eval(fragCoord + refractOffset + caShift);
            half4 cG = content.eval(fragCoord + refractOffset);
            half4 cB = content.eval(fragCoord + refractOffset - caShift);
            half4 refracted = half4(cR.r, cG.g, cB.b, cG.a);

            // Virtual directional specular + Fresnel rim reflection modulated by device IMU tilt
            float3 n3 = normalize(float3(normal2 * lensCurve * 0.85, sqrt(max(1.0 - lensCurve * lensCurve * 0.72, 0.05))));
            float3 lightDir = normalize(float3(-0.45 + tiltX * 0.35, -0.75 + tiltY * 0.35, 0.52));
            float3 viewDir = float3(0.0, 0.0, 1.0);
            float3 halfVec = normalize(lightDir + viewDir);
            float spec = pow(max(dot(n3, halfVec), 0.0), 26.0);
            float fresnel = pow(1.0 - max(dot(n3, viewDir), 0.0), 3.2);

            half3 glassTint = half3(0.92, 0.96, 1.0);
            half3 color = mix(refracted.rgb, refracted.rgb * glassTint, 0.14);
            color += half3(spec * 0.24 + fresnel * 0.16) * glassTint;

            return half4(clamp(color, 0.0, 1.0), refracted.a);
        }
    """

    fun createGlassRenderEffect(
        widthPx: Float,
        heightPx: Float,
        cornerRadiusPx: Float,
        blurRadiusPx: Float = 18f,
        refractionPx: Float = 7.5f,
        chromaticPx: Float = 1.6f,
        tiltX: Float = 0f,
        tiltY: Float = 0f
    ): RenderEffect {
        val shader = RuntimeShader(LIQUID_GLASS_AGSL).apply {
            setFloatUniform("resolution", widthPx.coerceAtLeast(2f), heightPx.coerceAtLeast(2f))
            setFloatUniform("cornerRadius", cornerRadiusPx)
            setFloatUniform("refractionStrength", refractionPx)
            setFloatUniform("chromaticAberration", chromaticPx)
            setFloatUniform("tiltX", tiltX.coerceIn(-1f, 1f))
            setFloatUniform("tiltY", tiltY.coerceIn(-1f, 1f))
        }
        val blur = RenderEffect.createBlurEffect(blurRadiusPx, blurRadiusPx, Shader.TileMode.CLAMP)
        val refract = RenderEffect.createRuntimeShaderEffect(shader, "content")
        return RenderEffect.createChainEffect(refract, blur)
    }
}

fun Modifier.opticalLiquidGlass(
    cornerRadiusPx: Float = 44f,
    blurRadiusPx: Float = 14f,
    refractionPx: Float = 6.5f,
    tiltX: Float = 0f,
    tiltY: Float = 0f,
    enabled: Boolean = true
): Modifier = this.graphicsLayer {
    if (enabled && size.width > 4f && size.height > 4f) {
        renderEffect = LiquidGlassShaders.createGlassRenderEffect(
            widthPx = size.width,
            heightPx = size.height,
            cornerRadiusPx = cornerRadiusPx,
            blurRadiusPx = blurRadiusPx,
            refractionPx = refractionPx,
            tiltX = tiltX,
            tiltY = tiltY
        ).asComposeRenderEffect()
    }
    clip = true
}
