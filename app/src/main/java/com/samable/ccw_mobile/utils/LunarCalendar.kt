package com.samable.ccw_mobile.utils

import java.util.Calendar

/**
 * 公历转农历工具类。
 *
 * 采用标准的 1900-2099 农历数据表算法：
 * - 基准日：1900-01-31（公历） = 1900 年正月初一（农历）
 * - 每年用 16 位编码存储闰月与各月大小：
 *   - 位 0-3（低 4 位）：闰月月份（0 表示无闰月）
 *   - 位 4-15（12 位）：正月~腊月的天数标记（1=30 天，0=29 天）
 *   - 位 16：闰月天数标记（1=30 天，0=29 天）
 */
object LunarCalendar {

    /**
     * 农历数据表，索引 0 对应 1900 年，共 200 个值覆盖 1900-2099 年。
     */
    private val lunarInfo = intArrayOf(
        0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2, // 1900-1909
        0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977, // 1910-1919
        0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970, // 1920-1929
        0x06566, 0x0d4a0, 0x0ea50, 0x16a95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950, // 1930-1939
        0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557, // 1940-1949
        0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0, // 1950-1959
        0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0, // 1960-1969
        0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6, // 1970-1979
        0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570, // 1980-1989
        0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x05ac0, 0x0ab60, 0x096d5, 0x092e0, // 1990-1999
        0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5, // 2000-2009
        0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930, // 2010-2019
        0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530, // 2020-2029
        0x05aa0, 0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45, // 2030-2039
        0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0, // 2040-2049
        0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06aa0, 0x1a6c4, 0x0aae0, // 2050-2059
        0x092e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4, // 2060-2069
        0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0, // 2070-2079
        0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160, // 2080-2089
        0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a4d0, 0x0d150, 0x0f252  // 2090-2099
    )

    /** 天干 */
    private val tianGan = arrayOf("甲", "乙", "丙", "丁", "戊", "己", "庚", "辛", "壬", "癸")

    /** 地支 */
    private val diZhi = arrayOf("子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥")

    /** 生肖 */
    private val shengXiao = arrayOf("鼠", "牛", "虎", "兔", "龙", "蛇", "马", "羊", "猴", "鸡", "狗", "猪")

    /** 农历月（正月~腊月） */
    private val lunarMonths = arrayOf("正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊")

    /** 农历日（初一~三十） */
    private val lunarDays = arrayOf(
        "初一", "初二", "初三", "初四", "初五", "初六", "初七", "初八", "初九", "初十",
        "十一", "十二", "十三", "十四", "十五", "十六", "十七", "十八", "十九", "二十",
        "廿一", "廿二", "廿三", "廿四", "廿五", "廿六", "廿七", "廿八", "廿九", "三十"
    )

    /**
     * 返回 [year] 的闰月月份（0 表示无闰月）。
     */
    private fun leapMonth(year: Int): Int = lunarInfo[year - 1900] and 0xf

    /**
     * 返回 [year] 闰月的天数；无闰月时返回 0。
     */
    private fun leapDays(year: Int): Int {
        if (leapMonth(year) == 0) return 0
        return if (lunarInfo[year - 1900] and 0x10000 != 0) 30 else 29
    }

    /**
     * 返回 [year] 年农历 [month] 月的天数（29 或 30）。
     */
    private fun monthDays(year: Int, month: Int): Int {
        return if (lunarInfo[year - 1900] and (1 shl (month + 3)) != 0) 30 else 29
    }

    /**
     * 返回 [year] 农历年总天数（含闰月）。
     */
    private fun yearDays(year: Int): Int {
        var sum = 0
        val info = lunarInfo[year - 1900]
        for (month in 1..12) {
            sum += if (info and (1 shl (month + 3)) != 0) 30 else 29
        }
        val leap = leapMonth(year)
        if (leap != 0) {
            sum += leapDays(year)
        }
        return sum
    }

    /**
     * 农历日期。
     *
     * @param year   农历年（1900-2099）
     * @param month  农历月（1-12）
     * @param day    农历日（1-30）
     * @param isLeap 是否为闰月
     */
    data class LunarDate(
        val year: Int,
        val month: Int,
        val day: Int,
        val isLeap: Boolean
    ) {
        /** 干支年，如 "丙午年" */
        val yearGanZhi: String
            get() {
                val ganIndex = (year - 4) % 10
                val zhiIndex = (year - 4) % 12
                return "${tianGan[ganIndex]}${diZhi[zhiIndex]}年"
            }

        /** 生肖，如 "马" */
        val zodiac: String
            get() = shengXiao[(year - 4) % 12]

        /** 农历月文本，如 "正月" 或 "闰七月" */
        val monthText: String
            get() {
                val base = "${lunarMonths[month - 1]}月"
                return if (isLeap) "闰$base" else base
            }

        /** 农历日文本，如 "初七" */
        val dayText: String
            get() = lunarDays[day - 1]
    }

    /**
     * 公历转农历。
     *
     * 以 1900-01-31（农历 1900 年正月初一）为基准，使用 [java.util.Calendar]
     * 计算目标日期与基准日之间的天数差，再按数据表逐月扣除得出农历日期。
     *
     * @param year  公历年
     * @param month 公历月（1-12）
     * @param day   公历日
     * @return 对应的农历日期；日期超出 1900-01-31 ~ 2099 支持范围时返回 null
     */
    fun solarToLunar(year: Int, month: Int, day: Int): LunarDate? {
        if (year < 1900 || year > 2099) return null

        val baseCal = Calendar.getInstance().apply {
            set(1900, Calendar.JANUARY, 31, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val targetCal = Calendar.getInstance().apply {
            set(year, month - 1, day, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }

        // 距基准日（1900-01-31）的天数
        val offset =
            ((targetCal.timeInMillis - baseCal.timeInMillis) / (1000L * 60 * 60 * 24)).toInt()
        if (offset < 0) return null

        // 1. 定位农历年份
        var lunarYear = 1900
        var remaining = offset
        var daysInYear = yearDays(lunarYear)
        while (remaining >= daysInYear) {
            remaining -= daysInYear
            lunarYear++
            if (lunarYear > 2099) return null
            daysInYear = yearDays(lunarYear)
        }

        // 2. 定位农历月份（含闰月）
        var lunarMonth = 1
        var isLeap = false
        val leap = leapMonth(lunarYear)

        while (lunarMonth <= 12) {
            val md = monthDays(lunarYear, lunarMonth)
            if (remaining < md) {
                break
            }
            remaining -= md

            // 该月之后紧跟闰月
            if (leap != 0 && lunarMonth == leap) {
                val ld = leapDays(lunarYear)
                if (remaining < ld) {
                    isLeap = true
                    break
                }
                remaining -= ld
            }
            lunarMonth++
        }

        // 3. 剩余天数 + 1 即为农历日
        val lunarDay = remaining + 1
        return LunarDate(lunarYear, lunarMonth, lunarDay, isLeap)
    }
}
