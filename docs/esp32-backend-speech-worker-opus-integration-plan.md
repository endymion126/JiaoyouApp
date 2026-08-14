# ESP32 接入 backend + speech-worker 直出 Opus 技术方案

## 1. 目标与边界

### 1.1 目标

- 尽量不修改 `esp32-main` 固件业务代码，仅允许修改服务端 URL/OTA URL 配置。
- 让 `esp32-main` 设备使用现有 `backend` 和 `speech-worker` 完成正常语音聊天。
- 设备首次连接时生成 6 位设备验证码，用户在 `frontend-uniapp` 小程序中输入验证码，将设备绑定到当前微信用户账号。
- `speech-worker` 增加 ESP32 可直接播放的 Opus 能力，避免在 `backend` 做音频转码。
- 不影响 `frontend-uniapp` 现有聊天、情绪、隐私等功能，只增强设备绑定和设备列表能力。

### 1.2 不做或延后

- 不重写 `esp32-main` 的 WebSocket 协议、音频协议、播放逻辑。
- 第一阶段不做端到端低延迟流式 ASR，先按 `listen start` 到 `listen stop` 聚合一轮语音；后续可升级为流式。
- 第一阶段不强制实现固件 OTA 升级包管理，OTA 接口先用于下发服务地址、时间和绑定信息。
- 第一阶段不把原 `xiaozhi-server` 整套 Python 服务迁入项目，只复用其 Opus 编解码方案和协议行为。

## 2. 现状分析

### 2.1 ESP32 固件现状

- 固件通过 OTA URL 获取服务配置，默认配置入口在 `esp32-main/main/Kconfig.projbuild`。
- OTA 请求会携带 `Device-Id`、`Client-Id`、`Activation-Version`、`User-Agent` 等请求头。
- OTA 响应支持下发：
  - `activation`：设备激活/绑定展示信息。
  - `websocket`：WebSocket URL、token、协议版本。
  - `mqtt`：MQTT 配置，本方案不用。
  - `server_time`：设备校时。
  - `firmware`：固件升级信息。
- WebSocket 音频协议：
  - 文本帧为 JSON 控制消息。
  - 二进制帧为 Opus 音频包。
  - 设备发 `hello` 后等待服务端 `hello`。
  - 设备发 `listen start`、二进制 Opus、`listen stop`。
  - 服务端回 `stt`、`tts` 状态和二进制 Opus 音频。

### 2.2 backend 现状

- 已有 Spring Boot 2.7 后端、MySQL、Redis、WebSocket 基础配置。
- 已有 `/api/v1/devices` 和 `/api/v1/devices/bind`，但当前是 mock/占位实现。
- 已有 `DeviceWebSocketHandler`，但当前不是小智协议，只会回固定 mock 消息。
- 已有聊天链路 `ChatService`、`ChatPersistenceService`、LLM 网关。
- 已有 `SpeechWorkerClient` 调用 `speech-worker` 的 ASR/TTS HTTP 接口。

### 2.3 speech-worker 现状

- 当前 `speech-worker` 支持：
  - `POST /internal/speech/asr`：接收文件，调用 faster-whisper。
  - `POST /internal/speech/tts`：生成 MP3 文件。
  - `GET /internal/speech/files/{filename}`：下载 MP3。
- 当前不支持直接接收 Opus 帧，也不支持直接输出 ESP32 可播放的 Opus 帧。

### 2.4 原 `xiaozhi-server` 可复用点

参考目录：`F:\mypythonPro\pythonproject\xiaozhi-esp32-server-main\xiaozhi-esp32-server-main\main`。

可复用设计：

- 使用 `opuslib_next` 编解码 Opus。
- 使用 `pydub + ffmpeg` 将任意音频转为 `16kHz / mono / 16-bit PCM`。
- Opus 播放帧参数：
  - sample rate：`16000`
  - channels：`1`
  - frame duration：`60ms`
  - samples per frame：`960`
