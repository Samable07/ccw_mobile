package com.samable.ccw_mobile.modeck.bridge

import android.webkit.WebView

/**
 * 向 WebView 注入 window.__modeckBridge 契约脚本（v19）与 HTML5 全屏 DOM 状态同步
 * 脚本（FULLSCREEN_SPOOF_JS，见其注释）。
 *
 * 双输入通道：
 * 1. 虚拟 Gamepad（官方 modeck 扩展唯一输入源）：shim navigator.getGamepads，
 *    扩展每帧轮询读到按键/摇杆/扳机（摇杆已真机验证）。
 * 2. 键盘直写：runtime.ioDevices.keyboard.postData({key, isDown})——绕过 DOM 合成事件
 *    （isTrusted/监听方式问题），直接改 VM 的键盘按下集合，`键按下?` 积木即时响应。
 *
 * runtime 获取（v7 新增）：modeck 扩展跑在独立 webpack 运行时 webpackChunkscratch_extensions
 * （官方源码第一行），扩展类把 runtime 存在实例上（this.runtime = t）。劫持其 push 插入探针
 * 捕获 __webpack_require__，扫模块缓存找到扩展类（prototype.refreshFrameSnapshot 特征），
 * 补丁 getInfo/refreshFrameSnapshot 捕获 this.runtime——作品摇杆能通过 shim 工作即证明
 * 该分包会加载、时机成立。
 *
 * 作品按键映射（键盘键位唯一来源）：vm.getGandiConfigProperty('modeckInputMapping')。
 * 官方 W 函数（vendor~Gandi）证实该方法在 VM 实例上（W 的 t 与 postIOData 同源），
 * 故主要读取通道是桥接捕获的 this._vm，runtime.vm/runtime 为兼容试探；
 * readWorkMapping 供原生侧轮询。App 不内置任何默认键位：作品没配置映射的按键
 * 不发键盘事件，只走虚拟手柄通道。VM getter 拿不到时，桥接在 runtime/target 上
 * 泛搜 gandi 配置（_scanGandiConfigs）、沿 fiber 树钓 React state 里的 mapping
 * （_fiberHunt，官方播放器自己会存一份）、解析 vm.toJSON() 产物；最后由原生侧
 * 经 getProjectResourceUrls 捕获工程文件 URL 下载解析（OSS 内容为 base64 封装，
 * 见 WorkMappingSb3）。
 * 诊断全进 console（logcat 可见），带版本号；失败限频 4s 一条。幂等可重复注入。
 */
object WebViewInjector {

    const val BRIDGE_NAME = "ModeckBridge"

    private const val TAG = "[ModeckBridge v19]"

    /**
     * 隐藏作品自带移动端虚拟按键（绿色按钮/摇杆）的 CSS。
     * 真实容器：<div class="gandi_virtual-keyboard_wrapper_3bPbd">（用户真机核实）。
     * CSS Module 哈希后缀随构建变化，故用稳定前缀 gandi_virtual-keyboard 做包含匹配，
     * 不会波及命名空间之外的元素。仅在 MoDeck 模式注入（inject 只在该模式下调用）。
     */
    const val MOBILE_CONTROLS_HIDE_CSS: String =
        "div[class*='gandi_virtual-keyboard']{display:none!important}"

    /**
     * 播放器弹窗响应式尺寸覆盖（对应站点 static/css/main.*.css 的 c-modal 断点规则）：
     *   @media(max-width:1439px){.c-modal-container{...width:31.25rem}}  -> width:60rem
     *   @media(max-width:1199px){.c-modal-title{...font-size:.75rem}}     -> font-size:1.75rem
     * 覆盖条件与原规则保持一致，其它断点（如 1439px 的 c-modal-title 字号）不动，
     * border-radius / box-shadow / padding-bottom / height / line-height 等也保持站点原值。
     *
     * 用不带构建哈希的全局类名匹配——CSS 文件名 main.c9502995.css 的哈希会随站点
     * 发版变化，但 .c-modal-container / .c-modal-title 是稳定类名。
     * !important 是必须的：注入的 <style> 可能早于外链 CSS 加载（源顺序更靠前），
     * 且站点还有更高特异性的派生规则（.multi-platform-adaptation.c-modal-container
     * {width:310px} 等）。标题选择器重复三次把特异性提到 (0,3,0)，用于压过站点另一处
     * .modalContainer-xxx .c-modal-title{font-size:1.5rem!important}（(0,2,0)）——
     * 同为 !important 时特异性高者胜，否则该弹窗标题仍会是 1.5rem。
     */
    const val PLAYER_MODAL_OVERRIDE_CSS: String =
        "@media(max-width:1439px){.c-modal-container{width:60rem!important}}" +
            "@media(max-width:1199px){.c-modal-title.c-modal-title.c-modal-title{font-size:1.75rem!important}}"

    /**
     * 幂等注入 PLAYER_MODAL_OVERRIDE_CSS：复用同一 <style>，并把它固定挂在 head 末尾。
     *
     * 【严禁往 document / documentElement 上追加节点】onPageStarted 注入时新文档才刚创建，
     * document.head 与 document.documentElement 往往都还是 null。旧实现在这时会退化成
     * `document.appendChild(style)`，让这个 <style> 成为文档的第一个元素——从此
     * document.documentElement 指向 style 本身，真正的 <html>/<head>/<body> 变成它的兄弟
     * 节点：document.body 为 null、documentElement.innerHTML 只剩这段 164 字符的 CSS，
     * 页面整块不渲染（只剩 WebView 深色底色），站点自己的 JS 也不执行。
     * 慢设备（文档创建到首个字节解析之间窗口几百毫秒）必中，快设备窗口只有几毫秒才侥幸不中；
     * 而且每次导航都会重注入，所以重载多少次都是白屏——试玩页「加载失败」的真凶即此。
     *
     * 现在只挂 head：head 还没解析出来就短暂轮询（25ms × 40 次）等它出现，永不碰 Document 节点。
     */
    private val PLAYER_MODAL_OVERRIDE_JS: String =
        "(function(){" +
            "var s=document.getElementById('__ccw_player_modal_css');" +
            "if(!s){s=document.createElement('style');s.id='__ccw_player_modal_css';}" +
            "s.textContent=" + PLAYER_MODAL_OVERRIDE_CSS.jsLiteral() + ";" +
            "function attach(){var h=document.head;if(h){h.appendChild(s);return true;}return false;}" +
            "if(attach()){return;}" +
            "var n=0;var t=setInterval(function(){" +
            "if(attach()||++n>40){clearInterval(t);}" +
            "},25);" +
            "})();"

