package com.samable.ccw_mobile.modeck.cast

import java.io.ByteArrayOutputStream

/**
 * 最小 MPEG-TS 打包器：仅 H264 单视频流（无音频），PAT/PMT + PES(仅 PTS)。
 * PAT/PMT 周期性重发、关键帧由调用方前置 SPS/PPS，保证电视端中途加入也能解码。
 */
class TsMuxer(
    private val videoPid: Int = 0x100,
    private val pmtPid: Int = 0x1000,
    private val programNumber: Int = 1,
) {
    private val continuity = HashMap<Int, Int>()
    private var auCount = 0

    /** 打包一个访问单元（完整 AnnexB 帧，含起始码），返回 TS 字节 */
    fun writeAu(au: ByteArray, keyframe: Boolean, pts90k: Long): ByteArray {
        val out = ByteArrayOutputStream(au.size + 400)
        if (auCount % 30 == 0) {
            out.write(sectionPacket(0, buildPat()))
            out.write(sectionPacket(pmtPid, buildPmt()))
        }
        auCount++
        val pes = buildPes(au, pts90k)
        var off = 0
        var first = true
        while (off < pes.size) {
            val capacity = if (first) 176 else 184
            val len = minOf(capacity, pes.size - off)
            out.write(packet(videoPid, pusi = first, nextCc(videoPid), pes, off, len, pcr90k = if (first) pts90k else -1L))
            off += len
            first = false
        }
        return out.toByteArray()
    }

    private fun nextCc(pid: Int): Int {
        val v = continuity.getOrDefault(pid, 0)
        continuity[pid] = (v + 1) and 0x0F
        return v
    }

    private fun buildPat(): ByteArray {
        val s = byteArrayOf(
            0x00,
            0xB0.toByte(), 0x0D,
            (programNumber shr 8).toByte(), (programNumber and 0xFF).toByte(),
            0xC1.toByte(), 0x00, 0x00,
            (programNumber shr 8).toByte(), (programNumber and 0xFF).toByte(),
            (0xE0 or ((pmtPid shr 8) and 0x1F)).toByte(), (pmtPid and 0xFF).toByte(),
        )
        return withCrc(s)
    }

    private fun buildPmt(): ByteArray {
        val s = byteArrayOf(
            0x02,
            0xB0.toByte(), 0x12,
            (programNumber shr 8).toByte(), (programNumber and 0xFF).toByte(),
            0xC1.toByte(), 0x00, 0x00,
            (0xE0 or ((videoPid shr 8) and 0x1F)).toByte(), (videoPid and 0xFF).toByte(),
            0xF0.toByte(), 0x00,
            0x1B,
            (0xE0 or ((videoPid shr 8) and 0x1F)).toByte(), (videoPid and 0xFF).toByte(),
            0xF0.toByte(), 0x00,
        )
        return withCrc(s)
    }

    private fun withCrc(section: ByteArray): ByteArray {
        val crc = crc32(section, 0, section.size)
        return section + byteArrayOf(
            (crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte()
        )
    }

    /** 带 pointer_field 的 section 打成 TS 包，不足部分 0xFF 补位 */
    private fun sectionPacket(pid: Int, section: ByteArray): ByteArray {
        val data = ByteArray(1 + section.size)
        data[0] = 0
        System.arraycopy(section, 0, data, 1, section.size)
        return packet(pid, pusi = true, nextCc(pid), data, 0, data.size, pcr90k = -1L)
    }

    private fun buildPes(au: ByteArray, pts90k: Long): ByteArray {
        val header = ByteArray(14)
        header[0] = 0; header[1] = 0; header[2] = 1; header[3] = 0xE0.toByte()
        val pesLen = au.size + 8
        if (pesLen <= 0xFFFF) {
            header[4] = ((pesLen shr 8) and 0xFF).toByte()
            header[5] = (pesLen and 0xFF).toByte()
        } // 超限时保持 0（TS 视频允许无界 PES）
        header[6] = 0x80.toByte()
        header[7] = 0x84.toByte() // PTS 存在 + 数据对齐
        header[8] = 5
        writeTsTimestamp(header, 9, 0x2, pts90k)
        return header + au
    }

    private fun packet(
        pid: Int, pusi: Boolean, cc: Int, payload: ByteArray, off: Int, len: Int, pcr90k: Long,
    ): ByteArray {
        val b = ByteArray(188)
        b[0] = 0x47
        b[1] = ((if (pusi) 0x40 else 0) or ((pid shr 8) and 0x1F)).toByte()
        b[2] = (pid and 0xFF).toByte()
        var pos = 4
        if (pcr90k >= 0) {
            b[3] = (0x30 or cc).toByte()
            b[4] = 7
            b[5] = 0x10 // PCR 标志
            writePcr(b, 6, pcr90k)
            pos = 12
        } else if (len < 184) {
            val afLen = 184 - len - 1
            b[3] = (0x30 or cc).toByte()
            b[4] = afLen.toByte()
            b[5] = 0
            for (p in 6 until 5 + afLen) { b[p] = 0xFF.toByte() }
            pos = 5 + afLen
        } else {
            b[3] = (0x10 or cc).toByte()
            pos = 4
        }
        System.arraycopy(payload, off, b, pos, len)
        return b
    }

    private fun writeTsTimestamp(b: ByteArray, off: Int, prefix: Int, t: Long) {
        val t33 = t and 0x1FFFFFFFFL
        b[off] = ((prefix shl 4) or (((t33 shr 30) and 0x7L).toInt() shl 1) or 1).toByte()
        b[off + 1] = ((t33 shr 22) and 0xFFL).toByte()
        b[off + 2] = ((((t33 shr 15) and 0x7FL).toInt()) shl 1 or 1).toByte()
        b[off + 3] = ((t33 shr 7) and 0xFFL).toByte()
        b[off + 4] = ((((t33 and 0x7FL).toInt()) shl 1) or 1).toByte()
    }

    private fun writePcr(b: ByteArray, off: Int, pts90k: Long) {
        val base = pts90k and 0x1FFFFFFFFL
        b[off] = ((base shr 25) and 0xFFL).toByte()
        b[off + 1] = ((base shr 17) and 0xFFL).toByte()
        b[off + 2] = ((base shr 9) and 0xFFL).toByte()
        b[off + 3] = ((base shr 1) and 0xFFL).toByte()
        b[off + 4] = (((base and 1L) shl 7) or 0x7EL).toByte()
        b[off + 5] = 0
    }

    /** MPEG-2 CRC-32（poly 0x04C11DB7，初值 0xFFFFFFFF，无终值异或） */
    private fun crc32(data: ByteArray, from: Int, len: Int): Int {
        var crc = -1
        for (i in from until from + len) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 24)
            repeat(8) {
                crc = if (crc and 0x80000000.toInt() != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1
            }
        }
        return crc
    }
}