- TTS 音频发送流程：
  - 先发 `tts sentence_start`。
  - 再按 60ms 节奏发送 Opus 二进制帧。
  - 最后发 `tts stop`。
- ASR 输入处理：
  - 将设备上传的 Opus 帧解码为 PCM/WAV，再送 ASR。

## 3. 总体架构

```mermaid
sequenceDiagram
  participant ESP32 as ESP32 设备
  participant Backend as backend(Spring Boot)
  participant Redis as Redis
  participant FE as frontend-uniapp
  participant Speech as speech-worker
  participant LLM as LLM/ChatService

  ESP32->>Backend: POST/GET /xiaozhi/ota/ headers(Device-Id, Client-Id)
  Backend->>Redis: 生成/刷新 6 位绑定码
  Backend-->>ESP32: activation.code + websocket.url + token
  FE->>Backend: POST /api/v1/devices/bind {code}
  Backend->>Redis: 校验 code
  Backend->>Backend: 写 devices/device_bindings
  Backend-->>FE: 绑定成功

  ESP32->>Backend: WS /xiaozhi/v1/ headers(Device-Id, Client-Id, Authorization)
  ESP32->>Backend: hello(JSON)
  Backend-->>ESP32: hello(JSON, audio_params=opus/16000/60ms)
  ESP32->>Backend: listen start + Opus frames + listen stop
  Backend->>Speech: /internal/speech/asr/opus-frames
  Speech-->>Backend: text
  Backend->>LLM: ChatService 生成回复
  LLM-->>Backend: reply text
  Backend->>Speech: /internal/speech/tts/opus-frames
  Speech-->>Backend: Opus frames
  Backend-->>ESP32: stt + tts sentence_start + Opus frames + tts stop
```

核心原则：

- `backend` 负责协议、设备、账号、会话、鉴权、聊天业务。
- `speech-worker` 负责音频格式能力和语音模型能力。
- Opus 编解码放在 `speech-worker`，避免 Java 后端维护音频转码复杂度。
- `frontend-uniapp` 只做用户绑定和设备展示，不参与语音流。

## 4. ESP32 侧改动方案

### 4.1 推荐仅修改 OTA URL

把固件的 OTA URL 指向后端：

```text
http://<后端局域网IP>:8080/xiaozhi/ota/
```

例如：

```text
http://192.168.1.14:8080/xiaozhi/ota/
```

注意：

- 不能填 `localhost`，ESP32 上的 `localhost` 是设备自己。
- Windows 防火墙需允许 `8080` 入站。
- 如果小程序真机也访问本地后端，开发阶段需关闭微信开发者工具域名校验；生产必须 HTTPS/WSS。

### 4.2 不修改协议代码

不修改：

- `main/ota.cc`
- `main/protocols/websocket_protocol.cc`
- `main/protocols/protocol.cc`

服务端按固件现有协议适配。

## 5. backend 详细设计

### 5.1 新增配置

在 `application.yml` 增加：

```yaml
device:
  ota:
    websocket-url: ${DEVICE_WS_URL:ws://192.168.1.14:8080/xiaozhi/v1/}
    websocket-token-ttl-seconds: ${DEVICE_WS_TOKEN_TTL_SECONDS:86400}
    bind-code-ttl-seconds: ${DEVICE_BIND_CODE_TTL_SECONDS:600}
    activation-timeout-ms: ${DEVICE_ACTIVATION_TIMEOUT_MS:600000}
  audio:
    max-session-seconds: ${DEVICE_AUDIO_MAX_SESSION_SECONDS:30}
    max-opus-frames: ${DEVICE_AUDIO_MAX_OPUS_FRAMES:800}
```

### 5.2 OTA 接口

新增控制器：`XiaozhiOtaController`。

#### `GET/POST /xiaozhi/ota/`

请求头：

- `Device-Id`：设备 MAC/设备 ID。
- `Client-Id`：设备 UUID。
- `Activation-Version`：激活协议版本。
- `User-Agent`：固件版本/板型信息。

