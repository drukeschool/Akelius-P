package com.example.akeliusp

import android.app.*
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.*
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs

class SoundRecorderService : Service() {

    private var isServiceRunning = false
    private var workerThread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val SAMPLE_RATE = 16000
    private val SOUND_THRESHOLD = 1800
    private val SILENCE_TIMEOUT_MS = 5000L

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isServiceRunning) {
            isServiceRunning = true
            startForegroundNotification()
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AkeliusP::MicLock")
            wakeLock?.acquire(10 * 60 * 60 * 1000L)
            startListeningLoop()
        }
        return START_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "akelius_p_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Akelius-P Recorder", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Akelius-P Active")
            .setContentText("Listening for audio above threshold")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        startForeground(1, notification)
    }

    private fun startListeningLoop() {
        val bufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )

        workerThread = Thread {
            val shortBuffer = ShortArray(bufferSize / 2)
            audioRecord.startRecording()

            var outputStream: FileOutputStream? = null
            var currentFile: File? = null
            var dataBytesWritten = 0L
            var lastLoudTime = 0L

            while (isServiceRunning) {
                val read = audioRecord.read(shortBuffer, 0, shortBuffer.size)
                if (read <= 0) continue

                var maxAmp = 0
                for (i in 0 until read) {
                    val v = abs(shortBuffer[i].toInt())
                    if (v > maxAmp) maxAmp = v
                }

                val now = System.currentTimeMillis()

                if (maxAmp >= SOUND_THRESHOLD) {
                    lastLoudTime = now
                    if (outputStream == null) {
                        currentFile = createNewWavFile()
                        outputStream = FileOutputStream(currentFile)
                        outputStream.write(ByteArray(44))
                        dataBytesWritten = 0L
                    }
                }

                if (outputStream != null) {
                    val bytes = ByteArray(read * 2)
                    for (i in 0 until read) {
                        bytes[i * 2] = (shortBuffer[i].toInt() and 0xFF).toByte()
                        bytes[i * 2 + 1] = ((shortBuffer[i].toInt() shr 8) and 0xFF).toByte()
                    }
                    outputStream.write(bytes)
                    dataBytesWritten += bytes.size

                    if (now - lastLoudTime > SILENCE_TIMEOUT_MS) {
                        outputStream.close()
                        currentFile?.let { writeWavHeader(it, dataBytesWritten) }
                        outputStream = null
                        currentFile = null
                    }
                }
            }

            outputStream?.close()
            currentFile?.let { writeWavHeader(it, dataBytesWritten) }
            audioRecord.stop()
            audioRecord.release()
        }.also { it.start() }
    }

    private fun createNewWavFile(): File {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "AkeliusP_Recordings"
        )
        if (!dir.exists()) dir.mkdirs()
        val ts = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault()).format(Date())
        return File(dir, "clip_$ts.wav")
    }

    private fun writeWavHeader(file: File, totalAudioLen: Long) {
        val totalDataLen = totalAudioLen + 36
        val byteRate = (SAMPLE_RATE * 16 * 1 / 8).toLong()
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xff).toByte()
        header[5] = ((totalDataLen shr 8) and 0xff).toByte()
        header[6] = ((totalDataLen shr 16) and 0xff).toByte()
        header[7] = ((totalDataLen shr 24) and 0xff).toByte()
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        header[16] = 16; header[20] = 1; header[22] = 1
        header[24] = (SAMPLE_RATE and 0xff).toByte()
        header[25] = ((SAMPLE_RATE shr 8) and 0xff).toByte()
        header[26] = ((SAMPLE_RATE shr 16) and 0xff).toByte()
        header[27] = ((SAMPLE_RATE shr 24) and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte()
        header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte()
        header[31] = ((byteRate shr 24) and 0xff).toByte()
        header[32] = 2; header[34] = 16
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        header[40] = (totalAudioLen and 0xff).toByte()
        header[41] = ((totalAudioLen shr 8) and 0xff).toByte()
        header[42] = ((totalAudioLen shr 16) and 0xff).toByte()
        header[43] = ((totalAudioLen shr 24) and 0xff).toByte()

        RandomAccessFile(file, "rw").use {
            it.seek(0)
            it.write(header)
        }
    }

    override fun onDestroy() {
        isServiceRunning = false
        workerThread?.join(1000)
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
