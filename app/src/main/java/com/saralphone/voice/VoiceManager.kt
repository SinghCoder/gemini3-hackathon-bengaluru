package com.saralphone.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import com.saralphone.agent.GeminiAgent
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class VoiceManager(private val context: Context, private val agent: GeminiAgent) {

    companion object {
        private const val TAG = "VoiceManager"
        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }

    private var audioRecord: AudioRecord? = null
    private var isRecording = false
    private var recordingJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun hasPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun recordAndTranscribe(
        onListening: () -> Unit,
        onProcessing: () -> Unit,
        maxDurationMs: Long = 10000
    ): String? {
        if (!hasPermission()) return null

        val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            CHANNEL_CONFIG,
            AUDIO_FORMAT,
            bufferSize * 2
        )

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord failed to initialize")
            return null
        }

        val audioData = ByteArrayOutputStream()
        val buffer = ByteArray(bufferSize)
        isRecording = true

        withContext(Dispatchers.Main) { onListening() }

        audioRecord?.startRecording()

        // Record for up to maxDurationMs, or until stopRecording() is called
        val startTime = System.currentTimeMillis()
        while (isRecording && (System.currentTimeMillis() - startTime) < maxDurationMs) {
            val bytesRead = audioRecord?.read(buffer, 0, buffer.size) ?: 0
            if (bytesRead > 0) {
                audioData.write(buffer, 0, bytesRead)
            }
        }

        audioRecord?.stop()
        audioRecord?.release()
        audioRecord = null
        isRecording = false

        withContext(Dispatchers.Main) { onProcessing() }

        // Convert to WAV and send to Gemini
        val pcmData = audioData.toByteArray()
        if (pcmData.isEmpty()) return null

        val wavBytes = pcmToWav(pcmData, SAMPLE_RATE, 1, 16)

        return try {
            agent.transcribeAudio(wavBytes, "audio/wav")
        } catch (e: Exception) {
            Log.e(TAG, "Transcription failed", e)
            null
        }
    }

    fun stopRecording() {
        isRecording = false
    }

    suspend fun speakLocalized(text: String) {
        try {
            val audioBytes = agent.textToSpeech(text) ?: return
            playPcmAudio(audioBytes)
        } catch (e: Exception) {
            Log.e(TAG, "TTS playback failed", e)
        }
    }

    @Deprecated("Use speakLocalized()")
    suspend fun speakHindi(text: String) {
        speakLocalized(text)
    }

    private fun playPcmAudio(pcmData: ByteArray) {
        val bufferSize = AudioTrack.getMinBufferSize(
            24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val audioTrack = AudioTrack.Builder()
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(24000)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(bufferSize, pcmData.size))
            .build()

        audioTrack.play()
        audioTrack.write(pcmData, 0, pcmData.size)
        audioTrack.stop()
        audioTrack.release()
    }

    private fun pcmToWav(pcmData: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataSize = pcmData.size
        val totalSize = 36 + dataSize

        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)

        // RIFF header
        dos.writeBytes("RIFF")
        dos.writeIntLE(totalSize)
        dos.writeBytes("WAVE")

        // fmt chunk
        dos.writeBytes("fmt ")
        dos.writeIntLE(16)
        dos.writeShortLE(1) // PCM
        dos.writeShortLE(channels)
        dos.writeIntLE(sampleRate)
        dos.writeIntLE(byteRate)
        dos.writeShortLE(blockAlign)
        dos.writeShortLE(bitsPerSample)

        // data chunk
        dos.writeBytes("data")
        dos.writeIntLE(dataSize)
        dos.write(pcmData)

        dos.flush()
        return out.toByteArray()
    }

    private fun DataOutputStream.writeIntLE(value: Int) {
        write(value and 0xFF)
        write((value shr 8) and 0xFF)
        write((value shr 16) and 0xFF)
        write((value shr 24) and 0xFF)
    }

    private fun DataOutputStream.writeShortLE(value: Int) {
        write(value and 0xFF)
        write((value shr 8) and 0xFF)
    }

    fun destroy() {
        isRecording = false
        audioRecord?.release()
        audioRecord = null
        scope.cancel()
    }
}
