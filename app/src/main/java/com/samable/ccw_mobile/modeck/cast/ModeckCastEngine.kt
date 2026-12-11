package com.samable.ccw_mobile.modeck.cast

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * DLNA 投屏引擎：主线程采集 WebView 帧 → MediaCodec 硬编 H264（1280×720 无音频视频流）
 * → MPEG-TS 打包 → 本地 HTTP 服务（/live.ts）。电视通过 SetAVTransportURI 拉流播放。
 * 投屏画面固定 720p，游戏帧按比例居中（黑边补齐）。
 */
class ModeckCastEngine(
    /** 主线程调用：把当前游戏画面绘制到给定 720p 画布（引擎负责黑底与计时） */
    private val drawGameInto: (Canvas) -> Unit,
) {
    companion object {
        const val WIDTH = 1280
        const val HEIGHT = 720
        private const val FRAME_INTERVAL_MS = 50L
        private const val FPS = 20
        private const val BITRATE = 2_500_000
    }

    /** 电视可访问的流地址；start 成功后有效 */
    @Volatile var streamUrl: String = ""
        private set

    private val hub = TsHub()
    private var server: CastStreamServer? = null
    private var codec: MediaCodec? = null
    private var encodeThread: Thread? = null
    private var captureHandler: Handler? = null

    @Volatile private var running = false
    private var frameIndex = 0
    private var spsPps: ByteArray? = null
    private val muxer = TsMuxer()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    // 双缓冲位图：主线程画一帧，编码线程转 YUV 后归还；队列满（编码跟不上）自动丢帧
    private val bitmaps = arrayOfNulls<Bitmap>(2)
    private val canvases = arrayOfNulls<Canvas>(2)
    private val freeBitmaps = ArrayBlockingQueue<Bitmap>(2)
    private val pendingFrames = ArrayBlockingQueue<Bitmap>(2)
    private val pixelBuffer = IntArray(WIDTH * HEIGHT)

    private val captureRunnable = object : Runnable {
        override fun run() {
            if (!running) { return }
            val bmp = freeBitmaps.poll()
            if (bmp != null) {
                val canvas = canvases[if (bmp === bitmaps[0]) 0 else 1]
                if (canvas != null) {
                    canvas.drawColor(Color.BLACK)
                    drawGameInto(canvas)
                    pendingFrames.offer(bmp)
                } else {
                    freeBitmaps.offer(bmp)
                }
            }
            captureHandler?.postDelayed(this, FRAME_INTERVAL_MS)
        }
    }

    /** 启动编码与服务，成功返回流地址，失败返回 null（可重复调用，已启动时返回现有地址） */
    @Synchronized
    fun start(): String? {
        if (running) { return streamUrl.ifEmpty { null } }
        hub.reset()
        val server = CastStreamServer(hub)
        val port = try { server.startServer() } catch (e: Exception) { return null }
        this.server = server
        val codec = try { createCodec() } catch (e: Exception) {
            server.stopServer()
            return null
        }
        this.codec = codec
        spsPps = null
        frameIndex = 0
        bitmaps[0] = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            .also { canvases[0] = Canvas(it) }
        bitmaps[1] = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            .also { canvases[1] = Canvas(it) }
        freeBitmaps.clear()
        pendingFrames.clear()
        freeBitmaps.offer(bitmaps[0])
        freeBitmaps.offer(bitmaps[1])
        running = true
        encodeThread = Thread({ encodeLoop(codec) }, "modeck-cast-encode").apply { start() }
        captureHandler = Handler(Looper.getMainLooper())
        captureHandler!!.post(captureRunnable)
        val ip = localIpAddress()
        if (ip == null) {
            stop()
            return null
        }
        streamUrl = "http://$ip:$port/live.ts"
        return streamUrl
    }

    @Synchronized
    fun stop() {
        val wasRunning = running
        running = false
        captureHandler?.removeCallbacksAndMessages(null)
        captureHandler = null
        encodeThread?.join(600)
        encodeThread = null
        try { codec?.stop() } catch (e: Exception) {}
        try { codec?.release() } catch (e: Exception) {}
        codec = null
        server?.stopServer()
        server = null
        bitmaps[0] = null
        bitmaps[1] = null
        canvases[0] = null
        canvases[1] = null
        pendingFrames.clear()
        freeBitmaps.clear()
        if (wasRunning) { streamUrl = "" }
    }

    private fun createCodec(): MediaCodec {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        return codec
    }

    private fun encodeLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val bmp = pendingFrames.poll(200, TimeUnit.MILLISECONDS) ?: continue
            val index = codec.dequeueInputBuffer(10_000)
            if (index < 0) {
                freeBitmaps.offer(bmp)
                continue
            }
            val image = try { codec.getInputImage(index) } catch (e: Exception) { null }
            if (image == null) {
                // 个别编码器不支持 Image 输入，跳帧保命
                codec.queueInputBuffer(index, 0, 0, frameIndex * FRAME_INTERVAL_MS * 1000, 0)
                frameIndex++
                freeBitmaps.offer(bmp)
                continue
            }
            fillImageFromBitmap(image, bmp)
            val size = image.planes[0].rowStride * image.height +
                image.planes[1].rowStride * (image.height / 2) +
                image.planes[2].rowStride * (image.height / 2)
            codec.queueInputBuffer(index, 0, size, frameIndex * FRAME_INTERVAL_MS * 1000, 0)
            frameIndex++
            freeBitmaps.offer(bmp)
            drainOutputs(codec, info)
        }
    }

    private fun drainOutputs(codec: MediaCodec, info: MediaCodec.BufferInfo) {
        while (running) {
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    spsPps = concatCsd(format.getByteBuffer("csd-0"), format.getByteBuffer("csd-1"))
                }
                index >= 0 -> {
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (isConfig) {
                        codec.getOutputBuffer(index)?.let { buf ->
                            if (info.size > 0) {
                                val bytes = ByteArray(info.size)
                                buf.position(info.offset)
                                buf.get(bytes)
                                spsPps = bytes
                            }
                        }
                    } else if (info.size > 0) {
                        codec.getOutputBuffer(index)?.let { buf ->
                            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                            val size = if (key && spsPps != null) spsPps!!.size + info.size else info.size
                            val bytes = ByteArray(size)
                            var pos = 0
                            if (key && spsPps != null) {
                                System.arraycopy(spsPps!!, 0, bytes, 0, spsPps!!.size)
                                pos = spsPps!!.size
                            }
                            buf.position(info.offset)
                            buf.get(bytes, pos, info.size)
                            hub.publish(muxer.writeAu(bytes, key, info.presentationTimeUs * 9 / 100))
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { return }
                }
                else -> return
            }
        }
    }

    private fun concatCsd(a: ByteBuffer?, b: ByteBuffer?): ByteArray? {
        if (a == null || b == null) { return null }
        val out = ByteArray(a.remaining() + b.remaining())
        a.get(out, 0, a.remaining())
        b.get(out, a.remaining(), b.remaining())
        return out
    }

    /** ARGB 位图 → 编码器 YUV（兼容 I420 与 NV12 半平面布局，按步长写入） */
    private fun fillImageFromBitmap(image: android.media.Image, src: Bitmap) {
        val w = image.width
        val h = image.height
        src.getPixels(pixelBuffer, 0, w, 0, 0, w, h)
        val planes = image.planes
        val yP = planes[0]
        val uP = planes[1]
        val vP = planes[2]
        val yB = yP.buffer
        val uB = uP.buffer
        val vB = vP.buffer
        for (row in 0 until h) {
            var off = row * yP.rowStride
            var pi = row * w
            for (col in 0 until w) {
                val px = pixelBuffer[pi++]
                val r = px and 0xFF
                val g = (px shr 8) and 0xFF
                val b = (px shr 16) and 0xFF
                yB.put(off + col, ((r * 77 + g * 150 + b * 29) shr 8).toByte())
            }
        }
        val cw = w / 2
        val ch = h / 2
        val semiPlanar = uP.pixelStride == 2
        for (row in 0 until ch) {
            for (col in 0 until cw) {
                val px = pixelBuffer[(row * 2) * w + (col * 2)]
                val r = px and 0xFF
                val g = (px shr 8) and 0xFF
                val b = (px shr 16) and 0xFF
                val u = 128 + ((-43 * r - 85 * g + 128 * b) shr 8)
                val v = 128 + ((112 * r - 74 * g - 38 * b) shr 8)
                if (semiPlanar) {
                    uB.put(row * uP.rowStride + col * 2, u.toByte())
                    vB.put(row * vP.rowStride + col * 2, v.toByte())
                } else {
                    uB.put(row * uP.rowStride + col, u.toByte())
                    vB.put(row * vP.rowStride + col, v.toByte())
                }
            }
        }
    }

    private fun localIpAddress(): String? {
        return try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (e: Exception) { null }
    }
}
