INSERT INTO users (id, nickname, avatar_url, status, source, created_at, updated_at) VALUES
  (1, '测试用户小林', '/static/avatar/demo-user-1.png', 'ACTIVE', 'WECHAT', '2026-06-20 09:10:00', '2026-06-24 09:20:00'),
  (2, '白领用户阿夏', '/static/avatar/demo-user-2.png', 'ACTIVE', 'GUEST', '2026-06-21 12:30:00', '2026-06-24 10:01:00'),
  (3, '王阿姨', '/static/avatar/demo-elder-1.png', 'ACTIVE', 'DEVICE', '2026-06-22 08:00:00', '2026-06-24 08:40:00'),
  (4, '运营测试账号', '/static/avatar/demo-admin-test.png', 'DISABLED', 'GUEST', '2026-06-19 15:00:00', '2026-06-22 15:00:00');

INSERT INTO user_profiles (id, user_id, age_group, tone_preference, avatar_role, memory_enabled, created_at, updated_at) VALUES
  (1, 1, '25-34', 'WARM', 'XIAOQING', TRUE, '2026-06-20 09:10:00', '2026-06-24 09:20:00'),
  (2, 2, '25-34', 'RATIONAL', 'XIAOQING', TRUE, '2026-06-21 12:30:00', '2026-06-24 10:01:00'),
  (3, 3, '60+', 'SLOW_WARM', 'XIAONUAN', TRUE, '2026-06-22 08:00:00', '2026-06-24 08:40:00'),
  (4, 4, '18-24', 'LIGHT', 'XIAOQING', FALSE, '2026-06-19 15:00:00', '2026-06-22 15:00:00');

INSERT INTO auth_identities (id, user_id, provider, provider_user_id, created_at) VALUES
  (1, 1, 'WECHAT', 'demo_openid_xiaolin', '2026-06-20 09:10:00'),
  (2, 2, 'GUEST', 'guest_axia_001', '2026-06-21 12:30:00'),
  (3, 3, 'DEVICE', 'device_user_wangayi', '2026-06-22 08:00:00'),
  (4, 4, 'GUEST', 'guest_disabled_001', '2026-06-19 15:00:00');

INSERT INTO chat_sessions (id, user_id, title, source, status, created_at, updated_at) VALUES
  (1, 1, '睡前清空', 'APP', 'ACTIVE', '2026-06-23 22:10:00', '2026-06-23 22:18:00'),
  (2, 2, '职场委屈复盘', 'APP', 'ACTIVE', '2026-06-24 09:30:00', '2026-06-24 09:38:00'),
  (3, 3, '早晨陪聊', 'DEVICE', 'ACTIVE', '2026-06-24 08:12:00', '2026-06-24 08:20:00');

INSERT INTO chat_messages (id, session_id, user_id, role, content, avatar_state, emotion_tags, created_at) VALUES
  (1, 1, 1, 'user', '晚上脑子停不下来，总是想今天没做好的事。', NULL, '焦虑,疲惫', '2026-06-23 22:10:30'),
  (2, 1, 1, 'assistant', '我在。我们先把担心拆成现在能做、明天再做、暂时放下三类。', 'comforting', '焦虑,睡前反刍', '2026-06-23 22:10:36'),
  (3, 2, 2, 'user', '今天领导说我考虑问题太简单，我觉得很委屈。', NULL, '委屈,工作', '2026-06-24 09:30:10'),
  (4, 2, 2, 'assistant', '这听起来不只是被评价，更像是你的努力没有被看见。我们先把事实和感受分开。', 'comforting', '委屈,疲惫', '2026-06-24 09:30:17'),
  (5, 3, 3, 'user', '今天有点想孩子，也不知道他们忙不忙。', NULL, '想念,孤独', '2026-06-24 08:12:00'),
  (6, 3, 3, 'assistant', '王阿姨，我在呢。要不要我帮您给孩子留一句话？', 'comforting', '陪伴,想念', '2026-06-24 08:12:08');

