# JiaoyouApp 情绪陪伴项目

第一期工程骨架已包含：

- `backend`：Java Spring Boot + MySQL + Redis + WebSocket + 智谱 LLM 网关
- `speech-worker`：Python FastAPI + Whisper/faster-whisper + edge-tts
- `frontend-uniapp`：标准 uni-app 小程序/App 前端骨架（推荐使用）
- `frontend`：旧前端实验目录，后续不建议继续导入调试
- `ui-design`：高保真 UI 设计稿

## 1. 启动基础依赖

```bash
docker compose up -d mysql redis
```

后端使用 Flyway 管理数据库结构和初始化数据：

- `backend/src/main/resources/db/migration/V1__init_schema.sql`：初始化 MySQL 表结构；
- `backend/src/main/resources/db/migration/V2__seed_demo_data.sql`：初始化本地开发模拟数据。
- `backend/src/main/resources/db/migration/V3__device_runtime_fields.sql`：ESP32 设备绑定运行时字段和索引增量。

模拟数据包含普通用户、老年陪伴用户、聊天记录、情绪签到、语音任务、ESP32 设备、虚拟形象资源、后台管理员、用量统计、会员套餐、订单和配额流水，方便第一期联调后台管理、前端页面和设备语音流程。

Docker MySQL 默认连接信息：

```bash
DB_URL=jdbc:mysql://localhost:3306/emotion_app?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai
DB_USERNAME=emotion
DB_PASSWORD=emotion_dev
```

如果需要重置本地 MySQL 并重新导入模拟数据：

```bash
docker compose down -v
docker compose up -d mysql redis
```

演示数据速览：

- 用户：`测试用户小林`、`白领用户阿夏`、`王阿姨`、`运营测试账号`；
- 设备：`xiaozhi-esp32-demo-001` 已绑定 `王阿姨`，`xiaozhi-esp32-demo-002` 未绑定；
- 后台账号：`admin`、`operator`；
- 会员套餐：`FREE`、`PLUS_MONTHLY`、`FAMILY_MONTHLY`。

## 2. 启动语音服务

语音服务已支持 ESP32 可直接播放的 Opus 帧接口。Windows 环境需要：

- Python 3.12 独立虚拟环境；
- `ffmpeg` 已加入 `PATH`；
- `opus.dll` 或 `libopus.dll` 可被系统加载（例如放在 `C:\Windows\System32`）。

Windows 推荐命令：

```powershell
cd speech-worker
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt -i https://pypi.tuna.tsinghua.edu.cn/simple
.\.venv\Scripts\python.exe -m uvicorn main:app --host 0.0.0.0 --port 8091
```

macOS/Linux：

```bash
cd speech-worker
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
uvicorn main:app --host 0.0.0.0 --port 8091
```

启动后检查 Opus 是否可用：

```bash
curl http://localhost:8091/internal/speech/health
```

返回中 `opusReady` 应为 `true`。

## 3. 启动后端

不要把真实密钥写入代码。使用环境变量：

