package com.samable.ccw_mobile.modeck.controller

import android.webkit.WebView
import com.samable.ccw_mobile.modeck.model.Control
import com.samable.ccw_mobile.modeck.model.KEY_MOUSE_LEFT

/**
 * Native → WebView 的输入注入。所有调用最终回到主线程执行。
 *
 * 键盘通道（最初可用版本的原样还原）：postKeyboard → 播放页自己的键盘管线，
 * 不做 VM 探测、不派发到 canvas、不发原生 KeyEvent。
 * 虚拟手柄通道：dispatchButton → 扩展的 Gamepad API 轮询。
 */
class InputDispatcher(private val webView: WebView) {

    fun dispatchKey(key: String, down: Boolean) {
        if (key == KEY_MOUSE_LEFT) {
            dispatchMouse(down)
            return
        }
        val js = "window.__modeckBridge && window.__modeckBridge.postKeyboard(${key.js()}, $down)"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    fun dispatchMouse(down: Boolean) {
        val js = "window.__modeckBridge && window.__modeckBridge.postMouse($down)"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    /** 虚拟手柄通道：bridge._pressed 更新 → 扩展每帧轮询 getGamepads 读到 */
    fun dispatchButton(controlId: String, down: Boolean) {
        val js = "window.__modeckBridge && window.__modeckBridge.postButton(${controlId.js()}, $down)"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    fun dispatchStick(stick: Control, x: Float, y: Float) {
        val stickId = when (stick) {
            Control.L3 -> "LEFT"
            Control.R3 -> "RIGHT"
            else -> stick.id
        }
        val js = "window.__modeckBridge && window.__modeckBridge.postStick(${stickId.js()}, $x, $y)"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    fun dispatchRestart() {
        val js = "window.__modeckBridge && window.__modeckBridge.restart && window.__modeckBridge.restart()"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    fun dispatchMotion(roll: Float, pitch: Float, yaw: Float) {
        val js = "window.__modeckBridge && window.__modeckBridge.postMotion($roll, $pitch, $yaw)"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    fun releaseAll() {
        val js = "window.__modeckBridge && window.__modeckBridge.releaseAll && window.__modeckBridge.releaseAll()"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    private fun String.js(): String =
        "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
