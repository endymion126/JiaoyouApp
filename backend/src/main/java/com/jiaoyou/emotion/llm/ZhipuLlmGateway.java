package com.jiaoyou.emotion.llm;

import com.jiaoyou.emotion.llm.LlmGateway.LlmResult;
import com.jiaoyou.emotion.llm.LlmGateway.ChatContext;
import com.jiaoyou.emotion.llm.LlmGateway.ConversationMessage;
import com.jiaoyou.emotion.llm.LlmGateway.MemoryCandidate;
import com.jiaoyou.emotion.llm.LlmGateway.MemoryExtractionContext;
import com.jiaoyou.emotion.llm.LlmGateway.SummaryContext;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RequestCallback;
import org.springframework.web.client.ResponseExtractor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Component
public class ZhipuLlmGateway implements LlmGateway {
  private final String apiKey;
  private final String defaultModel;
  private final String taskModel;
  private final String chatModel;
  private final String utilityModel;
  private final double taskTemperature;
  private final double chatTemperature;
  private final double utilityTemperature;
  private final String baseUrl;
  private final int taskMemoryMaxChars;
  private final int chatMemoryMaxChars;
  private final RestTemplate restTemplate;
  private final ObjectMapper objectMapper;
  private static final Logger log = LoggerFactory.getLogger(ZhipuLlmGateway.class);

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
      @Value("${llm.zhipu.timeout-ms:80000}") int timeoutMs,
      @Value("${chat.context.task-memory-max-chars:0}") int taskMemoryMaxChars,
      @Value("${chat.context.chat-memory-max-chars:600}") int chatMemoryMaxChars) {
    this.apiKey = apiKey;
    this.defaultModel = defaultModel;
    this.taskModel = StringUtils.hasText(taskModel) ? taskModel : defaultModel;
    this.chatModel = StringUtils.hasText(chatModel) ? chatModel : defaultModel;
    this.utilityModel = StringUtils.hasText(utilityModel) ? utilityModel : defaultModel;
    this.taskTemperature = taskTemperature;
    this.chatTemperature = chatTemperature;
    this.utilityTemperature = utilityTemperature;
    this.baseUrl = baseUrl;
    this.taskMemoryMaxChars = taskMemoryMaxChars;
    this.chatMemoryMaxChars = chatMemoryMaxChars;
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(10000);
    factory.setReadTimeout(timeoutMs);
    this.restTemplate = new RestTemplate(factory);
    this.objectMapper = new ObjectMapper();
  }

  private String resolveModel(ChatContext context) {
    String intent = context != null ? context.getIntent() : null;
    if ("TASK".equals(intent)) {
      return taskModel;
    }
    if ("CHAT".equals(intent)) {
      return chatModel;
    }
    return defaultModel;
  }

  private double resolveTemperature(ChatContext context) {
    String intent = context != null ? context.getIntent() : null;
    if ("TASK".equals(intent)) {
      return taskTemperature;
    }
    if ("CHAT".equals(intent)) {
      return chatTemperature;
    }
    return 0.7;
  }

  @Override
  public LlmResult chat(String userMessage) {
    return chat(new ChatContext(userMessage, null, Collections.<ConversationMessage>emptyList()));
  }

  @Override
  public LlmResult chat(ChatContext context) {
    String userMessage = context != null ? context.getUserMessage() : null;
    if (!StringUtils.hasText(apiKey)) {
      return fallback(userMessage);
    }
    try {
      ZhipuRequest request = new ZhipuRequest();
      request.setModel(resolveModel(context));
      request.setTemperature(resolveTemperature(context));
      request.setMessages(buildChatMessages(context));

      HttpHeaders headers = new HttpHeaders();
      headers.setContentType(MediaType.APPLICATION_JSON);
      headers.setBearerAuth(apiKey);
      ResponseEntity<ZhipuResponse> response = restTemplate.postForEntity(
          baseUrl + "/chat/completions", new HttpEntity<ZhipuRequest>(request, headers), ZhipuResponse.class);
      ZhipuResponse body = response.getBody();
      String reply = LlmGateway.stripEmoji(body != null && body.getChoices() != null && !body.getChoices().isEmpty()
          ? body.getChoices().get(0).getMessage().getContent()
          : fallback(userMessage).getReply());
      return new LlmResult(reply, avatarStateFor(userMessage), tagsFor(userMessage), "先做一次慢呼吸");
    } catch (Exception ex) {
      return fallback(userMessage);
    }
  }

  @Override
  public LlmResult streamChat(ChatContext context, Consumer<String> onDelta, BooleanSupplier cancelled) {
    return streamChat(context, null, null, onDelta, cancelled);
  }

  @Override
  public LlmResult streamChat(ChatContext context, List<ToolSpec> tools, ToolExecutor executor, Consumer<String> onDelta, BooleanSupplier cancelled) {
    String userMessage = context != null ? context.getUserMessage() : null;
    if (!StringUtils.hasText(apiKey)) {
      return fallback(userMessage);
    }
    boolean hasTools = tools != null && !tools.isEmpty() && executor != null;
    List<ZhipuTool> zhipuTools = hasTools ? toZhipuTools(tools) : Collections.<ZhipuTool>emptyList();
    List<ZhipuMessage> messages = new ArrayList<ZhipuMessage>(buildChatMessages(context));
    int maxRounds = hasTools ? 3 : 0;

    String currentModel = resolveModel(context);
    double currentTemp = resolveTemperature(context);

    StringBuilder full = new StringBuilder();
    for (int round = 0; round <= maxRounds; round++) {
      log.info("[LLM_DEBUG] round={} intent={} model={} messages={} tools={} temp={}", round, context != null ? context.getIntent() : null, currentModel, messages.size(), hasTools ? zhipuTools.size() : 0, currentTemp);
      ZhipuRequest request = new ZhipuRequest();
      request.setModel(currentModel);
      request.setTemperature(currentTemp);
      request.setMessages(messages);
      request.setStream(Boolean.TRUE);
      if (hasTools) {
        request.setTools(zhipuTools);
        request.setToolChoice("auto");
      }

      full.setLength(0);
      final StringBuilder roundContent = new StringBuilder();
      final Map<Integer, ZhipuToolCall> tcMap = new TreeMap<Integer, ZhipuToolCall>();
      final Map<Integer, StringBuilder> tcArgs = new TreeMap<Integer, StringBuilder>();
      final boolean[] hadToolCall = {false};

      try {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);
        String bodyJson = objectMapper.writeValueAsString(request);
        final byte[] bodyBytes = bodyJson.getBytes(StandardCharsets.UTF_8);
        RequestCallback requestCallback = req -> {
          req.getHeaders().putAll(headers);
          req.getBody().write(bodyBytes);
        };
        ResponseExtractor<Void> extractor = resp -> {
          BufferedReader reader = new BufferedReader(
              new InputStreamReader(resp.getBody(), StandardCharsets.UTF_8));
          String line;
          while ((line = reader.readLine()) != null) {
            if (cancelled.getAsBoolean()) {
              break;
            }
            if (!line.startsWith("data:")) {
              continue;
            }
            String data = line.substring(5).trim();
            if (data.isEmpty() || "[DONE]".equals(data)) {
              continue;
            }
            try {
              JsonNode node = objectMapper.readTree(data);
              JsonNode choices = node.get("choices");
              if (choices != null && choices.isArray() && choices.size() > 0) {
                JsonNode delta = choices.get(0).get("delta");
                if (delta != null) {
                  JsonNode tcNode = delta.get("tool_calls");
                  if (tcNode != null && tcNode.isArray()) {
                    hadToolCall[0] = true;
                    for (JsonNode tc : tcNode) {
                      int idx = tc.has("index") ? tc.get("index").asInt() : 0;
                      ZhipuToolCall call = tcMap.get(idx);
                      if (call == null) {
                        call = new ZhipuToolCall();
                        call.setFunction(new ZhipuFunctionCall());
                        tcMap.put(idx, call);
                        tcArgs.put(idx, new StringBuilder());
                      }
                      if (tc.has("id")) {
                        call.setId(tc.get("id").asText());
                      }
                      if (tc.has("type")) {
                        call.setType(tc.get("type").asText());
                      }
                      JsonNode fn = tc.get("function");
                      if (fn != null) {
                        if (fn.has("name")) {
                          call.getFunction().setName(fn.get("name").asText());
                        }
                        if (fn.has("arguments")) {
                          tcArgs.get(idx).append(fn.get("arguments").asText());
                        }
                      }
                    }
                    continue;
                  }
                  JsonNode contentNode = delta.get("content");
                  if (contentNode != null && !contentNode.isNull()) {
                    String text = contentNode.asText();
                    if (text != null && !text.isEmpty()) {
                      roundContent.append(text);
                      if (!hadToolCall[0] && onDelta != null) {
                        onDelta.accept(text);
                      }
                    }
                  }
                }
              }
            } catch (Exception parseEx) {
              // ignore single line parse error
            }
          }
          return null;
        };
        restTemplate.execute(baseUrl + "/chat/completions", HttpMethod.POST, requestCallback, extractor);
      } catch (Exception ex) {
        if (roundContent.length() == 0 && !hadToolCall[0] && round == 0) {
          if (!currentModel.equals(defaultModel)) {
            log.warn("[LLM_DEBUG] model_fallback from={} to={} reason={}", currentModel, defaultModel, ex.getMessage());
            currentModel = defaultModel;
            currentTemp = 0.7;
            continue;
          }
          return fallback(userMessage);
        }
        // partial content or later round, keep going with what we have
      }

      // finalize accumulated tool call arguments
      for (Map.Entry<Integer, ZhipuToolCall> e : tcMap.entrySet()) {
        e.getValue().getFunction().setArguments(tcArgs.get(e.getKey()).toString());
      }

      if (hadToolCall[0] && hasTools && round < maxRounds) {
        List<ZhipuToolCall> toolCalls = new ArrayList<ZhipuToolCall>(tcMap.values());
        log.info("[LLM_DEBUG] round={} LLM requested {} tool_calls", round, toolCalls.size());
        ZhipuMessage assistant = new ZhipuMessage();
        assistant.setRole("assistant");
        assistant.setContent(roundContent.length() > 0 ? roundContent.toString() : null);
        assistant.setToolCalls(toolCalls);
        messages.add(assistant);
        for (ZhipuToolCall tc : toolCalls) {
          String name = tc.getFunction() != null ? tc.getFunction().getName() : "";
          String args = tc.getFunction() != null ? tc.getFunction().getArguments() : "{}";
          log.info("[LLM_DEBUG] tool_call name={} args={}", name, args);
          String result;
          try {
            result = executor.execute(name, args);
          } catch (Exception ex) {
            result = "工具调用失败: " + ex.getMessage();
          }
          log.info("[LLM_DEBUG] tool_result name={} result={}", name, limit(result, 300));
          ZhipuMessage toolMsg = new ZhipuMessage();
          toolMsg.setRole("tool");
          toolMsg.setContent(result);
          toolMsg.setToolCallId(tc.getId());
          messages.add(toolMsg);
        }
        continue;
      }
      log.info("[LLM_DEBUG] round={} done content_len={}", round, roundContent.length());
      full.append(roundContent);
      break;
    }

    String reply = LlmGateway.stripEmoji(full.toString());
    if (!StringUtils.hasText(reply)) {
      return fallback(userMessage);
    }
    return new LlmResult(reply, avatarStateFor(userMessage), tagsFor(userMessage), "先做一次慢呼吸");
  }

  @Override
  public LlmResult chatWithToolLoop(ChatContext context, List<ToolSpec> tools, ToolExecutor executor, int maxRounds) {
    String userMessage = context != null ? context.getUserMessage() : null;
    if (!StringUtils.hasText(apiKey)) {
      return fallback(userMessage);
    }
    try {
      List<ZhipuMessage> messages = new ArrayList<ZhipuMessage>(buildChatMessages(context));
      List<ZhipuTool> zhipuTools = toZhipuTools(tools);
      String currentModel = resolveModel(context);
      double currentTemp = resolveTemperature(context);
      for (int round = 0; round <= maxRounds; round++) {
        ZhipuRequest request = new ZhipuRequest();
        request.setModel(currentModel);
        request.setTemperature(currentTemp);
        request.setMessages(messages);
        if (zhipuTools != null && !zhipuTools.isEmpty()) {
          request.setTools(zhipuTools);
          request.setToolChoice("auto");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);
        ResponseEntity<ZhipuResponse> response = restTemplate.postForEntity(
            baseUrl + "/chat/completions", new HttpEntity<ZhipuRequest>(request, headers), ZhipuResponse.class);
        ZhipuResponse body = response.getBody();
        if (body == null || body.getChoices() == null || body.getChoices().isEmpty()) {
          return fallback(userMessage);
        }
        ZhipuMessage msg = body.getChoices().get(0).getMessage();
        List<ZhipuToolCall> toolCalls = msg.getToolCalls();
        if (toolCalls == null || toolCalls.isEmpty()) {
          String reply = LlmGateway.stripEmoji(msg.getContent());
          return new LlmResult(reply != null ? reply : fallback(userMessage).getReply(),
              avatarStateFor(userMessage), tagsFor(userMessage), "先做一次慢呼吸");
        }
        if (round == maxRounds) {
          String reply = LlmGateway.stripEmoji(msg.getContent());
          return new LlmResult(reply != null ? reply : "我已经帮你处理好了。",
              avatarStateFor(userMessage), tagsFor(userMessage), "先做一次慢呼吸");
        }
        ZhipuMessage assistant = new ZhipuMessage();
        assistant.setRole("assistant");
        assistant.setContent(msg.getContent());
        assistant.setToolCalls(toolCalls);
        messages.add(assistant);
        for (ZhipuToolCall tc : toolCalls) {
          String name = tc.getFunction() != null ? tc.getFunction().getName() : "";
          String args = tc.getFunction() != null ? tc.getFunction().getArguments() : "{}";
          String result;
          try {
            result = executor.execute(name, args);
          } catch (Exception ex) {
            result = "工具调用失败: " + ex.getMessage();
          }
          ZhipuMessage toolMsg = new ZhipuMessage();
          toolMsg.setRole("tool");
          toolMsg.setContent(result);
          toolMsg.setToolCallId(tc.getId());
          messages.add(toolMsg);
        }
      }
      return fallback(userMessage);
    } catch (Exception ex) {
      return fallback(userMessage);
    }
  }

  private List<ZhipuTool> toZhipuTools(List<ToolSpec> tools) {
    if (tools == null || tools.isEmpty()) {
      return Collections.<ZhipuTool>emptyList();
    }
    List<ZhipuTool> result = new ArrayList<ZhipuTool>();
    for (ToolSpec spec : tools) {
      ZhipuFunction function = new ZhipuFunction();
      function.setName(spec.getName());
      function.setDescription(spec.getDescription());
      function.setParameters(spec.getParameters() != null ? spec.getParameters() : new LinkedHashMap<String, Object>());
      ZhipuTool tool = new ZhipuTool();
      tool.setType("function");
      tool.setFunction(function);
      result.add(tool);
      log.info("[LLM_DEBUG] tool_def name={} desc={}", spec.getName(), limit(spec.getDescription(), 120));
    }
    return result;
  }

  @Override
  public String summarize(SummaryContext context) {
    if (context == null || context.getMessages() == null || context.getMessages().isEmpty()) {
      return context != null ? context.getPreviousSummary() : null;
    }
    if (!StringUtils.hasText(apiKey)) {
      return fallbackSummary(context);
    }
    try {
      ZhipuRequest request = new ZhipuRequest();
      request.setModel(utilityModel);
      request.setTemperature(utilityTemperature);
      request.setMessages(Arrays.asList(
          new ZhipuMessage("system", "你负责为情绪陪伴聊天生成长期记忆摘要。只记录用户偏好、近期困扰、重要事实、沟通方式和已尝试的安抚方法。不要做诊断，不要给用药建议。控制在200字以内。"),
          new ZhipuMessage("user", buildSummaryPrompt(context))));
      HttpHeaders headers = new HttpHeaders();
      headers.setContentType(MediaType.APPLICATION_JSON);
      headers.setBearerAuth(apiKey);
      ResponseEntity<ZhipuResponse> response = restTemplate.postForEntity(
          baseUrl + "/chat/completions", new HttpEntity<ZhipuRequest>(request, headers), ZhipuResponse.class);
      ZhipuResponse body = response.getBody();
      if (body != null && body.getChoices() != null && !body.getChoices().isEmpty()) {
        return body.getChoices().get(0).getMessage().getContent();
      }
      return fallbackSummary(context);
    } catch (Exception ex) {
      return fallbackSummary(context);
    }
  }

  @Override
  public List<MemoryCandidate> extractMemories(MemoryExtractionContext context) {
    if (context == null || context.getMessages() == null || context.getMessages().isEmpty()) {
      return Collections.<MemoryCandidate>emptyList();
    }
    if (!StringUtils.hasText(apiKey)) {
      return fallbackMemoryCandidates(context);
    }
    try {
      ZhipuRequest request = new ZhipuRequest();
      request.setModel(utilityModel);
      request.setTemperature(utilityTemperature);
      request.setMessages(Arrays.asList(
          new ZhipuMessage("system", "你负责为情绪陪伴产品提取用户长期记忆。只保存用户明确表达、对陪伴有帮助的信息。禁止保存诊断、疾病标签、药名、用药建议、身份证、手机号、详细住址。只输出JSON数组，每项包含memoryType,memoryKey,memoryValue,confidence,evidence,shouldSave。memoryType只能是PERSONALITY,STYLE,LIFE,TRIGGER,COMFORT_METHOD,BOUNDARY。"),
          new ZhipuMessage("user", buildMemoryExtractionPrompt(context))));
      HttpHeaders headers = new HttpHeaders();
      headers.setContentType(MediaType.APPLICATION_JSON);
      headers.setBearerAuth(apiKey);
      ResponseEntity<ZhipuResponse> response = restTemplate.postForEntity(
          baseUrl + "/chat/completions", new HttpEntity<ZhipuRequest>(request, headers), ZhipuResponse.class);
      ZhipuResponse body = response.getBody();
      if (body != null && body.getChoices() != null && !body.getChoices().isEmpty()) {
        return parseMemoryCandidates(body.getChoices().get(0).getMessage().getContent());
      }
      return fallbackMemoryCandidates(context);
    } catch (Exception ex) {
      return fallbackMemoryCandidates(context);
    }
  }

 private List<ZhipuMessage> buildChatMessages(ChatContext context) {
   boolean isTask = "TASK".equals(context != null ? context.getIntent() : null);
   int summaryLimit = isTask ? 200 : 400;
   int profileLimit = isTask ? taskMemoryMaxChars : chatMemoryMaxChars;
   List<ZhipuMessage> messages = new ArrayList<ZhipuMessage>();
  messages.add(new ZhipuMessage("system", "你是小晴，一个温暖、有边界的情绪陪伴伙伴。回复要简短、自然、有陪伴感。不要诊断，不要用药建议，不要贴标签。回复必须是纯文字，禁止使用任何表情符号、emoji、颜文字。"));
  messages.add(new ZhipuMessage("system", "你拥有多种工具能力：当用户请求控制机器人动作（走路、转身、跳跃、挥手等）、调节设备（音量、亮度、主题）、拍照、管理提醒或播放留言时，必须调用对应工具执行，而不是只用文字回复。工具调用结果会自动返回给你，请根据结果简短回应。"));
  if (context != null && StringUtils.hasText(context.getMemorySummary())) {
    String summary = context.getMemorySummary();
    if (summary.length() > summaryLimit) {
      summary = summary.substring(0, summaryLimit) + "...";
    }
    messages.add(new ZhipuMessage("system", "这是当前会话摘要，用于理解上下文，不要直接复述：" + summary));
  }
  if (profileLimit > 0 && context != null && StringUtils.hasText(context.getUserMemoryProfile())) {
    String profile = context.getUserMemoryProfile();
    if (profile.length() > profileLimit) {
      profile = profile.substring(0, profileLimit) + "...";
    }
    messages.add(new ZhipuMessage("system", "这是这位用户的长期陪伴画像，只用于调整回应方式，不要直接复述；如与当前表达冲突，以当前表达为准：" + profile));
  }
   if (context != null && context.getRecentMessages() != null && !context.getRecentMessages().isEmpty()) {
     if (isTask) {
       ConversationMessage lastMsg = context.getRecentMessages().get(context.getRecentMessages().size() - 1);
       if (lastMsg != null && StringUtils.hasText(lastMsg.getContent())) {
         log.info("[LLM_DEBUG] last_history role={} content={}", lastMsg.getRole(), lastMsg.getContent());
         messages.add(new ZhipuMessage(toZhipuRole(lastMsg.getRole()), lastMsg.getContent()));
       }
     } else {
       for (ConversationMessage item : context.getRecentMessages()) {
         if (item != null && StringUtils.hasText(item.getContent())) {
           log.info("[LLM_DEBUG] history role={} content={}", item.getRole(), item.getContent());
           messages.add(new ZhipuMessage(toZhipuRole(item.getRole()), item.getContent()));
         }
       }
     }
   }
   if (context != null && StringUtils.hasText(context.getSystemPrompt())) {
     messages.add(new ZhipuMessage("system", context.getSystemPrompt()));
   }
   boolean userMessageAlreadyInHistory = false;
   if (context != null && context.getRecentMessages() != null && !context.getRecentMessages().isEmpty()) {
     ConversationMessage last = context.getRecentMessages().get(context.getRecentMessages().size() - 1);
     if (last != null && "USER".equalsIgnoreCase(last.getRole())
         && context.getUserMessage() != null && context.getUserMessage().equals(last.getContent())) {
       userMessageAlreadyInHistory = true;
     }
   }
   if (!userMessageAlreadyInHistory) {
     messages.add(new ZhipuMessage("user", context != null ? context.getUserMessage() : ""));
   }
  log.info("[LLM_DEBUG] ===== prompt messages={} =====", messages.size());
   log.info("[LLM_DEBUG] total_prompt_estimated_tokens={}", estimateMessagesTokens(messages));
   for (int i = 0; i < messages.size(); i++) {
     ZhipuMessage m = messages.get(i);
      log.info("[LLM_DEBUG] msg[{}] role={} content={}", i, m.getRole(), m.getContent());
    }
    return messages;
  }

  private String buildSummaryPrompt(SummaryContext context) {
    StringBuilder builder = new StringBuilder();
    if (StringUtils.hasText(context.getPreviousSummary())) {
      builder.append("已有摘要：").append(context.getPreviousSummary()).append("\n");
    }
    builder.append("新增聊天记录：\n");
    for (ConversationMessage message : context.getMessages()) {
      if (message != null && StringUtils.hasText(message.getContent())) {
        builder.append(message.getRole()).append("：").append(message.getContent()).append("\n");
      }
    }
    builder.append("请合并成新的长期记忆摘要。");
    return builder.toString();
  }

  private String buildMemoryExtractionPrompt(MemoryExtractionContext context) {
    StringBuilder builder = new StringBuilder();
    if (context.getExistingMemories() != null && !context.getExistingMemories().isEmpty()) {
      builder.append("已有记忆：\n");
      for (MemoryCandidate memory : context.getExistingMemories()) {
        if (memory != null && StringUtils.hasText(memory.getMemoryValue())) {
          builder.append(memory.getMemoryType()).append("/").append(memory.getMemoryKey()).append("：")
              .append(memory.getMemoryValue()).append("\n");
        }
      }
    }
    builder.append("新增聊天记录：\n");
    for (ConversationMessage message : context.getMessages()) {
      if (message != null && StringUtils.hasText(message.getContent())) {
        builder.append(message.getRole()).append("：").append(message.getContent()).append("\n");
      }
    }
    builder.append("请输出JSON数组。没有值得保存的信息就输出[]。");
    return builder.toString();
  }

  private List<MemoryCandidate> parseMemoryCandidates(String content) throws Exception {
    if (!StringUtils.hasText(content)) {
      return Collections.<MemoryCandidate>emptyList();
    }
    String json = extractJsonArray(content);
    List<Map<String, Object>> rows = objectMapper.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
    List<MemoryCandidate> candidates = new ArrayList<MemoryCandidate>();
    for (Map<String, Object> row : rows) {
      MemoryCandidate candidate = new MemoryCandidate(
          stringValue(row.get("memoryType")),
          stringValue(row.get("memoryKey")),
          stringValue(row.get("memoryValue")),
          intValue(row.get("confidence"), 60),
          stringValue(row.get("evidence")),
          booleanValue(row.get("shouldSave")));
      candidates.add(candidate);
    }
    return candidates;
  }

  private String extractJsonArray(String content) {
    int start = content.indexOf('[');
    int end = content.lastIndexOf(']');
    if (start >= 0 && end > start) {
      return content.substring(start, end + 1);
    }
    return "[]";
  }

  private String stringValue(Object value) {
    return value == null ? null : value.toString();
  }

  private Integer intValue(Object value, int defaultValue) {
    if (value instanceof Number) {
      return Integer.valueOf(((Number) value).intValue());
    }
    try {
      return Integer.valueOf(value == null ? defaultValue : Integer.parseInt(value.toString()));
    } catch (Exception ex) {
      return Integer.valueOf(defaultValue);
    }
  }

  private Boolean booleanValue(Object value) {
    if (value instanceof Boolean) {
      return (Boolean) value;
    }
    return Boolean.valueOf(value != null && "true".equalsIgnoreCase(value.toString()));
  }

  private String fallbackSummary(SummaryContext context) {
    StringBuilder builder = new StringBuilder();
    if (StringUtils.hasText(context.getPreviousSummary())) {
      builder.append(context.getPreviousSummary()).append("；");
    }
    int kept = 0;
    for (ConversationMessage message : context.getMessages()) {
      if (message != null && "USER".equalsIgnoreCase(message.getRole()) && StringUtils.hasText(message.getContent())) {
        if (kept > 0) {
          builder.append("；");
        }
        builder.append("用户提到：").append(limit(message.getContent(), 40));
        kept++;
        if (kept >= 3) {
          break;
        }
      }
    }
    return limit(builder.toString(), 200);
  }

  private List<MemoryCandidate> fallbackMemoryCandidates(MemoryExtractionContext context) {
    List<MemoryCandidate> candidates = new ArrayList<MemoryCandidate>();
    for (ConversationMessage message : context.getMessages()) {
      if (message == null || !"USER".equalsIgnoreCase(message.getRole()) || !StringUtils.hasText(message.getContent())) {
        continue;
      }
      String content = message.getContent();
      if (containsSensitiveMemory(content)) {
        continue;
      }
      if (content.contains("喜欢") || content.contains("不喜欢")) {
        candidates.add(new MemoryCandidate("STYLE", "communication_preference", limit(content, 80), Integer.valueOf(65), limit(content, 80), Boolean.TRUE));
      } else if (content.contains("妈妈") || content.contains("孩子") || content.contains("同事") || content.contains("领导") || content.contains("家人")) {
        candidates.add(new MemoryCandidate("LIFE", "life_context", limit(content, 80), Integer.valueOf(60), limit(content, 80), Boolean.TRUE));
      } else if (content.contains("焦虑") || content.contains("烦") || content.contains("委屈") || content.contains("孤独") || content.contains("累")) {
        candidates.add(new MemoryCandidate("TRIGGER", "emotion_trigger", limit(content, 80), Integer.valueOf(60), limit(content, 80), Boolean.TRUE));
      }
      if (candidates.size() >= 3) {
        break;
      }
    }
    return candidates;
  }

  private boolean containsSensitiveMemory(String content) {
    return content.contains("药") || content.contains("诊断") || content.contains("医院") || content.contains("身份证") || content.contains("手机号") || content.contains("地址");
  }

  private String toZhipuRole(String role) {
  return "ASSISTANT".equalsIgnoreCase(role) ? "assistant" : "user";
}

  private int estimateMessagesTokens(List<ZhipuMessage> messages) {
    int total = 0;
    for (ZhipuMessage m : messages) {
      total += 4;
      if (m.getContent() != null) {
        total += estimateTextTokens(m.getContent());
      }
      if (m.getToolCalls() != null) {
        for (ZhipuToolCall tc : m.getToolCalls()) {
          total += 8;
          if (tc.getFunction() != null) {
            if (tc.getFunction().getName() != null) total += estimateTextTokens(tc.getFunction().getName());
            if (tc.getFunction().getArguments() != null) total += estimateTextTokens(tc.getFunction().getArguments());
          }
        }
      }
    }
    return total;
  }

  private static int estimateTextTokens(String text) {
    if (text == null || text.isEmpty()) {
      return 0;
    }
    int cjk = 0;
    int other = 0;
    for (int i = 0; i < text.length(); ) {
      int cp = text.codePointAt(i);
      int len = Character.charCount(cp);
      if ((cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF) || (cp >= 0x3000 && cp <= 0x30FF)) {
        cjk++;
      } else {
        other++;
      }
      i += len;
    }
    return (int) Math.ceil(cjk * 1.5 + other * 0.4);
  }