INSERT INTO emotion_checkins (id, user_id, session_id, emotion, intensity, scene, note, source, created_at) VALUES
  (1, 1, 1, '焦虑', 7, '睡前', '担心工作没收尾', 'CHAT', '2026-06-23 22:12:00'),
  (2, 1, NULL, '平静', 4, '独处', '做完呼吸后好一点', 'MANUAL', '2026-06-24 08:30:00'),
  (3, 2, 2, '委屈', 8, '工作', '被领导评价后很难受', 'CHAT', '2026-06-24 09:31:00'),
  (4, 2, NULL, '疲惫', 6, '工作', '午休前记录', 'MANUAL', '2026-06-24 12:20:00'),
  (5, 3, 3, '孤独', 5, '早晨', '想和孩子说话', 'DEVICE', '2026-06-24 08:13:00');

INSERT INTO llm_call_logs (id, user_id, session_id, provider, model, input_tokens, output_tokens, latency_ms, success, error_message, created_at) VALUES
  (1, 1, 1, 'ZHIPU', 'glm-4-flash', 180, 96, 1260, TRUE, NULL, '2026-06-23 22:10:36'),
  (2, 2, 2, 'ZHIPU', 'glm-4-flash', 210, 112, 1390, TRUE, NULL, '2026-06-24 09:30:17'),
  (3, 3, 3, 'ZHIPU', 'glm-4-flash', 130, 80, 1180, TRUE, NULL, '2026-06-24 08:12:08'),
  (4, 2, 2, 'ZHIPU', 'glm-4-flash', 160, 0, 30000, FALSE, 'timeout', '2026-06-24 09:33:00');

INSERT INTO speech_tasks (id, user_id, device_id, task_type, provider, audio_path, text_content, duration_ms, latency_ms, status, error_message, created_at) VALUES
  (1, 1, NULL, 'ASR', 'WHISPER', '/tmp/asr-user1-001.wav', '晚上脑子停不下来', 4200, 980, 'SUCCESS', NULL, '2026-06-23 22:10:26'),
  (2, 1, NULL, 'TTS', 'EDGE_TTS', '/tmp/tts-user1-001.mp3', '我在，我们先把担心拆开。', 2600, 620, 'SUCCESS', NULL, '2026-06-23 22:10:38'),
  (3, 3, 1, 'ASR', 'WHISPER', '/tmp/asr-device1-001.wav', '今天有点想孩子', 3600, 1100, 'SUCCESS', NULL, '2026-06-24 08:12:03'),
  (4, 3, 1, 'TTS', 'EDGE_TTS', '/tmp/tts-device1-001.mp3', '王阿姨，我在呢。', 1800, 540, 'SUCCESS', NULL, '2026-06-24 08:12:09');

INSERT INTO user_memories (id, user_id, memory_key, memory_value, created_at, updated_at) VALUES
  (1, 1, 'preferred_support', '用户喜欢先被安慰，再做结构化复盘。', '2026-06-23 22:18:00', '2026-06-23 22:18:00'),
  (2, 2, 'work_trigger', '工作反馈和领导评价是高频触发因素。', '2026-06-24 09:38:00', '2026-06-24 09:38:00'),
  (3, 3, 'family_connection', '老人经常想念孩子，适合引导语音留言。', '2026-06-24 08:20:00', '2026-06-24 08:20:00');

INSERT INTO devices (id, device_id, name, device_type, device_token_hash, status, firmware_version, created_at, updated_at) VALUES
  (1, 'esp32-xiaonuan-001', '客厅小暖灯', 'ESP32_S3', 'demo-token-hash-001', 'BOUND', '0.1.0', '2026-06-22 08:00:00', '2026-06-24 08:40:00'),
  (2, 'esp32-xiaonuan-002', '卧室小暖灯', 'ESP32_S3', 'demo-token-hash-002', 'UNBOUND', '0.1.0', '2026-06-23 11:00:00', '2026-06-23 11:00:00');

