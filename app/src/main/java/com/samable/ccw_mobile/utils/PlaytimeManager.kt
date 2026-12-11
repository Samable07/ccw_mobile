package com.samable.ccw_mobile.utils

import android.content.Context
import android.os.SystemClock
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 游玩时长统计（按天记录）：
 * - 进入试玩页 start() 开始计时；关闭试玩页 / 离开软件 / 关闭软件（onStop）stop() 终止；
 * - 以分钟为最小单位，按「作品 oid → 日期」分别记录当天的游玩分钟数；
 *   跨天会话按自然日拆分归属（如 23:58 玩到次日 00:05，两天的时长各自计入）；
 * - 某作品某天累计 ≤ 1 分钟时不保留该天的记录（该天过去后清理）；
 * - JSON 持久化在 filesDir（个人应用数据，不受「清除缓存」影响）：
 *   { "作品oid": { "2026-10-24": 当日分钟, ... }, ... }
 * - 试玩页存活期间每分钟 flush() 落盘一次，进程被系统直接杀死（无 onDestroy）时
 *   最多损失最后一分钟。
 */
object PlaytimeManager {

    private const val FILE_NAME = "playtime.json"
    private val gson = Gson()
    private val dayFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    // 当前计时会话（仅试玩页前台存活期间有值）。
    // elapsedRealtime 负责计量真实经过的时长（不受改系统时间影响），
    // (startElapsed, startWall) 锚点把时长换算回墙上时钟，从而按自然日拆分归属
    private var sessionOid: String? = null
    private var sessionStartElapsed = 0L
    private var sessionStartWall = 0L

    /** 本会话已落盘的分钟数（同一会话多次 flush 之间去重） */
    private var sessionSavedMinutes = 0

    /** 进入试玩页：结束上一个未终止的会话（如有）后开始新会话 */
    @Synchronized
    fun start(context: Context, oid: String) {
        if (oid.isBlank()) return
        stop(context)
        sessionOid = oid
        sessionStartElapsed = SystemClock.elapsedRealtime()
        sessionStartWall = System.currentTimeMillis()
        sessionSavedMinutes = 0
    }

    /** 终止计时：把本次会话累计的整分钟按天写入本地 */
    @Synchronized
    fun stop(context: Context) {
        saveSession(context)
        sessionOid = null
        sessionSavedMinutes = 0
    }

    /**
     * 会话进行中周期落盘（试玩页每分钟调用一次）：
     * 把新增的整分钟按天写入本地，进程被直接杀死时最多丢失最后一分钟。
     */
    @Synchronized
    fun flush(context: Context) {
        saveSession(context)
    }

    /** 读取某作品的累计游玩分钟数（各天求和；小文件同步读取，UI 调用方自行放后台线程） */
    fun getMinutes(context: Context, oid: String): Int {
        if (oid.isBlank()) return 0
        return synchronized(this) { readAll(file(context))[oid]?.values?.sum() ?: 0 }
    }

    /**
     * 全量统计快照（游玩时长页用）：{ 作品oid → { 日期 → 当日分钟 } } 的拷贝，
     * 日期为 "yyyy-MM-dd"（ISO 格式，可直接按字符串比较大小）。
     * 小文件同步读取，UI 调用方自行放后台线程。
     */
    fun getAllByDay(context: Context): Map<String, Map<String, Int>> {
        return synchronized(this) { readAll(file(context)).mapValues { it.value.toMap() } }
    }

    /** 本会话新增的整分钟按自然日拆分后写入本地（须在锁内调用） */
    private fun saveSession(context: Context) {
        val oid = sessionOid ?: return
        val totalMinutes = ((SystemClock.elapsedRealtime() - sessionStartElapsed) / 60_000L).toInt()
        if (totalMinutes <= sessionSavedMinutes) return
        val newMinutes = totalMinutes - sessionSavedMinutes
        sessionSavedMinutes = totalMinutes

        // 会话时长段（elapsed 域）换算到墙上时钟域：两者同速率推进，偏移恒定
        val wallOffset = sessionStartWall - sessionStartElapsed
        val spanStart = sessionStartElapsed + (totalMinutes - newMinutes) * 60_000L + wallOffset
        val spanEnd = spanStart + newMinutes * 60_000L

        addAndSave(file(context), oid, splitByDay(spanStart, spanEnd))
    }

    /** 把墙上时钟时间段 [start, end) 按自然日（本地时区）拆分为 日期 → 分钟 */
    private fun splitByDay(start: Long, end: Long): Map<String, Int> {
        val result = mutableMapOf<String, Int>()
        var cursor = start
        while (cursor < end) {
            val dayKey = dayFormat.format(Date(cursor))
            val dayEnd = Calendar.getInstance().apply {
                timeInMillis = cursor
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_MONTH, 1)
            }.timeInMillis
            val segmentEnd = minOf(end, dayEnd)
            val minutes = ((segmentEnd - cursor) / 60_000L).toInt()
            if (minutes > 0) result[dayKey] = (result[dayKey] ?: 0) + minutes
            cursor = segmentEnd
        }
        return result
    }

    /**
     * 累计各天分钟数并落盘；顺带清理该天已过去且累计 ≤ 1 分钟的零头记录
     * （当天不清理，之后还可能继续累加；过天后其总量不会再增长）。
     */
    private fun addAndSave(file: File, oid: String, minutesByDay: Map<String, Int>) {
        val data = readAll(file)
        val days = data.getOrPut(oid) { mutableMapOf() }
        minutesByDay.forEach { (day, minutes) ->
            days[day] = (days[day] ?: 0) + minutes
        }
        val today = dayFormat.format(Date())
        data.values.forEach { workDays ->
            workDays.entries.removeAll { entry -> entry.value <= 1 && entry.key != today }
        }
        data.entries.removeAll { it.value.isEmpty() }
        writeAll(file, data)
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    /** 文件内容：{ "作品oid": { "yyyy-MM-dd": 当日分钟, ... }, ... } */
    private fun readAll(file: File): MutableMap<String, MutableMap<String, Int>> = try {
        if (file.exists()) {
            gson.fromJson<MutableMap<String, MutableMap<String, Int>>>(
                file.readText(),
                object : TypeToken<MutableMap<String, MutableMap<String, Int>>>() {}.type
            ) ?: mutableMapOf()
        } else {
            mutableMapOf()
        }
    } catch (_: Exception) {
        mutableMapOf()
    }

    /** 先写临时文件再原子替换，避免写一半被杀导致整个记录损坏 */
    private fun writeAll(file: File, data: Map<String, MutableMap<String, Int>>) {
        try {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(gson.toJson(data))
            if (!tmp.renameTo(file)) {
                tmp.delete()
                file.writeText(gson.toJson(data))
            }
        } catch (_: Exception) {
        }
    }
}