private String limit(String value, int maxLength) {
    if (value == null || value.length() <= maxLength) {
      return value;
    }
    return value.substring(0, maxLength);
  }

  private LlmResult fallback(String userMessage) {
    return new LlmResult(
        "我在听。你可以先不用说得很完整，告诉我此刻最堵的那一句就好。",
        avatarStateFor(userMessage),
        tagsFor(userMessage),
        "把最困扰的一件事写成一句话");
  }

  private String avatarStateFor(String text) {
    if (text == null) return "thinking";
    if (text.contains("开心") || text.contains("好多了")) return "happy";
    if (text.contains("睡") || text.contains("累")) return "sleep";
    if (text.contains("委屈") || text.contains("难过") || text.contains("孤独")) return "comforting";
    return "thinking";
  }

  private List<String> tagsFor(String text) {
    if (text == null) return Collections.singletonList("倾诉");
    if (text.contains("委屈")) return Collections.singletonList("委屈");
    if (text.contains("焦虑") || text.contains("烦")) return Collections.singletonList("焦虑");
    if (text.contains("累")) return Collections.singletonList("疲惫");
    return Collections.singletonList("倾诉");
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public static class ZhipuRequest {
    private String model;
    private List<ZhipuMessage> messages;
    private double temperature;
    private List<ZhipuTool> tools;
    @JsonProperty("tool_choice")
    private String toolChoice;
    private Boolean stream;
    public String getModel() { return model; }
    public List<ZhipuMessage> getMessages() { return messages; }
    public double getTemperature() { return temperature; }
    public List<ZhipuTool> getTools() { return tools; }
    public String getToolChoice() { return toolChoice; }
    public void setModel(String model) { this.model = model; }
    public void setMessages(List<ZhipuMessage> messages) { this.messages = messages; }
    public void setTemperature(double temperature) { this.temperature = temperature; }
    public void setTools(List<ZhipuTool> tools) { this.tools = tools; }
    public void setToolChoice(String toolChoice) { this.toolChoice = toolChoice; }
    public Boolean getStream() { return stream; }
    public void setStream(Boolean stream) { this.stream = stream; }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public static class ZhipuMessage {
    private String role;
    private String content;
    @JsonProperty("tool_calls")
    private List<ZhipuToolCall> toolCalls;
    @JsonProperty("tool_call_id")
    private String toolCallId;
    public ZhipuMessage() {}
    public ZhipuMessage(String role, String content) { this.role = role; this.content = content; }
    public String getRole() { return role; }
    public String getContent() { return content; }
    public List<ZhipuToolCall> getToolCalls() { return toolCalls; }
    public String getToolCallId() { return toolCallId; }
    public void setRole(String role) { this.role = role; }
    public void setContent(String content) { this.content = content; }
    public void setToolCalls(List<ZhipuToolCall> toolCalls) { this.toolCalls = toolCalls; }
    public void setToolCallId(String toolCallId) { this.toolCallId = toolCallId; }
  }

  public static class ZhipuResponse {
    private List<ZhipuChoice> choices;
    public List<ZhipuChoice> getChoices() { return choices; }
    public void setChoices(List<ZhipuChoice> choices) { this.choices = choices; }
  }

  public static class ZhipuChoice {
    private ZhipuMessage message;
    public ZhipuMessage getMessage() { return message; }
    public void setMessage(ZhipuMessage message) { this.message = message; }
  }

  public static class ZhipuTool {
    private String type;
    private ZhipuFunction function;
    public String getType() { return type; }
    public ZhipuFunction getFunction() { return function; }
    public void setType(String type) { this.type = type; }
    public void setFunction(ZhipuFunction function) { this.function = function; }
  }

  public static class ZhipuFunction {
    private String name;
    private String description;
    private Map<String, Object> parameters;
    public String getName() { return name; }
    public String getDescription() { return description; }
    public Map<String, Object> getParameters() { return parameters; }
    public void setName(String name) { this.name = name; }
    public void setDescription(String description) { this.description = description; }
    public void setParameters(Map<String, Object> parameters) { this.parameters = parameters; }
  }

  public static class ZhipuToolCall {
    private String id;
    private String type;
    private ZhipuFunctionCall function;
    public String getId() { return id; }
    public String getType() { return type; }
    public ZhipuFunctionCall getFunction() { return function; }
    public void setId(String id) { this.id = id; }
    public void setType(String type) { this.type = type; }
    public void setFunction(ZhipuFunctionCall function) { this.function = function; }
  }

  public static class ZhipuFunctionCall {
    private String name;
    private String arguments;
    public String getName() { return name; }
    public String getArguments() { return arguments; }
    public void setName(String name) { this.name = name; }
    public void setArguments(String arguments) { this.arguments = arguments; }
  }
}