响应示例（未绑定）：

```json
{
  "activation": {
    "message": "请在小程序设备页输入验证码绑定设备",
    "code": "123456",
    "timeout_ms": 600000
  },
  "websocket": {
    "url": "ws://192.168.1.14:8080/xiaozhi/v1/",
    "token": "device-session-token",
    "version": 1
  },
  "server_time": {
    "timestamp": 1782960000000,
    "timezone_offset": 480
  },
  "firmware": {
    "version": "0.1.0",
    "url": ""
  }
}
```

响应示例（已绑定）：

```json
{
  "websocket": {
    "url": "ws://192.168.1.14:8080/xiaozhi/v1/",
    "token": "device-session-token",
    "version": 1
  },
  "server_time": {
    "timestamp": 1782960000000,
    "timezone_offset": 480
  },
  "firmware": {
    "version": "0.1.0",
    "url": ""
  }
}
```

#### `POST /xiaozhi/ota/activate`

用于兼容固件激活回调。

第一阶段可返回：

```json
{
  "success": true,
  "message": "activation accepted"
}
```

绑定仍以小程序验证码为准。

### 5.3 WebSocket 协议适配

新增 Handler：`XiaozhiWebSocketHandler`。

注册路径：

```text
/xiaozhi/v1/
```

保留现有路径：

```text
/ws/v1/devices
```

避免影响已有调试能力。

#### 连接建立

校验请求头：

- `Device-Id`
- `Client-Id`
- `Authorization`
- `Protocol-Version`

处理策略：

- 已绑定：允许进入聊天。
- 未绑定：允许连接，但仅提示绑定验证码，不调用 LLM。
- token 缺失或错误：开发阶段可警告并允许；生产阶段改为拒绝。

#### 收到 `hello`

服务端回复：

```json
{
  "type": "hello",
  "transport": "websocket",
  "session_id": "uuid",
  "audio_params": {
    "format": "opus",
    "sample_rate": 16000,
    "channels": 1,
    "frame_duration": 60
  }
}
```

#### 收到 `listen start`

- 清空当前 session 的 Opus frame buffer。
- 标记当前设备正在说话。
- 如服务端正在推 TTS，执行 abort。

#### 收到二进制帧

- 直接按收到顺序缓存 `byte[]`。
- 不在 Java 后端解码。
- 限制最大帧数和最大会话时长。

#### 收到 `listen stop`

流程：

1. 将缓存 Opus 帧提交给 `speech-worker` 的 Opus ASR 接口。
2. 得到识别文本。
3. 回发：

```json
{"type":"stt","text":"识别文本","session_id":"..."}
```

4. 调用 `ChatService` 生成回复。
5. 调用 `speech-worker` 的 Opus TTS 接口。
6. 回发：

```json
{"type":"tts","state":"sentence_start","text":"回复文本","session_id":"..."}
```

7. 逐帧发送 `speech-worker` 返回的 Opus 二进制。
8. 回发：

```json
{"type":"tts","state":"stop","session_id":"..."}
```

#### 收到 `abort`

- 设置 session abort 标记。
- 停止当前 Opus 帧推送。
- 回发：

```json
{"type":"tts","state":"stop","session_id":"..."}
```

### 5.4 设备绑定设计

#### Redis key

```text
device:bind-code:{code} -> { deviceId, clientId, createdAt }
device:token:{token} -> { deviceId, clientId }
device:online:{deviceId} -> sessionId
```

#### MySQL 表

优先复用现有：

- `devices`
- `device_bindings`

建议新增迁移字段：

```sql
ALTER TABLE devices ADD COLUMN client_id VARCHAR(100);
ALTER TABLE devices ADD COLUMN mac_address VARCHAR(100);
ALTER TABLE devices ADD COLUMN last_seen_at DATETIME;
ALTER TABLE devices ADD COLUMN last_bind_code VARCHAR(10);
ALTER TABLE devices ADD COLUMN bind_code_expires_at DATETIME;
ALTER TABLE devices ADD UNIQUE KEY uk_devices_client_id (client_id);
```

