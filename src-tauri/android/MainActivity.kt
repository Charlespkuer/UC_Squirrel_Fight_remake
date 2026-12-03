package com.ssdz.classic

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.enableEdgeToEdge
import org.json.JSONObject

class MainActivity : TauriActivity() {
  /** Tauri 创建出来的 WebView；onPause 时用它把最后一次防抖写盘立刻刷到原生存档。 */
  private var gameWebView: WebView? = null

  /** 导出桥要接系统权限回调（Android 9 及以下写公共下载目录需要存储权限）。 */
  private var exportBridge: AndroidExportBridge? = null

  /** 主线程消息队列：用来「稍等一拍再冻结 WebView」。 */
  private val ui = Handler(Looper.getMainLooper())

  /** 合并连续的系统配置变化：新机（Android 16 / 折叠屏 / 分屏）一次转屏或系统栏动画
   *  会在几帧内连发多次 `onConfigurationChanged`。每次立即 evaluate 会让页面反复
   *  fitCanvas，表现就是「界面缩放不停切换」。这里只保留最后一拍，80ms 后通知一次。 */
  private val relayoutRunnable = Runnable {
    try {
      gameWebView?.evaluateJavascript(
        "window.__ssdzRelayout && window.__ssdzRelayout()",
        null,
      )
    } catch (_: Exception) {
      // 页面还没建好；启动/回前台还会再补一次。
    }
  }

  /** 生命周期序号：onPause 排的冻结任务只有在期间没回到前台时才执行。 */
  private var lifecycleSeq = 0

  /** 当前是否已冻结（pauseTimers）。 */
  private var frozen = false

  /** 设置页「后台运行」：true = 切后台不冻结计时器（音乐也由页面自己决定是否继续）。 */
  @Volatile private var backgroundRun = false

  companion object {
    /* 为什么冻结要延后 250ms：onPause 里那段 evaluateJavascript 要先把音乐 pause 掉、
     * 再把最后一次存档 flush 出去（安卓这一串是异步 IPC）。立刻 pauseTimers 有可能把
     * 还没执行的脚本一起按停 —— 那正是「有时候退出会存档、有时候不会」的成因之一。
     * 250ms 足够闲时跑完这次写盘，又不会让后台多跑多久。 */
    private const val FREEZE_DELAY_MS = 250L
  }

  /**
   * Android 16 / Adreno 8xx 的合成器绿色空层规避开关。
   *
   * Chromium 公开放置的问题（issues.chromium.org/576362369，SM-S928B / Android 16）：
   * WebView 在 Vulkan 合成路径下会丢掉**整块贴图层**，页面只剩 CSS 底色与文字/悬浮 DOM
   * —— 与玩家反馈的「深绿底 + 只显示部分特效与悬浮奖励」一致。K90 Pro Max 与
   * MagicPad3 Pro 都是第五代骁龙 8 至尊版（SM8850）+ Android 16，Honor 100 Pro 是
   * 8 Gen 2 + Android 14（不走 Vulkan 路径），正好解释「只有新机绿屏」。
   *
   * 原生层没有 `--disable-features=WebViewVulkanIntermediateBuffer` 的公开入口，所以
   * 在 WebView 上显式落到软件图层：整棵页面由 HWUI 画进软件位图，绕开 Vulkan 合成器。
   * 只对已知风险 SoC 自动开启；其它机器可用 Intent extra `forceSoftware=true` 或页面里的
   * `window.SSDZRender.setSoftwareRender('1')` 做验证/逃生。
   */
  private var forceSoftwareRender = false

  @Volatile private var softwareRender = false

  private var probeEnabled = false
  private var probeStarted = 0L
  private var greenStrikes = 0
  private var lastSurfaceRepair = 0L
  private var probeBitmap: Bitmap? = null
  private var probePixels: IntArray? = null
  private val probeSize = 96
  private val screenProbe = object : Runnable {
    override fun run() {
      if (!probeEnabled) return
      try { probeScreen() } catch (_: Exception) { greenStrikes = 0 }
      val elapsed = android.os.SystemClock.uptimeMillis() - probeStarted
      if (probeEnabled) ui.postDelayed(this, if (elapsed < 60_000L) 3_000L else if (elapsed < 300_000L) 15_000L else 30_000L)
    }
  }

