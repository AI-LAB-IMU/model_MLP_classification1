package com.example.classification_0623

import android.content.Context
import android.os.BatteryManager
import android.os.Environment
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class BatteryCsvLogger(
    private val context: Context
) {

    companion object {
        private const val TAG = "BatteryCsvLogger"

        // 1분마다 기록
        private const val INTERVAL_SECONDS = 60L
    }

    private var executor: ScheduledExecutorService? = null

    private var csvFile: File? = null

    @Volatile
    private var running = false

    private val lock = Any()

    // ==================== 배터리 잔량 ====================

    private fun getBatteryLevel(): Int? {

        val batteryManager =
            context.getSystemService(
                Context.BATTERY_SERVICE
            ) as? BatteryManager ?: return null

        val level = batteryManager.getIntProperty(
            BatteryManager.BATTERY_PROPERTY_CAPACITY
        )

        return level.takeIf { it in 0..100 }
    }

    // ==================== 기록 시작 ====================

    @Synchronized
    fun start() {

        if (running) return

        try {

            val directory =
                context.getExternalFilesDir(
                    Environment.DIRECTORY_DOWNLOADS
                ) ?: context.filesDir

            val batteryDirectory =
                File(directory, "battery_logs")

            if (!batteryDirectory.exists()) {
                batteryDirectory.mkdirs()
            }

            val startTime = SimpleDateFormat(
                "yyyyMMdd_HHmmss_SSS",
                Locale.US
            ).format(Date())

            csvFile = File(
                batteryDirectory,
                "battery_local_only_${startTime}.csv"
            )

            // CSV 헤더 생성 및 즉시 저장
            appendAndSync(
                csvFile!!,
                "timestamp,battery_level\n"
            )

            running = true

            executor =
                Executors.newSingleThreadScheduledExecutor()

            // 시작 즉시 첫 기록
            // 이후 60초마다 기록
            executor!!.scheduleAtFixedRate(
                {
                    recordBattery()
                },
                0L,
                INTERVAL_SECONDS,
                TimeUnit.SECONDS
            )

            Log.i(
                TAG,
                "[BATTERY_LOG_START] " +
                        "file=${csvFile?.absolutePath}"
            )

        } catch (e: Exception) {

            running = false

            executor?.shutdownNow()
            executor = null

            Log.e(
                TAG,
                "[BATTERY_LOG_START_FAILED]",
                e
            )
        }
    }

    // ==================== 배터리 기록 ====================

    private fun recordBattery() {

        synchronized(lock) {

            if (!running) return

            val file = csvFile ?: return

            try {

                val timestamp = SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss",
                    Locale.US
                ).format(Date())

                val batteryLevel = getBatteryLevel()

                val row =
                    "$timestamp,${batteryLevel ?: ""}\n"

                // 한 행씩 즉시 파일에 저장
                appendAndSync(file, row)

                Log.i(
                    TAG,
                    "[BATTERY_CSV_SAVED] " +
                            "timestamp=$timestamp " +
                            "battery=$batteryLevel%"
                )

            } catch (e: Exception) {

                Log.e(
                    TAG,
                    "[BATTERY_CSV_FAILED]",
                    e
                )
            }
        }
    }

    // ==================== 즉시 디스크 저장 ====================

    private fun appendAndSync(
        file: File,
        content: String
    ) {

        FileOutputStream(file, true).use { stream ->

            stream.write(
                content.toByteArray(Charsets.UTF_8)
            )

            // 출력 스트림 반영
            stream.flush()

            // 저장 장치에 동기화 요청
            stream.fd.sync()
        }
    }

    // ==================== 기록 종료 ====================

    @Synchronized
    fun stop() {

        synchronized(lock) {

            running = false

            executor?.shutdownNow()
            executor = null

            Log.i(
                TAG,
                "[BATTERY_LOG_STOP] " +
                        "file=${csvFile?.absolutePath}"
            )

            csvFile = null
        }
    }
}
