# 双模型分流方案：MCP 工具调用 vs 自然聊天

> 制定时间：2026-07-14
> 目标：让 TASK 意图（设备控制/MCP 工具调用）和 CHAT 意图（情绪聊天）使用不同的 LLM 模型，兼顾工具调用精度与对话温度
> 前置条件：已完成意图识别驱动的上下文策略方案（`intent-based-context-strategy.md`）

---

## 一、为什么需要双模型

当前 `ZhipuLlmGateway` 使用单一 `model` 字段（`GLM-4`），所有场景统一调用。存在矛盾：

| 场景 | 理想模型特征 | 当前单一模型的问题 |
|---|---|---|
| TASK（设备控制） | 函数调用准确率高、参数 JSON 格式稳定、响应快 | 大模型偶尔不触发 tool_call 或参数格式错误，且大模型延迟高 |
| CHAT（情绪聊天） | 共情能力强、对话自然、风格温暖 | 工具模型偏向"任务执行"风格，共情表达偏机械 |
| 摘要/记忆提取 | 快速、便宜、能输出结构化内容 | 用对话级大模型做后台批处理，成本浪费 |

**核心思路**：意图已经识别好（`ChatContext.intent`），只需在请求时选择对应模型即可，零额外延迟。

---

## 二、模型角色定义

```
┌─────────────────────────────────────────────────┐
│                  ChatContext.intent             │
│                                                 │
│    TASK                    CHAT                 │
│      │                      │                   │
│      ▼                      ▼                   │
│  taskModel               chatModel              │
│  (函数调用专精)          (共情对话专精)           │
│  temp: 0.3              temp: 0.8              │
│      │                      │                   │
│      ▼                      ▼                   │
│  streamChat(含工具循环)   streamChat(纯对话)     │
└─────────────────────────────────────────────────┘

  后台任务（summarize / extractMemories）
      │
      ▼
  utilityModel（快速便宜）
  temp: 0.1~0.2
```

| 模型角色 | 用途 | 推荐模型 | Temperature | 理由 |
|---|---|---|---|---|
| **taskModel** | 设备控制、MCP 工具调用、提醒/留言工具 | `GLM-4-Plus` 或 `GLM-4-0520` | 0.3 | 函数调用需要低温度保证 JSON 格式稳定 |
| **chatModel** | 情绪聊天、日常对话、情感支持 | `GLM-4-Air` 或 `Qwen-Turbo` | 0.8 | 高温度让回复更自然有温度 |
| **utilityModel** | 会话摘要、记忆提取 | `GLM-4-Flash` 或 `GLM-4-Air` | 0.1 | 后台批处理，追求速度和成本 |

> 三个角色可以指向同一模型（降级为单模型），也可以指向不同供应商（见第三节配置）。

---

## 三、配置设计

### 3.1 application.yml 新增配置

```yaml
llm:
  zhipu:
    base-url: ${ZHIPU_BASE_URL:https://open.bigmodel.cn/api/paas/v4}
    api-key: ${ZHIPU_API_KEY:xxx}

    # ── 默认模型（向后兼容，未指定 intent 时使用）──
    model: ${ZHIPU_MODEL:GLM-4}

    # ── TASK 意图：设备控制 / MCP 工具调用 ──
    task-model: ${ZHIPU_TASK_MODEL:GLM-4-Plus}
    task-temperature: ${ZHIPU_TASK_TEMP:0.3}

    # ── CHAT 意图：情绪聊天 / 日常对话 ──
    chat-model: ${ZHIPU_CHAT_MODEL:GLM-4-Air}
    chat-temperature: ${ZHIPU_CHAT_TEMP:0.8}

    # ── 后台任务：摘要 / 记忆提取 ──
    utility-model: ${ZHIPU_UTILITY_MODEL:GLM-4-Flash}
    utility-temperature: ${ZHIPU_UTILITY_TEMP:0.1}

    timeout-ms: ${ZHIPU_TIMEOUT_MS:80000}
```

### 3.2 跨供应商支持（可选进阶）

如果 CHAT 模型需要用不同供应商（如通义千问），各角色可独立配置 base-url + api-key：

```yaml
llm:
  zhipu:
    # TASK 用智谱
    task-model: GLM-4-Plus
    task-base-url: https://open.bigmodel.cn/api/paas/v4
    task-api-key: ${ZHIPU_API_KEY:xxx}

    # CHAT 用通义千问（OpenAI 兼容格式）
    chat-model: qwen-turbo
    chat-base-url: https://dashscope.aliyuncs.com/compatible-mode/v1
    chat-api-key: ${DASHSCOPE_API_KEY:xxx}

    # 后台用智谱 Flash
    utility-model: GLM-4-Flash
    utility-base-url: https://open.bigmodel.cn/api/paas/v4
    utility-api-key: ${ZHIPU_API_KEY:xxx}
```

