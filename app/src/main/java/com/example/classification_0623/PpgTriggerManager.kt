package com.example.classification_0623

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

object PpgTriggerManager {

    private const val TAG = "PpgTriggerManager"
    private const val DURATION_MS = 300_000L

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var endTimeMs = 0L

    private var monitoring = false
    private var active = false
    private var armed = true

    var onStateChanged: ((Boolean) -> Unit)? = null

    private val stopTask = Runnable {
        finishSession()
    }

    fun startMonitoring() {
        if (monitoring) return

        monitoring = true
        active = false
        armed = true
        endTimeMs = 0L

        Log.i(TAG, "[MONITORING_START]")
    }

    fun onImuLevel(level: Int) {
        handler.post {

            if (!monitoring) return@post

            if (active && !isPpgActive()) {
                finishSession()
            }

            // 이미 측정 중이면 타이머 연장하지 않음
            if (active) {
                return@post
            }

            // 새로운 위험 감지 준비
            if (level in 1..3) {
                armed = true
                return@post
            }

            // Level 4~5 최초 감지
            if (level in 4..5 && armed) {

                armed = false
                active = true

                endTimeMs =
                    SystemClock.elapsedRealtime() + DURATION_MS

                handler.removeCallbacks(stopTask)
                handler.postDelayed(stopTask, DURATION_MS)

                Log.i(
                    TAG,
                    "[PPG_START] level=$level duration=300s"
                )

                onStateChanged?.invoke(true)
            }
        }
    }

    fun isPpgActive(): Boolean {
        return endTimeMs > SystemClock.elapsedRealtime()
    }

    fun remainingSeconds(): Long {
        return (
                (endTimeMs - SystemClock.elapsedRealtime())
                    .coerceAtLeast(0L) + 999L
                ) / 1000L
    }

    private fun finishSession() {

        handler.removeCallbacks(stopTask)

        val wasActive = active

        active = false
        endTimeMs = 0L

        if (wasActive) {
            Log.i(TAG, "[PPG_STOP]")
            onStateChanged?.invoke(false)
        }
    }

    fun stopMonitoring() {

        monitoring = false

        finishSession()

        armed = true

        Log.i(TAG, "[MONITORING_STOP]")
    }
}