    /**
     * HTML5 全屏 DOM 状态同步（ModeckFs v1）。
     *
     * WebView 的 onShowCustomView 走 embedder 级全屏，不回写 DOM 状态机：进入全屏后
     * document.fullscreenElement 仍为 null、fullscreenchange 不派发，部分作品依赖
     * 这两个信号判断全屏才能游玩。这里随 inject 在页面脚本运行前包一层
     * Element.prototype.requestFullscreen / document.exitFullscreen：调用原生方法
     * 之前先同步改写 document 上的全屏状态（fullscreenElement 及 webkit/moz/ms
     * 别名、webkitIsFullScreen 等布尔别名，全部用 Object.defineProperty 覆盖为
     * 自有属性）并补发 fullscreenchange / webkitfullscreenchange；退出时 delete
     * 掉自有覆盖（fullscreenElement 的 getter 挂在 Document.prototype 上，
     * delete 后原型 getter 自然恢复，不依赖原始描述符）。同步发生在原生调用
     * 之前，作品在 Promise then / 事件回调里同步读到的都是正确值。
     * 之前先同步改写 document 上的全屏状态（fullscreenElement 及 webkit/moz/ms
     * 别名、webkitIsFullScreen 等布尔别名，全部用 Object.defineProperty 覆盖为
     * 自有属性）并补发 fullscreenchange / webkitfullscreenchange；退出时 delete
     * 掉自有覆盖（fullscreenElement 的 getter 挂在 Document.prototype 上，
     * delete 后原型 getter 自然恢复，不依赖原始描述符）。同步发生在原生调用
     * 之前，作品在 Promise then / 事件回调里同步读到的都是正确值。
     * MoDeck 模拟器模式下（window.__modeckFsEmbed，见 setFullscreenEmbed）
     * requestFullscreen 只同步 DOM 状态、跳过原生调用——若走原生会触发
     * onShowCustomView 的全屏接管，把掌机外壳整个盖掉；且此模式下全屏状态
     * 常驻不清（屏幕框内无真实全屏可退出，也免疫站点 orientationchange
     * 兜底的重置）。普通模式原生全屏照常，DOM 与原生状态一致。
     * 幂等可重复注入。
     */
    val FULLSCREEN_SPOOF_JS: String = """
        (function() {
          if (window.__modeckFsPatched) { return; }
          var TAG = '[ModeckFs v1]';
          var doc = document;

          function dispatchChange() {
            try { doc.dispatchEvent(new Event('fullscreenchange')); } catch (e) {}
            try { doc.dispatchEvent(new Event('webkitfullscreenchange')); } catch (e2) {}
          }

          var fakeEl = null;
          var ELEM_PROPS = ['fullscreenElement', 'webkitFullscreenElement',
                            'mozFullScreenElement', 'msFullscreenElement'];
          var BOOL_PROPS = ['webkitIsFullScreen', 'fullScreen', 'webkitFullScreen'];

          function applyFake(el) {
            fakeEl = el;
            for (var i = 0; i < ELEM_PROPS.length; i++) {
              try {
                Object.defineProperty(doc, ELEM_PROPS[i],
                    { get: function() { return el; }, configurable: true });
              } catch (e) {}
            }
            for (var j = 0; j < BOOL_PROPS.length; j++) {
              try {
                Object.defineProperty(doc, BOOL_PROPS[j],
                    { get: function() { return true; }, configurable: true });
              } catch (e3) {}
            }
          }

          function removeFake() {
            for (var i = 0; i < ELEM_PROPS.length; i++) {
              try { delete doc[ELEM_PROPS[i]]; } catch (e) {}
            }
            for (var j = 0; j < BOOL_PROPS.length; j++) {
              try { delete doc[BOOL_PROPS[j]]; } catch (e2) {}
            }
          }

          function setFakeFs(el) {
            if (window.__modeckFsActive) { return; }
            window.__modeckFsActive = true;
            applyFake(el);
            dispatchChange();
            try { console.log(TAG + ' synced: ' + (el && el.tagName)); } catch (e4) {}
          }

          function clearFakeFs() {
            if (!window.__modeckFsActive) { return; }
            window.__modeckFsActive = false;
            removeFake();
            dispatchChange();
            try { console.log(TAG + ' restored'); } catch (e5) {}
          }

          // 供原生在合成 orientationchange/resize 前后调用（见 notifyViewportChanged）：
          // 站点的 orientationchange 兜底（fullscreenElement 非空即调 exitFullscreen）
          // 会在切换模式/旋转掌机派发事件时把全屏状态清掉，导致需要全屏判定的作品
          // 失效。suspend 无声摘掉状态（不派发事件）让兜底跳过，事件派发完 resume
          // 无声恢复（fakeEl 记录的元素），作品视角状态从未变化。
          window.__modeckFsSuspend = function() {
            if (!window.__modeckFsActive) { return false; }
            window.__modeckFsActive = false;
            removeFake();
            return true;
          };
          window.__modeckFsResume = function() {
            if (window.__modeckFsActive || !fakeEl) { return; }
            window.__modeckFsActive = true;
            applyFake(fakeEl);
          };

          try {
            var reqs = ['requestFullscreen', 'webkitRequestFullscreen'];
            for (var r = 0; r < reqs.length; r++) {
              var origReq = Element.prototype[reqs[r]];
              if (typeof origReq === 'function' && !origReq.__modeckPatched) {
                (function(name, fn) {
                  var patched = function() {
                    try { setFakeFs(this); } catch (e) {}
                    // MoDeck 模拟器模式（__modeckFsEmbed，原生经 setFullscreenEmbed 设置）：
                    // WebView 已嵌在屏幕框内，若继续走原生全屏会触发 onShowCustomView
                    // 的全屏接管，把掌机布局整个盖掉。此模式只同步 DOM 状态
                    // （作品判断全屏用），跳过原生调用，直接返回已成功的 Promise。
                    try {
                      if (window.__modeckFsEmbed) { return Promise.resolve(); }
                    } catch (e2) {}
                    return fn.apply(this, arguments);
                  };
                  patched.__modeckPatched = true;
                  Element.prototype[name] = patched;
                })(reqs[r], origReq);
              }
            }
          } catch (e6) {}

          try {
            var exits = ['exitFullscreen', 'webkitExitFullscreen'];
            for (var x = 0; x < exits.length; x++) {
              var origExit = doc[exits[x]];
              if (typeof origExit === 'function' && !origExit.__modeckPatched) {
                (function(name, fn) {
                  var patched = function() {
                    // 嵌入模式不清状态（常驻全屏）：屏幕框内本无真实全屏可退出，
                    // 且站点的 orientationchange 兜底（In()&&Tn()）会在容器重排时调
                    // exitFullscreen，若清掉会让依赖 fullscreenElement 的作品中途失效。
                    // 普通模式退出时照常清状态再走原生。
                    try {
                      if (window.__modeckFsEmbed) { return Promise.resolve(); }
                      clearFakeFs();
                    } catch (e) {}
                    return fn.apply(this, arguments);
                  };
                  patched.__modeckPatched = true;
                  doc[name] = patched;
                })(exits[x], origExit);
              }
            }
          } catch (e7) {}

          window.__modeckFsSet = setFakeFs;
          window.__modeckFsClear = clearFakeFs;
          // 安装全部成功才标记完成；onPageStarted 时上下文未就绪导致的失败
          // 会在 onPageFinished 的重注入时重试
          window.__modeckFsPatched = true;
        })();
    """.trimIndent()

