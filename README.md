<div align="center">
  <img src="assets/logo.png" width="168" alt="Oplus Assistant Hook Logo" />
  <h1>Oplus Assistant Hook (ColorOS 15 Fix)</h1>
  <p>在国行 ColorOS 15 一加设备上稳定唤醒 <b>Google Gemini</b>（长按电源键 0.5s / 锁屏秒弹）与 <b>Google 一圈即搜 Circle to Search</b>（长按底部小白条）的 LSPosed 模块续作修复版。</p>
  <p>
    <img src="https://img.shields.io/badge/License-GPL--3.0-blue.svg" alt="GPL-3.0" />
    <img src="https://img.shields.io/badge/LSPosed-API%20101%2F102-green.svg" alt="LSPosed API 101" />
    <img src="https://img.shields.io/badge/Android-15%20(ColorOS%2015)-orange.svg" alt="ColorOS 15" />
  </p>
</div>

---

## 界面预览

<div align="center">
  <img src="assets/preview_ui.jpg" width="320" alt="Oplus Assistant Hook 昼儿暖奶油磨砂主题预览" />
</div>

---

## 实测机型与兼容性说明

| 机型 / 代号 | 系统版本 | Android 版本 | Root / 框架环境 | 状态 |
| :--- | :--- | :--- | :--- | :--- |
| **一加 Ace 5 Pro (`PKR110`)** | `PKR110_15.0.0.403(CN01)` (ColorOS 15.0) | Android 15 | KernelSU + Zygisk LSPosed (API 102) | **已实测完整通过** |
| 其他一加 / OPPO 机型 | **ColorOS 其他版本** | - | - | **兼容性待确认**（欢迎提 Issue / PR 反馈） |

---

## 核心修复与改进点

针对原停更项目在 **ColorOS 15 (Android 15)** 上出现的唤醒失效、锁屏被拦、手势小白条不响应及连续触发卡死问题，完成了以下底层适配：

1. **电源键长按 0.5s 稳定唤醒 Google Gemini（含息屏 / 锁屏 `<100ms` 秒弹直通）**
   - 适配 ColorOS 15 `PhoneWindowManagerExtImpl$OplusSpeechHandler` (`MSG 1011`) 长按拦截；
   - 挂载 `OplusInterceptLockScreenWindow.preCheckInterceptCondition` 锁屏窗口白名单并采用直通会话态 + `45ms` 轮询校验，息屏或锁屏下长按电源键可直接点亮屏幕并在 `<100ms` 内拉起 Gemini 浮窗（冷启动态超过 `225ms` 自动切换 `UID 1000` 直拉 `FloatyActivity` 兜底）；
   - 内置 `900ms` 硬件防抖与陈旧 VIMS 会话自清理，解决连续快速长按导致 Gemini 僵尸浮窗卡死的问题。
2. **底部手势指示条（小白条）长按唤醒 Google 一圈即搜（Circle to Search）**
   - 适配 ColorOS 15 全新重构的 `com.oplus.systemui.navigationbar.gesture.sidegesture.GestureHomeHandleEventController` 与 `com.oplus.uxicon.speedchassist.SpeedChassistMainBusiness`，同时兼容经典三键虚拟导航 Home 键长按。
3. **防止系统重置默认数字助理（VIMS 守护与冷启动自愈）**
   - 拦截 ColorOS `VoiceInteractionManagerServiceStub` 在开机 Direct Boot、解锁或清理后台时将 `voice_interaction_service` 清空的行为，并同步补齐 `voice_recognition_service`。
4. **Gemini 与一圈即搜屏幕互斥防抢屏**
   - 触发一圈即搜时自动收起残留 Gemini 会话并在 `ActivityStarter.executeRequest` 层拦截延迟到达的旧 `FloatyActivity` 请求，彻底消除解锁后两者抢占前台焦点的问题。
5. **跨进程实时热切换与交互优化（v2.3.1）**
   - 新增实时广播 + `Settings.Global` + `RemotePreferences` 双写同步机制，切换「电源键长按替换」模式或「手势指示条替换」开关即时跨进程生效，无需重启即可热切换；
   - 底部手势开关卡片支持整行点击切换，并在进入系统默认数字助理设置手动切回小布/无时自动放行。
6. **借壳小布硬件 DSP 零耗电语音唤醒 Gemini（v2.4.0）**
   - Hook `com.oplus.ovoicemanager.wakeup`（`OVoiceManagerService`）统一唤醒出口，复用高通硬件 DSP 监听「小布小布」，**0 额外后台耗电、息屏可用、与小布 100% 互斥不抢屏**；
   - 拦截后保留 `140ms` 麦克风释放缓冲并通过 `SHOW_SOURCE_PUSH_TO_TALK` + `invocation_type=3` 直接拉起 **Gemini 语音聆听模式**；
   - 模块首页新增「小布语音唤醒替换」热切换开关：开启时喊「小布小布」直呼 Gemini，关闭即恢复小布助手。
7. **昼儿小天使暖奶油磨砂 UI 主题（v2.4.0）**
   - 重构模块内页视觉风格为暖奶油磨砂玻璃 + 焦糖橙高亮配色，并在页面右下角融入低透明度柔光人物水印，卡片半透明透底同时保持高对比可读性。

---

## 使用方法

1. 确保手机已安装 **Google** App（`com.google.android.googlequicksearchbox`）与 **Gemini**，且拥有 Root + **LSPosed**（支持 `libxposed` API 101/102 的新版 Zygisk LSPosed）。
2. 从 [Releases](../../releases) 下载并安装 `Oplus_Assistant_Hook_ColorOS15.apk`（若手机开启了多开/工作资料沙盒，建议仅安装在主用户 `User 0`：`adb install --user 0 -r Oplus_Assistant_Hook_ColorOS15.apk`）。
3. 在 **LSPosed** 中启用本模块，确认勾选以下 4 个推荐作用域：
   - `系统框架` (`system`)
   - `系统界面` (`com.android.systemui`)
   - `Google` (`com.google.android.googlequicksearchbox`)
   - `语音唤醒` (`com.oplus.ovoicemanager.wakeup`)（如需使用「小布语音唤醒替换」）
4. 打开模块桌面应用，将默认数字助理设为 **Google**，按需开启「电源键长按替换为 Gemini」与「手势指示条长按替换为一圈即搜」（同时在系统设置 → 系统导航方式中保持小白条开启）。
5. **重启手机**使 `system_server` 与 `SystemUI` 钩子生效。

---

## 从源码复现构建

仓库内附带自动化补丁编译与重打包脚本 [scripts/build_patch.py](scripts/build_patch.py)（基于 `orig/Oplus_Assistant_Hook.apk` 编译注入 [ColorOs15Fix.java](src/com/xdreamllc/oplus/hook/ColorOs15Fix.java)，完整保留 `META-INF/xposed/*` 与未压缩 `resources.arsc` 对齐结构）：

```bash
# 需准备 JDK 17/21、Pillow，以及 tools/ 下的 apktool.jar、r8.jar、signer.jar
python scripts/build_patch.py
```

构建完成后将在仓库根目录输出已对齐并完成 V1/V2/V3 签名的 `Oplus_Assistant_Hook_ColorOS15.apk`。

---

## 致谢与开源协议

- 致敬原作者停更模块 `com.xdreamllc.oplus` 提供的基础 UI 与早期框架。
- 本项目采用 **[GNU General Public License v3.0 (GPL-3.0)](LICENSE)** 协议开源。