INSERT INTO device_bindings (id, user_id, device_pk, status, bound_at) VALUES
  (1, 3, 1, 'ACTIVE', '2026-06-22 08:05:00');

INSERT INTO device_events (id, device_pk, event_type, payload, created_at) VALUES
  (1, 1, 'ONLINE', '{"battery":82,"wifiRssi":-58}', '2026-06-24 08:00:00'),
  (2, 1, 'VOICE_CHAT', '{"durationMs":3600,"avatarState":"comforting"}', '2026-06-24 08:12:10'),
  (3, 1, 'HEARTBEAT', '{"battery":78,"wifiRssi":-62}', '2026-06-24 08:40:00');

INSERT INTO safety_events (id, user_id, event_type, risk_level, action_taken, created_at) VALUES
  (1, 4, 'KEYWORD_BOUNDARY', 'MEDIUM', 'SHOW_BOUNDARY_REPLY', '2026-06-22 16:10:00');

INSERT INTO avatar_assets (id, role_key, state_key, asset_url, created_at) VALUES
  (1, 'XIAOQING', 'idle', '/static/avatar/xiaoqing/idle.gif', '2026-06-20 09:00:00'),
  (2, 'XIAOQING', 'thinking', '/static/avatar/xiaoqing/thinking.gif', '2026-06-20 09:00:00'),
  (3, 'XIAOQING', 'comforting', '/static/avatar/xiaoqing/comforting.gif', '2026-06-20 09:00:00'),
  (4, 'XIAOQING', 'happy', '/static/avatar/xiaoqing/happy.gif', '2026-06-20 09:00:00'),
  (5, 'XIAONUAN', 'idle', '/static/avatar/xiaonuan/idle.gif', '2026-06-20 09:00:00'),
  (6, 'XIAONUAN', 'comforting', '/static/avatar/xiaonuan/comforting.gif', '2026-06-20 09:00:00');

INSERT INTO app_configs (id, config_key, config_value, updated_at) VALUES
  (1, 'prompt.system.xiaoqing', '你是小晴，一个温暖、有边界的情绪陪伴伙伴。', '2026-06-20 09:00:00'),
  (2, 'prompt.system.xiaonuan', '你是小暖，说话慢一点、亲切一点，适合陪老人聊天。', '2026-06-20 09:00:00'),
  (3, 'quota.free.text_chat_daily', '10', '2026-06-20 09:00:00'),
  (4, 'quota.free.voice_seconds_daily', '180', '2026-06-20 09:00:00');

INSERT INTO admin_users (id, username, password_hash, role, status, created_at) VALUES
  (1, 'admin', '$2a$12$3R9Pz4aH2ZyLzJ4z0ci6Bu4Z7o4jZs9WxtFsp2cRz3G6tX6kQYx9e', 'SUPER_ADMIN', 'ACTIVE', '2026-06-20 09:00:00'),
  (2, 'operator', '$2a$12$3R9Pz4aH2ZyLzJ4z0ci6Bu4Z7o4jZs9WxtFsp2cRz3G6tX6kQYx9e', 'OPERATOR', 'ACTIVE', '2026-06-20 09:00:00');

INSERT INTO admin_audit_logs (id, admin_id, action, target_type, target_id, ip_address, created_at) VALUES
  (1, 1, 'CREATE_PLAN', 'BILLING_PLAN', 'FREE', '127.0.0.1', '2026-06-20 09:10:00'),
  (2, 1, 'GRANT_ENTITLEMENT', 'USER', '1', '127.0.0.1', '2026-06-20 09:12:00');