    val BRIDGE_JS: String = """
        (function() {
          if (window.__modeckBridge) { return; }
          var TAG = '$TAG';
          // 官方 Gamepad 按钮索引表（与扩展的 v 映射逐位一致）
          var BUTTON_ORDER = ['A', 'B', 'X', 'Y', 'L1', 'R1', 'L2', 'R2',
                              'SELECT', 'START', 'L3', 'R3',
                              'UP', 'DOWN', 'LEFT', 'RIGHT'];
          // 扩展选手柄的 id 正则（源码逐字抄录）
          var MODECK_ID_RE = /modeck|retrogame[_ -]?joypad|rg[ _-]?vita/i;
          var bridge = {
            _vm: null,
            _vmPoll: null,
            _runtime: null,
            _lastFailLog: 0,
            _gamepadShim: false,
            _fakePad: null,
            _pressed: {},
            _sticks: { LEFT: { x: 0, y: 0 }, RIGHT: { x: 0, y: 0 } },
            _workMapping: null,
            _netUrls: {},
            _gandiScan: null,
            _tojsonTried: false,
            _tojsonHit: false,
            _workMappingParsed: null,
            _hookNetwork: function() {
              // 记录页面发起的 fetch/XHR URL：工程文件的下载地址不一定叫 *.sb3，
              // 资源时间线也可能溢出，这里双保险留档
              var self = this;
              try {
                if (!window.__modeckFetchHooked && typeof window.fetch === 'function') {
                  window.__modeckFetchHooked = true;
                  var origFetch = window.fetch;
                  window.fetch = function(input, init) {
                    try {
                      var u = typeof input === 'string' ? input : (input && input.url) || '';
                      if (u) { self._netUrls[u] = true; }
                    } catch (e) {}
                    return origFetch.apply(this, arguments);
                  };
                }
              } catch (e1) {}
              try {
                if (!XMLHttpRequest.prototype.__modeckOpenHooked) {
                  XMLHttpRequest.prototype.__modeckOpenHooked = true;
                  var origOpen = XMLHttpRequest.prototype.open;
                  XMLHttpRequest.prototype.open = function(method, url) {
                    try { if (url) { self._netUrls[String(url)] = true; } } catch (e2) {}
                    return origOpen.apply(this, arguments);
                  };
                }
              } catch (e3) {}
            },
            _cursor: null,
            _mouseDown: false,
            setVM: function(vm) { this._vm = vm; },
            getVM: function() { return this._vm; },
            _vmLike: function(v) {
              return !!(v && v.runtime && v.postIOData);
            },
            // ---------- 虚拟 Gamepad（扩展唯一输入源，已真机验证） ----------
            _ensureFakePad: function() {
              if (this._fakePad) { return this._fakePad; }
              var buttons = [];
              for (var i = 0; i < BUTTON_ORDER.length; i++) {
                buttons.push({ pressed: false, value: 0 });
              }
              this._fakePad = {
                index: 0,
                id: 'MoDeck Virtual Gamepad (modeck)',
                connected: true,
                mapping: 'standard',
                timestamp: 0,
                buttons: buttons,
                axes: [0, 0, 0, 0],
                // 震动：扩展的 startVibration/stopVibration 积木走 playEffect/pulse/reset，
                // 转发桥接 onVibration 由原生振动；reset 为停止（原生侧时长很短自然结束）
                vibrationActuator: {
                  playEffect: function(type, opts) {
                    try {
                      var o = opts || {};
                      var d = Math.max(0, Math.min(o.duration || 0, 5000));
                      if (d > 0) {
                        window.__modeckBridge && window.__modeckBridge.onVibration && window.__modeckBridge.onVibration(d);
                      }
                    } catch (e) {}
                    return Promise.resolve();
                  },
                  pulse: function(intensity, duration) {
                    try {
                      var d = Math.max(0, Math.min(duration || 0, 5000));
                      if (d > 0) {
                        window.__modeckBridge && window.__modeckBridge.onVibration && window.__modeckBridge.onVibration(d);
                      }
                    } catch (e) {}
                    return Promise.resolve();
                  },
                  reset: function() { return Promise.resolve(); }
                },
                lightColorActuator: {
                  setColor: function() { return Promise.resolve(); }
                }
              };
              return this._fakePad;
            },
            _syncFakePad: function() {
              var pad = this._ensureFakePad();
              for (var i = 0; i < BUTTON_ORDER.length; i++) {
                var down = !!this._pressed[BUTTON_ORDER[i]];
                pad.buttons[i].pressed = down;
                pad.buttons[i].value = down ? 1 : 0;
              }
              var l = this._sticks.LEFT, r = this._sticks.RIGHT;
              pad.axes[0] = l.x; pad.axes[1] = -l.y;
              pad.axes[2] = r.x; pad.axes[3] = -r.y;
              try { pad.timestamp = (window.performance && performance.now) ? performance.now() : Date.now(); } catch (e) {}
              return pad;
            },
            installGamepadShim: function() {
              if (this._gamepadShim) { return; }
              this._gamepadShim = true;
              var self = this;
              var orig = null;
              try {
                var desc = Object.getOwnPropertyDescriptor(Navigator.prototype, 'getGamepads');
                if (desc && desc.get) { orig = desc.get.bind(navigator); }
              } catch (e) {}
              if (!orig) {
                try { orig = navigator.getGamepads ? navigator.getGamepads.bind(navigator) : null; } catch (e2) {}
              }
              var shim = function() {
                var pads = [];
                try { if (orig) { pads = orig() || []; } } catch (e) {}
                var out = [self._syncFakePad()];
                for (var i = 0; i < pads.length; i++) {
                  if (pads[i] && pads[i].connected && !MODECK_ID_RE.test(pads[i].id || '')) {
                    out.push(pads[i]);
                  }
                }
                return out;
              };
              try {
                navigator.getGamepads = shim;
                try { console.log(TAG + ' gamepad shim installed'); } catch (e3) {}
              } catch (e4) {
                try { console.log(TAG + ' gamepad shim FAILED: ' + e4); } catch (e5) {}
              }
            },
            // ---------- 扩展分包劫持 → 捕获 runtime（v7 核心） ----------
            _hookExtensionChunk: function() {
              try {
                var arr = self.webpackChunkscratch_extensions =
                  self.webpackChunkscratch_extensions || [];
                if (arr.push && arr.push.__modeckPush) { return; }
                var self = this;
                var origPush = arr.push ? arr.push.bind(arr) : null;
                var modeckPush = function(chunk) {
                  try {
                    if (!window.__modeckRequireExt && chunk && chunk[1] && typeof chunk[1] === 'object') {
                      chunk[1]['__modeck_ext_probe'] = function(module, exports, __webpack_require__) {
                        window.__modeckRequireExt = __webpack_require__;
                      };
                      if (Array.isArray(chunk[2])) { chunk[2].push(['__modeck_ext_probe']); }
                    }
                  } catch (e) {}
                  var r = origPush ? origPush.apply(this, arguments) : undefined;
                  try { self._captureRuntime(); } catch (e2) {}
                  return r;
                };
                modeckPush.__modeckPush = true;
                arr.push = modeckPush;
              } catch (e3) {}
            },
            _captureRuntime: function() {
              try {
                if (this._runtime) { return; }
                var req = window.__modeckRequireExt;
                if (!req || !req.c) { return; }
                for (var id in req.c) {
                  var exp = req.c[id] && req.c[id].exports;
                  if (!exp) { continue; }
                  var cls = exp.default || exp;
                  if (cls && cls.prototype && typeof cls.prototype.refreshFrameSnapshot === 'function'
                      && !cls.prototype.__modeckPatched) {
                    cls.prototype.__modeckPatched = true;
                    var self = this;
                    var methods = ['getInfo', 'refreshFrameSnapshot'];
                    for (var m = 0; m < methods.length; m++) {
                      (function(name) {
                        if (typeof cls.prototype[name] !== 'function') { return; }
                        var orig = cls.prototype[name];
                        cls.prototype[name] = function() {
                          if (!self._runtime && this.runtime) {
                            self._runtime = this.runtime;
                            self._onRuntimeAttached('ext.' + name);
                          }
                          return orig.apply(this, arguments);
                        };
                      })(methods[m]);
                    }
                  }
                }
              } catch (e) {}
            },
            _onRuntimeAttached: function(how) {
              try {
                var io = Object.keys((this._runtime.ioDevices) || {});
                console.log(TAG + ' runtime captured via ' + how + '; ioDevices=' + JSON.stringify(io));
              } catch (e) {}
              // 作品配置的按键映射：捕获即读一次缓存（readWorkMapping 轮询时也会现读）
              try {
                var m = this._workMappingRaw();
                if (m != null) {
                  this._workMapping = JSON.stringify(m);
                  console.log(TAG + ' work mapping: ' + this._workMapping);
                }
              } catch (e2) {}
            },
            // ---------- VM 获取（增强路径） ----------
            _scanWindow: function() {
              try {
                var keys = Object.keys(window);
                for (var i = 0; i < keys.length; i++) {
                  var v = null;
                  try { v = window[keys[i]]; } catch (e) { continue; }
                  if (this._vmLike(v)) { return v; }
                }
              } catch (e2) {}
              return null;
            },
            _hookJsonp: function() {
              try {
                var name = null;
                for (var k in window) {
                  if (k.indexOf('webpackJsonp') === 0) { name = k; break; }
                }
                if (!name) { return; }
                var arr = window[name] = window[name] || [];
                if (arr.push && arr.push.__modeckPush) { return; }
                var self = this;
                var origPush = arr.push ? arr.push.bind(arr) : null;
                var modeckPush = function(chunk) {
                  try {
                    if (!window.__modeckRequire && chunk && chunk[1] && typeof chunk[1] === 'object') {
                      chunk[1]['__modeck_probe'] = function(module, exports, __webpack_require__) {
                        window.__modeckRequire = __webpack_require__;
                      };
                      if (Array.isArray(chunk[2])) { chunk[2].push(['__modeck_probe']); }
                    }
                  } catch (e) {}
                  var r = origPush ? origPush.apply(this, arguments) : undefined;
                  try { self._scanModuleCache(); } catch (e2) {}
                  return r;
                };
                modeckPush.__modeckPush = true;
                arr.push = modeckPush;
              } catch (e3) {}
            },
            _scanModuleCache: function() {
              try {
                var req = window.__modeckRequire;
                if (!req || !req.c || this._vmLike(this._vm)) { return; }
                for (var id in req.c) {
                  var mod = req.c[id];
                  var exp = mod && mod.exports;
                  if (!exp) { continue; }
                  var cands = [exp, exp.default, exp.vm, exp.default ? exp.default.vm : null];
                  for (var i = 0; i < cands.length; i++) {
                    var v = cands[i];
                    if (this._vmLike(v)) {
                      this._vm = v;
                      this._onAttached('module-cache#' + id);
                      return;
                    }
                    if (v && v.prototype && v.prototype.postIOData && !v.prototype.__modeckPatched) {
                      v.prototype.__modeckPatched = true;
                      var self = this;
                      var methods = ['postIOData', 'greenFlag', 'start'];
                      for (var m = 0; m < methods.length; m++) {
                        (function(name) {
                          if (typeof v.prototype[name] !== 'function') { return; }
                          var orig = v.prototype[name];
                          v.prototype[name] = function() {
                            if (!self._vmLike(self._vm)) {
                              self._vm = this;
                              self._onAttached('prototype.' + name);
                            }
                            return orig.apply(this, arguments);
                          };
                        })(methods[m]);
                      }
                    }
                  }
                  if (this._vmLike(this._vm)) { return; }
                }
              } catch (e) {}
            },
            _stageCanvas: function() {
              var best = null, bestArea = 0;
              try {
                var list = document.querySelectorAll('canvas');
                for (var i = 0; i < list.length; i++) {
                  var rect = list[i].getBoundingClientRect();
                  var area = rect.width * rect.height;
                  if (rect.width > 0 && rect.height > 0 && area > bestArea) {
                    best = list[i];
                    bestArea = area;
                  }
                }
              } catch (e) {}
              return best;
            },
            _fiberKeysOf: function(el) {
              var out = [];
              try {
                var keys = Object.keys(el);
                for (var i = 0; i < keys.length; i++) {
                  var k = keys[i];
                  if (k.indexOf('__reactFiber') === 0 || k.indexOf('__reactInternalInstance') === 0) {
                    out.push(k);
                  }
                }
              } catch (e) {}
              return out;
            },
            tryAttachVM: function() {
              if (this._vmLike(this._vm)) { return true; }
              this._vm = null;
              try {
                if (this._vmLike(window.vm)) {
                  this._vm = window.vm;
                  this._onAttached('window.vm');
                  return true;
                }
              } catch (e) {}
              var w = this._scanWindow();
              if (w) {
                this._vm = w;
                this._onAttached('window-scan');
                return true;
              }
              this._hookJsonp();
              this._scanModuleCache();
              if (this._vmLike(this._vm)) {
                this._onAttached('module-cache');
                return true;
              }
              var canvas = this._stageCanvas();
              if (!canvas) { this._logFail('no-canvas'); return false; }
              var fiberKeys = this._fiberKeysOf(canvas);
              if (!fiberKeys.length) { this._logFail('no-fiber-key'); return false; }
              for (var f = 0; f < fiberKeys.length; f++) {
                var fiber = canvas[fiberKeys[f]];
                for (var hop = 0; hop < 200 && fiber; hop++) {
                  var props = fiber.memoizedProps;
                  if (props && typeof props === 'object') {
                    if (this._vmLike(props.vm)) {
                      this._vm = props.vm;
                      this._onAttached('fiber.props.vm@' + hop);
                      return true;
                    }
                    if (this._vmLike(props.value)) {
                      this._vm = props.value;
                      this._onAttached('fiber.props.value@' + hop);
                      return true;
                    }
                  }
                  fiber = fiber.return;
                }
              }
              this._logFail('fiber-walk-miss');
              return false;
            },
            _onAttached: function(how) {
              try {
                console.log(TAG + ' VM attached via ' + how);
              } catch (e3) {}
            },
            _logFail: function(reason) {
              var now = Date.now();
              if (now - this._lastFailLog < 4000) { return; }
              this._lastFailLog = now;
              try {
                console.log(TAG + ' attach pending: ' + reason);
              } catch (e) {}
            },
            startVMPoll: function() {
              if (this._vmPoll) { return; }
              var self = this;
              this._vmPoll = window.setInterval(function() {
                if (self.tryAttachVM()) {
                  window.clearInterval(self._vmPoll);
                  self._vmPoll = null;
                }
              }, 500);
            },
            // ---------- 输入入口 ----------
            postButton: function(control, isDown) {
              if (isDown) { this._pressed[control] = true; } else { delete this._pressed[control]; }
              // Gamepad shim 自动生效（扩展每帧轮询 getGamepads 读到）
            },
            postStick: function(stick, x, y) {
              var id = stick === 'L3' ? 'LEFT' : stick === 'R3' ? 'RIGHT' : stick;
              this._sticks[id] = { x: x, y: y };
              try { if (window.__modeckStick) window.__modeckStick(id, x, y); } catch (e) {}
            },
            postKeyboard: function(key, isDown) {
              // 1) VM 直连（VM 可达时）。键名必须转成 DOM event.key 形态（' '、'ArrowUp'、'e'…）：
              //    实体键盘在网页上产生的就是这种形态，部分 VM fork 不识别 Scratch 键名
              //    （发 'space' 不触发、发 ' ' 才触发；单字母两者相同所以看不出来）
              try {
                if (this.tryAttachVM() && this._vm.postIOData) {
                  var dom = this._scratchToDomKey(key);
                  this._vm.postIOData('keyboard', {key: dom.key, isDown: isDown});
                  try { console.log(TAG + ' kb via vm: ' + key + '->' + dom.key + ' ' + isDown); } catch (e0) {}
                  return;
                }
              } catch (e) {}
              // 2) runtime 键盘设备直写（v7：扩展补丁捕获 runtime 后可用；
              //    直接改 VM 的按键按下集合，无需 DOM 事件/isTrusted）
              try {
                if (this._runtime && this._runtime.ioDevices && this._runtime.ioDevices.keyboard) {
                  var dom = this._scratchToDomKey(key);
                  this._runtime.ioDevices.keyboard.postData({key: dom.key, isDown: isDown});
                  try { console.log(TAG + ' kb via runtime: ' + key + ' ' + isDown); } catch (e0) {}
                  return;
                }
              } catch (e2) {}
              // 3) DOM 合成事件兜底（最初可用形态：activeElement/body 目标 + 大写字母）
              try {
                var domKey = {
                  'up arrow': 'ArrowUp', 'down arrow': 'ArrowDown',
                  'left arrow': 'ArrowLeft', 'right arrow': 'ArrowRight',
                  'space': ' ', 'enter': 'Enter', 'shift': 'Shift',
                  'backspace': 'Backspace', 'delete': 'Delete',
                  'caps lock': 'CapsLock', 'scroll lock': 'ScrollLock',
                  'control': 'Control', 'escape': 'Escape', 'insert': 'Insert',
                  'home': 'Home', 'end': 'End', 'page up': 'PageUp', 'page down': 'PageDown'
                }[key];
                if (domKey === undefined) { domKey = key.length === 1 ? key.toUpperCase() : key; }
                var target = document.activeElement || document.body || window;
                target.dispatchEvent(new KeyboardEvent(isDown ? 'keydown' : 'keyup', {
                  key: domKey, bubbles: true, cancelable: true
                }));
                try { console.log(TAG + ' kb via dom: ' + key + ' ' + isDown); } catch (e0) {}
              } catch (e3) {}
            },
            _scratchToDomKey: function(key) {
              // 与官方 Gandi 包的 l 表一致（作品映射的键名归一化后即此集合）
              var map = {
                'space': [' ', 32],
                'up arrow': ['ArrowUp', 38],
                'down arrow': ['ArrowDown', 40],
                'left arrow': ['ArrowLeft', 37],
                'right arrow': ['ArrowRight', 39],
                'enter': ['Enter', 13],
                'shift': ['Shift', 16],
                'backspace': ['Backspace', 8],
                'delete': ['Delete', 46],
                'caps lock': ['CapsLock', 20],
                'scroll lock': ['ScrollLock', 145],
                'control': ['Control', 17],
                'escape': ['Escape', 27],
                'insert': ['Insert', 45],
                'home': ['Home', 36],
                'end': ['End', 35],
                'page up': ['PageUp', 33],
                'page down': ['PageDown', 34]
              };
              if (map[key]) { return { key: map[key][0], code: map[key][1] }; }
              if (key.length === 1) {
                var c = key.charCodeAt(0);
                var code = (c >= 97 && c <= 122) ? c - 32 : c; // a-z -> A-Z 的 keyCode
                return { key: key, code: code };
              }
              return { key: key, code: 0 };
            },
            postMouse: function(isDown) {
              this._mouseDown = isDown;
              this._emulateMouse(isDown);
            },
            /**
             * 「鼠标左键」自定义按键：在 VM 当前的鼠标位置按下/抬起。
             * @return 是否写成功
             */
            _emulateMouse: function(isDown) {
              try {
                var mouse = this._vm && this._vm.runtime && this._vm.runtime.ioDevices ? this._vm.runtime.ioDevices.mouse : null;
                if (!mouse) { return false; }
                var data = {isDown: isDown, button: 0};
                var r = this._stageRect();
                if (r) {
                  data.x = mouse.getClientX();
                  data.y = mouse.getClientY();
                  data.canvasWidth = r.width;
                  data.canvasHeight = r.height;
                }
                return this._postMouseData(data);
              } catch (e) { return false; }
            },
            // ---------- 鼠标数据格式 ----------
            // 与作品页舞台组件发给 VM 的一致：x/y 是相对舞台画布左上角的 CSS 像素，canvasWidth/Height 是画布的 CSS 尺寸。
            // VM 的 mouse 设备按 x/canvasWidth 换算舞台坐标，并且只在 isDown 变化、落点在画布内时触发「当角色/舞台被点击」；
            // 缺了 canvasWidth/Height 鼠标坐标会变成 NaN，也不会触发点击。
            /** 把一条鼠标数据直接写给 VM；@return 是否写成功 */
            _postMouseData: function(data) {
              try {
                if (!this.tryAttachVM() || !this._vm || !this._vm.postIOData) { return false; }
                this._vm.postIOData('mouse', data);
                return true;
              } catch (e) { return false; }
            },
            /** 舞台画布在页面里的位置和尺寸（CSS 像素）；取不到返回 null */
            _stageRect: function() {
              try {
                var c = this._stageCanvas();
                if (!c) { return null; }
                var rect = c.getBoundingClientRect();
                if (!(rect.width > 0) || !(rect.height > 0)) { return null; }
                return {left: rect.left, top: rect.top, width: rect.width, height: rect.height};
              } catch (e) { return null; }
            },
            /** WebView 像素坐标 → 画布内坐标（带画布尺寸）；不在舞台画布上时返回 null */
            _canvasPoint: function(x, y, viewWidthPx) {
              try {
                if (typeof x !== 'number' || typeof y !== 'number' || x < 0 || y < 0) { return null; }
                var r = this._stageRect();
                if (!r) { return null; }
                var cssWidth = window.innerWidth || document.documentElement.clientWidth;
                var scale = (viewWidthPx > 0 && cssWidth > 0) ? cssWidth / viewWidthPx : 1;
                var cx = x * scale - r.left;
                var cy = y * scale - r.top;
                if (cx < 0 || cx > r.width || cy < 0 || cy > r.height) { return null; }
                return {x: cx, y: cy, canvasWidth: r.width, canvasHeight: r.height};
              } catch (e) { return null; }
            },
            // ---------- 多指时「空白处点击」的页面侧兜底 ----------
            // 按住摇杆/按键期间落在空白处的手指，原生把它拆成标准单指流转发给页面，并在起落时调用
            // tapDown / tapUp。转发的触摸未必被页面当成一次点击：所以按下后先等一小会儿，
            // 页面一直没收到 touchstart 就按舞台组件同款的数据把这次点击直接写给 VM；
            // 收到了就交给页面自己处理，不重复注入。
            _tap: null,
            _tapWaitMs: 120,
            _lastTouchStart: -1e9,
            /** 页面上还按着的手指数（作品页自己收到的触摸，不含被拦掉的） */
            _domTouches: 0,
            _tapWatcherOn: false,
            _watchTouch: function() {
              if (this._tapWatcherOn) { return; }
              this._tapWatcherOn = true;
              var self = this;
              // 捕获阶段，先于页面自己的处理
              var onTouch = function(e) {
                if (e.pointerType && e.pointerType !== 'touch') { return; }
                if (self._tap && self._tap.emulating) {
                  // 已改走 VM 注入的这次触摸：起止都不让页面看到，免得同一点击被页面再处理一遍、或只收到一半
                  try { e.stopImmediatePropagation(); e.preventDefault(); } catch (e1) {}
                  return;
                }
                var type = e.type;
                if (type === 'touchstart' || type === 'pointerdown') { self._lastTouchStart = Date.now(); }
                var changed = e.changedTouches ? e.changedTouches.length : 0;
                if (type === 'touchstart') {
                  self._domTouches += changed || 1;
                } else if (type === 'touchend' || type === 'touchcancel') {
                  self._domTouches = Math.max(0, self._domTouches - (changed || 1));
                }
              };
              try {
                var types = ['touchstart', 'pointerdown', 'touchmove', 'pointermove', 'touchend', 'pointerup', 'touchcancel', 'pointercancel'];
                for (var i = 0; i < types.length; i++) { window.addEventListener(types[i], onTouch, true); }
              } catch (e2) {}
            },
            /**
             * 空白处的手指按下。
             * @param x/y WebView 像素坐标；viewWidthPx 为 WebView 宽度（像素），用来换算成页面 CSS 像素
             */
            tapDown: function(x, y, viewWidthPx) {
              this._watchTouch();
              // 已有一根空白处的手指在处理中：以它为准，后来的手指不再另起一次点击
              if (this._tap) { return; }
              try {
                if (!this.tryAttachVM() || !this._vm || !this._vm.postIOData) { return; }
                // 点在舞台画布之外（作品自带的 HTML 界面等）：只靠转发的真实触摸
                var pt = this._canvasPoint(x, y, viewWidthPx);
                if (!pt) { return; }
                var self = this;
                this._tap = {pt: pt, t0: Date.now(), released: false, emulating: false, timer: 0};
                this._tap.timer = window.setTimeout(function() { self._tapDecide(); }, this._tapWaitMs);
              } catch (e) {}
            },
            /** 判定窗口内出现过 touchstart 才算「页面收到了这次点击」。作品卡顿时原生调用和页面处理都会被推迟，
             *  先后顺序不一定，所以调用之前一小段时间内的也算。 */
            _tapSeen: function(t) { return this._lastTouchStart >= t.t0 - 250; },
            _tapDecide: function() {
              var t = this._tap;
              if (!t || !t.timer) { return; }
              t.timer = 0;
              if (this._tapSeen(t)) {
                this._tap = null;
                if (t.released) { this._guardStuckMouse(); }
                return;
              }
              t.emulating = true;
              if (!this._postMouseData({isDown: true, x: t.pt.x, y: t.pt.y, canvasWidth: t.pt.canvasWidth, canvasHeight: t.pt.canvasHeight})) {
                this._tap = null;
                return;
              }
              // 判定前手指就抬起了：按住两个 VM 步长以上再抬，保证「按下」被作品读到
              if (t.released) {
                var self = this;
                window.setTimeout(function() { self._tapRelease(t); }, 60);
              }
            },
            /**
             * 页面自己处理了这次触摸时的保险：手指抬起一小会儿后，页面上按着的手指数没有变少
             * （这根手指的抬起页面没收到）而鼠标还停在按下，就替它补一次抬起，不让点击卡在按下。
             * 「鼠标左键」按键按住期间鼠标本来就应该是按下的，不算。
             */
            _guardStuckMouse: function() {
              var self = this;
              var before = this._domTouches;
              window.setTimeout(function() {
                try {
                  if (self._mouseDown || self._tap || self._domTouches < before) { return; }
                  var mouse = self._vm && self._vm.runtime && self._vm.runtime.ioDevices ? self._vm.runtime.ioDevices.mouse : null;
                  if (mouse && mouse.getIsDown()) { self._postMouseData({isDown: false}); }
                } catch (e) {}
              }, 80);
            },
            /** 注入的按下必须跟着抬起：位置沿用已经算好的结果，不依赖此刻还能不能取到画布 */
            _tapRelease: function(t) {
              this._postMouseData({isDown: false, x: t.pt.x, y: t.pt.y, canvasWidth: t.pt.canvasWidth, canvasHeight: t.pt.canvasHeight, wasDragged: false});
              if (this._tap === t) { this._tap = null; }
            },
            /** 手指还在舞台画布上时，把这次点击的位置更新到手指处 */
            _tapMove: function(t, x, y, viewWidthPx) {
              var pt = this._canvasPoint(x, y, viewWidthPx);
              if (pt) { t.pt = pt; }
            },
            /**
             * 空白处的手指在舞台画布上移动。
             * @param x/y 手指当前处的 WebView 像素坐标
             */
            tapMove: function(x, y, viewWidthPx) {
              var t = this._tap;
              if (!t) { return; }
              var pt = this._canvasPoint(x, y, viewWidthPx);
              if (!pt) { return; }
              t.pt = pt;
              // 已改走 VM 注入：位置要跟着手指走，对应舞台组件对 touchmove 的处理
              if (t.emulating) {
                this._postMouseData({x: pt.x, y: pt.y, canvasWidth: pt.canvasWidth, canvasHeight: pt.canvasHeight});
              }
            },
            /**
             * 空白处的手指抬起。
             * @param x/y 手指抬起处的 WebView 像素坐标；负数表示位置未知（沿用之前的位置）
             */
            tapUp: function(x, y, viewWidthPx) {
              var t = this._tap;
              if (!t) { return; }
              if (t.timer) { t.released = true; this._tapMove(t, x, y, viewWidthPx); return; } // 还在判定窗口内：等 _tapDecide 收尾
              this._tap = null;
              if (t.emulating) {
                this._tapMove(t, x, y, viewWidthPx);
                this._tapRelease(t);
              } else {
                // 页面自己处理了这次触摸：事后确认它有把鼠标松开
                this._guardStuckMouse();
              }
            },
            postMotion: function(roll, pitch, yaw) {
              try { if (window.__modeckMotion) window.__modeckMotion(roll, pitch, yaw); } catch (e) {}
            },
            restart: function() {
              // 1) VM greenFlag（VM 可达时最干净）
              try {
                if (this.tryAttachVM() && this._vm) {
                  if (this._vm.stopAll) { try { this._vm.stopAll(); } catch (e2) {} }
                  if (this._vm.greenFlag) { this._vm.greenFlag(); return; }
                  if (this._vm.start) { this._vm.start(); return; }
                }
              } catch (e) {}
              // 2) 播放页的绿旗/重启按钮
              try {
                var sels = ['[class*="green-flag"]', '[class*="green_flag"]', '[class*="greenFlag"]',
                  '[class*="greenflag"]', '[aria-label*="绿旗"]', '[aria-label*="重新开始"]',
                  '[class*="restart"]', '[class*="reload"]'];
                for (var i = 0; i < sels.length; i++) {
                  var btn = document.querySelector(sels[i]);
                  if (btn) { btn.click(); return; }
                }
              } catch (e3) {}
              // 3) 兜底：整页刷新（必定重开作品；bridge 幂等会自动重注入）
              try { location.reload(); } catch (e4) {}
            },
            releaseAll: function() {
              this._pressed = {};
              if (this._mouseDown) { this._mouseDown = false; this._emulateMouse(false); }
              try {
                // 页面可能留着一次没松开的鼠标：离开试玩时一并抬起
                var mouse = this._vm && this._vm.runtime && this._vm.runtime.ioDevices ? this._vm.runtime.ioDevices.mouse : null;
                if (mouse && mouse.getIsDown()) { this._postMouseData({isDown: false}); }
              } catch (e) {}
              if (this._tap) {
                // 还没判定就取消；已经注入了按下的一律补抬起，绝不让鼠标停在按下
                if (this._tap.timer) { window.clearTimeout(this._tap.timer); }
                if (this._tap.emulating) { this._tapRelease(this._tap); }
                this._tap = null;
              }
              this._sticks = { LEFT: { x: 0, y: 0 }, RIGHT: { x: 0, y: 0 } };
            },
            // ---------- 作品按键映射（原生侧轮询读取，键盘键位唯一来源） ----------
            // 官方 W 函数（vendor~Gandi）同款读取：t.getGandiConfigProperty('modeckInputMapping')，
            // t 是 VM 实例（与 postIOData 同源）。桥接捕获的 this._vm 为主要通道，
            // runtime.vm/runtime 为兼容试探；getter 拿不到时在 runtime/target 上泛搜配置。
            _workMappingRaw: function() {
              try { this.tryAttachVM(); } catch (e0) {}
              var candidates = [];
              if (this._runtime) { candidates.push(this._runtime.vm, this._runtime); }
              if (this._vm) { candidates.push(this._vm, this._vm.runtime); }
              for (var i = 0; i < candidates.length; i++) {
                var h = candidates[i];
                if (!h || typeof h.getGandiConfigProperty !== 'function') { continue; }
                try {
                  var m = h.getGandiConfigProperty('modeckInputMapping');
                  if (m !== undefined) { this._gandiScan = 'getter'; return m; }
                } catch (e) {}
              }
              var scanned = this._scanGandiConfigs();
              if (scanned !== undefined) { return scanned; }
              var fished = this._fiberHunt();
              if (fished !== undefined) { return fished; }
              return this._tryTojson();
            },
            _fiberHit: null,
            _fiberHunt: function() {
              // 播放器组件把官方 W 读出的 mapping 存进 React state（Pe(o.mapping)）、
              // 分析对象存进 Oe(n)（n.modeckInputMapping）——沿 fiber 树找这两种形状。
              if (this._fiberHit) { return this._fiberHit; }
              var looksLike = function(o) {
                return o && typeof o === 'object' && o.schemaVersion === 1 && Array.isArray(o.bindings);
              };
              var pick = function(o) {
                if (looksLike(o)) { return o; }
                if (o && typeof o === 'object' && looksLike(o.modeckInputMapping)) { return o.modeckInputMapping; }
                return null;
              };
              var self = this;
              var visited = 0;
              var found = null;
              var queue = [];
              var enqueueFiber = function(el) {
                try {
                  var keys = Object.keys(el);
                  for (var i = 0; i < keys.length; i++) {
                    var k = keys[i];
                    if (k.indexOf('__reactFiber') === 0 || k.indexOf('__reactInternalInstance') === 0) {
                      queue.push(el[k]);
                      return true;
                    }
                  }
                } catch (e) {}
                return false;
              };
              try {
                var anchors = document.querySelectorAll('canvas,[id*=root],[class*=player],[class*=stage],[class*=gandi]');
                for (var a = 0; a < anchors.length && queue.length === 0; a++) { enqueueFiber(anchors[a]); }
                if (queue.length === 0) {
                  var all = document.querySelectorAll('*');
                  for (var i = 0; i < all.length && i < 600 && queue.length === 0; i++) { enqueueFiber(all[i]); }
                }
                // 状态在舞台的祖先组件里：先把锚点的 return 链全部入队，再 BFS 其子树
                var up = queue.slice();
                for (var u = 0; u < up.length; u++) {
                  var f = up[u].return;
                  while (f && queue.indexOf(f) === -1) { queue.push(f); f = f.return; }
                }
                var cursor = 0;
                while (cursor < queue.length && visited < 4000 && !found) {
                  var fiber = queue[cursor];
                  cursor++;
                  visited++;
                  if (!fiber || typeof fiber !== 'object') { continue; }
                var hook = fiber.memoizedState;
                for (var h = 0; h < 60 && hook && !found; h++) {
                  var hv = hook.memoizedState;
                  found = pick(hv);
                  // 顺手捕获 VM：官方门面（main 包）证实 VM 上有 getGandiConfigProperty
                  if (!self._vm && self._vmLike(hv)) {
                    self._vm = hv;
                    console.log(TAG + ' VM captured via fiber state');
                  }
                  if (!found) { hook = hook.next; }
                }
                if (!found && fiber.memoizedProps && typeof fiber.memoizedProps === 'object') {
                  var pks = Object.keys(fiber.memoizedProps);
                  for (var p = 0; p < pks.length && !found; p++) {
                    var pv;
                    try { pv = fiber.memoizedProps[pks[p]]; } catch (e3) { continue; }
                    found = pick(pv);
                    if (!self._vm && pv && typeof pv === 'object') {
                      // 播放器组件树里有 props.vm 直接挂 VM（G.c 组件），context 形态是 pv.vm
                      try {
                        if (self._vmLike(pv)) {
                          self._vm = pv;
                          console.log(TAG + ' VM captured via fiber props');
                        } else if (self._vmLike(pv.vm)) {
                          self._vm = pv.vm;
                          console.log(TAG + ' VM captured via fiber props.vm');
                        }
                      } catch (e7) {}
                    }
                  }
                }
                  if (!found) {
                    try { if (fiber.child) { queue.push(fiber.child); } } catch (e4) {}
                    try { if (fiber.sibling) { queue.push(fiber.sibling); } } catch (e5) {}
                  }
                }
              } catch (e6) {}
              if (found) {
                this._fiberHit = found;
                self._gandiScan = 'fiber';
                console.log(TAG + ' work mapping via fiber hunt');
                return found;
              }
              return undefined;
            },
            _tojsonTried: false,
            _tryTojson: function() {
              // 最后的页面内手段：vm.toJSON() 序列化整个工程——CCW 保存/导出必须把
              // gandi.configs 写回 project.json，故序列化产物里应带完整配置。
              // 序列化开销大，每个页面只做一次；Promise 形态则异步落缓存供下轮读取。
              if (this._tojsonTried) { return this._tojsonHit ? this._workMappingParsed : undefined; }
              this._tojsonTried = true;
              try {
                var vm = this._vm;
                if (!vm || typeof vm.toJSON !== 'function') { return undefined; }
                var out = vm.toJSON();
                if (out && typeof out.then === 'function') {
                  var self = this;
                  out.then(function(s) {
                    try {
                      var obj = JSON.parse(s);
                      var configs = obj && obj.gandi && obj.gandi.configs;
                      if (configs && configs.modeckInputMapping !== undefined) {
                        self._tojsonHit = true;
                        self._workMappingParsed = configs.modeckInputMapping;
                        self._gandiScan = 'tojson';
                        console.log(TAG + ' work mapping via toJSON');
                      }
                    } catch (e2) {}
                  });
                  return undefined;
                }
                var obj = typeof out === 'string' ? JSON.parse(out) : out;
                var configs = obj && obj.gandi && obj.gandi.configs;
                if (configs && configs.modeckInputMapping !== undefined) {
                  this._tojsonHit = true;
                  this._workMappingParsed = configs.modeckInputMapping;
                  this._gandiScan = 'tojson';
                  console.log(TAG + ' work mapping via toJSON');
                  return this._workMappingParsed;
                }
              } catch (e) {}
              return undefined;
            },
            _scanGandiConfigs: function() {
              // fork 把 gandi.configs 挂在 runtime 或 target 的哪个字段不可考，
              // 浅层泛搜：跳过 blocks 等大对象，找 .configs.modeckInputMapping / .modeckInputMapping
              this._gandiScan = 'miss';
              var roots = [];
              if (this._runtime) { roots.push(this._runtime); }
              if (this._vm && this._vm.runtime && this._vm.runtime !== this._runtime) { roots.push(this._vm.runtime); }
              for (var r = 0; r < roots.length; r++) {
                var rt = roots[r];
                var owners = [rt];
                try { if (rt.targets && rt.targets.length) { owners = owners.concat(rt.targets); } } catch (e) {}
                for (var i = 0; i < owners.length; i++) {
                  var o = owners[i];
                  if (!o || typeof o !== 'object') { continue; }
                  var keys;
                  try { keys = Object.keys(o); } catch (e2) { continue; }
                  for (var k = 0; k < keys.length; k++) {
                    var key = keys[k];
                    if (key === 'blocks' || key === '_blocks' || key === 'variables' ||
                        key === 'comments' || key === 'costumes' || key === 'sounds' || key === 'targets') {
                      continue;
                    }
                    var v;
                    try { v = o[key]; } catch (e3) { continue; }
                    if (!v || typeof v !== 'object' || Array.isArray(v)) { continue; }
                    try {
                      if (v.configs && typeof v.configs === 'object' && v.configs.modeckInputMapping !== undefined) {
                        this._gandiScan = 'hit:' + key + '.configs';
                        return v.configs.modeckInputMapping;
                      }
                      if (v.modeckInputMapping !== undefined) {
                        this._gandiScan = 'hit:' + key;
                        return v.modeckInputMapping;
                      }
                    } catch (e4) {}
                  }
                }
              }
              return undefined;
            },
            readWorkMapping: function() {
              // 属性存在即作品侧定论：null = 未配置 → 回空表让原生侧停止轮询（空表不缓存）
              try {
                var m = this._workMappingRaw();
                if (m !== undefined) {
                  if (m == null) { return '{"schemaVersion":1,"bindings":[],"ignoredKeys":[]}'; }
                  this._workMapping = JSON.stringify(m);
                  return this._workMapping;
                }
              } catch (e) {}
              return this._workMapping || null;
            },
            getProjectResourceUrls: function() {
              // 工程文件候选 URL：.sb3 直接命中；其余 fetch/XHR 记录交给原生按 ZIP 校验。
              // 顺序：.sb3 命中 → 其余按发现先后（工程文件通常加载较早）
              try {
                var seen = {};
                var out = [];
                var push = function(n) {
                  if (!n || seen[n]) { return; }
                  seen[n] = true;
                  out.push(n);
                };
                var i, n;
                for (n in this._netUrls) {
                  if (Object.prototype.hasOwnProperty.call(this._netUrls, n)) { push(n); }
                }
                var entries = performance.getEntriesByType('resource') || [];
                for (i = 0; i < entries.length; i++) {
                  n = entries[i].name || '';
                  var it = entries[i].initiatorType;
                  if (it === 'fetch' || it === 'xmlhttprequest' || /\.sb3([?#]|$)/i.test(n)) { push(n); }
                }
                var sb3 = [], rest = [];
                for (i = 0; i < out.length; i++) {
                  if (/\.sb3([?#]|$)/i.test(out[i])) { sb3.push(out[i]); } else { rest.push(out[i]); }
                }
                return JSON.stringify(sb3.concat(rest).slice(0, 40));
              } catch (e) { return '[]'; }
            },
            // ---------- 作品是否使用 modeck 扩展（播放页自动切换模式的唯一依据） ----------
            isModeckWork: function() {
              // 严格判定「使用了 modeck 扩展」：扩展 runtime 已捕获 / 扩展管理器已加载 /
              // _blockInfo 已注册 / 工程积木存在 modeck_ 前缀 opcode（与官方 extensionIds 语义一致）
              try { if (this._runtime) { return 'true'; } } catch (e) {}
              try {
                var vm = this._vm;
                if (!vm || !vm.runtime) { return 'false'; }
                var s = vm.extensionManager && vm.extensionManager.loadedExtensions;
                if (s && typeof s.has === 'function' && s.has('modeck')) { return 'true'; }
                var infos = vm.runtime._blockInfo;
                if (infos && infos.length) {
                  for (var i = 0; i < infos.length; i++) {
                    if (infos[i] && infos[i].id === 'modeck') { return 'true'; }
                  }
                }
                var targets = vm.runtime.targets || [];
                for (var t = 0; t < targets.length; t++) {
                  var blocks = targets[t] && targets[t].blocks && targets[t].blocks._blocks;
                  for (var id in blocks) {
                    if (String((blocks[id] && blocks[id].opcode) || '').indexOf('modeck') === 0) { return 'true'; }
                  }
                }
              } catch (e2) {}
              return 'false';
            },
            // ---------- 诊断 ----------
            status: function() {
              return JSON.stringify({
                version: 'v19',
                vm: !!(this._vm && this._vm.runtime),
                runtime: !!this._runtime,
                gamepadShim: !!this._gamepadShim,
                polling: !!this._vmPoll,
                pressed: Object.keys(this._pressed)
              });
            },
            diag: function() {
              var netCount = 0;
              try { for (var k in this._netUrls) { netCount++; } } catch (e) {}
              var vmGetter = false;
              try { vmGetter = !!(this._vm && typeof this._vm.getGandiConfigProperty === 'function'); } catch (e) {}
              var out = {
                bridge: 'v19',
                vm: !!(this._vm && this._vm.runtime),
                vmGetter: vmGetter,
                runtime: !!this._runtime,
                workMapping: this._workMapping || null,
                gandiScan: this._gandiScan || null,
                netUrls: netCount,
                vmGlobal: false,
                gamepadShim: !!this._gamepadShim,
                extChunkHooked: false,
                extRequireCaptured: !!window.__modeckRequireExt,
                canvas: 0,
                iframes: 0
              };
              try { out.vmGlobal = !!(window.vm && window.vm.runtime); } catch (e0) {}
              try { out.canvas = document.querySelectorAll('canvas').length; } catch (e1) {}
              try { out.iframes = document.querySelectorAll('iframe').length; } catch (e5) {}
              try { out.extChunkHooked = !!(self.webpackChunkscratch_extensions &&
                      self.webpackChunkscratch_extensions.push &&
                      self.webpackChunkscratch_extensions.push.__modeckPush); } catch (e6) {}
              try {
                if (this._runtime && this._runtime.ioDevices) {
                  out.runtimeIo = Object.keys(this._runtime.ioDevices);
                }
              } catch (e2) {}
              try {
                var pads = navigator.getGamepads ? navigator.getGamepads() : null;
                if (pads && pads.length > 0) {
                  var p0 = pads[0];
                  out.fakeGamepadTest = {
                    id: p0 ? String(p0.id).slice(0, 48) : null,
                    connected: p0 ? !!p0.connected : false,
                    buttons: p0 && p0.buttons ? p0.buttons.length : 0,
                    axes: p0 && p0.axes ? p0.axes.length : 0
                  };
                }
              } catch (e7) { out.gamepadError = String(e7).slice(0, 80); }
              return JSON.stringify(out);
            }
          };
          window.__modeckBridge = bridge;
          bridge.installGamepadShim();
          bridge._hookExtensionChunk();
          bridge._hookNetwork();
          bridge.startVMPoll();
          // 兜底震动：无执行器的调用方走 navigator.vibrate，转原生
          try {
            if (typeof navigator.vibrate === 'function' && !navigator.vibrate.__modeckHooked) {
              navigator.vibrate.__modeckHooked = true;
              var origVibrate = navigator.vibrate.bind(navigator);
              navigator.vibrate = function(pattern) {
                try {
                  var d = pattern instanceof Array ? pattern[0] : pattern;
                  if (typeof d === 'number' && d > 0) {
                    window.__modeckBridge && window.__modeckBridge.onVibration && window.__modeckBridge.onVibration(Math.min(d, 5000));
                  }
                } catch (e) {}
                return true;
              };
            }
          } catch (e) {}
          // 放大资源时间线缓冲，避免长列表页把工程文件的加载记录挤出
          try { performance.setResourceTimingBufferSize(2000); } catch (e) {}
        })();
    """.trimIndent()

