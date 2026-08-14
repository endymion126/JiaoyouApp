package com.jiaoyou.emotion.safety;

import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class SafetyService {
  private static final List<String> HIGH_RISK_TERMS = Arrays.asList("自杀", "不想活", "伤害自己", "伤害别人", "轻生");

  public boolean isHighRisk(String text) {
    if (text == null) {
      return false;
    }
    for (String term : HIGH_RISK_TERMS) {
      if (text.contains(term)) {
        return true;
      }
    }
    return false;
  }

  public String boundaryReply() {
    return "我很重视你刚才说的内容。此刻请先让自己处在安全的地方，并尽快联系身边可信任的人、紧急联系人或当地紧急服务。我会陪你把下一步说清楚，但安全要放在第一位。";
  }
}
