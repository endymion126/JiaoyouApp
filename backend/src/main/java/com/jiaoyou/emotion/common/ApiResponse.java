package com.jiaoyou.emotion.common;

import java.time.Instant;

public class ApiResponse<T> {
  private boolean success;
  private T data;
  private String error;
  private Instant timestamp;

  public ApiResponse() {}

  public ApiResponse(boolean success, T data, String error, Instant timestamp) {
    this.success = success;
    this.data = data;
    this.error = error;
    this.timestamp = timestamp;
  }

  public static <T> ApiResponse<T> ok(T data) {
    return new ApiResponse<T>(true, data, null, Instant.now());
  }

  public static <T> ApiResponse<T> fail(String error) {
    return new ApiResponse<T>(false, null, error, Instant.now());
  }

  public boolean isSuccess() { return success; }
  public T getData() { return data; }
  public String getError() { return error; }
  public Instant getTimestamp() { return timestamp; }

  public void setSuccess(boolean success) { this.success = success; }
  public void setData(T data) { this.data = data; }
  public void setError(String error) { this.error = error; }
  public void setTimestamp(Instant timestamp) { this.timestamp = timestamp; }
}
