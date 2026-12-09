# Tmall Genie Mod (TG_Z02 / AILABS_S1L_CM)

将中国移动定制版天猫精灵有屏音箱（MT8167 / Android 8.1 / 1024×600）改造为全能本地 AI 语音助手与高密度 Bento 智能桌面中枢。

## 核心特性
- **保留原厂高灵敏度远场唤醒 & 和家亲远程看家**：不修改 `/system`，所有原厂分区已完整备份可随时还原。
- **高密度 Bento 智能桌面 (`app/genie-home` + `ai-server/web/dashboard.html`)**：
  - 时钟、本地天气（点击看 3 天逐 3 小时预报 + 语音播报）、热点新闻滚动条（点击看详情 + AI 朗读）。
  - 6 项系统与 AI 状态胶囊（Wi-Fi 信号、亮度、运行时长、今日热量、声纹人数、今日对话轮数）+ RAM / 存储 / 音量控制。
  - 淡边界滚动 AI 对话历史 + 拦截输入/输出开关。
  - 紧凑媒体控制中心 + `USER.md` 长期记忆速览 + 桌面相册自动轮播（支持原地大图弹窗）。
  - 12 宫格长按可拖动排序快捷磁贴（控制台、洛雪音乐、网易云、B站、YouTube、Clash、拍照、相册、声纹、原厂桌面、设置、全部应用）。
- **GenieAI 后端与双端控制台 (`ai-server/`)**：
  - 支持 Ollama 本地模型（原生 `/api/chat` 真正开关深度思考）、DeepSeek、OpenAI / Codex、豆包及自定义 OpenAI 兼容接口。
  - 长期记忆（`USER.md` / `MEMORY.md` / 完整对话记录 / 饮食热量）+ 本地声纹识别。
  - 10 项可扩展 Agent 工具集 + 标准 **MCP Server**（HTTP `/mcp` 与 `mcp_stdio.py`）。
  - 3 引擎 TTS 切换（Windows 本地 SAPI ~21ms 极速播报 / Edge-TTS / 自定义 OpenAI TTS）+ 极速本地 Fast-Path 路由。

## 目录结构
- `ai-server/`：FastAPI 后端、Agent 引擎、TTS/ADB 桥接、桌面与手机控制台前端。
- `app/genie-home/`：音箱端轻量化桌面与本地 HTTP/Audio/Camera 桥接 APK 源码与构建脚本。
- `scripts/`：Boot 分区 ADB 开启补丁与实用工具脚本。