  private fun startScreenProbe() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    probeEnabled = true
    probeStarted = android.os.SystemClock.uptimeMillis()
    greenStrikes = 0
    ui.removeCallbacks(screenProbe)
    ui.postDelayed(screenProbe, 3000L)
  }

  private fun stopScreenProbe() {
    probeEnabled = false
    greenStrikes = 0
    ui.removeCallbacks(screenProbe)
  }

  private fun probeScreen() {
    if (softwareRender || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val view = gameWebView ?: return
    if (!view.isShown || view.width < probeSize || view.height < probeSize) return
    val location = IntArray(2)
    view.getLocationInWindow(location)
    val left = (location[0] + (view.width - probeSize) / 2).coerceAtLeast(0)
    val top = (location[1] + (view.height - probeSize) / 2).coerceAtLeast(0)
    val bitmap = probeBitmap ?: Bitmap.createBitmap(probeSize, probeSize, Bitmap.Config.ARGB_8888).also { probeBitmap = it }
    val pixels = probePixels ?: IntArray(probeSize * probeSize).also { probePixels = it }
    PixelCopy.request(window, Rect(left, top, left + probeSize, top + probeSize), bitmap, { result ->
      if (result != PixelCopy.SUCCESS || !probeEnabled || softwareRender) { greenStrikes = 0; return@request }
      try {
        bitmap.getPixels(pixels, 0, probeSize, 0, 0, probeSize, probeSize)
        var green = 0
        var total = 0
        for (y in 0 until probeSize step 3) for (x in 0 until probeSize step 3) {
          val color = pixels[y * probeSize + x]
          val r = (color shr 16) and 255
          val g = (color shr 8) and 255
          val b = color and 255
          if (r < 40 && g > 130 && b < 212 && g - r > 90 && g - b > 25) green++
          total++
        }
        if (total == 0 || green * 100 < total * 92) { greenStrikes = 0; return@request }
        greenStrikes++
        if (greenStrikes < 2) return@request
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastSurfaceRepair > 12_000L) {
          lastSurfaceRepair = now
          view.invalidate()
          view.requestLayout()
          view.evaluateJavascript("window.__ssdzRepairSurface && window.__ssdzRepairSurface()", null)
        } else {
          greenStrikes = 0
          applySoftwareRender(view, true)
          view.evaluateJavascript("window.__ssdzRenderCompatAuto && window.__ssdzRenderCompatAuto()", null)
        }
      } catch (_: Exception) { greenStrikes = 0 }
    }, ui)
  }

  /** 只在 Android 16 + 现场确认过绿屏的**整机**上自动启用（K90 Pro Max / MagicPad3 Pro）。
   *
   *  ⚠ 自动档只覆盖这两台现场确认过绿屏的机器（同 SM8850 的其它机型不算）。
   *  1.1.6 曾把 SM8450/8475/8550/8650/8750 一起自动落到软件层；1.1.7 又按 SoC 把整个
   *  SM8850 家族都按到软件层 —— 软件光栅化要把整棵 WebView 每帧画到 CPU 上（模拟器实测
   *  50 分位 16.7ms → 33.3ms，约 30fps），于是“画面本来正常的机器”更新后变成战斗卡顿。
   *  没有绿屏证据的机器不再自动开；仍可用设置页「兼容渲染 → 开」或
   *  `--ez forceSoftware true` 手动逃生。 */
  private fun shouldUseSoftwareRenderer(): Boolean {
    if (Build.VERSION.SDK_INT < 36) return false
    val maker = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MANUFACTURER else ""
    val model = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else ""
    val qualcomm = maker.equals("Qualcomm", ignoreCase = true) ||
      Build.HARDWARE.startsWith("qcom", ignoreCase = true)
    if (!qualcomm) return false
    val known = listOf("SM8850")
    if (!known.any { model.startsWith(it, ignoreCase = true) }) return false
    /* 【2026-11 性能口径】**同 SoC 不等于同毛病**：1.1.6/1.1.7 只要 SM8850 就自动落软件层，
     * 于是所有新骁龙 8 至尊版（不止 K90 Pro Max）都被按到 CPU 光栅化 —— 模拟器实测软件层
     * 满分辨率 50 分位 33ms（约 30fps，硬件路径 16.7ms/60fps），这正是玩家反馈“战斗还是卡”
     * 的主要来源。自动档现在只认**现场确认过绿屏**的整机（K90 Pro Max / MagicPad3 Pro，
     * 按型号/产品名/代号匹配）；其余 SM8850 保持硬件渲染，真遇到绿屏仍可在
     * 「系统 → 兼容渲染 → 开」手动逃生，或 `--ez forceSoftware true`。 */
    val names = listOf(Build.MODEL, Build.DEVICE, Build.PRODUCT, Build.BRAND, Build.MANUFACTURER)
      .joinToString(" ").lowercase().replace(" ", "")
    return names.contains("k90") || names.contains("25102") ||
      names.contains("magicpad3") || names.contains("elpw") || names.contains("elpn")
  }

  /** 切 WebView 的图层类型；必须在主线程调用。重复调用是幂等的。 */
  private fun applySoftwareRender(view: WebView?, enabled: Boolean) {
    val target = view ?: return
    ui.post {
      try {
        target.setLayerType(if (enabled) View.LAYER_TYPE_SOFTWARE else View.LAYER_TYPE_HARDWARE, null)
        softwareRender = enabled
      } catch (_: Exception) {
        // 个别 ROM 不允许改图层；保持默认硬件路径，页面照样能玩。
      }
    }
  }

  /** 调试/逃生桥：`window.SSDZRender.setSoftwareRender('auto'|'1'|'0')`。 */
  private inner class RenderBridge {
    @JavascriptInterface
    fun setSoftwareRender(mode: String): String {
      val text = mode.trim().lowercase()
      val on = when (text) {
        "1", "true", "on" -> true
        "0", "false", "off" -> false
        else -> shouldUseSoftwareRenderer() || forceSoftwareRender
      }
      applySoftwareRender(gameWebView, on)
      return JSONObject().put("ok", true).put("software", on).put("mode", text).toString()
    }

    @JavascriptInterface
    fun renderInfo(): String = JSONObject()
      .put("software", softwareRender)
      .put("sdk", Build.VERSION.SDK_INT)
      .put("soc", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else "")
      .toString()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    /* 验证/逃生：`adb shell am start ... --ez forceSoftware true` 强制软件图层。 */
    forceSoftwareRender = intent?.getBooleanExtra("forceSoftware", false) == true
    super.onCreate(savedInstanceState)
  }

  /** 告诉页面「进后台了」：停音乐 + 立刻把最后一次存档刷到原生存档 + 导出一份到下载目录。
   *
   *  以前这里只 flush 存档，不停音乐：安卓 WebView 的 <audio> 不跟应用生命周期走，
   *  按 Home 之后 AudioPlaybackConfiguration 仍然是 state:started（API 35 模拟器实测），
   *  玩家听到的就是「音乐一直在后台响，除非彻底杀掉后台」。 */
  private fun notifyPageBackground() {
    try {
      gameWebView?.evaluateJavascript(
        "window.__ssdzEnterBackground && window.__ssdzEnterBackground();" +
          "window.__ssdzFlushSave && window.__ssdzFlushSave();" +
          "window.__ssdzAutoExportSave && window.__ssdzAutoExportSave()",
        null,
      )
    } catch (_: Exception) {
      // WebView 已被销毁时忽略；下一次启动会从 progress.json 恢复。
    }
  }

  /** 冻结 WebView：rAF / setInterval 一起停摆，后台不再推进游戏进度（音乐由上面那段 JS 停）。 */
  private fun freezeWebViewSoon() {
    /* Android 16（API 36，含小米 HyperOS 3 / 澎湃 3）**不再冻结 WebView**：
     * 实测（Android 16 x86_64 模拟器 / WebView 133）按 Home 超过 250ms 后，
     * `onPause()` + `pauseTimers()` 能让页面在回前台时**永远停在被冻结前的最后一帧** ——
     * DOM 还在、JS 还能跑（CDP 能改节点），但画面不再更新：该出现的名字缺字、
     * 新加的图层不出现；切后台时间再长一点就是整屏黑/旧画面。玩家看到的是
     * 「黑屏 / 屏幕显示有问题」（2026-10 红米 K90 Pro Max / HyperOS 3 反馈）。
     *
     * 计时器继续跑只会让体力/建筑这类按时间推进的进度在后台照算（与设置里
     * 「后台运行：开」相同），耗电差异远小于黑屏；音乐的暂停仍由上面的
     * notifyPageBackground() 交给页面处理。Android 15 及以下保持原冻结行为。 */
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) return
    /* 玩家在设置里打开「后台运行」时不冻结：让计时器 / 动画继续跑（更耗电，玩家自己选）。 */
    if (backgroundRun) return
    val view = gameWebView ?: return
    if (frozen) return
    val seq = lifecycleSeq
    ui.postDelayed({
      if (lifecycleSeq != seq || frozen) return@postDelayed   // 这期间已经回到前台了
      try {
        view.onPause()
        view.pauseTimers()
        frozen = true
      } catch (_: Exception) {
        // 冻结失败不影响存档；下一次 onResume 会照常恢复。
      }
    }, FREEZE_DELAY_MS)
  }

  /** 解冻：恢复 JS 计时器与渲染，再让页面把音乐接回原来的位置。 */
  private fun thawWebView() {
    try {
      /* pauseTimers 是进程级状态，frozen 只是这个 Activity 的记账。
       * Activity 重建后 frozen 会归零，仍必须恢复上一个实例暂停的计时器。 */
      gameWebView?.resumeTimers()
      gameWebView?.onResume()
    } catch (_: Exception) {
      // 忽略：实在恢复不了，下一次启动会重新建一个 WebView。
    }
    frozen = false
  }

  override fun onPause() {
    lifecycleSeq++
    stopScreenProbe()
    /* 安卓按 Home / 切后台 / 被系统回收前先让前端停音乐并 flush 一次；
     * 前端的 pagehide 在部分 WebView 上不触发，不能只靠 400ms 防抖。 */
    notifyPageBackground()
    super.onPause()
    freezeWebViewSoon()
  }

  override fun onResume() {
    super.onResume()
    startScreenProbe()
    lifecycleSeq++
    ui.removeCallbacks(relayoutRunnable)
    thawWebView()
    try {
      /* 先让页面按当前窗口重排，再恢复音乐/系统栏。部分 ROM（iQOO / HyperOS）回前台
       * 不会补发 JS resize；Android 16 上 WebView 还可能停在冻结前的尺寸上。 */
      gameWebView?.evaluateJavascript(
        "window.__ssdzRelayout && window.__ssdzRelayout();" +
          "window.__ssdzEnterForeground && window.__ssdzEnterForeground()",
        null,
      )
    } catch (_: Exception) {
    }
  }

  /** 转屏 / 分屏 / 系统栏变化时 WebView 不一定会发 JS resize（iQOO 等 ROM 上实测会停用旧
   *  viewport）。Activity 的 configChanges 已经声明了 orientation|screenSize|smallestScreenSize，
   *  系统不会重建 Activity，所以必须在这里主动通知页面重新量一次。 */
  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    /* 多拍合并：系统栏 / 转屏 / 分屏会连续发配置变化，单拍立即重排会让页面在两个
     * 尺寸之间来回缩放。只留最后一拍，等 80ms 稳定后再量。 */
    ui.removeCallbacks(relayoutRunnable)
    ui.postDelayed(relayoutRunnable, 80L)
  }

  override fun onDestroy() {
    lifecycleSeq++
    stopScreenProbe()
    ui.removeCallbacksAndMessages(null)
    /* 保证同进程内重建 Activity 时不把全局计时器留在暂停状态。 */
    try { gameWebView?.resumeTimers() } catch (_: Exception) {}
    frozen = false
    gameWebView = null
    exportBridge = null
    super.onDestroy()
  }

  /**
   * **不要再调 `WebView.freeMemory()`**（2026-10 荣耀丢图）。
   *
   * 旧代码在 `level >= TRIM_MEMORY_RUNNING_LOW` 时调它，注释写的是“只释放原生缓存，
   * 不动 JS 素材”。实际行为不是这样：`freeMemory()` 会把 WebView 已经解码的图片一起
   * 丢掉。正常设备会按需重新解码，但荣耀 / MagicOS 的 WebView 在图片解码数据被回收后
   * 可能不再恢复 —— 战斗里所有角色、特效、场景都来自图集，玩家看到的就是整屏只剩
   * canvas 深色底 + 伤害飘字 + 悬浮奖励（`images/` 全部“消失”）。
   *
   * 而且 `TRIM_MEMORY_RUNNING_LOW` 这个门槛包含了 `TRIM_MEMORY_UI_HIDDEN` 和
   * `BACKGROUND`：每次按 Home 都会走一次，等于主动把战斗图片清掉。内存交给 WebView
   * 自己的 onTrimMemory 处理；页面侧只在回前台时补拉真正失败过的图片。
   */
  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
  }

  /**
   * 给 WebView 注入「导出到系统下载目录」的桥。
   * 放在 onWebViewCreate 里、页面加载前挂上，避免第一次导出时接口还没到。
   */
  override fun onWebViewCreate(webView: WebView) {
    super.onWebViewCreate(webView)
    gameWebView = webView
    startScreenProbe()
    /* WebView 可能晚于 onResume 创建，不能只依赖 Activity 的恢复回调。 */
    webView.resumeTimers()
    frozen = false
    /* Android 16 + Adreno 的 Vulkan 合成丢层：在页面加载前就落到软件图层，避免先闪一次绿底。
     * 这是整棵 WebView 的绘制路径切换，不是改页面内容；关闭时仍回硬件图层。
     * 用 post 再落一次：个别 ROM 在 attach 到窗口时会把图层属性重置，等第一帧前重设最稳。 */
    if (forceSoftwareRender || shouldUseSoftwareRenderer()) {
      softwareRender = true
      applySoftwareRender(webView, true)
    }
    val bridge = AndroidExportBridge(this, { gameWebView }) { enabled -> backgroundRun = enabled }
    exportBridge = bridge
    webView.addJavascriptInterface(bridge, "SSDZAndroid")
    webView.addJavascriptInterface(RenderBridge(), "SSDZRender")
  }

  /** 存储权限弹窗的结果转给导出桥（Android 9 及以下才有这条路径）。 */
  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<out String>,
    grantResults: IntArray,
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    exportBridge?.onRequestPermissionsResult(requestCode, grantResults)
  }
}