> 由于智谱、通义、DeepSeek 等 API 均兼容 OpenAI `/chat/completions` 格式，现有 `ZhipuLlmGateway` 的请求结构无需改动，只需在构造请求时填入对应 base-url / api-key / model。

### 3.3 向后兼容策略

- 未配置 `task-model` / `chat-model` / `utility-model` 时，自动回退到 `model`
- 未配置 `task-temperature` 等时，使用硬编码默认值
- 确保现有环境变量不改动也能正常运行

---

## 四、路由设计

### 4.1 模型解析方法

在 `ZhipuLlmGateway` 中新增模型解析逻辑，替换当前 5 处硬编码的 `request.setModel(model)`：

```java
/** 根据意图选择模型 */
private String resolveModel(ChatContext context) {
  String intent = context != null ? context.getIntent() : null;
  if (ChatService.INTENT_TASK.equals(intent)) {
    return taskModel;
  }
  if (ChatService.INTENT_CHAT.equals(intent)) {
    return chatModel;
  }
  return defaultModel;  // intent 为 null 时用默认模型
}

/** 根据意图选择 temperature */
private double resolveTemperature(ChatContext context) {
  String intent = context != null ? context.getIntent() : null;
  if (ChatService.INTENT_TASK.equals(intent)) {
    return taskTemperature;
  }
  if (ChatService.INTENT_CHAT.equals(intent)) {
    return chatTemperature;
  }
  return 0.7;  // 默认
}

/** 后台任务专用模型 */
private String utilityModel() {
  return utilityModel;
}
private double utilityTemperature() {
  return utilityTemperature;
}
```

### 4.2 各方法替换对照表

| 方法 | 当前 | 改为 | 说明 |
|---|---|---|---|
| `chat(ChatContext)` | `model` + `temp 0.7` | `resolveModel(ctx)` + `resolveTemperature(ctx)` | APP 非流式聊天 |
| `streamChat(ctx, tools, ...)` | `model` + `temp 0.7` | `resolveModel(ctx)` + `resolveTemperature(ctx)` | 设备流 + APP 流（含工具循环） |
| `chatWithToolLoop(ctx, ...)` | `model` + `temp 0.7` | `resolveModel(ctx)` + `resolveTemperature(ctx)` | 非流式工具调用 |
| `summarize(ctx)` | `model` + `temp 0.2` | `utilityModel` + `utilityTemperature` | 后台摘要 |
| `extractMemories(ctx)` | `model` + `temp 0.1` | `utilityModel` + `utilityTemperature` | 后台记忆提取 |

### 4.3 构造函数改造

```java
public ZhipuLlmGateway(
    @Value("${llm.zhipu.base-url}") String baseUrl,
    @Value("${llm.zhipu.api-key}") String apiKey,
    @Value("${llm.zhipu.model:GLM-4}") String defaultModel,
    @Value("${llm.zhipu.task-model:#{null}}") String taskModel,
    @Value("${llm.zhipu.task-temperature:0.3}") double taskTemperature,
    @Value("${llm.zhipu.chat-model:#{null}}") String chatModel,
    @Value("${llm.zhipu.chat-temperature:0.8}") double chatTemperature,
    @Value("${llm.zhipu.utility-model:#{null}}") String utilityModel,
    @Value("${llm.zhipu.utility-temperature:0.1}") double utilityTemperature,
    @Value("${llm.zhipu.timeout-ms:80000}") int timeoutMs) {
  // ...
  this.defaultModel = defaultModel;
  // 未配置时回退到默认模型
  this.taskModel = StringUtils.hasText(taskModel) ? taskModel : defaultModel;
  this.chatModel = StringUtils.hasText(chatModel) ? chatModel : defaultModel;
  this.utilityModel = StringUtils.hasText(utilityModel) ? utilityModel : defaultModel;
  this.taskTemperature = taskTemperature;
  this.chatTemperature = chatTemperature;
  this.utilityTemperature = utilityTemperature;
}
```

---

## 五、工具循环中的模型一致性

`streamChat(ctx, tools, executor, ...)` 内部有多轮工具循环（最多 3 轮）。**同一请求的所有轮次必须使用同一模型**，避免中途切换导致上下文不一致：

```java
@Override
public LlmResult streamChat(ChatContext context, List<ToolSpec> tools, ToolExecutor executor,
    Consumer<String> onDelta, BooleanSupplier cancelled) {
  // 在循环外解析一次，循环内复用
  String model = resolveModel(context);
  double temperature = resolveTemperature(context);

  for (int round = 0; round <= maxRounds; round++) {
    ZhipuRequest request = new ZhipuRequest();
    request.setModel(model);            // ← 用解析出的 model
    request.setTemperature(temperature); // ← 用解析出的 temperature
    // ... 其余不变
  }
}
```

---

## 六、降级与容错

### 6.1 模型不可用时的降级链

