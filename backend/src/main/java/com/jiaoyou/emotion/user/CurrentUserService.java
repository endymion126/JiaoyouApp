package com.jiaoyou.emotion.user;

import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class CurrentUserService {
  private static final String WECHAT_PROVIDER = "WECHAT_MP";

  private final UserRepository userRepository;
  private final AuthIdentityRepository authIdentityRepository;

  public CurrentUserService(UserRepository userRepository, AuthIdentityRepository authIdentityRepository) {
    this.userRepository = userRepository;
    this.authIdentityRepository = authIdentityRepository;
  }

  @Transactional
  public UserEntity requireUserByOpenid(String openid) {
    if (!StringUtils.hasText(openid)) {
      throw new IllegalArgumentException("缺少微信 openid，请先登录");
    }
    return authIdentityRepository.findByProviderAndProviderUserId(WECHAT_PROVIDER, openid)
        .flatMap(identity -> userRepository.findById(identity.getUserId()))
        .orElseGet(() -> createWechatUser(openid));
  }

  private UserEntity createWechatUser(String openid) {
    Instant now = Instant.now();
    UserEntity user = new UserEntity();
    user.setNickname("微信用户");
    user.setStatus("ACTIVE");
    user.setSource("WECHAT_MP");
    user.setCreatedAt(now);
    user.setUpdatedAt(now);
    UserEntity savedUser = userRepository.saveAndFlush(user);

    AuthIdentityEntity identity = new AuthIdentityEntity();
    identity.setUserId(savedUser.getId());
    identity.setProvider(WECHAT_PROVIDER);
    identity.setProviderUserId(openid);
    identity.setCreatedAt(now);
    authIdentityRepository.saveAndFlush(identity);
    return savedUser;
  }
}
