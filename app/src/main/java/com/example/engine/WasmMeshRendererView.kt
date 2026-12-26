package com.example.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.i18n.StudioStrings
import com.example.model.CameraPreset
import com.example.model.CharacterType
import com.example.model.HairStyle
import com.example.model.PropType
import com.example.model.RgbColor
import com.example.model.Vec3
import com.example.ui.components.EngineLoadingOverlay
import com.example.ui.theme.StudioBorder
import com.example.ui.theme.StudioCoral
import com.example.ui.theme.StudioCyan
import com.example.ui.theme.StudioSurfaceElevated
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale

private const val RENDERER_ORIGIN_HOST = "appassets.androidplatform.net"
private const val RENDERER_VIEWER_URL = "https://$RENDERER_ORIGIN_HOST/renderer/viewer.html"
private val ALLOWED_RENDERER_FILES = setOf(
    "viewer.html",
    "index.js",
    "index.wasm",
    "index.data",
    "initWasmFunctions.js"
)

data class WasmRendererState(
    val ready: Boolean = false,
    val progress: Float = 0.0f,
    val supportsBodyMorphs: Boolean = false,
    val morphStatus: String = "unlocked",
    val lockedModelId: String? = null,
    val selection: Int = 0,
    val error: String? = null
)

class WasmRendererController {
    private var webView: WebView? = null
    private var isReady: Boolean = false

    internal fun attach(view: WebView) {
        webView = view
    }

    internal fun detach() {
        webView = null
        isReady = false
    }

    internal fun markReady(ready: Boolean) {
        isReady = ready
    }

    private fun eval(script: String) {
        val view = webView ?: return
        if (!isReady) return
        view.post {
            view.evaluateJavascript(script, null)
        }
    }

    private fun jsString(raw: String): String = JSONObject.quote(raw)

    fun addModel(type: CharacterType, resetMorphs: Boolean = true) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.addModel(${jsString(type.wasmModelId)}, $resetMorphs);")
    }

    fun changeModel(type: CharacterType) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.changeModel(${jsString(type.wasmModelId)});")
    }

    fun addProp(type: PropType) {
        val propKey = when (type) {
            PropType.SPHERE,
            PropType.CUBE,
            PropType.CONE,
            PropType.CYLINDER,
            PropType.HEX,
            PropType.PYRAMID,
            PropType.RECTANGLE,
            PropType.STAIRS,
            PropType.TORUS,
            PropType.WALL -> type.key
            else -> "cube_prop"
        }
        eval("window.MagicPoserBridge && window.MagicPoserBridge.addProp(${jsString(propKey)});")
    }

    fun applyBodyPose(poseIndex: Int) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.applyBodyPose($poseIndex);")
    }

    fun applyHandPose(poseIndex: Int, isLeft: Boolean) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.applyHandPose($poseIndex, $isLeft);")
    }

    fun setHandMode(enabled: Boolean) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setHandMode($enabled);")
    }

    fun selectHair(style: HairStyle) {
        if (style == HairStyle.NAKED) {
            eval("window.MagicPoserBridge && window.MagicPoserBridge.removeHair();")
        } else {
            eval("window.MagicPoserBridge && window.MagicPoserBridge.addHair(${jsString(style.key)});")
        }
    }

    fun setBodyColor(color: RgbColor) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setBodyColor(${color.r}, ${color.g}, ${color.b});")
    }

    fun setHairColor(color: RgbColor) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setHairColor(${color.r}, ${color.g}, ${color.b});")
    }

    fun setGrid(on: Boolean) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setGrid($on);")
    }

    fun setSky(on: Boolean) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setSky($on);")
    }

    fun setUnderwear(on: Boolean) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setUnderwear($on);")
    }

    fun setPreview(on: Boolean) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setPreview($on);")
    }

    fun setBrightness(value: Float) {
        val v = value.coerceIn(0f, 1f)
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setBrightness($v);")
    }

    fun setGiStrength(value: Float) {
        val v = value.coerceIn(0f, 1f)
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setGiStrength($v);")
    }

    fun setFov(fovDeg: Float) {
        val v = fovDeg.coerceIn(30f, 90f)
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setFov($v);")
    }

    fun setCameraPreset(preset: CameraPreset) {
        val idx = when (preset) {
            CameraPreset.LEFT -> 0
            CameraPreset.RIGHT -> 1
            CameraPreset.BOTTOM -> 2
            CameraPreset.TOP -> 3
            CameraPreset.FRONT -> 4
            CameraPreset.BACK -> 5
            CameraPreset.ISOMETRIC -> 4
        }
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setView($idx);")
    }

    fun frameSelected() {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.frameSelected();")
    }

    fun setLock(on: Boolean) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setLock($on);")
    }

    fun setManipulatorMode(rotate: Boolean) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setManipulatorMode($rotate);")
    }

    fun setObjectPos(pos: Vec3) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setObjectPos(${pos.x}, ${pos.y}, ${pos.z});")
    }

    fun setScale(scale: Float) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setScale(${scale.coerceAtLeast(0.1f)});")
    }

    fun setPropScale(scale: Vec3) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setPropScale(${scale.x}, ${scale.y}, ${scale.z});")
    }

    fun duplicate() {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.duplicate();")
    }

    fun remove() {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.remove();")
    }

    fun resetPose() {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.resetPose();")
    }

    fun undo() {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.undo();")
    }

    fun redo() {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.redo();")
    }

    fun lockBodyMorphToSelected(modelId: String) {
        eval("window.MagicPoserBridge && window.MagicPoserBridge.lockBodyMorphToSelected(${jsString(modelId)});")
    }

    fun setBodyPartMorphValues(values: FloatArray, modelId: String?) {
        val arrayLiteral = values.take(9).joinToString(prefix = "[", postfix = "]") {
            String.format(Locale.US, "%.4f", it.coerceIn(-1f, 1f))
        }
        val idArg = modelId?.let { jsString(it) } ?: "null"
        eval("window.MagicPoserBridge && window.MagicPoserBridge.setBodyPartMorphValues($arrayLiteral, $idArg);")
    }

    fun syncInitialCharacter(
        modelId: String,
        hairId: String,
        bodyColor: RgbColor,
        hairColor: RgbColor,
        morphValues: FloatArray,
        grid: Boolean,
        sky: Boolean,
        sportswear: Boolean,
        brightness: Float,
        giStrength: Float,
        fov: Float
    ) {
        val morphJson = morphValues.take(9).joinToString(prefix = "[", postfix = "]") {
            String.format(Locale.US, "%.4f", it.coerceIn(-1f, 1f))
        }
        val settingsJson = JSONObject().apply {
            put("grid", grid)
            put("sky", sky)
            put("sportswear", sportswear)
            put("brightness", brightness.coerceIn(0f, 1f).toDouble())
            put("giStrength", giStrength.coerceIn(0f, 1f).toDouble())
            put("fov", fov.coerceIn(30f, 90f).toDouble())
        }.toString()
        val script = buildString {
            append("window.MagicPoserBridge && window.MagicPoserBridge.syncInitialCharacter(")
            append(jsString(modelId)).append(", ")
            append(jsString(hairId)).append(", ")
            append("[${bodyColor.r},${bodyColor.g},${bodyColor.b}], ")
            append("[${hairColor.r},${hairColor.g},${hairColor.b}], ")
            append(morphJson).append(", ")
            append(settingsJson)
            append(");")
        }
        eval(script)
    }
}