后端已适配 Spring Boot 2.7 和 JDK 1.8。请确保 `java -version` 显示 `1.8.0`，必要时显式设置 `JAVA_HOME`：

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 1.8)
export PATH="$JAVA_HOME/bin:$PATH"
```

```bash
export ZHIPU_API_KEY="your-key"
export DB_URL="jdbc:mysql://localhost:3306/emotion_app?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
export DB_USERNAME="emotion"
export DB_PASSWORD="emotion_dev"
export REDIS_HOST="localhost"
export REDIS_PORT="6379"
export REDIS_PASSWORD="19800120"
export SPEECH_WORKER_BASE_URL="http://localhost:8091"
export DEVICE_WS_URL="ws://你的电脑局域网IP:8080/xiaozhi/v1/"
export FLYWAY_ENABLED="false"
export JPA_DDL_AUTO="update"
cd backend
mvn spring-boot:run
```

Windows PowerShell 示例：

```powershell
$env:DB_URL="jdbc:mysql://localhost:3306/emotion_app?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
$env:DB_USERNAME="emotion"
$env:DB_PASSWORD="emotion_dev"
$env:REDIS_HOST="localhost"
$env:REDIS_PORT="6379"
$env:REDIS_PASSWORD="19800120"
$env:SPEECH_WORKER_BASE_URL="http://localhost:8091"
$env:DEVICE_WS_URL="ws://你的电脑局域网IP:8080/xiaozhi/v1/"
$env:FLYWAY_ENABLED="false"
$env:JPA_DDL_AUTO="update"
cd backend
mvn spring-boot:run
```

`DEVICE_WS_URL` 必须使用电脑局域网 IP，不能使用 `localhost`，否则 ESP32 会连接到设备自身。

本机 MySQL 9.x 会导致 Spring Boot 2.7 默认的 Flyway 8.5 无法识别数据库版本，报 `Unsupported Database: MySQL 9.6`。本地开发默认关闭 Flyway，并用 Hibernate `update` 自动补齐表字段；如果使用 MySQL 8 或生产环境，可设置 `FLYWAY_ENABLED=true`、`JPA_DDL_AUTO=none` 改回迁移脚本模式。

默认无 `ZHIPU_API_KEY` 时，聊天接口会使用本地 fallback 回复，方便开发 UI。

## 4. 启动前端 H5 预览

推荐使用新的标准 uni-app 项目：`frontend-uniapp`。该目录严格采用 CLI 识别的标准结构：`src/App.vue`、`src/main.js`、`src/manifest.json`、`src/pages.json`、`src/pages/*`。

微信小程序构建：

```bash
cd frontend-uniapp
npm install --legacy-peer-deps
npm run build:mp-weixin
```

然后在微信开发者工具中导入：

```bash
frontend-uniapp/dist/build/mp-weixin
```

如果只想测试前端交互，保持 `frontend-uniapp/src/config/runtime.js` 中 `useMockApi: true`。如果要联调真实后端，先启动后端，再改成 `false` 并重新构建。

旧前端目录仅作为历史备份：

```bash
cd frontend
npm install --legacy-peer-deps
npm run dev:h5
```

如果只是验证构建：

```bash
npm run build:h5
npm run build:mp-weixin
```

注意：本项目已改为 npm 安装方式，不要混用 pnpm 和 npm 的 `node_modules`。如之前用过 pnpm，请先删除 `frontend/node_modules` 后重新执行 `npm install --legacy-peer-deps`。

微信小程序构建成功后，产物在 `frontend/dist/build/mp-weixin`。如果 HBuilderX 仍提示“node_modules缺少编译器模块”，可先在命令行执行 `npm run build:mp-weixin`，然后用微信开发者工具直接导入该产物目录。

前端运行配置统一写在 `frontend/src/config/runtime.js`，不要再通过 `.env` 切换关键运行模式，避免 HBuilderX 热重载和 CLI 构建读取环境不一致。当前小程序默认是离线演示模式：`useMockApi: true`，聊天发送不会访问后端；需要联调后端时再改成 `false` 并重新执行 `npm run build:mp-weixin`。

小程序构建脚本会先删除旧的 `dist/unpackage`，再执行构建，并运行产物校验：

```bash
cd frontend
npm run build:mp-weixin
```

请在微信开发者工具中导入 `frontend/dist/build/mp-weixin`，不要导入 `frontend` 源码目录，否则会进入热重载模式，可能出现旧内容未生效或缓存混用。

微信小程序和 Android App 建议用 HBuilderX 导入 `frontend` 目录调试。

微信开发者工具里如果看到 `Error: timeout`，通常是小程序请求不到本机后端：

1. 确认后端健康检查可访问：`curl http://127.0.0.1:8080/api/v1/health`；
2. 本机模拟器调试默认使用 `frontend/src/config/runtime.js` 中的 `apiBaseUrl`；
3. 真机预览不能使用 `localhost/127.0.0.1`，需要把 `apiBaseUrl` 改为电脑局域网 IP，例如 `http://192.168.1.23:8080`；
4. 微信开发者工具开发阶段请勾选“详情 / 本地设置 / 不校验合法域名、web-view、TLS 版本以及 HTTPS 证书”。

如果 HBuilderX 提示“appid 不存在，请在 manifest.json 中重新获取”：

1. 打开 `frontend/src/manifest.json`；
2. 点击 HBuilderX 可视化界面中的“重新获取/获取 AppID”；
3. 或登录 DCloud 开发者中心创建应用后，把生成的 `__UNI__xxxxxx` 填入 `appid`；
4. 微信小程序的 `mp-weixin.appid` 需要替换成你自己的微信小程序 AppID。

设备绑定页在 `frontend-uniapp/src/pages/device/list.vue`。ESP32 首次联网后会从后端 OTA 接口获取 6 位验证码，用户在小程序设备页输入验证码后绑定当前微信用户。开发阶段如果 `dist/build/mp-weixin` 被 HBuilderX 或微信开发者工具占用，请先关闭相关工具再执行 `npm run build:mp-weixin`。

## 5. ESP32 设备联调

尽量不修改 `esp32-main` 源码，只修改 OTA URL 配置为：

```text
http://你的电脑局域网IP:8080/xiaozhi/ota/
```

联调顺序：

1. 启动 Redis、MySQL；
2. 启动 `speech-worker`，确认 `GET /internal/speech/health` 中 `opusReady=true`；
3. 启动 `backend`，确认 `DEVICE_WS_URL` 为 `ws://你的电脑局域网IP:8080/xiaozhi/v1/`；
4. 编译/烧录 ESP32，并设置 OTA URL 为 `http://你的电脑局域网IP:8080/xiaozhi/ota/`；
5. ESP32 首次联网后获取绑定验证码；
6. 小程序设备页输入 6 位验证码完成绑定；
7. 设备再次发起 WebSocket 会话后，可走 Opus ASR、LLM 聊天、Opus TTS 播放链路。

局域网联调注意：

- Windows 防火墙需要允许后端 `8080` 入站；
- ESP32、手机/微信开发者工具、本机后端应在同一局域网；
- 小程序真机预览不能使用 `localhost/127.0.0.1`；
- 生产环境需要 HTTPS/WSS 和正式设备鉴权。

## 6. 关键接口

- 后端健康检查：`GET http://localhost:8080/api/v1/health`
- 聊天会话：`POST http://localhost:8080/api/v1/chat/sessions`
- 发送消息：`POST http://localhost:8080/api/v1/chat/sessions/{id}/messages`
- 情绪签到：`POST http://localhost:8080/api/v1/emotions/checkins`
- 语音 ASR：`POST http://localhost:8080/api/v1/speech/asr`
- 语音 Opus ASR：`POST http://localhost:8091/internal/speech/asr/opus-frames`
- 语音 Opus TTS：`POST http://localhost:8091/internal/speech/tts/opus-frames`
- 设备 WebSocket：`ws://localhost:8080/ws/v1/devices?deviceId=dev&token=dev`
- ESP32 OTA：`GET/POST http://localhost:8080/xiaozhi/ota/`
- ESP32 WebSocket：`ws://localhost:8080/xiaozhi/v1/`
- 小程序设备绑定：`POST http://localhost:8080/api/v1/devices/bind`
- 管理后台总览：`GET http://localhost:8080/admin/api/v1/dashboard/summary`

## 7. 安全注意

- 智谱 Key、数据库密码、JWT Secret 必须使用环境变量。
- 前端和 ESP32 设备不能直接调用大模型。
- 后台管理接口当前是开发骨架，正式环境必须接入完整 JWT、角色权限、审计和 IP/VPN 限制。
