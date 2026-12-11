package com.samable.ccw_mobile.modeck.bridge

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import com.samable.ccw_mobile.modeck.controller.ModeckController

/**
 * WebView → Native 回调。@JavascriptInterface 方法运行在 JavaBridge 线程，
 * 一律转主线程后再触碰 controller/UI。
 */
class ModeckJsBridge(private val controller: ModeckController) {

    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onVibration(durationMs: Long) {
        main.post { controller.requestVibration(durationMs) }
    }

    @JavascriptInterface
    fun onLightColor(color: String) {
        main.post { controller.requestLightColor(color) }
    }

    @JavascriptInterface
    fun onProjectReady(reqJson: String) {
        // 键盘需求分析运行端暂不消费，留日志便于排查
        Log.d("ModeckBridge", "onProjectReady: $reqJson")
    }

    @JavascriptInterface
    fun onActivity(controlId: String, key: String) {
        Log.d("ModeckBridge", "onActivity: $controlId -> $key")
    }
}