```
TASK 意图: taskModel 不可用 → 降级到 defaultModel → 降级到 fallback 文案
CHAT 意图: chatModel 不可用 → 降级到 defaultModel → 降级到 fallback 文案
后台任务:  utilityModel 不可用 → 降级到 defaultModel → 跳过（不阻塞主流程）
```

### 6.2 实现方式

在 `streamChat` 的 catch 块中，如果是第一轮且内容为空，尝试用 `defaultModel` 重试一次：

```java
catch (Exception ex) {
  if (round == 0 && roundContent.length() == 0 && !hadToolCall[0]) {
    if (!model.equals(defaultModel)) {
      log.warn("[LLM_DEBUG] model_fallback from={} to={} reason={}", model, defaultModel, ex.getMessage());
      model = defaultModel;
      continue;  // 用默认模型重试当前轮
    }
    return fallback(userMessage);
  }
}
```

---

## 七、成本与延迟预估

| 意图 | 模型 | 预估单价 | 预估延迟 | 对比当前 |
|---|---|---|---|---|
| TASK | GLM-4-Plus | ¥0.05/千token | ~1.5s | 贵但工具调用更稳 |
| CHAT | GLM-4-Air | ¥0.001/千token | ~0.8s | 便宜 50x 且更快 |
| 后台 | GLM-4-Flash | 免费/极低 | ~1s | 几乎零成本 |

> CHAT 意图占 80%+ 流量，用便宜模型可大幅降低成本。TASK 意图占 20% 但需要精度，用贵模型值得。

---

## 八、实施步骤

### 第一步：配置与构造函数（30分钟）

1. `application.yml` 新增 `task-model` / `chat-model` / `utility-model` 及对应 temperature
2. `ZhipuLlmGateway` 构造函数新增字段，未配置时回退到 `model`
3. 新增 `resolveModel(ChatContext)` 和 `resolveTemperature(ChatContext)` 方法

### 第二步：替换 5 处 setModel（20分钟）

4. `chat(ChatContext)` → 用 `resolveModel` + `resolveTemperature`
5. `streamChat(ctx, tools, ...)` → 循环外解析，循环内复用
6. `chatWithToolLoop(ctx, ...)` → 同上
7. `summarize(ctx)` → 用 `utilityModel` + `utilityTemperature`
8. `extractMemories(ctx)` → 同上

### 第三步：降级容错（20分钟）

9. `streamChat` 的 catch 块增加模型降级重试逻辑
10. `summarize` / `extractMemories` 失败时静默跳过（已有 try-catch）

### 第四步：日志增强（10分钟）

11. `[LLM_DEBUG]` 日志补充 `intent` 和实际使用的 `model`，便于排查：

```java
log.info("[LLM_DEBUG] round={} intent={} model={} temp={} messages={} tools={}",
    round, context.getIntent(), model, temperature, messages.size(),
    hasTools ? zhipuTools.size() : 0);
```

### 第五步：验证（20分钟）

12. 编译通过
13. 日志验证：
    - 说"让机器人走两步" → 日志显示 `intent=TASK model=GLM-4-Plus`
    - 说"今天好累" → 日志显示 `intent=CHAT model=GLM-4-Air`
    - 后台摘要 → 日志显示 `model=GLM-4-Flash`
14. 场景测试：
    - TASK 意图工具调用成功率是否提升
    - CHAT 意图对话风格是否更温暖自然
    - 模型降级：临时配错 task-model，观察是否自动回退到 defaultModel

---

## 九、风险与应对

| 风险 | 影响 | 应对 |
|---|---|---|
| 不同模型 system prompt 兼容性 | 各模型对 system role 理解不一 | system prompt 保持简洁通用；先在同供应商内切换模型验证 |
| 跨供应商响应格式差异 | 流式 SSE 解析可能不兼容 | 现有解析基于 OpenAI 标准格式，智谱/通义/DeepSeek 均兼容；如有差异在 extractor 中适配 |
| CHAT 模型意外触发工具 | 无工具时不会触发，但 taskModel 降级到 chatModel 时工具可能失效 | 降级仅在无工具场景使用；有工具场景降级到 defaultModel 而非 chatModel |
| 成本超预期 | taskModel 单价高 | TASK 意图占比低（~20%），且有 token 预算上限；可配额监控 |
| 后台任务模型切换影响摘要质量 | 不同模型摘要风格不一 | utilityModel 选稳定输出模型；摘要有已有格式约束 prompt |

---

## 十、未来扩展

- **A/B 测试**：为同一意图配置多个候选模型，按比例分流，对比效果
- **动态降级**：监控模型响应时间/错误率，自动切换到备用模型
- **意图微调**：新增 `EMOTION` 意图（纯情绪危机），用专门的安全模型处理
- **本地模型**：CHAT 意图用本地部署的小模型（如 Qwen-7B），零 API 成本
