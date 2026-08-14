package com.jiaoyou.emotion.admin;

import com.jiaoyou.emotion.common.ApiResponse;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/api/v1")
public class AdminController {
  @PostMapping("/auth/login")
  public ApiResponse<Map<String, Object>> login(@RequestBody Map<String, String> request) {
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("token", "dev-admin-token");
    data.put("username", request.getOrDefault("username", "admin"));
    return ApiResponse.ok(data);
  }

  @GetMapping("/dashboard/summary")
  public ApiResponse<Map<String, Object>> dashboard() {
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("dau", 128);
    data.put("chatCount", 420);
    data.put("voiceSeconds", 1860);
    data.put("deviceOnline", 12);
    return ApiResponse.ok(data);
  }

  @GetMapping("/users")
  public ApiResponse<List<Map<String, Object>>> users() {
    Map<String, Object> user = new LinkedHashMap<String, Object>();
    user.put("id", 1);
    user.put("nickname", "测试用户");
    user.put("status", "ACTIVE");
    user.put("chatCount", 18);
    return ApiResponse.ok(Collections.singletonList(user));
  }

  @GetMapping("/users/{id}")
  public ApiResponse<Map<String, Object>> userDetail(@PathVariable Long id) {
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("id", id);
    data.put("nickname", "测试用户");
    data.put("voiceSeconds", 320);
    data.put("textChats", 18);
    return ApiResponse.ok(data);
  }

  @PatchMapping("/users/{id}/status")
  public ApiResponse<Map<String, Object>> updateStatus(@PathVariable Long id, @RequestBody Map<String, String> request) {
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("id", id);
    data.put("status", request.getOrDefault("status", "ACTIVE"));
    return ApiResponse.ok(data);
  }

  @GetMapping("/usage/overview")
  public ApiResponse<Map<String, Object>> usageOverview() {
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("llmCalls", 420);
    data.put("whisperTasks", 86);
    data.put("edgeTtsTasks", 91);
    data.put("estimatedCost", 32.8);
    return ApiResponse.ok(data);
  }
}
