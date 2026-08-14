import { runtimeConfig } from '../config/runtime'

export const API_BASE_URL = normalizeBaseUrl(runtimeConfig.apiBaseUrl)
export const USE_MOCK_API = runtimeConfig.useMockApi

function normalizeBaseUrl(baseUrl) {
  return String(baseUrl || '').replace(/\/+$/, '')
}

function normalizePath(path) {
  const value = String(path || '')
  return value.charAt(0) === '/' ? value : '/' + value
}

function buildUrl(path) {
  return API_BASE_URL + normalizePath(path)
}

function companionReply(text) {
  if (text.indexOf('开心') >= 0 || text.indexOf('好多了') >= 0) return '听到你状态好一些，我也替你松了一口气。要不要把这一刻记录下来？'
  if (text.indexOf('累') >= 0 || text.indexOf('睡') >= 0) return '听起来你真的撑了很久。我们先不解决所有事，只把身体和心放慢一分钟。'
  if (text.indexOf('委屈') >= 0 || text.indexOf('难过') >= 0 || text.indexOf('孤独') >= 0) return '这份委屈我听见了。你不用马上变好，可以先把最刺痛的那句话说给我。'
  return '我在听。你可以先不用说得很完整，告诉我此刻最堵的那一句就好。'
}

function mockRequest(path, options = {}) {
  const normalizedPath = normalizePath(path)
  if (normalizedPath === '/api/v1/health') return Promise.resolve({ status: 'MOCK_UP', service: 'emotion-frontend-mock', baseUrl: API_BASE_URL })
  if (normalizedPath === '/api/v1/chat/sessions') return Promise.resolve({ id: Date.now(), title: '小晴陪伴', source: 'APP' })
  if (normalizedPath.indexOf('/api/v1/chat/sessions/') === 0 && normalizedPath.indexOf('/messages') > 0) {
    const text = options.data && options.data.content ? options.data.content : ''
    return Promise.resolve({ messageId: Date.now(), content: companionReply(text), avatarState: text.indexOf('开心') >= 0 ? 'happy' : 'comforting', emotionTags: ['倾诉'], riskLevel: 'normal' })
  }
  if (normalizedPath === '/api/v1/emotions/summary') return Promise.resolve({ values: [4, 6, 5, 8, 7, 4, 6], days: ['一', '二', '三', '四', '五', '六', '日'], insight: '你最容易在工作日晚上感到疲惫。' })
  if (normalizedPath === '/api/v1/emotions/checkins') return Promise.resolve({ id: Date.now(), saved: true })
  if (normalizedPath === '/api/v1/devices') return Promise.resolve([{ id: 1, name: '客厅小暖灯', status: 'MOCK_ONLINE', battery: 78, firmware: '0.1.0' }])
  if (normalizedPath.indexOf('/api/v1/chat/devices/') === 0) {
    return Promise.resolve([
      { id: 1, sessionId: 1, role: 'USER', content: '今天有点累', avatarState: 'comforting', emotionTags: '疲惫', createdAt: new Date().toISOString() },
      { id: 2, sessionId: 1, role: 'ASSISTANT', content: '我在听，先慢慢说，不用急。', avatarState: 'comforting', emotionTags: '倾听', createdAt: new Date().toISOString() }
    ])
  }
  if (normalizedPath === '/api/v1/devices/bind') return Promise.resolve({ id: Date.now(), deviceId: 'mock-esp32-device', name: options.data && options.data.name ? options.data.name : '小暖设备', status: 'BOUND', firmware: '0.1.0' })
  return Promise.reject(new Error('Mock API 未实现：' + normalizedPath))
}

function unwrapResponse(responseData, path) {
  if (responseData && responseData.success === false) {
    throw new Error(responseData.error || ('接口返回失败：' + normalizePath(path)))
  }
  if (responseData && Object.prototype.hasOwnProperty.call(responseData, 'data')) {
    return responseData.data
  }
  return responseData
}

function isPublicApi(path) {
  const normalizedPath = normalizePath(path)
  return normalizedPath === '/api/v1/health' || normalizedPath === '/api/v1/auth/wechat/login'
}

function uniLogin() {
  return new Promise((resolve, reject) => {
    uni.login({
      provider: 'weixin',
      success(result) {
        if (result && result.code) {
          resolve(result.code)
          return
        }
        reject(new Error('微信登录未返回 code'))
      },
      fail(error) {
        reject(new Error(error && error.errMsg ? error.errMsg : '微信登录失败'))
      }
    })
  })
}

async function ensureWechatOpenid() {
  const cachedOpenid = uni.getStorageSync('wxOpenid')
  if (cachedOpenid) return cachedOpenid
  const code = await uniLogin()
  const loginResult = await apiRequest('/api/v1/auth/wechat/login', {
    method: 'POST',
    data: { code },
    skipAuth: true,
    forceNetwork: true
  })
  if (!loginResult || !loginResult.openid) {
    throw new Error('获取微信 openid 失败')
  }
  uni.setStorageSync('wxOpenid', loginResult.openid)
  uni.setStorageSync('currentUserId', loginResult.userId)
  return loginResult.openid
}

