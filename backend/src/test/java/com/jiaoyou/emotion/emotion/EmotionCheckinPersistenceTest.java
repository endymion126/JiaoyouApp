package com.jiaoyou.emotion.emotion;

import com.jiaoyou.emotion.common.ApiResponse;
import com.jiaoyou.emotion.emotion.EmotionController.EmotionCheckinRequest;
import com.jiaoyou.emotion.user.AuthIdentityRepository;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class EmotionCheckinPersistenceTest {
  @Autowired
  private EmotionController emotionController;

  @Autowired
  private EmotionCheckinRepository checkinRepository;

  @Autowired
  private AuthIdentityRepository authIdentityRepository;

  @Test
  void checkinPersistsUserIdAndSessionId() {
    EmotionCheckinRequest request = new EmotionCheckinRequest();
    request.setSessionId(2L);
    request.setEmotion("委屈");
    request.setIntensity(7);
    request.setScene("今日记录");
    request.setNote("给今天一个名字");
    request.setSource("MANUAL");

    String openid = "emotion-test-openid";

    ApiResponse<Map<String, Object>> response = emotionController.checkin(openid, request);

    Long id = (Long) response.getData().get("id");
    EmotionCheckinEntity saved = checkinRepository.findById(id).get();
    Long openidUserId = authIdentityRepository.findByProviderAndProviderUserId("WECHAT_MP", openid).get().getUserId();
    assertThat(saved.getUserId()).isEqualTo(openidUserId);
    assertThat(saved.getSessionId()).isEqualTo(2L);
    assertThat(saved.getEmotion()).isEqualTo("委屈");
    assertThat(saved.getIntensity()).isEqualTo(7);
    assertThat(saved.getScene()).isEqualTo("今日记录");
    assertThat(saved.getNote()).isEqualTo("给今天一个名字");
    assertThat(saved.getSource()).isEqualTo("MANUAL");
    assertThat(response.getData().get("note")).isEqualTo("给今天一个名字");
  }

  @Test
  void summaryCalculatesCurrentWeekTrendByOpenidUser() {
    String openid = "trend-test-openid";
    EmotionCheckinRequest first = new EmotionCheckinRequest();
    first.setSessionId(2L);
    first.setEmotion("平静");
    first.setIntensity(4);
    first.setScene("今日记录");
    first.setNote("上午还可以");
    first.setSource("MANUAL");
    emotionController.checkin(openid, first);

    EmotionCheckinRequest second = new EmotionCheckinRequest();
    second.setSessionId(2L);
    second.setEmotion("焦虑");
    second.setIntensity(8);
    second.setScene("今日记录");
    second.setNote("下午有点紧");
    second.setSource("MANUAL");
    emotionController.checkin(openid, second);

    ApiResponse<Map<String, Object>> response = emotionController.summary(openid, "this_week");

    assertThat(response.getData().get("checkinCount")).isEqualTo(2);
    assertThat(response.getData().get("values").toString()).contains("6");
    assertThat(response.getData().get("insight").toString()).contains("平均强度6/10");
  }
}