INSERT INTO usage_records (id, user_id, usage_type, quantity, unit, source_id, created_at) VALUES
  (1, 1, 'TEXT_CHAT', 8, 'COUNT', 'session:1', '2026-06-23 22:18:00'),
  (2, 1, 'VOICE_INPUT', 42, 'SECONDS', 'speech:1', '2026-06-23 22:18:00'),
  (3, 2, 'TEXT_CHAT', 12, 'COUNT', 'session:2', '2026-06-24 09:38:00'),
  (4, 3, 'DEVICE_CHAT', 18, 'MINUTES', 'device:1', '2026-06-24 08:40:00'),
  (5, 3, 'TTS_OUTPUT', 160, 'CHARS', 'speech:4', '2026-06-24 08:40:00');

INSERT INTO usage_daily_summaries (id, user_id, summary_date, text_chat_count, voice_seconds, tts_chars, device_minutes, created_at) VALUES
  (1, 1, '2026-06-23', 8, 42, 120, 0, '2026-06-23 23:59:00'),
  (2, 2, '2026-06-24', 12, 0, 0, 0, '2026-06-24 10:00:00'),
  (3, 3, '2026-06-24', 6, 36, 160, 18, '2026-06-24 10:00:00');

INSERT INTO billing_plans (id, plan_code, name, price_cents, billing_cycle, text_chat_quota, voice_seconds_quota, device_quota, status, created_at) VALUES
  (1, 'FREE', '免费版', 0, 'MONTHLY', 300, 1800, 1, 'ACTIVE', '2026-06-20 09:00:00'),
  (2, 'PLUS_MONTHLY', '小晴会员月卡', 2900, 'MONTHLY', 3000, 18000, 2, 'ACTIVE', '2026-06-20 09:00:00'),
  (3, 'FAMILY_MONTHLY', '小暖家庭版月卡', 5900, 'MONTHLY', 5000, 36000, 5, 'ACTIVE', '2026-06-20 09:00:00');

INSERT INTO user_entitlements (id, user_id, plan_code, text_chat_remaining, voice_seconds_remaining, valid_until, created_at) VALUES
  (1, 1, 'FREE', 220, 1500, '2026-07-20 00:00:00', '2026-06-20 09:12:00'),
  (2, 2, 'PLUS_MONTHLY', 2888, 18000, '2026-07-21 00:00:00', '2026-06-21 12:35:00'),
  (3, 3, 'FAMILY_MONTHLY', 4994, 35964, '2026-07-22 00:00:00', '2026-06-22 08:10:00');

INSERT INTO quota_transactions (id, user_id, quota_type, delta_value, reason, created_at) VALUES
  (1, 1, 'TEXT_CHAT', 300, 'FREE_PLAN_GRANT', '2026-06-20 09:12:00'),
  (2, 1, 'TEXT_CHAT', -8, 'SESSION_USAGE', '2026-06-23 22:18:00'),
  (3, 2, 'TEXT_CHAT', 3000, 'PLUS_PLAN_GRANT', '2026-06-21 12:35:00'),
  (4, 3, 'VOICE_SECONDS', 36000, 'FAMILY_PLAN_GRANT', '2026-06-22 08:10:00');

INSERT INTO orders (id, user_id, plan_code, amount_cents, status, external_order_id, created_at) VALUES
  (1, 2, 'PLUS_MONTHLY', 2900, 'PAID', 'demo_order_plus_001', '2026-06-21 12:35:00'),
  (2, 3, 'FAMILY_MONTHLY', 5900, 'PAID', 'demo_order_family_001', '2026-06-22 08:10:00'),
  (3, 1, 'PLUS_MONTHLY', 2900, 'CREATED', 'demo_order_pending_001', '2026-06-24 10:30:00');

INSERT INTO practice_records (id, user_id, practice_key, status, created_at, completed_at) VALUES
  (1, 1, 'breathing_3min', 'COMPLETED', '2026-06-23 22:15:00', '2026-06-23 22:18:00'),
  (2, 2, 'work_event_review', 'COMPLETED', '2026-06-24 09:35:00', '2026-06-24 09:42:00'),
  (3, 3, 'morning_greeting', 'COMPLETED', '2026-06-24 08:18:00', '2026-06-24 08:20:00');
