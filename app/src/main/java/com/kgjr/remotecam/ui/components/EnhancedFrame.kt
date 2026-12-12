package com.kgjr.remotecam.ui.components

import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.kgjr.remotecam.core.model.PictureSettings
import kotlin.math.max
import kotlin.math.min

val isGpuEnhanceSupported: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

@Composable
fun EnhancedFrame(
    bitmap: Bitmap,
    picture: PictureSettings,
    modifier: Modifier = Modifier,
    enhance: Boolean = true,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val pixelScale = if (size.width == 0) 1f else max(
        1f, min(size.width / bitmap.width.toFloat(), size.height / bitmap.height.toFloat())
    )
    val colorFilter = remember(picture.contrast, picture.brightness, picture.saturation, picture.warmth) {
        ColorFilter.colorMatrix(colorMatrix(picture))
    }

    val effectModifier = if (enhance && isGpuEnhanceSupported && picture.usesShader) {
        val effect = remember(pixelScale, picture.sharpness, picture.detail, picture.denoise, picture.shadows) {
            enhanceEffect(pixelScale, picture)
        }
        Modifier.graphicsLayer { renderEffect = effect }
    } else {
        Modifier
    }

    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = "Live camera feed",
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.High,
        colorFilter = if (enhance) colorFilter else null,
        modifier = modifier.onSizeChanged { size = it }.then(effectModifier),
    )
}

private fun colorMatrix(p: PictureSettings): ColorMatrix {
    val offset = (0.5f - 0.5f * p.contrast + p.brightness) * 255f
    val red = p.contrast * (1f + p.warmth)
    val blue = p.contrast * (1f - p.warmth)
    val tone = ColorMatrix(
        floatArrayOf(
            red, 0f, 0f, 0f, offset,
            0f, p.contrast, 0f, 0f, offset,
            0f, 0f, blue, 0f, offset,
            0f, 0f, 0f, 1f, 0f,
        )
    )
    return ColorMatrix().apply {
        setToSaturation(p.saturation)
        timesAssign(tone)
    }
}

/*
 * Single-pass enhancement, sampled in source pixels (radius = upscale factor):
 * 1. Edge-preserving denoise: 3×3 bilateral filter, hides JPEG blocks without blurring edges.
 * 2. Contrast-adaptive sharpening (CAS): sharpens flat areas more than edges, so no halos or noise boost.
 * 3. Detail: wide-radius local contrast, weighted to midtones.
 * 4. Shadows: gamma lift for dark scenes.
 */
private const val ENHANCE_SHADER = """
uniform shader content;
uniform float radius;
uniform float sharpness;
uniform float detail;
uniform float denoise;
uniform float shadows;

half3 px(float2 p) { return content.eval(p).rgb; }

half3 bilateral(half3 c, half3 s, inout half wsum) {
    half3 d = s - c;
    half w = exp(-dot(d, d) * 60.0);
    wsum += w;
    return s * w;
}

half4 main(float2 p) {
    half4 center = content.eval(p);
    if (center.a < 0.01) return center;

    float r = radius;
    half3 a = px(p + float2(-r, -r)); half3 b = px(p + float2(0.0, -r)); half3 c = px(p + float2(r, -r));
    half3 d = px(p + float2(-r, 0.0)); half3 e = center.rgb;         half3 f = px(p + float2(r, 0.0));
    half3 g = px(p + float2(-r, r));  half3 h = px(p + float2(0.0, r));  half3 i = px(p + float2(r, r));

    half3 base = e;
    if (denoise > 0.001) {
        half wsum = 1.0;
        half3 acc = e;
        acc += bilateral(e, a, wsum); acc += bilateral(e, b, wsum); acc += bilateral(e, c, wsum);
        acc += bilateral(e, d, wsum); acc += bilateral(e, f, wsum);
        acc += bilateral(e, g, wsum); acc += bilateral(e, h, wsum); acc += bilateral(e, i, wsum);
        base = mix(e, acc / wsum, half(denoise));
    }

    half3 outRgb = base;
    if (sharpness > 0.001) {
        half3 mn = min(min(min(b, d), min(f, h)), base);
        half3 mx = max(max(max(b, d), max(f, h)), base);
        mn += min(min(a, c), min(g, i));
        mx += max(max(a, c), max(g, i));
        half3 amp = sqrt(clamp(min(mn, 2.0 - mx) / max(mx, half3(0.0001)), 0.0, 1.0));
        half3 w = amp * (-1.0 / mix(8.0, 5.0, half(sharpness)));
        half3 sharp = clamp((b * w + d * w + f * w + h * w + base) / (1.0 + 4.0 * w), 0.0, 1.0);
        outRgb = mix(base, sharp, half(min(sharpness * 4.0, 1.0)));
    }

    if (detail > 0.001) {
        float R = r * 4.0;
        half3 wide = (px(p + float2(-R, 0.0)) + px(p + float2(R, 0.0)) + px(p + float2(0.0, -R)) + px(p + float2(0.0, R))
                    + px(p + float2(-R, -R)) + px(p + float2(R, R)) + px(p + float2(-R, R)) + px(p + float2(R, -R))) / 8.0;
        half luma = dot(outRgb, half3(0.299, 0.587, 0.114));
        half midtones = 1.0 - abs(luma * 2.0 - 1.0);
        outRgb += (outRgb - wide) * half(detail) * 1.5 * midtones;
    }

    outRgb = clamp(outRgb, 0.0, 1.0);
    if (shadows > 0.001) outRgb = pow(outRgb, half3(1.0 / (1.0 + half(shadows) * 0.9)));
    return half4(outRgb, center.a);
}
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun enhanceEffect(radius: Float, p: PictureSettings): androidx.compose.ui.graphics.RenderEffect {
    val shader = RuntimeShader(ENHANCE_SHADER).apply {
        setFloatUniform("radius", radius)
        setFloatUniform("sharpness", p.sharpness)
        setFloatUniform("detail", p.detail)
        setFloatUniform("denoise", p.denoise)
        setFloatUniform("shadows", p.shadows)
    }
    return RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
}
