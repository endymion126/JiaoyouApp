package com.jiaoyou.emotion.memory;

import com.jiaoyou.emotion.common.ApiResponse;
import com.jiaoyou.emotion.memory.UserMemoryModels.UserMemoryListResponse;
import com.jiaoyou.emotion.user.CurrentUserService;
import com.jiaoyou.emotion.user.UserEntity;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/user/memories")
public class UserMemoryController {
  private final UserMemoryService userMemoryService;
  private final CurrentUserService currentUserService;

  public UserMemoryController(UserMemoryService userMemoryService, CurrentUserService currentUserService) {
    this.userMemoryService = userMemoryService;
    this.currentUserService = currentUserService;
  }

  @GetMapping
  public ApiResponse<UserMemoryListResponse> list(@RequestHeader("X-Wx-Openid") String openid) {
    return ApiResponse.ok(userMemoryService.listMemories(currentUser(openid).getId()));
  }

  @DeleteMapping("/{memoryId}")
  public ApiResponse<Map<String, Object>> deleteOne(@RequestHeader("X-Wx-Openid") String openid, @PathVariable Long memoryId) {
    long deletedCount = userMemoryService.deleteMemory(currentUser(openid).getId(), memoryId);
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("deletedCount", deletedCount);
    return ApiResponse.ok(data);
  }

  @DeleteMapping
  public ApiResponse<Map<String, Object>> deleteAll(@RequestHeader("X-Wx-Openid") String openid) {
    long deletedCount = userMemoryService.deleteAllMemories(currentUser(openid).getId());
    Map<String, Object> data = new LinkedHashMap<String, Object>();
    data.put("deletedCount", deletedCount);
    return ApiResponse.ok(data);
  }

  private UserEntity currentUser(String openid) {
    return currentUserService.requireUserByOpenid(openid);
  }
}
