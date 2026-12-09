# 天猫精灵 TG_Z02（移动版）刷机解锁与改造避坑指南

> 适用机型：中国移动定制版天猫精灵有屏音箱（型号 `AILABS_S1L_CM` / TG_Z02 / CCH）  
> 硬件规格：MediaTek MT8167（4核 ARMv7 32位）、1GB RAM、4GB eMMC（`/data` 仅 1.7GB）、1024×600 横屏、Android 8.1（SDK 27）、单频 2.4G Wi-Fi  
> 核心原则：**绝不修改 `/system` 分区**，所有原厂分区提前备份，随时可 100% 还原。

---

## 一、精准刷机与开启永久 ADB（Windows）

### 1. 硬件接线与驱动准备
1. 撬开音箱底部圆形橡胶垫，露出隐藏的 **Micro-USB** 接口（无需外接电源时直接插数据线到电脑 USB 口即可被识别）。
2. 在 Windows 安装：
   - **UsbDk**（供 `mtkclient` 直接接管 MediaTek BROM/Preloader USB 设备）；
   - **Google USB Driver**（在设备管理器对 `Android` 设备手动指定 `android_winusb.inf` → `Android Bootloader Interface`）。

### 2. 修复 `mtkclient` 在 Windows 下的 Stage2 断连 Bug
编辑 `tools/mtkclient/mtkclient/Library/DA/xflash/xflash_lib.py` 第 1025 行，关闭高速重连（否则 Windows 下必定卡死退出）：
```python
if False and speed == b"full-speed":
```

### 3. 备份原厂分区 & 解锁 Bootloader
进入 BROM/Preloader 模式（断电状态下按住机身按键插 USB，触发 `mtkclient` 握手），依次执行：
```powershell
# 1) 备份 6 个核心分区（还原保命用）
python mtk.py r boot,recovery,lk,lk2,seccfg,odmdtbo backups/boot.img,backups/recovery.img,backups/lk.img,backups/lk2.img,backups/seccfg.img,backups/odmdtbo.img

# 2) 解锁 Bootloader
python mtk.py da seccfg unlock
```

### 4. 修补 `boot.img` 开启永久 USB + 无线 ADB
使用 `scripts/patch_boot.py` 解包 `backups/boot.img`，在 `init.usb.rc` 中注入：
```rc
setprop persist.sys.adb.enabled 1
setprop persist.adb.tcp.port 5555
```
重新打包为 `backups/boot_adb.img`，通过 Fastboot 或 `mtkclient` 刷入：
```powershell
python mtk.py w boot backups/boot_adb.img
python mtk.py reset
```
重启进入系统后，`adb devices` 即可稳定识别，并支持 `adb connect <音箱IP>:5555` 无线调试。

### 5. 一键还原出厂状态
```powershell
python mtk.py w boot backups/boot.img
python mtk.py w seccfg backups/seccfg.img
python mtk.py reset
```

---

## 二、实战踩坑与精准解决方案

### 1. AliOS 系统命令阉割与权限坑
| 现象 | 根因 | 解决方案 |
| :--- | :--- | :--- |
| `pm uninstall` / `pm grant` / `pm disable-user` 报错 | AliOS 阉割了 `pm` 子命令 | 改用 `cmd package uninstall <pkg>` 与 `adb install -r -g <apk>`（安装时自动授予全部运行时权限） |
| `monkey -p <pkg> 1` 启动应用崩溃 | ROM 精简导致 `MonkeyUtils.<clinit>` 抛异常 | 禁止用 `monkey`；App 内用 `PackageManager.getLaunchIntentForPackage(pkg)`，ADB 用 `cmd package resolve-activity --brief <pkg>` + `am start -n` |
| 普通 App 写 `/data/local/tmp` 或 `/sdcard` 失败 | `u0_aXX` 权限隔离 | 拍照 JPG / 声纹 WAV 不落盘，直接在内存中 HTTP `POST` 上传到局域网 `GenieAI` 服务 |
| VPN 授权弹窗点「确定」毫无反应 | 原厂 `smartapp` 绘制了全屏透明手势悬浮层 `genieui-gesture`，触发 Android `filterTouchesWhenObscured` | 用键盘焦点绕过：`adb shell "input keyevent 61; input keyevent 61; input keyevent 66"`（`TAB + TAB + ENTER`） |
| 底部方块键 `GLOBAL_ACTION_RECENTS` 无响应 | AliOS 移除了原生 RecentsActivity | 在 `NavBarService` 中自建悬浮任务管理器（显示实时可用内存 + 8 应用快切 + 一键清理后台） |

