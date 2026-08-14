const fs = require('fs')
const path = require('path')
const root = process.cwd()
const requiredFiles = [
  'dist/build/mp-weixin/app.json',
  'dist/build/mp-weixin/common/api.js',
  'dist/build/mp-weixin/common/vendor.js',
  'dist/build/mp-weixin/config/runtime.js',
  'dist/build/mp-weixin/pages/index/index.wxml',
  'dist/build/mp-weixin/pages/chat/chat.wxml',
  'dist/build/mp-weixin/pages/chat/voice.wxml',
  'dist/build/mp-weixin/pages/emotion/checkin.wxml',
  'dist/build/mp-weixin/pages/emotion/history.wxml',
  'dist/build/mp-weixin/pages/device/list.wxml',
  'dist/build/mp-weixin/pages/profile/profile.wxml'
]
for (const file of requiredFiles) {
  if (!fs.existsSync(path.join(root, file))) throw new Error(`Missing build file: ${file}`)
}
const read = file => fs.readFileSync(path.join(root, file), 'utf8')
const appJson = JSON.parse(read('dist/build/mp-weixin/app.json'))
const api = read('dist/build/mp-weixin/common/api.js')
const chatJs = read('dist/build/mp-weixin/pages/chat/chat.js')
const chatWxml = read('dist/build/mp-weixin/pages/chat/chat.wxml')
const chatWxss = read('dist/build/mp-weixin/pages/chat/chat.wxss')
const indexWxml = read('dist/build/mp-weixin/pages/index/index.wxml')
const privacyJs = read('dist/build/mp-weixin/pages/profile/privacy.js')
const privacyWxml = read('dist/build/mp-weixin/pages/profile/privacy.wxml')
const vendor = read('dist/build/mp-weixin/common/vendor.js')
const runtime = read('dist/build/mp-weixin/config/runtime.js')
const mockEnabled = runtime.includes('useMockApi:!0') || runtime.includes('useMockApi:true')
const checks = [
  [appJson.pages.includes('pages/chat/voice'), 'voice page should be registered'],
  [appJson.pages.includes('pages/emotion/checkin'), 'emotion checkin page should be registered'],
  [appJson.pages.includes('pages/device/list'), 'device page should be registered'],
  [api.includes('接口返回失败') && api.includes('success'), 'api response should reject success=false envelopes'],
  [api.includes('downloadFileRequest') && api.includes('downloadFile') && api.includes('X-Wx-Openid'), 'authenticated audio download should be bundled'],
  [chatJs.includes('/api/v1/chat/sessions'), 'chat send path should be bundled'],
  [chatJs.includes('/api/v1/speech/tts'), 'chat tts path should be bundled'],
  [chatJs.includes('/api/v1/speech/asr'), 'chat voice asr path should be bundled'],
  [chatJs.includes('getRecorderManager') && chatJs.includes('uploadFileRequest'), 'chat hold-to-talk upload should be bundled'],
  [chatJs.includes('toggleInputMode') || (chatJs.includes('voice') && chatJs.includes('text') && chatJs.includes('⌨️')), 'chat input switch handler should be bundled'],
  [chatJs.includes('输入一句话') && chatJs.includes('按住说话'), 'chat should support text-first input and voice mode'],
  [chatJs.includes('createInnerAudioContext'), 'chat audio playback should be bundled'],
  [chatJs.includes('继续播放') && chatJs.includes('暂停'), 'chat audio controls should be bundled'],
  [chatWxml.includes('message-voice') && chatWxml.includes('voice-action'), 'chat audio controls should be rendered under each reply'],
  [chatWxml.includes('mode-switch') && chatWxml.includes('composer-shell'), 'chat input mode switcher should be rendered'],
  [chatWxss.includes('position:fixed') && chatWxss.includes('safe-area-inset-bottom'), 'chat composer should be fixed to bottom'],
  [chatWxml.includes('voice-composer') && chatWxml.includes('voice-hold'), 'chat hold-to-talk control should be rendered'],
  [privacyJs.includes('/api/v1/user/memories'), 'privacy memory api should be bundled'],
  [privacyWxml.includes('小晴记住了什么') && privacyWxml.includes('长期记忆'), 'privacy memory management should be rendered'],
  [!chatJs.includes('console.log(111)'), 'debug console log should not be bundled'],
  [!chatWxml.includes('真实API检测') && !chatWxml.includes('Mock检测'), 'api check debug buttons should not be bundled'],
  [chatWxml.includes('发送'), 'send button should exist'],
  [indexWxml.includes('情绪天气'), 'home design content should exist'],
  [!vendor.includes('if(h(wx.preloadAssets))'), 'wx.preloadAssets should be disabled']
]
if (mockEnabled) {
  checks.push([api.includes('MOCK_UP'), 'mock health response should be bundled'])
  checks.push([api.includes('/api/v1/devices'), 'device api mock should be bundled'])
  checks.push([api.includes('Mock API') || api.includes('Mock API 未实现'), 'unknown mock api should not silently return empty object'])
} else {
  checks.push([api.includes('request'), 'real api request should be bundled'])
}
const failed = checks.filter(([ok]) => !ok).map(([, message]) => message)
if (failed.length) throw new Error('Build verification failed:\n- ' + failed.join('\n- '))
console.log('Designed uni-app mini program build verification passed')
