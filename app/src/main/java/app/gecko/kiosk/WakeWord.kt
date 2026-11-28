package app.gecko.kiosk

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * On-device openWakeWord (same maths as openwakeword/utils.py AudioFeatures, streaming mode):
 * 16 kHz PCM in 80 ms chunks -> melspectrogram.onnx (/10 + 2) -> embedding_model.onnx over the last 76 mel frames
 * -> every wakeword model in assets/wakeword/ over the last 16 embeddings. The mic stays open; after a hit the same
 * audio is streamed to the page (onAudio) until the page says it's done, so there's no mic handover gap and
 * "hey home, lights on" in one breath works.
 */
class WakeWord(
    private val ctx: Context,
    private val onWake: (String) -> Unit,
    private val onAudio: (String) -> Unit,   // base64 little-endian PCM16, 80 ms per call
) {
    @Volatile var streaming = false
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread(::loop, "wakeword").apply { priority = Thread.NORM_PRIORITY - 1; start() }
    }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    @SuppressLint("MissingPermission")   // caller checks RECORD_AUDIO
    private fun loop() {
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1)
            try { addXnnpack(mapOf("intra_op_num_threads" to "1")) } catch (e: Exception) { Log.w(TAG, "no xnnpack", e) }
        }
        fun load(name: String) = env.createSession(ctx.assets.open("wakeword/$name").use { it.readBytes() }, opts)
        val mel = load("melspectrogram.onnx")
        val emb = load("embedding_model.onnx")
        val words = ctx.assets.list("wakeword")!!.filter { it.endsWith(".onnx") && it != "melspectrogram.onnx" && it != "embedding_model.onnx" }
            .associate { it.removeSuffix(".onnx") to load(it) }
        Log.i(TAG, "models: ${words.keys}")

        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), CHUNK * 8))
        val raw = ShortArray(CHUNK + CTX)            // previous 480 samples + this chunk, as openWakeWord feeds the mel model
        val mels = ArrayDeque<FloatArray>()           // 32-bin frames
        val feats = ArrayDeque<FloatArray>()          // 96-d embeddings
        var cooldown = 0
        val hits = HashMap<String, Int>()             // consecutive 80 ms frames over threshold, per model
        try {
            rec.startRecording()
            val chunk = ShortArray(CHUNK)
            val bytes = ByteBuffer.allocate(CHUNK * 2).order(ByteOrder.LITTLE_ENDIAN)
            while (running) {
                var got = 0
                while (got < CHUNK && running) { val n = rec.read(chunk, got, CHUNK - got); if (n < 0) throw IllegalStateException("read $n"); got += n }
                if (streaming) {   // the page is listening: hand it the audio, don't look for the wake word
                    bytes.clear(); bytes.asShortBuffer().put(chunk)
                    onAudio(Base64.encodeToString(bytes.array(), Base64.NO_WRAP))
                    feats.clear(); cooldown = 10
                }
                System.arraycopy(raw, CHUNK, raw, 0, CTX); System.arraycopy(chunk, 0, raw, CTX, CHUNK)

                val x = FloatArray(raw.size) { raw[it].toFloat() }
                OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, x.size.toLong())).use { t ->
                    mel.run(mapOf(mel.inputNames.first() to t)).use { r ->
                        val out = (r[0] as OnnxTensor).floatBuffer
                        while (out.remaining() >= 32) mels.addLast(FloatArray(32) { out.get() / 10f + 2f })
                    }
                }
                while (mels.size > 76) mels.removeFirst()
                if (mels.size < 76) continue
                val m = FloatArray(76 * 32); var i = 0
                for (f in mels) for (v in f) m[i++] = v
                OnnxTensor.createTensor(env, FloatBuffer.wrap(m), longArrayOf(1, 76, 32, 1)).use { t ->
                    emb.run(mapOf(emb.inputNames.first() to t)).use { r -> feats.addLast(FloatArray(96).also { (r[0] as OnnxTensor).floatBuffer.get(it) }) }
                }
                while (feats.size > 16) feats.removeFirst()
                if (cooldown > 0) { cooldown--; continue }
                if (feats.size < 16 || streaming) continue
                val f = FloatArray(16 * 96); i = 0
                for (e in feats) for (v in e) f[i++] = v
                OnnxTensor.createTensor(env, FloatBuffer.wrap(f), longArrayOf(1, 16, 96)).use { t ->
                    for ((name, s) in words) {
                        val score = s.run(mapOf(s.inputNames.first() to t)).use { (it[0] as OnnxTensor).floatBuffer.get() }
                        val n = if (score >= (THRESHOLDS[name] ?: THRESHOLD)) (hits[name] ?: 0) + 1 else 0
                        hits[name] = n
                        if (n >= PATIENCE) {   // a real "Hey Home" holds for several frames; chatter spikes for one
                            hits.clear()
                            Log.i(TAG, "wake $name ${"%.2f".format(score)}")
                            streaming = true; cooldown = 25
                            onWake(name)
                            break
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (running) Log.w(TAG, "stopped", e)
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release(); mel.close(); emb.close(); words.values.forEach { it.close() }
            running = false
        }
    }

    companion object {
        private const val TAG = "WakeWord"
        private const val CHUNK = 1280   // 80 ms
        private const val CTX = 480      // 3 hops of mel context
        const val THRESHOLD = 0.5f
        // per-model thresholds, raised to cut false wakes from chatter; PATIENCE = frames in a row needed
        val THRESHOLDS = mapOf("hey_home" to 0.55f, "hey_house" to 0.6f)
        const val PATIENCE = 2
    }
}