也可新增单独表 `device_bind_codes`，但第一阶段用 Redis 更简单。

#### 小程序绑定接口

```text
POST /api/v1/devices/bind
```

请求：

```json
{
  "code": "123456",
  "name": "客厅小暖灯"
}
```

鉴权：继续使用现有 `X-Wx-Openid`。

响应：

```json
{
  "bound": true,
  "deviceId": "xx:xx:xx:xx:xx:xx",
  "name": "客厅小暖灯",
  "status": "BOUND"
}
```

## 6. speech-worker 直出/直收 Opus 设计

### 6.1 新增依赖

在 `speech-worker/requirements.txt` 增加：

```text
opuslib-next==1.1.2
numpy>=1.26.0
pydub==0.25.1
```

说明：

- `opuslib_next`：与原 `xiaozhi-server` 一致，用于 Opus 编码/解码。
- `pydub`：读取 MP3/WAV/AAC 并统一为 PCM。
- `ffmpeg`：系统级依赖，`pydub` 调用。Windows 需安装并加入 `PATH`。

### 6.2 新增音频工具模块

新增：`speech-worker/opus_codec.py`。

核心函数：

- `decode_opus_frames_to_wav_bytes(frames, sample_rate=16000, channels=1, frame_duration_ms=60)`
- `encode_pcm_to_opus_frames(pcm_bytes, sample_rate=16000, channels=1, frame_duration_ms=60)`
- `audio_file_to_opus_frames(path, sample_rate=16000, channels=1, frame_duration_ms=60)`
- `audio_bytes_to_opus_frames(audio_bytes, format)`

编码参数与原服务保持一致：

```text
sample_rate = 16000
channels = 1
frame_duration_ms = 60
frame_size = 960 samples
sample_width = 2 bytes
```

### 6.3 Opus ASR 接口

新增：

```text
POST /internal/speech/asr/opus-frames
```

建议请求格式使用 JSON + Base64，便于 Java 后端实现：

```json
{
  "frames": ["base64-opus-frame-1", "base64-opus-frame-2"],
  "sampleRate": 16000,
  "channels": 1,
  "frameDurationMs": 60,
  "language": "zh"
}
```

处理流程：

1. Base64 解码得到 Opus 帧列表。
2. `opuslib_next.Decoder(16000, 1)` 解码为 PCM。
3. 写入临时 WAV。
4. 调用现有 faster-whisper ASR。
5. 返回与现有 ASR 接口兼容的结果。

响应：

```json
{
  "text": "今天有点想孩子",
  "language": "zh",
  "provider": "faster-whisper-opus",
  "frameCount": 42,
  "audioFormat": "opus/frames",
  "latencyMs": 1200
}
```

### 6.4 Opus TTS 接口

新增：

```text
POST /internal/speech/tts/opus-frames
```

请求：

```json
{
  "text": "我在呢。我们慢慢说。",
  "voice": "zh-CN-XiaoxiaoNeural",
  "sampleRate": 16000,
  "channels": 1,
  "frameDurationMs": 60,
  "encoding": "base64"
}
```

处理流程：

1. 复用现有 edge-tts 生成 MP3。
2. 使用 `pydub` 读取 MP3。
3. 转为 `16kHz / mono / 16-bit PCM`。
4. 使用 `opuslib_next.Encoder` 按 60ms 编码为 Opus 帧。
5. 返回 Base64 帧数组和音频参数。

响应：

```json
{
  "provider": "edge-tts-opus",
  "text": "我在呢。我们慢慢说。",
  "audioParams": {
    "format": "opus",
    "sampleRate": 16000,
    "channels": 1,
    "frameDurationMs": 60
  },
  "frames": ["base64-opus-frame-1", "base64-opus-frame-2"],
  "frameCount": 28,
  "durationMs": 1680,
  "latencyMs": 900
}
```

