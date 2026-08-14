package com.jiaoyou.emotion.speech;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.RequestCallback;
import org.springframework.web.client.ResponseExtractor;
import org.springframework.http.HttpMethod;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.concurrent.TimeUnit;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class SpeechWorkerClient {
  private final String baseUrl;
  private final RestTemplate restTemplate;
  private final RestTemplate vadRestTemplate;
  private final ObjectMapper objectMapper;

  public SpeechWorkerClient(
      @Value("${speech.worker.base-url}") String baseUrl,
      @Value("${speech.worker.timeout-ms:60000}") int timeoutMs,
      ObjectMapper objectMapper) {
    this.baseUrl = baseUrl;
    this.objectMapper = objectMapper;
    // 连接池化：VAD 每 150ms 一次调用，避免每次新建 TCP
    PoolingHttpClientConnectionManager connectionManager = new PoolingHttpClientConnectionManager();
    connectionManager.setMaxTotal(100);
    connectionManager.setDefaultMaxPerRoute(50);
    CloseableHttpClient httpClient = HttpClients.custom()
        .setConnectionManager(connectionManager)
        .evictIdleConnections(30, TimeUnit.SECONDS)
        .build();
    HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory(httpClient);
    factory.setConnectTimeout(10000);
    factory.setReadTimeout(timeoutMs);
    this.restTemplate = new RestTemplate(factory);
    HttpComponentsClientHttpRequestFactory vadFactory = new HttpComponentsClientHttpRequestFactory(httpClient);
    vadFactory.setConnectTimeout(3000);
    vadFactory.setReadTimeout(5000);
    this.vadRestTemplate = new RestTemplate(vadFactory);
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> asr(MultipartFile file) {
    return asr(file, null);
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> asr(MultipartFile file, String filename) {
    try {
      MultiValueMap<String, Object> body = new LinkedMultiValueMap<String, Object>();
      body.add("file", new MultipartByteArrayResource(file.getBytes(), resolveFilename(file, filename)));
      HttpHeaders headers = new HttpHeaders();
      headers.setContentType(MediaType.MULTIPART_FORM_DATA);
      Map<String, Object> result = restTemplate.postForObject(baseUrl + "/internal/speech/asr", new HttpEntity<MultiValueMap<String, Object>>(body, headers), Map.class);
      if (result == null) {
        Map<String, Object> empty = new LinkedHashMap<String, Object>();
        empty.put("text", "");
        empty.put("provider", "empty-response");
        empty.put("message", "ASR 服务没有返回内容");
        return empty;
      }
      if (!StringUtils.hasText(result.get("text") == null ? null : result.get("text").toString())) {
        result.put("message", result.get("message") == null ? "没有识别到有效语音，请靠近麦克风重试" : result.get("message"));
      }
      return result;
    } catch (Exception ex) {
      Map<String, Object> fallback = new LinkedHashMap<String, Object>();
      fallback.put("text", "我今天有点烦，但又说不清是为什么。");
      fallback.put("provider", "fallback");
      return fallback;
    }
  }

  private String resolveFilename(MultipartFile file, String filename) {
    if (StringUtils.hasText(filename)) {
      return filename;
    }
    if (StringUtils.hasText(file.getOriginalFilename())) {
      return file.getOriginalFilename();
    }
    return "audio.aac";
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> vad(List<String> frames, double threshold) {
    try {
      Map<String, Object> body = new LinkedHashMap<String, Object>();
      body.put("frames", frames);
      body.put("sampleRate", 16000);
      body.put("channels", 1);
      body.put("frameDurationMs", 60);
      body.put("threshold", threshold);
      HttpHeaders headers = new HttpHeaders();
      headers.setContentType(MediaType.APPLICATION_JSON);
      Map<String, Object> result = vadRestTemplate.postForObject(
          baseUrl + "/internal/speech/vad", new HttpEntity<Map<String, Object>>(body, headers), Map.class);
      if (result == null) {
        result = new LinkedHashMap<String, Object>();
        result.put("voice", false);
      }
      return result;
    } catch (Exception ex) {
      Map<String, Object> fallback = new LinkedHashMap<String, Object>();
      fallback.put("voice", false);
      fallback.put("error", ex.getMessage());
      return fallback;
    }
  }
  public Map<String, Object> tts(String text) {
    try {
      Map<String, Object> body = new LinkedHashMap<String, Object>();
      body.put("text", text);
      return restTemplate.postForObject(baseUrl + "/internal/speech/tts", body, Map.class);
    } catch (Exception ex) {
      Map<String, Object> fallback = new LinkedHashMap<String, Object>();
      fallback.put("audioUrl", "");
      fallback.put("provider", "fallback");
      fallback.put("text", text);
      return fallback;
    }
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> asrOpusFrames(List<String> frames) {
    try {
      Map<String, Object> body = new LinkedHashMap<String, Object>();
      body.put("frames", frames);
      body.put("sampleRate", 16000);
      body.put("channels", 1);
      body.put("frameDurationMs", 60);
      return restTemplate.postForObject(baseUrl + "/internal/speech/asr/opus-frames", body, Map.class);
    } catch (Exception ex) {
      Map<String, Object> fallback = new LinkedHashMap<String, Object>();
      fallback.put("text", "我今天有点烦，但又说不清是为什么。");
      fallback.put("provider", "fallback-opus-asr");
      fallback.put("message", ex.getMessage());
      return fallback;
    }
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> ttsOpusFrames(String text) {
    try {
      Map<String, Object> body = new LinkedHashMap<String, Object>();
      body.put("text", text);
      body.put("sampleRate", 16000);
      body.put("channels", 1);
      body.put("frameDurationMs", 60);
      return restTemplate.postForObject(baseUrl + "/internal/speech/tts/opus-frames", body, Map.class);
    } catch (Exception ex) {
      Map<String, Object> fallback = new LinkedHashMap<String, Object>();
      fallback.put("frames", java.util.Collections.emptyList());
      fallback.put("provider", "fallback-opus-tts");
      fallback.put("message", ex.getMessage());
      fallback.put("text", text);
      return fallback;
    }
  }

  @SuppressWarnings("unchecked")
  public Map<String, Object> saveOpusFrames(List<String> frames) {
    try {
      Map<String, Object> body = new LinkedHashMap<String, Object>();
      body.put("frames", frames);
      body.put("sampleRate", 16000);
      body.put("channels", 1);
      body.put("frameDurationMs", 60);
      return restTemplate.postForObject(baseUrl + "/internal/speech/voice/save-opus", body, Map.class);
    } catch (Exception ex) {
      Map<String, Object> fallback = new LinkedHashMap<String, Object>();
      fallback.put("filename", null);
      fallback.put("error", ex.toString());
      return fallback;
    }
  }

  public ResponseEntity<byte[]> downloadSpeechFile(String filename) {
    String url = UriComponentsBuilder.fromHttpUrl(baseUrl)
        .pathSegment("internal", "speech", "files", filename)
        .build()
        .toUriString();
    return restTemplate.getForEntity(url, byte[].class);
  }

  public void ttsOpusFramesStream(String text, Consumer<byte[]> onFrame) {
    try {
      Map<String, Object> body = new LinkedHashMap<String, Object>();
      body.put("text", text);
      body.put("sampleRate", 16000);
      body.put("channels", 1);
      body.put("frameDurationMs", 60);
      HttpHeaders headers = new HttpHeaders();
      headers.setContentType(MediaType.APPLICATION_JSON);
      String bodyJson = objectMapper.writeValueAsString(body);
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
          if (line.isEmpty()) {
            continue;
          }
          try {
            JsonNode node = objectMapper.readTree(line);
            JsonNode frameNode = node.get("frame");
            if (frameNode != null && !frameNode.isNull()) {
              byte[] bytes = java.util.Base64.getDecoder().decode(frameNode.asText());
              onFrame.accept(bytes);
            }
          } catch (Exception parseEx) {
            // ignore single line parse error
          }
        }
        return null;
      };
      restTemplate.execute(baseUrl + "/internal/speech/tts/opus-stream", HttpMethod.POST, requestCallback, extractor);
    } catch (Exception ex) {
      throw new RuntimeException("tts stream failed: " + ex.getMessage(), ex);
    }
  }

  private static class MultipartByteArrayResource extends ByteArrayResource {
    private final String filename;

    MultipartByteArrayResource(byte[] byteArray, String filename) {
      super(byteArray);
      this.filename = filename == null ? "audio.wav" : filename;
    }

    @Override
    public String getFilename() {
      return filename;
    }
  }
}
