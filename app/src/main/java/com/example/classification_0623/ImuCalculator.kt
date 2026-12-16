package com.example.classification_0623

import android.content.Context
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.sqrt

class ImuCalculator(context: Context) : AutoCloseable {

    companion object {
        const val SAMPLE_RATE = 25
        const val WINDOW_SEC = 12
        const val SAMPLE_COUNT = 300

        private const val GRAVITY = 9.80665f
        private const val G_UNIT_MEDIAN_MAX = 3.0f

        private const val TH_P5 = 0.90
        private const val TH_P4 = 0.70

        private const val MARGIN_P5 = 0.30
        private const val MARGIN_P4 = 0.18

        private const val GATE_Z_STD = 0.80
        private const val GATE_Z_DSTD = 0.90

        private const val TH_ACTIVITY = 10.45
        private const val TH_D_ACTIVITY = 0.40

        private const val TH_ACTIVE_STD = 1.0
        private const val TH_ACTIVE_DSTD = 1.2

        private const val MOD_STD_MIN = 0.30
        private const val MOD_DSTD_MIN = 0.30

        private const val HYST_UP_CONSEC = 1
        private const val HYST_DOWN_CONSEC = 2

        private const val TH_P3_UP = 0.40
        private const val TH_P3_DOWN = 0.45

        private const val MARGIN_P3_UP = 0.10
        private const val MARGIN_P3_DOWN = 0.05

        private const val SHAKE_DSTD_HIGH = 1.60
        private const val SHAKE_MEAN_MAX = 11.25

        private const val P3_STRONG_MIN = 0.60
        private const val JERK_RATIO_TH = 1.30

        private const val TH_L3_STD_MIN = 4.50
        private const val TH_L3_STD_MAX = 8.40
    }

    data class Result(
        val level: Int,
        val features: FloatArray,
        val probs: FloatArray
    )

    private val mu4: FloatArray
    private val sigma4: FloatArray

    private val interpreter: Interpreter

    private val recentP = ArrayDeque<FloatArray>()
    private val recentX = ArrayDeque<FloatArray>()
    private val recentGrade = ArrayDeque<Int>()

    private var consec3Cond = 0
    private var consec2Cond = 0
    private var state23 = 2

    init {

        // scaler.json 로드
        val scalerText = context.assets
            .open("scaler.json")
            .bufferedReader()
            .use { it.readText() }

        val scaler = JSONObject(scalerText)

        val mean = scaler.optJSONArray("mean_")
            ?: scaler.getJSONArray("mean")

        val scale = scaler.optJSONArray("scale_")
            ?: scaler.getJSONArray("scale")

        require(mean.length() == 4)
        require(scale.length() == 4)

        mu4 = FloatArray(4) {
            mean.getDouble(it).toFloat()
        }

        sigma4 = FloatArray(4) {
            scale.getDouble(it).toFloat()
        }

        // TFLite 모델 로드
        val modelBytes = context.assets
            .open("model_classification.tflite")
            .use { it.readBytes() }

        val modelBuffer = ByteBuffer
            .allocateDirect(modelBytes.size)
            .order(ByteOrder.nativeOrder())

        modelBuffer.put(modelBytes)
        modelBuffer.rewind()

        val options = Interpreter.Options()
            .setNumThreads(4)

        interpreter = Interpreter(
            modelBuffer,
            options
        )

        interpreter.allocateTensors()
    }

    private fun svm(sample: FloatArray): Float {

        return sqrt(
            sample[0] * sample[0] +
                    sample[1] * sample[1] +
                    sample[2] * sample[2]
        )
    }

    private fun mean(values: FloatArray): Float {
        return values.average().toFloat()
    }

    private fun std(values: FloatArray): Float {

        val m = mean(values)

        var sum = 0f

        for (v in values) {
            val diff = v - m
            sum += diff * diff
        }

        return sqrt(sum / values.size)
    }

    private fun isGUnit(
        samples: List<FloatArray>
    ): Boolean {

        val sorted = samples
            .map { svm(it) }
            .sorted()

        val n = sorted.size

        val median = if (n % 2 == 0) {
            (sorted[n / 2 - 1] + sorted[n / 2]) / 2f
        } else {
            sorted[n / 2]
        }

        return median < G_UNIT_MEDIAN_MAX
    }

    private fun extractFeatures(
        samples: List<FloatArray>
    ): FloatArray {

        require(samples.size == SAMPLE_COUNT)

        require(samples.all {
            it.size == 3 && it.all { v -> v.isFinite() }
        })

        val converted = if (isGUnit(samples)) {

            samples.map { sample ->
                FloatArray(3) {
                    sample[it] * GRAVITY
                }
            }

        } else {
            samples
        }

        val svmValues = FloatArray(converted.size) {
            svm(converted[it])
        }

        val dSvm = FloatArray(svmValues.size - 1) {
            abs(svmValues[it + 1] - svmValues[it])
        }

        return floatArrayOf(
            mean(svmValues),
            std(svmValues),
            mean(dSvm),
            std(dSvm)
        )
    }

    private fun predictProbs(
        raw4: FloatArray
    ): FloatArray {

        val normalized = FloatArray(4) { i ->

            val safeSigma = if (sigma4[i] == 0f) {
                1f
            } else {
                sigma4[i]
            }

            (raw4[i] - mu4[i]) / safeSigma
        }

        val input = arrayOf(normalized)
        val output = Array(1) { FloatArray(5) }

        interpreter.run(input, output)

        // 서버 MODEL_OUTPUT_IS_PROBS = True
        return output[0]
    }