    fun inject(webView: WebView) {
        webView.post {
            // 弹窗尺寸覆盖：播放页 onPageStarted / onPageFinished 都会调 inject，
            // 重复执行幂等；head 解析完成后会被挪到 head 末尾，排在外链 CSS 之后
            webView.evaluateJavascript(PLAYER_MODAL_OVERRIDE_JS, null)
            webView.evaluateJavascript(BRIDGE_JS, null)
            // 全屏 DOM 状态同步要在页面脚本运行前生效，onPageStarted 的注入时机足够早
            webView.evaluateJavascript(FULLSCREEN_SPOOF_JS, null)
        }
    }

    /**
     * 宿主主动结束 HTML5 全屏（摘除 custom view）时同步清掉 DOM 全屏状态。
     * 页面自己调 exitFullscreen 的路径已由 FULLSCREEN_SPOOF_JS 的钩子覆盖，
     * 这里只兜宿主侧（onDestroy / onCustomViewHidden 强制收回）。幂等。
     */
    fun notifyDomFullscreenExited(webView: WebView) {
        val js = "(function(){try{" +
            "window.__modeckFsClear&&window.__modeckFsClear();" +
            "}catch(e){}})();"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    /**
     * 设置页面全屏的「嵌入模式」开关（对应 window.__modeckFsEmbed，页面重载后由
     * onPageStarted/Finished 随注入重设）：
     * enabled = MoDeck 模拟器模式——WebView 已嵌在屏幕框内，页面调 requestFullscreen
     * 时只同步 DOM 全屏状态、跳过原生调用，避免 onShowCustomView 的全屏接管把掌机
     * 布局整个盖掉；enabled = false（普通模式）时原生全屏照常，custom view 全屏显示。
     */
    fun setFullscreenEmbed(webView: WebView, enabled: Boolean) {
        val js = "(function(){try{window.__modeckFsEmbed=" + enabled + ";}catch(e){}})();"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    /**
     * 通知页面视口已变化。播放页只在收到 orientationchange 事件时才重算舞台显示范围
     * （普通 resize 事件不触发重算），而 WebView 视图被原生改尺寸不会产生该事件，
     * 故模拟器屏幕框 ↔ 全屏切换后需手动派发，否则作品仍按旧视口尺寸显示。
     */
    fun notifyViewportChanged(webView: WebView) {
        // 派发前用 __modeckFsSuspend 无声摘掉 DOM 全屏状态：站点的 orientationchange
        // 兜底（fullscreenElement 非空即调 exitFullscreen）会把全屏信号清掉，导致
        // 切换 MoDeck/普通模式、旋转掌机后需要全屏判定的作品失效；事件派发完
        // __modeckFsResume 无声恢复，作品视角状态从未变化。未进过全屏时两者皆空操作。
        val js = "(function(){try{" +
            "var __fsSuspended=window.__modeckFsSuspend&&window.__modeckFsSuspend();" +
            "window.dispatchEvent(new Event('orientationchange'));" +
            "window.dispatchEvent(new Event('resize'));" +
            "if(__fsSuspended&&window.__modeckFsResume){window.__modeckFsResume();}" +
            "}catch(e){}})();"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    /** 暂停或恢复作品运行时，沿用试玩页自身的 VM runtime.setPaused 机制。 */
    fun setPaused(webView: WebView, paused: Boolean) {
        val js = "(function(){try{" +
            "var vm=window.__modeckBridge&&window.__modeckBridge.getVM&&window.__modeckBridge.getVM();" +
            "if(vm&&vm.runtime&&typeof vm.runtime.setPaused==='function'){vm.runtime.setPaused(" +
            paused + ");}" +
            "}catch(e){}})();"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    /** 模拟模式下隐藏作品自带移动端触控键；普通模式恢复显示 */
    fun setMobileControlsHidden(webView: WebView, hidden: Boolean) {
        if (hidden) {
            injectMobileControlsHidden(webView)
        } else {
            val js = "(function(){var s=document.getElementById('__modeck_hide_mobile');" +
                "if(s&&s.parentNode){s.parentNode.removeChild(s);}})();"
            webView.post { webView.evaluateJavascript(js, null) }
        }
    }

    /**
     * 注入隐藏移动端虚拟按键的样式；CSS 对后创建的元素同样生效，页面加载早期注入即可。
     * 与 PLAYER_MODAL_OVERRIDE_JS 同一条铁律：只往 head 里挂，head 未解析出来时短暂轮询，
     * 绝不 append 到 document / documentElement（否则会顶掉文档根节点，整页白屏）。
     */
    private fun injectMobileControlsHidden(webView: WebView) {
        val css = MOBILE_CONTROLS_HIDE_CSS
        if (css.isBlank()) return
        val js = "(function(){var s=document.getElementById('__modeck_hide_mobile');" +
            "if(!s){s=document.createElement('style');s.id='__modeck_hide_mobile';}" +
            "s.textContent=" + css.jsLiteral() + ";" +
            "function attach(){var h=document.head;if(h){h.appendChild(s);return true;}return false;}" +
            "if(attach()){return;}" +
            "var n=0;var t=setInterval(function(){" +
            "if(attach()||++n>40){clearInterval(t);}" +
            "},25);" +
            "})();"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    private fun String.jsLiteral(): String =
        "\"" + replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
}
