# 设备拍照识别物体 实现方案

## 1. 机制与现状

**固件侧（esp32-main）**
- `McpServer::AddCommonTools` 中，若板子有摄像头则注册 `self.camera.take_photo` 工具（参数 `question`）。
- 调用时：`camera->Capture()` 拍照 → 编码 JPEG → 用 HTTP POST `multipart/form-data`（字段 `question` + 图片文件，chunked 传输）上传到 `explain_url_`，带 `Device-Id` / `Authorization: Bearer <token>` 头。
- `explain_url_` 和 token 来自 MCP `initialize` 消息的 `capabilities.vision = {url, token}`（固件 `ParseCapabilities` → `camera->SetExplainUrl`）。
- 上传后读取响应体作为工具返回值（包进 `{content:[{type:text,text:<响应体>}],isError:false}`）。

**参考服务端（xiaozhi-server）**
- vision 端点 `POST /mcp/vision/explain`：验 Bearer token（auth_key 签发，校验 device-id 一致）→ 解析 multipart（question + image）→ base64 图片 → 调 OpenAI 兼容视觉模型 `response(question, image_base64)` → 返回描述。
- 视觉模型走 `core/providers/vllm/openai.py`：messages 用 `[{type:text},{type:image_url, image_url:{url:"data:image/jpeg;base64,..."}}]`。

**我方后端现状**
- `sendMcpInitialize` 发的 `capabilities` 是空对象——**没下发 vision url/token**，所以设备 `take_photo` 调用时 `explain_url_` 为空，直接返回失败。
- LLM 用 `glm-4-flash`（纯文本），需视觉模型 `glm-4v-flash`（Zhipu 同一 api-key，OpenAI 兼容）。
- 已有 `chatWithToolLoop`：工具结果回灌 LLM 生成自然回复（无需改）。
- 已有 `DeviceBindingService.validateToken(token, deviceId)`（Redis，TTL 86400s）可复用做 vision 端点鉴权。

## 2. 视觉模型配置（独立 vllm 段）

复用 Zhipu 同一 base-url / api-key，模型改 `glm-4v-flash`：

```yaml
vllm:
  zhipu:
    base-url: ${ZHIPU_BASE_URL:https://open.bigmodel.cn/api/paas/v4}
    api-key: ${ZHIPU_API_KEY:008f85575dc64ac08abd6af796ab02d8.dDWFtitrAugG1CIH}
    model: ${VLLM_MODEL:glm-4v-flash}
    timeout-ms: ${VLLM_TIMEOUT_MS:80000}

device:
  vision:
    url: ${DEVICE_VISION_URL:http://192.168.1.14:8080/xiaozhi/vision/explain}
```

## 3. 新增组件

### 3.1 视觉 LLM 网关（新组件 `ZhipuVisionGateway`）
- `String describe(String question, String base64Image)`
- POST `{base-url}/chat/completions`，model=`glm-4v-flash`，messages：
  ```json
  [{"role":"user","content":[
    {"type":"text","text":"<question>（请用中文回复）"},
    {"type":"image_url","image_url":{"url":"data:image/jpeg;base64,<base64Image>"}}
  ]}]
  ```
- 返回 `choices[0].message.content`（纯文本描述）。
- 与文本 LLM 分离：独立 `@Component`，独立配置项，互不影响。

### 3.2 视觉 HTTP 端点（新 `XiaozhiVisionController`）
- `POST /xiaozhi/vision/explain`，收 `multipart/form-data`。
- 入参：`question`（String）+ 图片文件字段（字段名需与固件一致，实现时核对 `esp32_camera.cc` 的 `Content-Disposition name`）。
- 读请求头 `Device-Id` + `Authorization`。
- 鉴权：`deviceBindingService.validateToken(authorization, deviceId)`，不通过返 401。
- base64 编码图片字节 → `visionGateway.describe(question, base64)` → 返回**纯文本**描述（让设备工具结果干净，回灌 LLM 时不带 JSON 壳）。
- 失败返错误文本（如「拍照识别失败，请重试」），HTTP 200 + 文本，避免设备解析异常。
- 注意：返回纯文本而非 `{success,response}` JSON，因为我方 `chatWithToolLoop` 把工具结果回灌 LLM，纯文本最干净。

### 3.3 MCP initialize 补 vision capabilities
- `sendMcpInitialize` 的 `capabilities` 加 `vision: {url, token}`：
  - `url` = 配置 `device.vision.url`
  - `token` = 设备连接时携带的 token（见 3.4）
- 这样设备 `take_photo` 调用时 `explain_url_` 已就位。

### 3.4 DeviceSession 存 token
- `afterConnectionEstablished` 已读 `Authorization` 头并校验；把它存进 `DeviceSession.authToken`（去掉 `Bearer ` 前缀的裸 token）。
- `sendMcpInitialize` 取 `ds.authToken` 作为 vision token 下发。
- token 复用同一把 Redis key，TTL 86400s，会话内有效。

## 4. 端到端数据流

```
用户「看看前面是什么」
 → ASR → LLM(带 take_photo 工具) 
 → tool_call: take_photo(question="前面有什么东西")
 → 后端 tools/call 转发设备
 → 设备拍照 → POST 图片+question 到 /xiaozhi/vision/explain (带 Device-Id + Bearer token)
 → 后端验 token → base64 图片 → glm-4v-flash 描述「前面有一只橙色的猫坐在沙发上」
 → 设备把描述回传(工具结果)
 → 后端 callMcpTool 拿到描述 → 回灌 LLM → 「我看到前面有一只橙色的猫，坐在沙发上呢」→ TTS
```

## 5. 实施阶段

1. **配置 + 视觉网关**：加 `vllm.zhipu` 配置；实现 `ZhipuVisionGateway.describe`，先用一张本地图片 base64 调通 glm-4v-flash（可单独验证）。
2. **vision 端点**：实现 `XiaozhiVisionController`，验 token + multipart 解析 + 调网关返纯文本。
3. **MCP 下发 vision**：`sendMcpInitialize` 加 `capabilities.vision`；`DeviceSession` 存 token。
4. **联调**：唤醒设备说「看看前面是什么」，确认 `take_photo` 触发→上传→识别→回复。
5. **打磨**：图片大小限制、超时、错误文案、无摄像头时的降级（工具不注册则 LLM 自然不会调）。

## 6. 关键决策点

- **结果是否二次过 LLM**：当前架构统一回灌 LLM（REQLLM 式），vision 结果也回灌——好处是带陪伴人设、可追加情绪回应；代价是多一轮 LLM（~1s）。参考用的是 RESPONSE（直接播报）。建议先回灌 LLM，若延迟敏感再改为直接播报。
- **vision 端点返回格式**：纯文本（非 JSON），匹配回灌 LLM 的需求。
- **鉴权**：复用 `DeviceBindingService` 的 Redis token，不另造签名机制。
- **图片字段名**：实现前核对 `esp32_camera.cc` multipart 的 file 字段名，端点用同名 `@RequestParam`。
- **无摄像头设备**：固件不注册 `take_photo`，工具列表里没有它，LLM 不会调用——天然降级，无需特殊处理。