    private fun <T> appendLimited(
        queue: ArrayDeque<T>,
        value: T,
        maxSize: Int
    ) {
        queue.addLast(value)

        while (queue.size > maxSize) {
            queue.removeFirst()
        }
    }

    private fun meanOfQueue(
        queue: ArrayDeque<FloatArray>,
        size: Int
    ): FloatArray {

        return FloatArray(size) { i ->
            queue.map { it[i] }.average().toFloat()
        }
    }

    private fun calculateGrade(
        raw4: FloatArray,
        probs: FloatArray
    ): Int {

        val x1 = raw4[0].toDouble()
        val x2 = raw4[1].toDouble()
        val x3 = raw4[2].toDouble()
        val x4 = raw4[3].toDouble()

        val p3 = probs[2].toDouble()
        val p4 = probs[3].toDouble()
        val p5 = probs[4].toDouble()

        val sigmaStd = if (sigma4[1] == 0f) {
            1.0
        } else {
            sigma4[1].toDouble()
        }

        val sigmaDstd = if (sigma4[3] == 0f) {
            1.0
        } else {
            sigma4[3].toDouble()
        }

        val zStd = (x2 - mu4[1]) / sigmaStd
        val zDstd = (x4 - mu4[3]) / sigmaDstd

        val allowHigh =
            abs(zStd) >= GATE_Z_STD ||
                    abs(zDstd) >= GATE_Z_DSTD

        val isStatic =
            x1 < TH_ACTIVITY &&
                    x3 < TH_D_ACTIVITY

        val isActiveAny =
            x2 >= TH_ACTIVE_STD ||
                    x4 >= TH_ACTIVE_DSTD

        appendLimited(recentP, probs.copyOf(), 2)
        appendLimited(recentX, raw4.copyOf(), 3)

        val pMean = meanOfQueue(recentP, 5)
        val xMean = meanOfQueue(recentX, 4)

        val mp1 = pMean[0].toDouble()
        val mp2 = pMean[1].toDouble()
        val mp3 = pMean[2].toDouble()

        val mx1 = xMean[0].toDouble()
        val mx2 = xMean[1].toDouble()
        val mx4 = xMean[3].toDouble()

        val maxLow = maxOf(mp1, mp2)

        val allow3Up =
            mp3 >= TH_P3_UP &&
                    mp3 - maxLow >= MARGIN_P3_UP

        val allow3Down =
            mp3 < TH_P3_DOWN ||
                    mp3 - maxLow < MARGIN_P3_DOWN

        val jerkRatio = mx4 / (mx2 + 1e-6)

        val isJerkLike =
            (x4 >= SHAKE_DSTD_HIGH ||
                    mx4 >= SHAKE_DSTD_HIGH) &&
                    (x1 <= SHAKE_MEAN_MAX &&
                            mx1 <= SHAKE_MEAN_MAX) &&
                    (p3 < P3_STRONG_MIN &&
                            mp3 < P3_STRONG_MIN) &&
                    jerkRatio >= JERK_RATIO_TH

        // Level 5 최우선
        if (
            allowHigh &&
            p5 >= TH_P5 &&
            p5 - p3 >= MARGIN_P5
        ) {
            return 5
        }

        // Level 4
        if (
            allowHigh &&
            p4 >= TH_P4 &&
            p4 - p3 >= MARGIN_P4
        ) {
            return 4
        }

        // Level 1
        if (isStatic) {

            appendLimited(recentGrade, 1, 3)

            return 1
        }

        val inModerateBand =
            x2 >= MOD_STD_MIN &&
                    x2 <= TH_ACTIVE_STD - 1e-6 &&
                    x4 >= MOD_DSTD_MIN &&
                    x4 <= TH_ACTIVE_DSTD - 1e-6

        // Level 2 / 3 hysteresis
        if (isJerkLike) {

            consec3Cond = 0
            consec2Cond++

            if (consec2Cond >= HYST_DOWN_CONSEC) {
                state23 = 2
            }

        } else {

            if (allow3Up && isActiveAny) {

                consec3Cond++
                consec2Cond = 0

                if (consec3Cond >= HYST_UP_CONSEC) {
                    state23 = 3
                }

            } else if (
                allow3Down || inModerateBand
            ) {

                consec2Cond++
                consec3Cond = 0

                if (consec2Cond >= HYST_DOWN_CONSEC) {
                    state23 = 2
                }

            } else {

                consec3Cond = 0
                consec2Cond = 0
            }
        }

        appendLimited(recentGrade, state23, 3)

        val gradeCandidate = if (
            recentGrade.size == 3
        ) {
            recentGrade.sorted()[1]
        } else {
            state23
        }

        // 서버의 Level 3 강제 밴드
        if (
            x2 >= TH_L3_STD_MIN &&
            x2 <= TH_L3_STD_MAX
        ) {
            return 3
        }

        var grade = minOf(gradeCandidate, 3)

        if (
            grade == 3 &&
            inModerateBand &&
            mp3 < TH_P3_DOWN
        ) {
            grade = 2
        }

        return grade.coerceIn(1, 5)
    }

    @Synchronized
    fun calculate(
        samples: List<FloatArray>
    ): Result {

        val raw4 = extractFeatures(samples)

        val probs = predictProbs(raw4)

        require(probs.all { it.isFinite() })

        val level = calculateGrade(raw4, probs)

        return Result(
            level = level,
            features = raw4,
            probs = probs
        )
    }

    @Synchronized
    override fun close() {
        interpreter.close()
    }
}
