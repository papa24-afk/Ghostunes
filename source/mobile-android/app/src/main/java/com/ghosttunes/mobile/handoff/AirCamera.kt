package com.ghosttunes.mobile.handoff

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Air transfer on the phone: the front camera at 320x240, ~12 fps, through MediaPipe's hand model on the
 * phone itself. Calls [onGesture] on a grab (true) or a drop (false), and [onFrame] with the hand's
 * position and the room's brightness.
 *
 * Night vision: in a dark room the camera's exposure compensation goes to the top, and dim frames are
 * brightened before the hand model sees them. (The app also lights the edges of the screen; see AirLayer.)
 *
 * Privacy: frames stay in memory on the phone and are thrown away. Bound to the screen's lifecycle, so the
 * camera is off whenever the app isn't on screen.
 */
class AirCamera(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val onGesture: (grab: Boolean, handSize: Float) -> Unit,
    private val onFrame: (palm: AirGesture.Point?, luma: Float) -> Unit,
    private val onProblem: (String) -> Unit = {},
    private val onWave: () -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val detector = AirGestureDetector()
    private val waveDetector = CameraWaveDetector()
    @Volatile private var lastHandAt = Long.MIN_VALUE / 4
    private var landmarker: HandLandmarker? = null
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var camera: Camera? = null
    private var lastFrameAt = 0L
    private var lumaEma = 128f
    private var night = false
    @Volatile private var stopped = false

    fun start() {
        // GPU first (on the PC it found hands where CPU mode didn't), CPU if the phone can't.
        fun build(delegate: Delegate) = run {
            val base = BaseOptions.builder().setModelAssetPath("hand_landmarker.task").setDelegate(delegate).build()
            HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.4f)
                .setMinHandPresenceConfidence(0.4f)
                .setMinTrackingConfidence(0.4f)
                .setResultListener { result: HandLandmarkerResult, image -> handle(result, image.width, image.height) }
                .setErrorListener { e -> Log.w(TAG, "hand model: ${e.message}") }
                .build()
        }
        runCatching {
            landmarker = runCatching { HandLandmarker.createFromOptions(context, build(Delegate.GPU)) }
                .getOrElse { Log.w(TAG, "GPU hand model unavailable, using CPU: ${it.message}"); HandLandmarker.createFromOptions(context, build(Delegate.CPU)) }
        }.onFailure { Log.w(TAG, "hand model failed to load", it); main.post { onProblem("Air transfer couldn't start (hand model: ${it.message})") }; return }

        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped) return@addListener
            runCatching {
                val p = future.get()
                provider = p
                val selector = ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build()
                val a = ImageAnalysis.Builder()
                    .setResolutionSelector(selector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                a.setAnalyzer(executor) { proxy -> analyze(proxy) }
                analysis = a
                camera = p.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, a)
            }.onFailure { Log.w(TAG, "front camera unavailable", it); main.post { onProblem("Air transfer couldn't open the front camera") } }
        }, ContextCompat.getMainExecutor(context))
    }

    fun stop() {
        stopped = true
        runCatching { analysis?.let { provider?.unbind(it) } }
        runCatching { landmarker?.close() }
        landmarker = null
        executor.shutdown()
    }

    private fun analyze(proxy: ImageProxy) {
        val now = SystemClock.uptimeMillis()
        if (stopped || now - lastFrameAt < FRAME_MS) { proxy.close(); return }
        lastFrameAt = now
        try {
            val raw = proxy.toBitmap()
            val rotation = proxy.imageInfo.rotationDegrees
            val upright = if (rotation != 0) {
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rotation.toFloat()) }, false)
            } else raw
            // Two quick passes close in front of the camera (no hand recognition: dark rooms, poor cameras).
            run {
                val w = upright.width; val h = upright.height
                val px = IntArray(w * h)
                upright.getPixels(px, 0, w, 0, 0, w, h)
                // Only when the hand can't be recognised (dark / poor camera): otherwise open/fist does it.
                if (waveDetector.feed(CameraWaveDetector.grid(px, w, h), now) && now - lastHandAt > 500) main.post { if (!stopped) onWave() }
            }
            val luma = averageLuma(upright)
            lumaEma = lumaEma * 0.8f + luma * 0.2f
            nightMode(lumaEma)
            val input = if (lumaEma < DIM) brighten(upright, lumaEma) else upright
            landmarker?.detectAsync(BitmapImageBuilder(input).build(), now)
        } catch (e: Exception) {
            Log.w(TAG, "frame skipped: ${e.message}")
        } finally {
            proxy.close()
        }
    }

    private fun handle(result: HandLandmarkerResult, w: Int, h: Int) {
        val lm = result.landmarks().firstOrNull()?.map { AirGesture.Point(it.x(), it.y(), it.z()) }
        val pose = lm?.let { AirGesture.classifyHand(it, w.toFloat() / h) }
        // The front camera sees you mirrored: flip x so moving your hand right moves things right.
        val palm = AirGesture.palmCenter(lm)?.let { AirGesture.Point(1f - it.x, it.y) }
        if (palm != null) lastHandAt = SystemClock.uptimeMillis()
        // How big the hand looks (closer = bigger): decides which device catches a drop.
        val size = lm?.let { kotlin.math.hypot((it[0].x - it[9].x) * (w.toFloat() / h), it[0].y - it[9].y) } ?: 0f
        val event = detector.feed(pose, SystemClock.uptimeMillis())
        val l = lumaEma
        main.post {
            if (stopped) return@post
            onFrame(palm, l)
            when (event) {
                AirGesture.Event.Grab -> onGesture(true, size)
                AirGesture.Event.Release -> onGesture(false, size)
                AirGesture.Event.None -> Unit
            }
        }
    }

    /** Dark: the camera's own exposure compensation to the top (and back once there's real light). */
    private fun nightMode(l: Float) {
        val want = if (night) l < 200f else l < DIM
        if (want == night) return
        night = want
        val cam = camera ?: return
        val exposure = cam.cameraInfo.exposureState
        if (!exposure.isExposureCompensationSupported) return
        val index = if (want) exposure.exposureCompensationRange.upper else 0
        main.post { runCatching { cam.cameraControl.setExposureCompensationIndex(index) } }
    }

    companion object {
        private const val TAG = "AirCamera"
        private const val FRAME_MS = 40L // ~25 fps: quick to react
        private const val DIM = 90f

        fun averageLuma(b: Bitmap): Float {
            val w = b.width
            val h = b.height
            val px = IntArray(w * h)
            b.getPixels(px, 0, w, 0, 0, w, h)
            var sum = 0L
            var n = 0
            var i = 0
            while (i < px.size) {
                val c = px[i]
                sum += (299 * ((c shr 16) and 0xff) + 587 * ((c shr 8) and 0xff) + 114 * (c and 0xff)) / 1000
                n++
                i += 7
            }
            return if (n == 0) 0f else sum.toFloat() / n
        }

        /** Gain so a dim frame's average comes up to ~125 (at most 5x). */
        fun brighten(b: Bitmap, luma: Float): Bitmap {
            val gain = (125f / luma.coerceAtLeast(4f)).coerceIn(1f, 5f)
            val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(gain, gain, gain, 1f) }) }
            Canvas(out).drawBitmap(b, 0f, 0f, paint)
            return out
        }
    }
}