### 2. Android 8.1 WebView（Chrome 61）前端坑
- **严禁使用 ES2020+ 语法**：`??`（空值合并）、`catch {}`（省略参数）、CSS `inset: 0` 在 Chrome 61 会直接导致整页 JS 静默白屏/卡「连接中」。每次修改前端必须用 `node --check` 校验。
- **严禁使用大半径 CSS `filter: blur(22px)`**：在 MT8167 上会触发全帧软件高斯模糊，每秒时钟刷新都会把 `GenieHome` CPU 顶到 **115%**；改为 `opacity: 0.05` + 半透明渐变遮罩后 CPU 直接降到 **< 3%**。
- **防止触摸与鼠标事件双触发**：磁贴同时绑定 `touch` 和 `mouse` 时，Android WebView 会先发 `touchend`、300ms 后再发合成 `mouseup`，导致弹窗请求发两次；需记录 `lastTouchTs` 屏蔽 600ms 内的合成鼠标事件。
- **防 WebView 缓存 & Wi-Fi 瞬断黑屏**：`WebView` 设置 `LOAD_NO_CACHE`，服务端返回 `Cache-Control: no-store`，并在 `onReceivedError` 中每 3 秒自动 `loadUrl()` 重试。

### 3. 语音唤醒、拦截与音量归 0 坑
- **严禁在 `onSpeechWakeup` 期间启动 `AudioRecord`**：会直接抢走 `smartapp` 的麦克风，导致用户话说到一半被截断。
- **严禁永久持有 `AUDIOFOCUS_GAIN`**：会阻断原厂远场拾音。播报 TTS 时用 `AUDIOFOCUS_GAIN_TRANSIENT` 并在结束后立即释放；强停原厂音乐（`actions=0` 忽略媒体键）时申请 350ms 短暂焦点后释放。
- **音量范围是 `0~100` 而非 `0~15`**：所有音量接口与 UI 必须按 `0~100` 适配。
- **拦截静默指令导致音量卡在 0**：静音原厂播报后若命中静默 Fast-Path（如 `暂停/继续播放/下一首`），必须在 `finally` 中无条件恢复音量，并增加 **4.5 秒兜底自动恢复定时器**。

### 4. 大模型响应、TTS 延迟与工具幻觉
- **Ollama 关不掉深度思考**：OpenAI 兼容接口 `/v1/chat/completions` 会忽略 Qwen3.5 的 `think: false`，必须改走 Ollama 原生 `/api/chat` 并显式传 `"think": false` 与 `"keep_alive": "30m"`。
- **TTS 延迟从 3000ms 压到 21ms**：Edge-TTS 单次合成耗时 ~3 秒，改为常驻 PowerShell `System.Speech`（`Microsoft Yaoyao`）本地引擎后热启动仅 **21 ms**，局域网 `:8766` 直推音箱仅 **3 ms**。
- **小模型定时/闹钟工具幻觉**：9B 模型关闭思考时容易嘴上答应「已设好提醒」却不调工具。高频确定性指令（闹钟、倒计时、音量、切歌、打开应用）全部前置到 **2ms 本地 Fast-Path 路由器**。

### 5. CPU 负载与 2.4G Wi-Fi 拥塞优化
- **杜绝高频 `adb shell dumpsys`**：每 3 秒跑一次 `dumpsys wifi + media_session` 会把 4 核 MT8167 负载顶到 **16.38** 并拖死 `logcat` 监听。改为：
  - CPU%、RAM、网速、VPN 走纯内核 `/proc` 直读；
  - `dumpsys` 类指标降频到 **15 秒缓存**；
  - `/api/dashboard` 改为后台轮询 + **纯内存直出（`4,337ms` → `15ms`，快 260 倍）**。
- **硬件 RTSP 推流防 2.4G 拥塞**：Camera2 Surface 直连 `OMX.MTK.VIDEO.ENCODER.AVC`（几乎零 CPU），锁定 `10fps`、`CBR 320kbps`、`1s GOP`，并用 `BufferedOutputStream(16KB)` **按帧 Flush**（发包量减少 5 倍）。
- **2.4G 信道分流**：多台 2K 摄像头 + 音箱挤在同一 2.4G 信道会导致路由器 ping 飙到 2000ms+；建议 2.4G 固定 **20MHz 频宽**、手动选 **1 / 6 / 11** 干净信道，支持 5G 的设备全部迁到 5G。

### 6. 1.7GB `/data` 存储空间管理
- 保留：和家亲/远程看家（`aicare`/`linkvisual`/`rtc`）、原厂唤醒（`smartapp`）、抖音（`aweme`）。
- 卸载：原厂预装视频/儿童/游戏大户，以及 500MB 的完整版网易云（改用 12MB 洛雪音乐 / 6.6MB BBLL / 24MB SmartTube / 45MB Clash Meta）。
- 定期 `pm clear` 清理原厂桌面、屏保、`waft` 等无用缓存，可保持 **570MB+** 充裕空间。