### 6.5 可选二进制接口

Base64 简单但有约 33% 体积膨胀。后续可加二进制接口：

```text
POST /internal/speech/tts/opus-bundle
```

返回自定义 bundle：

```text
magic: JOPO
version: uint16
frame_count: uint32
repeated: frame_len(uint16) + frame_bytes
```

第一阶段不建议做，先用 JSON Base64 降低联调复杂度。

## 7. frontend-uniapp 调整方案

### 7.1 设备页增强

修改 `frontend-uniapp/src/pages/device/list.vue`：

- 保留设备列表展示。
- 增加 6 位验证码输入框。
- 增加“绑定设备”按钮。
- 增加绑定提示：
  - “请让设备联网启动，听到或看到 6 位验证码后输入。”
  - “验证码 10 分钟内有效。”
- 绑定成功后刷新设备列表。

### 7.2 API 调整

增强 `frontend-uniapp/src/common/api.js` mock：

- `GET /api/v1/devices`
- `POST /api/v1/devices/bind`

保持 `useMockApi` 时也能演示绑定流程，不影响现有页面。

### 7.3 页面入口

当前 `pages/device/list` 已注册，但不在 tabBar 中。

建议：

- 第一阶段保留现状，从“我的”或首页入口跳转。
- 如需要高频使用，再加入 tabBar，但这会改变现有导航结构，暂不建议。

## 8. 开发步骤

### 阶段 A：协议与绑定打通

1. `backend` 新增 `/xiaozhi/ota/`。
2. `backend` 新增 `/xiaozhi/ota/activate`。
3. `backend` 新增 `/xiaozhi/v1/` WebSocket handler。
4. `backend` 实现设备验证码 Redis 存储。
5. `frontend-uniapp` 设备页支持输入验证码绑定。
6. ESP32 OTA URL 指向 `backend`。

验收：

- ESP32 启动后能获取验证码。
- 小程序输入验证码能绑定设备。
- 已绑定设备再次启动 OTA 不再生成新验证码。
- WebSocket `hello` 能成功握手。

### 阶段 B：speech-worker Opus 能力

1. 增加 `opuslib-next`、`pydub` 依赖。
2. 新增 `opus_codec.py`。
3. 新增 `/internal/speech/asr/opus-frames`。
4. 新增 `/internal/speech/tts/opus-frames`。
5. 编写最小测试脚本：MP3/WAV -> Opus frames -> WAV，验证可解码。

验收：

- TTS 文本能返回 Opus frame 数组。
- Opus frame 可用 `opuslib_next.Decoder` 解码回 WAV。
- ASR Opus frame 输入能识别文本。

### 阶段 C：真实聊天链路

1. `backend` WebSocket 缓存设备上传 Opus frame。
2. `listen stop` 后调用 `speech-worker /asr/opus-frames`。
3. 调用 `ChatService` 生成回复并保存 `source=DEVICE`。
4. 调用 `speech-worker /tts/opus-frames`。
5. 后端逐帧发给 ESP32。

验收：

- ESP32 说一句话，后端识别出文本。
- 后端生成回复。
- ESP32 能直接播放 `speech-worker` 生成的 Opus。

### 阶段 D：稳定性与体验

1. WebSocket 心跳和在线状态。
2. TTS 推流中断。
3. 设备解绑。
4. 音频帧大小和会话时长限制。
5. 临时音频文件清理。
6. 设备 token 正式鉴权。

## 9. 测试方案

### 9.1 speech-worker 单测/脚本测试

- `tts/opus-frames` 返回 frameCount > 0。
- 解码所有 Opus frame 得到 WAV，WAV 时长合理。
- 将解码 WAV 送现有 ASR 接口，确认格式可读。

### 9.2 backend 集成测试

