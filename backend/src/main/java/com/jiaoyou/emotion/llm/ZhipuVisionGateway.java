package com.jiaoyou.emotion.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;

@Component
public class ZhipuVisionGateway {
  private static final Logger log = LoggerFactory.getLogger(ZhipuVisionGateway.class);

  private final String baseUrl;
  private final String apiKey;
  private final String model;
  private final RestTemplate restTemplate;
  private final ObjectMapper objectMapper = new ObjectMapper();

  public ZhipuVisionGateway(
      @Value("${vllm.zhipu.base-url}") String baseUrl,
      @Value("${vllm.zhipu.api-key}") String apiKey,
      @Value("${vllm.zhipu.model}") String model,
      @Value("${vllm.zhipu.timeout-ms:80000}") int timeoutMs) {
    this.baseUrl = baseUrl;
    this.apiKey = apiKey;
    this.model = model;
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(10000);
    factory.setReadTimeout(timeoutMs);
    this.restTemplate = new RestTemplate(factory);
  }

  public String describe(String question, String base64Image) {
    if (!StringUtils.hasText(apiKey)) {
      return "视觉模型未配置，无法识别图片";
    }
    try {
      List<Map<String, Object>> content = new ArrayList<Map<String, Object>>();
      Map<String, Object> textPart = new LinkedHashMap<String, Object>();
      textPart.put("type", "text");
      textPart.put("text", (StringUtils.hasText(question) ? question : "描述这张图片") + "（请用中文回复）");
      content.add(textPart);
      Map<String, Object> imageUrl = new LinkedHashMap<String, Object>();
      imageUrl.put("url", "data:image/jpeg;base64," + base64Image);
      Map<String, Object> imagePart = new LinkedHashMap<String, Object>();
      imagePart.put("type", "image_url");
      imagePart.put("image_url", imageUrl);
      content.add(imagePart);

      Map<String, Object> message = new LinkedHashMap<String, Object>();
      message.put("role", "user");
      message.put("content", content);

      Map<String, Object> body = new LinkedHashMap<String, Object>();
      body.put("model", model);
      body.put("messages", Collections.singletonList(message));
      body.put("max_tokens", 500);

      HttpHeaders headers = new HttpHeaders();
      headers.setContentType(MediaType.APPLICATION_JSON);
      headers.setBearerAuth(apiKey);

      ResponseEntity<String> response = restTemplate.postForEntity(
          baseUrl + "/chat/completions", new HttpEntity<Map<String, Object>>(body, headers), String.class);
      String respBody = response.getBody();
      if (!StringUtils.hasText(respBody)) {
        return "图片识别没有返回内容";
      }
      JsonNode root = objectMapper.readTree(respBody);
      JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
      String result = contentNode.isMissingNode() ? "" : contentNode.asText("");
      if (!StringUtils.hasText(result)) {
        return "图片识别没有返回内容";
      }
      return result;
    } catch (Exception ex) {
      log.warn("vision_describe_failed model={} error={}", model, ex.toString());
      return "拍照识别失败，请稍后重试";
    }
  }
}