export async function getWechatOpenid() {
  return ensureWechatOpenid()
}

export async function apiRequest(path, options = {}) {
  if (USE_MOCK_API && !options.forceNetwork) return mockRequest(path, options)

  const authHeader = {}
  if (!options.skipAuth && !isPublicApi(path)) {
    authHeader['X-Wx-Openid'] = await ensureWechatOpenid()
  }

  return new Promise((resolve, reject) => {
    const normalizedPath = normalizePath(path)
    const url = buildUrl(normalizedPath)
    uni.request({
      url,
      method: options.method || 'GET',
      data: options.data || {},
      timeout: options.timeout || runtimeConfig.timeout,
      header: Object.assign({ 'Content-Type': 'application/json' }, authHeader, options.header || {}),
      success(res) {
        try {
          if (res.statusCode < 200 || res.statusCode >= 300) {
            reject(new Error('HTTP ' + res.statusCode + '：' + normalizedPath))
            return
          }
          resolve(unwrapResponse(res.data, normalizedPath))
        } catch (error) {
          reject(error)
        }
      },
      fail(error) {
        reject(new Error((error && error.errMsg ? error.errMsg : 'request fail') + '：' + url))
      }
    })
  })
}

export async function uploadFileRequest(path, filePath, options = {}) {
  if (USE_MOCK_API && !options.forceNetwork) {
    return Promise.resolve({ text: '我今天有点烦，但又说不清是为什么1。', provider: 'MOCK_ASR' })
  }
  const normalizedPath = normalizePath(path)
  const url = buildUrl(normalizedPath)
  const authHeader = {}
  if (!options.skipAuth && !isPublicApi(path)) {
    authHeader['X-Wx-Openid'] = await ensureWechatOpenid()
  }
  return new Promise((resolve, reject) => {
    uni.uploadFile({
      url,
      filePath,
      name: options.name || 'file',
      formData: options.formData || {},
      timeout: options.timeout || 30000,
      header: Object.assign(authHeader, options.header || {}),
      success(res) {
        try {
          if (res.statusCode < 200 || res.statusCode >= 300) {
            reject(new Error('HTTP ' + res.statusCode + '：' + normalizedPath))
            return
          }
          const data = typeof res.data === 'string' ? JSON.parse(res.data) : res.data
          resolve(unwrapResponse(data, normalizedPath))
        } catch (error) {
          reject(error)
        }
      },
      fail(error) {
        reject(new Error((error && error.errMsg ? error.errMsg : 'upload fail') + '：' + url))
      }
    })
  })
}

export async function downloadFileRequest(path, options = {}) {
  const normalizedPath = normalizePath(path)
  const url = buildUrl(normalizedPath)
  const authHeader = {}
  if (!options.skipAuth && !isPublicApi(path)) {
    authHeader['X-Wx-Openid'] = await ensureWechatOpenid()
  }
  return new Promise((resolve, reject) => {
    uni.downloadFile({
      url,
      timeout: options.timeout || 30000,
      header: Object.assign(authHeader, options.header || {}),
      success(res) {
        if (res.statusCode < 200 || res.statusCode >= 300) {
          reject(new Error('HTTP ' + res.statusCode + '：' + normalizedPath))
          return
        }
        if (!res.tempFilePath) {
          reject(new Error('下载文件为空：' + normalizedPath))
          return
        }
        resolve(res)
      },
      fail(error) {
        reject(new Error((error && error.errMsg ? error.errMsg : 'download fail') + '：' + url))
      }
    })
  })
}

export function rawHealthCheck() {
  return new Promise((resolve, reject) => {
    const url = buildUrl('/api/v1/health')
    uni.request({
      url,
      method: 'GET',
      timeout: 3000,
      success(res) { resolve({ url, statusCode: res.statusCode, data: res.data }) },
      fail(error) { reject(new Error(url + '\n' + (error && error.errMsg ? error.errMsg : 'request fail'))) }
    })
  })
}

export function listVoiceMessages(direction) {
  const data = direction ? { direction } : {}
  return apiRequest('/api/v1/voice-messages', { data })
}

export function voiceMessageUnreadCount() {
  return apiRequest('/api/v1/voice-messages/unread-count')
}

export function uploadVoiceMessage(filePath, deviceId) {
  return uploadFileRequest('/api/v1/voice-messages', filePath, {
    formData: { deviceId }
  })
}

export function markVoiceMessageRead(id) {
  return apiRequest('/api/v1/voice-messages/' + id + '/read', { method: 'POST' })
}

export async function downloadVoiceMessageAudio(id) {
  const res = await downloadFileRequest('/api/v1/voice-messages/' + id + '/audio')
  return res.tempFilePath
}