- OTA 未绑定返回 `activation.code`。
- 小程序绑定接口能校验 Redis code。
- WebSocket hello 返回正确 `audio_params`。
- 未绑定设备连接时只提示绑定，不进入 LLM。
- 已绑定设备 `listen stop` 后进入 ASR/LLM/TTS。

### 9.3 真机测试

- ESP32 联网启动。
- 设备显示或播报验证码。
- 小程序输入验证码绑定。
- 按住说话/唤醒说话。
- 设备播放小晴回复。
- 打断说话验证 `abort`。

## 10. 风险与规避

### 10.1 `opuslib_next` Windows 安装风险

规避：

- 先在 `speech-worker` 独立 venv 内安装验证。
- 如 Windows wheel 缺失，备选方案是使用原 `xiaozhi-server` 依赖版本或 Docker 化 `speech-worker`。

### 10.2 ffmpeg 缺失

规避：

- `speech-worker` 启动健康检查增加 `ffmpegAvailable`。
- 文档提示 Windows 安装 ffmpeg 并加入 PATH。

### 10.3 Base64 帧数组过大

规避：

- 第一阶段回复文本限制长度。
- 后续增加二进制 bundle 或 backend 到 speech-worker 的流式接口。

### 10.4 ESP32 播放参数不匹配

规避：

- 固定 `16kHz/mono/60ms`。
- WebSocket `hello` 返回同样参数。
- 复用原服务 `opuslib_next` 编码参数。

### 10.5 不影响小程序现有功能

规避：

- 只改设备页和 mock API。
- 不改聊天页、情绪页、隐私页接口语义。
- 保持 `X-Wx-Openid` 鉴权逻辑不变。

## 11. 推荐最终目录变更

### backend

```text
backend/src/main/java/com/jiaoyou/emotion/device/
  XiaozhiOtaController.java
  XiaozhiWebSocketHandler.java
  DeviceBindingService.java
  DeviceSessionService.java
  DeviceEntity.java
  DeviceRepository.java
  DeviceBindingEntity.java
  DeviceBindingRepository.java
```

```text
backend/src/main/resources/db/migration/
  V3__device_binding_runtime_fields.sql
```

### speech-worker

```text
speech-worker/
  opus_codec.py
  main.py
  requirements.txt
```

### frontend-uniapp

```text
frontend-uniapp/src/pages/device/list.vue
frontend-uniapp/src/common/api.js
```

### esp32-main

仅修改 OTA URL 配置，不改协议代码。

## 12. 推荐优先级

1. 先做 `speech-worker` Opus 编解码接口，确认 Windows 环境能跑通。
2. 再做 `backend` OTA + WebSocket hello，确认 ESP32 能连上。
3. 再做小程序验证码绑定。
4. 最后串 ASR/LLM/TTS 完整聊天链路。

## 13. 当前实现状态

- 已新增 `speech-worker/opus_codec.py`，使用 `opuslib_next` 按 `16kHz/mono/60ms` 编解码 Opus 帧。
- 已新增 `speech-worker` 接口：`POST /internal/speech/asr/opus-frames`。
- 已新增 `speech-worker` 接口：`POST /internal/speech/tts/opus-frames`。
- 已新增 `speech-worker` 健康字段：`opusReady`、`opusError`。
- 已新增 `backend` OTA 接口：`GET/POST /xiaozhi/ota/`。
- 已新增 `backend` 兼容激活接口：`POST /xiaozhi/ota/activate`。
- 已新增 `backend` 小智 WebSocket 路径：`/xiaozhi/v1/`。
- 已将小程序设备页改为 6 位验证码绑定流程。

当前已验证：

- `opuslib_next` 在本机可导入并完成编码/解码。
- `speech-worker /internal/speech/tts/opus-frames` 可返回 Opus frame。
- `speech-worker /internal/speech/asr/opus-frames` 可接收 Opus frame。
- `backend` 可编译通过。
- `frontend-uniapp` H5 源码可构建通过；默认 `dist` 目录如果被 HBuilderX/微信开发者工具占用，需要先关闭相关工具再执行标准构建。
