# Tmall Genie Mod (TG_Z02 / AILABS_S1L_CM)

将中国移动定制版天猫精灵有屏音箱（MT8167 / Android 8.1 / 1024×600 / 1GB RAM）改造为全能本地 AI 语音助手、高密度 Bento 智能桌面中枢、跨端同步终端与常驻 RTSP 监控摄像头。

> 📘 **完整刷机教程与深度避坑沉淀**：请查看 [**docs/GUIDE.md**](docs/GUIDE.md)（包含 Windows 下 BROM 备份/解锁、`mtkclient` 补丁、永久 ADB 注入、WebView/音频焦点/CPU/2.4G Wi-Fi 优化全记录）。

---

## 核心特性
- **无损改造 & 100% 可还原**：不修改 `/system` 分区，原厂 6 个核心分区完整备份；保留原厂高灵敏度远场唤醒、和家亲远程看家与抖音。
- **高密度 Bento 智能桌面（`app/genie-home` + `ai-server/web/dashboard.html`）**：
  - 手机式顶部状态栏（Capclip 状态、VPN 状态、实时 CPU%、实时上下行网速、Wi-Fi 信号、亮度、音量、设置）与底部全局三键导航条（`🛡 Clash` / `◁ 返回` / `○ 回极简桌面` / `▢ 悬浮任务管理器` / `⌄ 一键收起`）。
  - 时钟 + 闹钟/备忘提醒/倒计时（AI 可完全控制，到点语音播报）+ 本地 3 天逐 3 小时天气预报 + 热点新闻滚动条与朗读。
  - 淡边界滚动 AI 对话历史 + 拦截输入/输出开关 + `USER.md` 长期记忆速览 + 桌面相册轮播（支持暂停与隐私遮罩）。
  - 12 宫格长按可拖动排序快捷磁贴（控制台、洛雪音乐、B站、YouTube、Clash、Capclip、拍照、相册、声纹、原厂桌面、全部应用等）。
- **GenieAI 后端与双端控制台（`ai-server/`）**：
  - 支持 Ollama 本地模型（原生 `/api/chat` 真正开关深度思考）、DeepSeek、OpenAI / Codex、豆包及自定义接口。
  - 长期记忆（`USER.md` / `MEMORY.md` / 完整对话日志 / 饮食热量）+ 本地声纹识别 + **Capclip 精简版常驻跨端同步**（收到的图片自动进入音箱相册轮播，支持原生剪贴板一键复制）。
  - 11 项可扩展 Agent 工具集 + 标准 **MCP Server**（HTTP `/mcp` 与 `mcp_stdio.py`）。
  - 3 引擎 TTS（Windows SAPI **21ms** 极速本地播报 / Edge-TTS / 自定义 OpenAI TTS）+ **2ms** 本地 Fast-Path 路由。
- **常驻后台硬件 RTSP 摄像头（`RtspServerService.java`）**：
  - Camera2 Surface 直通 MT8167 硬件 H.264 编码器（`rtsp://<音箱IP>:8554/live`，640×480 @ 10fps CBR 320kbps，按需开摄像头、支持多路拉流），可直接接入局域网 NVR / 录像服务。

---

## 快速刷机与关键避坑速览

| 阶段 | 关键步骤 / 避坑要点 |
| :--- | :--- |
| **1. 解锁与永久 ADB** | 撬开底部橡胶垫接 Micro-USB → 装 `UsbDk` & Google USB Driver → 修复 `mtkclient` `xflash_lib.py:1025` Windows 重连 Bug → 备份 `boot/recovery/lk/lk2/seccfg/odmdtbo` → `seccfg unlock` → 用 `scripts/patch_boot.py` 注入 `persist.sys.adb.enabled=1` 刷入 `boot`。 |
| **2. AliOS 权限与系统坑** | `pm uninstall/grant` 和 `monkey` 被阉割，改用 `cmd package uninstall`、`adb install -r -g` 与 `PackageManager.getLaunchIntentForPackage`；VPN 授权弹窗被 `genieui-gesture` 遮挡时用 `TAB + TAB + ENTER` 绕过。 |
| **3. WebView & CPU 优化** | Android 8.1 Chrome 61 禁用 `??` / `catch {}` / `filter: blur(22px)`（后者曾把 CPU 顶到 115%，移除后降至 < 3%）；`/api/dashboard` 改为后台 `/proc` 轮询 + 15s `dumpsys` 缓存，接口耗时从 **4,337ms 降至 15ms**。 |
| **4. 音频焦点与音量** | 不在唤醒时抢 `AudioRecord`、不永久持有 `AUDIOFOCUS_GAIN`；音量区间为 `0~100`；拦截静音后加 `finally` + 4.5s 兜底恢复定时器防止归 0。 |

> 完整命令、参数与排查细节见 [**docs/GUIDE.md**](docs/GUIDE.md)。

---

## 目录结构
- `ai-server/`：FastAPI 后端、Agent 引擎、闹钟/记忆/声纹/Capclip 同步、TTS & ADB 桥接、桌面与手机控制台前端。
- `app/genie-home/`：音箱端极简桌面、全局三键导航与任务管理器、本地 HTTP/Audio/Camera 桥接、硬件 H.264 RTSP 服务源码与构建脚本。
- `scripts/`：Boot 分区 ADB 补丁、应用下载与 Clash 配置导入脚本。
- `docs/`：完整刷机与改造避坑指南（`GUIDE.md`）及设备硬件信息。
