package com.example.classification_0623.ppg

import android.content.Context
import android.os.Environment
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * PPG 3채널만 CSV로 기록. 형식: "timestamp,value"\n
 * 세션 동안 파일 핸들을 열어두고 재사용 (샘플마다 open/close하지 않음 - I/O 부하 방지)
 */
class FileStreamer(private val ctx: Context) {
    private var sessionDir: File? = null
    private var greenWriter: BufferedWriter? = null
    private var irWriter: BufferedWriter? = null
    private var redWriter: BufferedWriter? = null

    private val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun startSession(subjectNumber: String, subjectName: String) {
        val base = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?:ctx.filesDir
        val safeNumber = subjectNumber.replace(Regex("[^0-9A-Za-z_-]"), "_")
        val safeName   = subjectName.replace(Regex("[^0-9A-Za-z_-]"), "_")
        val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
        val dir = File(base, "PPG/PPG_${stamp}_${safeNumber}_${safeName}").apply{mkdirs()}
        sessionDir = dir

        // PPG 이외 CSV 사전 정리(이전 런 잔존/타 컴포넌트 생성물 제거)
        dir.listFiles()?.forEach { f ->
            val name = f.name.lowercase()
            val isPpg = name == "ppg_green.csv" || name == "ppg_ir.csv" || name == "ppg_red.csv"
            if (name.endsWith(".csv") && !isPpg) {
                try { f.delete() } catch (_: Exception) {}
            }
        }

        greenWriter = openWriter(File(dir, "ppg_green.csv"))
        irWriter = openWriter(File(dir, "ppg_ir.csv"))
        redWriter = openWriter(File(dir, "ppg_red.csv"))
    }

    private fun openWriter(f: File): BufferedWriter {
        val writer = BufferedWriter(OutputStreamWriter(FileOutputStream(f, false), Charset.forName("UTF-8")))
        writer.write("timestamp,value\n")
        writer.flush()
        return writer
    }

    fun appendGreen(tsMillis: Long, value: Float) = appendLine(greenWriter, tsMillis, value)
    fun appendIr(tsMillis: Long, value: Float) = appendLine(irWriter, tsMillis, value)
    fun appendRed(tsMillis: Long, value: Float) = appendLine(redWriter, tsMillis, value)

    private fun appendLine(writer: BufferedWriter?, tsMillis: Long, value: Float) {
        if (writer == null) return
        val tsStr = sdf.format(Date(tsMillis))
        writer.write("$tsStr,$value\n")
        writer.flush()
    }

    fun endSession() {
        runCatching { greenWriter?.close() }
        runCatching { irWriter?.close() }
        runCatching { redWriter?.close() }
        sessionDir = null
        greenWriter = null
        irWriter = null
        redWriter = null
    }
}