private class WasmAssetWebViewClient(
    private val context: Context,
    private val onLoadError: (String) -> Unit
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        return !(uri.scheme == "https" && uri.host == RENDERER_ORIGIN_HOST && uri.path?.startsWith("/renderer/") == true)
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url
        if (uri.scheme != "https" || uri.host != RENDERER_ORIGIN_HOST) {
            return emptyResponse(403, "Forbidden")
        }
        val rawPath = uri.path ?: return emptyResponse(404, "Not Found")
        if (!rawPath.startsWith("/renderer/") || rawPath.contains("..")) {
            return emptyResponse(404, "Not Found")
        }
        val fileName = rawPath.removePrefix("/renderer/")
        if (!ALLOWED_RENDERER_FILES.contains(fileName)) {
            return emptyResponse(404, "Not Found")
        }
        val mime = when {
            fileName.endsWith(".html") -> "text/html"
            fileName.endsWith(".js") -> "application/javascript"
            fileName.endsWith(".wasm") -> "application/wasm"
            fileName.endsWith(".data") -> "application/octet-stream"
            else -> "application/octet-stream"
        }
        val encoding = if (fileName.endsWith(".html") || fileName.endsWith(".js")) "UTF-8" else null
        return try {
            val stream = context.assets.open("renderer/$fileName")
            val headers = HashMap<String, String>()
            headers["Cache-Control"] = "no-store"
            headers["X-Content-Type-Options"] = "nosniff"
            if (fileName == "index.data") {
                headers["Content-Length"] = "49668542"
            } else if (fileName == "index.wasm") {
                headers["Content-Length"] = "1019592"
            }
            WebResourceResponse(mime, encoding, 200, "OK", headers, stream)
        } catch (ex: Exception) {
            onLoadError(ex.message ?: "Missing renderer asset: $fileName")
            emptyResponse(500, "Asset Error")
        }
    }

    private fun emptyResponse(code: Int, reason: String): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "UTF-8",
            code,
            reason,
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0))
        )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WasmMeshRendererView(
    controller: WasmRendererController,
    strings: StudioStrings,
    onStateChanged: (WasmRendererState) -> Unit,
    onReady: () -> Unit,
    onFallbackToNative: () -> Unit,
    modifier: Modifier = Modifier
) {
    var localState by remember { mutableStateOf(WasmRendererState()) }
    var progress by remember { mutableFloatStateOf(0.02f) }
    val currentOnStateChanged by rememberUpdatedState(onStateChanged)
    val currentOnReady by rememberUpdatedState(onReady)

    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            controller.detach()
            webViewRef?.apply {
                stopLoading()
                removeJavascriptInterface("AndroidBridge")
                destroy()
            }
            webViewRef = null
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .testTag("wasm_mesh_renderer_view"),
            factory = { ctx ->
                WebView(ctx).apply {
                    webViewRef = this
                    controller.attach(this)
                    setBackgroundColor(Color.parseColor("#141720"))
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = false
                        allowFileAccess = false
                        allowContentAccess = false
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        mediaPlaybackRequiresUserGesture = true
                        setSupportMultipleWindows(false)
                        loadWithOverviewMode = true
                        useWideViewPort = true
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                            return true
                        }
                    }
                    webViewClient = WasmAssetWebViewClient(
                        context = ctx,
                        onLoadError = { message ->
                            post {
                                val next = localState.copy(ready = false, error = message)
                                localState = next
                                currentOnStateChanged(next)
                            }
                        }
                    )
                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun onEvent(rawJson: String) {
                            post {
                                runCatching {
                                    val obj = JSONObject(rawJson)
                                    when (obj.optString("type")) {
                                        "progress" -> {
                                            val value = obj.optDouble("value", 0.0).toFloat().coerceIn(0f, 1f)
                                            progress = value
                                            val next = localState.copy(progress = value)
                                            localState = next
                                            currentOnStateChanged(next)
                                        }
                                        "ready" -> {
                                            controller.markReady(true)
                                            progress = 1f
                                            val next = localState.copy(
                                                ready = true,
                                                progress = 1f,
                                                supportsBodyMorphs = obj.optBoolean("supportsBodyMorphs", true),
                                                morphStatus = obj.optString("morphStatus", "unlocked"),
                                                lockedModelId = obj.optString("targetModelId").takeIf { it.isNotBlank() },
                                                selection = obj.optInt("selection", 0),
                                                error = null
                                            )
                                            localState = next
                                            currentOnStateChanged(next)
                                            currentOnReady()
                                        }
                                        "selection" -> {
                                            val next = localState.copy(
                                                selection = obj.optInt("selection", 0),
                                                morphStatus = obj.optString("morphStatus", localState.morphStatus),
                                                lockedModelId = obj.optString("targetModelId").takeIf { it.isNotBlank() }
                                                    ?: localState.lockedModelId,
                                                supportsBodyMorphs = obj.optBoolean("supportsBodyMorphs", localState.supportsBodyMorphs)
                                            )
                                            localState = next
                                            currentOnStateChanged(next)
                                        }
                                        "morphLocked" -> {
                                            val next = localState.copy(
                                                morphStatus = "locked",
                                                lockedModelId = obj.optString("modelId").takeIf { it.isNotBlank() }
                                            )
                                            localState = next
                                            currentOnStateChanged(next)
                                        }
                                        "morphStatus" -> {
                                            val next = localState.copy(
                                                morphStatus = obj.optString("morphStatus", "waiting"),
                                                lockedModelId = obj.optString("modelId").takeIf { it.isNotBlank() }
                                                    ?: localState.lockedModelId
                                            )
                                            localState = next
                                            currentOnStateChanged(next)
                                        }
                                        "unsupported", "error" -> {
                                            controller.markReady(false)
                                            val next = localState.copy(
                                                ready = false,
                                                error = obj.optString("reason", strings.wasmRendererUnsupported)
                                            )
                                            localState = next
                                            currentOnStateChanged(next)
                                        }
                                    }
                                }
                            }
                        }
                    }, "AndroidBridge")
                    loadUrl(RENDERER_VIEWER_URL)
                }
            }
        )

        if (!localState.ready && localState.error == null) {
            EngineLoadingOverlay(
                visible = true,
                progress = progress,
                strings = strings,
                modifier = Modifier.fillMaxSize()
            )
        }

        val err = localState.error
        if (err != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.92f))
                    .padding(24.dp)
                    .testTag("wasm_renderer_error_card")
            ) {
                Surface(
                    color = StudioSurfaceElevated,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, StudioBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 360.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(20.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ErrorOutline,
                            contentDescription = null,
                            tint = StudioCoral,
                            modifier = Modifier.size(34.dp)
                        )
                        Text(
                            text = strings.wasmRendererUnsupported,
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(
                            onClick = onFallbackToNative,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = StudioCyan,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("wasm_fallback_native_button")
                        ) {
                            Text(text = strings.switchToNativeRenderer)
                        }
                    }
                }
            }
        }
    }
}
