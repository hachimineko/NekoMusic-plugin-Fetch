const API_BASE = '/api/plugin/fetch'
const token = localStorage.getItem('userToken') || ''
let neteaseAccount = null
let qqAccount = null
let appleAccount = null
let appleNativeAvailable = true
let appleLoginId = ''

const $ = (id) => document.getElementById(id)
const message = $('message')

const PAGE_META = {
  overview: ['概览', '查看下载服务和账号状态。'],
  netease: ['网易云', '搜索、浏览网易云音乐内容，并查看歌曲详情。'],
  accounts: ['账号与下载', '集中管理账号权益、音质、超时和并发参数。'],
  filter: ['内容过滤', '只作用于第三方来源，在下载前拦截命中词条。'],
  about: ['运行说明', '插件只接管第三方来源下载，不保存站内曲库副本。']
}

function activatePage(page) {
  if (!PAGE_META[page]) return
  document.querySelectorAll('.nav-item').forEach((item) => {
    item.classList.toggle('is-active', item.dataset.page === page)
  })
  document.querySelectorAll('.page-panel').forEach((panel) => {
    panel.classList.toggle('is-active', panel.dataset.panel === page)
  })
  $('page-title').textContent = PAGE_META[page][0]
  $('page-desc').textContent = PAGE_META[page][1]
}

document.querySelectorAll('.nav-item').forEach((item) => {
  item.addEventListener('click', () => activatePage(item.dataset.page))
})

document.querySelectorAll('[data-goto]').forEach((item) => {
  item.addEventListener('click', () => activatePage(item.dataset.goto))
})

function setMessage(text, error = false) {
  message.textContent = text
  message.hidden = !text
  message.classList.toggle('message--error', error)
}

async function request(path, options = {}) {
  const response = await fetch(API_BASE + path, {
    ...options,
    headers: {
      'Content-Type': 'application/json',
      Authorization: `Bearer ${token}`,
      ...(options.headers || {})
    }
  })
  const data = await response.json().catch(() => ({}))
  if (!response.ok || !data.success) {
    throw new Error(data.message || `请求失败 (${response.status})`)
  }
  return data.data
}

function applySettings(data) {
  const values = data.values || {}
  $('apple-enabled').checked = values['apple_music_search_fill.enabled'] === 'true'
  $('apple-storefront').value = values['apple_music_search_fill.storefront'] || 'auto'
  $('netease-enabled').checked = values['netease_search_fill.enabled'] === 'true'
  const neteaseQuality = values['netease_search_fill.quality'] || 'hires'
  $('netease-quality').value = ['hires', 'lossless', 'exhigh', 'standard'].includes(neteaseQuality)
    ? neteaseQuality
    : 'hires'
  $('netease-timeout').value = values['netease_search_fill.http_timeout_seconds'] || '45'
  $('netease-parallel').value = values['netease_search_fill.max_parallel_fills'] || '10'
  $('qq-enabled').checked = values['qq_search_fill.enabled'] === 'true'
  $('content-blacklist').value = values['content_filter.blacklist'] || ''
  updateOverview()
}

function updateOverview() {
  const apple = $('apple-enabled').checked
  const netease = $('netease-enabled').checked
  const qq = $('qq-enabled').checked
  $('overview-apple').textContent = apple ? '已启用' : '已停用'
  $('overview-netease').textContent = netease ? '已启用' : '已停用'
  $('overview-qq').textContent = qq ? '已启用' : '已停用'
  $('sidebar-state').style.background = apple || netease || qq ? '#53d59a' : '#8a6b3d'
  $('sidebar-state-text').textContent = apple || netease || qq ? '下载服务运行中' : '下载源未启用'
  updateFilterCount()
}

function updateFilterCount() {
  const count = $('content-blacklist').value
    .split(/\r?\n/)
    .map((value) => value.trim())
    .filter(Boolean)
    .length
  $('overview-filter-count').textContent = String(count)
  $('filter-count').textContent = String(count)
}

function formatCount(value) {
  const number = Number(value || 0)
  return number.toLocaleString('zh-CN')
}

function formatAccountDate(value) {
  const timestamp = Number(value || 0)
  if (!timestamp) return ''
  return new Date(timestamp).toLocaleDateString('zh-CN')
}

function applyNeteaseAccountDetails(data) {
  const loggedIn = !!data?.loggedIn
  const dataBox = $('netease-account-data')
  const vip = $('netease-vip')
  const level = $('netease-level')
  const stats = $('netease-stats')
  const signature = $('netease-signature')
  const hasVip = loggedIn && !!data?.vip
  vip.hidden = !hasVip
  if (hasVip) {
    vip.textContent = data.svip ? 'SVIP' : 'VIP'
  }
  const accountLevel = Number(data?.level || 0)
  level.hidden = !loggedIn || accountLevel <= 0
  level.textContent = `Lv.${accountLevel}`

  const summary = []
  if (loggedIn && data?.listenSongs !== undefined) summary.push(`听歌 ${formatCount(data.listenSongs)}`)
  if (loggedIn && data?.follows !== undefined) summary.push(`关注 ${formatCount(data.follows)}`)
  if (loggedIn && data?.followeds !== undefined) summary.push(`粉丝 ${formatCount(data.followeds)}`)
  if (loggedIn && data?.playlistCount !== undefined) summary.push(`歌单 ${formatCount(data.playlistCount)}`)
  const vipExpiry = formatAccountDate(data?.vipExpireTime)
  if (hasVip && vipExpiry) summary.push(`权益到期 ${vipExpiry}`)
  stats.textContent = summary.join(' · ')
  stats.hidden = summary.length === 0

  const profileSignature = loggedIn ? String(data?.signature || '').trim() : ''
  signature.textContent = profileSignature
  signature.hidden = !profileSignature
  dataBox.hidden = !loggedIn
      || (!hasVip && accountLevel <= 0 && summary.length === 0 && !profileSignature)
}

function storefrontLabel(code) {
  const value = String(code || '').trim().toUpperCase()
  if (!value) return ''
  const labels = {
    CN: '中国大陆',
    US: '美国',
    JP: '日本',
    HK: '香港',
    TW: '台湾',
    SG: '新加坡',
    GB: '英国',
    CA: '加拿大',
    AU: '澳大利亚',
    KR: '韩国',
    DE: '德国',
    FR: '法国'
  }
  return labels[value] || value
}

function applyAppleAccountDetails(data) {
  const loggedIn = !!data?.loggedIn
  const dataBox = $('apple-account-data')
  const subscription = $('apple-subscription')
  const storefront = $('apple-storefront')
  const handle = $('apple-handle')
  const stats = $('apple-stats')

  const active = data?.subscriptionActive
  const hasSubscription = loggedIn && (typeof active === 'boolean' || !!data?.subscriptionState)
  subscription.hidden = !hasSubscription
  if (hasSubscription) {
    subscription.textContent = active === true
      ? '订阅有效'
      : active === false
        ? '未订阅'
        : (String(data?.subscriptionState || '订阅状态未知'))
    subscription.classList.toggle('account-chip--vip', active === true)
  } else {
    subscription.classList.remove('account-chip--vip')
  }

  const storeLabel = loggedIn ? storefrontLabel(data?.storefront) : ''
  storefront.hidden = !storeLabel
  storefront.textContent = storeLabel

  const handleValue = loggedIn ? String(data?.handle || '').trim() : ''
  handle.hidden = !handleValue
  if (handleValue) {
    handle.textContent = handleValue.startsWith('@') ? handleValue : `@${handleValue}`
  }

  const summary = []
  if (loggedIn && data?.accountId) summary.push(`账号 ${data.accountId}`)
  if (loggedIn && data?.subscriptionExpiresAt) {
    summary.push(`订阅到期 ${formatAccountDate(data.subscriptionExpiresAt)}`)
  }
  if (loggedIn && data?.subscriptionFamily) summary.push('家庭订阅')
  const subscriptionReason = loggedIn && data?.subscriptionActive !== true
    ? String(data?.subscriptionReason || '').trim()
    : ''
  if (subscriptionReason) summary.push(subscriptionReason)
  stats.textContent = summary.join(' · ')
  stats.hidden = summary.length === 0
  dataBox.hidden = !loggedIn
    || (!hasSubscription && !storeLabel && !handleValue && summary.length === 0)
}

function applyQqAccountDetails(data) {
  const loggedIn = !!data?.loggedIn
  const dataBox = $('qq-account-data')
  const vip = $('qq-vip')
  const vipLevel = $('qq-vip-level')
  const level = $('qq-level')
  const stats = $('qq-stats')
  const signature = $('qq-signature')

  const hasVip = loggedIn && !!data?.vip
  vip.hidden = !hasVip
  if (hasVip) vip.textContent = data.svip ? 'SVIP' : 'VIP'

  const accountVipLevel = Number(data?.vipLevel || 0)
  vipLevel.hidden = !loggedIn || accountVipLevel <= 0
  vipLevel.textContent = `会员 Lv.${accountVipLevel}`

  const musicLevel = Number(data?.level || 0)
  level.hidden = !loggedIn || musicLevel <= 0
  level.textContent = `音乐 Lv.${musicLevel}`

  const summary = []
  if (loggedIn && data?.listenSongs !== undefined) summary.push(`听歌 ${formatCount(data.listenSongs)}`)
  if (loggedIn && data?.follows !== undefined) summary.push(`关注 ${formatCount(data.follows)}`)
  if (loggedIn && data?.followeds !== undefined) summary.push(`粉丝 ${formatCount(data.followeds)}`)
  if (loggedIn && data?.playlistCount !== undefined) summary.push(`歌单 ${formatCount(data.playlistCount)}`)
  const vipExpiry = loggedIn && hasVip
    ? (String(data?.vipExpireText || '').trim() || formatAccountDate(data?.vipExpireTime))
    : ''
  if (vipExpiry) summary.push(`权益到期 ${vipExpiry}`)
  stats.textContent = summary.join(' · ')
  stats.hidden = summary.length === 0

  const profileSignature = loggedIn ? String(data?.signature || '').trim() : ''
  signature.textContent = profileSignature
  signature.hidden = !profileSignature
  dataBox.hidden = !loggedIn
    || (!hasVip && accountVipLevel <= 0 && musicLevel <= 0 && summary.length === 0 && !profileSignature)
}

function applyAccount(prefix, data) {
  if (prefix === 'netease') {
    neteaseAccount = data || null
    applyNeteaseAccountDetails(neteaseAccount)
  } else if (prefix === 'apple') {
    appleAccount = data || null
    applyAppleAccountDetails(appleAccount)
  } else if (prefix === 'qq') {
    qqAccount = data || null
    applyQqAccountDetails(qqAccount)
  }
  const configured = !!data?.configured
  const loggedIn = !!data?.loggedIn
  const name = data?.nickname || (loggedIn ? '已登录' : '未登录')
  $(`${prefix}-name`).textContent = name
  $(`${prefix}-hint`).textContent = configured
    ? (loggedIn ? '登录凭据有效' : '已配置凭据，当前未确认在线')
    : '未配置登录凭据'
  $(`${prefix}-logout`).hidden = !configured
  const avatar = $(`${prefix}-avatar`)
  if (data?.avatarUrl) {
    avatar.innerHTML = ''
    const img = document.createElement('img')
    img.src = data.avatarUrl
    img.alt = ''
    img.referrerPolicy = 'no-referrer'
    avatar.appendChild(img)
  } else if (!loggedIn) {
    avatar.textContent = prefix === 'apple' ? 'A' : prefix === 'netease' ? '云' : 'Q'
  }
}

async function loadSettings() {
  try {
    const [settings, apple, netease, qq] = await Promise.all([
      request('/settings'),
      request('/apple/status'),
      request('/netease/status'),
      request('/qq/status')
    ])
    applySettings(settings)
    applyAccount('apple', apple)
    appleNativeAvailable = apple?.nativeAvailable !== false
    if (!appleNativeAvailable && !apple?.loggedIn) {
      $('apple-hint').textContent = '当前平台仅支持手动令牌'
    }
    applyAccount('netease', netease)
    applyAccount('qq', qq)
    $('save-state').textContent = '已同步'
  } catch (error) {
    setMessage(error.message, true)
  }
}

async function saveSettings() {
  try {
    const data = await request('/settings', {
      method: 'PUT',
      body: JSON.stringify({
        values: {
          'apple_music_search_fill.enabled': String($('apple-enabled').checked),
          'apple_music_search_fill.storefront': $('apple-storefront').value,
          'netease_search_fill.enabled': String($('netease-enabled').checked),
          'netease_search_fill.quality': $('netease-quality').value,
          'netease_search_fill.http_timeout_seconds': $('netease-timeout').value,
          'netease_search_fill.max_parallel_fills': $('netease-parallel').value,
          'qq_search_fill.enabled': String($('qq-enabled').checked),
          'content_filter.blacklist': $('content-blacklist').value
        }
      })
    })
    applySettings(data)
    $('save-state').textContent = '已保存'
    setMessage('设置已保存')
  } catch (error) {
    setMessage(error.message, true)
  }
}

let neteasePoll = null
let qqPoll = null

async function startNeteaseLogin() {
  clearInterval(neteasePoll)
  $('netease-qr-panel').hidden = false
  $('netease-qr-hint').textContent = '正在申请二维码…'
  try {
    const data = await request('/netease/qr/key', { method: 'POST' })
    const qrUrl = data.qrUrl
    $('netease-qr').src = `https://api.qrserver.com/v1/create-qr-code/?size=240x240&data=${encodeURIComponent(qrUrl)}`
    $('netease-qr-hint').textContent = '请使用网易云音乐 App 扫码并确认'
    const key = data.key
    neteasePoll = setInterval(async () => {
      try {
        const check = await request(`/netease/qr/check?key=${encodeURIComponent(key)}`)
        if (check.status === 'scanned') $('netease-qr-hint').textContent = '已扫码，请在手机上确认'
        if (check.status === 'expired') {
          clearInterval(neteasePoll)
          $('netease-qr-hint').textContent = '二维码已过期，请重新申请'
        }
        if (check.status === 'confirmed') {
          clearInterval(neteasePoll)
          $('netease-qr-panel').hidden = true
          applyAccount('netease', check)
          setMessage('网易云登录成功')
        }
      } catch (error) {
        clearInterval(neteasePoll)
        $('netease-qr-hint').textContent = error.message
      }
    }, 2000)
  } catch (error) {
    $('netease-qr-hint').textContent = error.message
  }
}

async function startQqLogin() {
  clearInterval(qqPoll)
  $('qq-qr-panel').hidden = false
  $('qq-qr-hint').textContent = '正在申请二维码…'
  try {
    const data = await request('/qq/qr/key', { method: 'POST' })
    $('qq-qr').src = data.qrImage
    $('qq-qr-hint').textContent = '请使用手机 QQ「扫一扫」并确认'
    const key = data.key
    qqPoll = setInterval(async () => {
      try {
        const check = await request(`/qq/qr/check?key=${encodeURIComponent(key)}`)
        if (check.status === 'scanned') $('qq-qr-hint').textContent = '已扫码，请在手机上确认'
        if (check.status === 'expired') {
          clearInterval(qqPoll)
          $('qq-qr-hint').textContent = '二维码已过期，请重新申请'
        }
        if (check.status === 'confirmed') {
          clearInterval(qqPoll)
          $('qq-qr-panel').hidden = true
          applyAccount('qq', check)
          setMessage('QQ 音乐登录成功')
        }
      } catch (error) {
        clearInterval(qqPoll)
        $('qq-qr-hint').textContent = error.message
      }
    }, 2000)
  } catch (error) {
    $('qq-qr-hint').textContent = error.message
  }
}

async function logout(prefix, path) {
  const label = prefix === 'netease' ? '网易云' : prefix === 'apple' ? ' Apple Music' : ' QQ 音乐'
  if (!confirm(`确定退出${label}登录吗？`)) return
  try {
    await request(path, { method: 'POST' })
    applyAccount(prefix, { configured: false, loggedIn: false })
    setMessage('已退出登录')
  } catch (error) {
    setMessage(error.message, true)
  }
}

function openAppleLogin() {
  setMessage('')
  $('apple-credential-panel').hidden = true
  if (!appleNativeAvailable) {
    openAppleTokenPanel()
    setMessage('当前平台不支持 Apple ID 原生登录，请使用手动令牌', true)
    return
  }
  $('apple-native-panel').hidden = false
  $('apple-credentials-step').hidden = false
  $('apple-2fa-panel').hidden = true
  $('apple-login-hint').hidden = true
  $('apple-id').focus()
}

function openAppleTokenPanel() {
  $('apple-native-panel').hidden = true
  $('apple-credential-panel').hidden = false
  $('apple-token').focus()
  setMessage('')
}

function clearAppleLoginForm() {
  appleLoginId = ''
  $('apple-id').value = ''
  $('apple-password').value = ''
  $('apple-2fa-code').value = ''
  $('apple-credentials-step').hidden = false
  $('apple-2fa-panel').hidden = true
  $('apple-login-hint').hidden = true
}

function showAppleLoginError(text) {
  $('apple-login-hint').textContent = text || 'Apple ID 登录失败'
  $('apple-login-hint').hidden = false
}

function setButtonBusy(id, busy) {
  const button = $(id)
  if (!button) return
  button.disabled = busy
  button.setAttribute('aria-busy', busy ? 'true' : 'false')
}

function finishAppleLogin(data) {
  $('apple-native-panel').hidden = true
  $('apple-credential-panel').hidden = true
  clearAppleLoginForm()
  applyAccount('apple', data)
  setMessage('Apple Music 登录成功')
}

async function startAppleNativeLogin() {
  const appleId = $('apple-id').value.trim()
  const password = $('apple-password').value
  if (!appleId || !password) {
    showAppleLoginError('请输入 Apple ID 和密码')
    return
  }
  setButtonBusy('apple-login-next', true)
  try {
    const data = await request('/apple/native/login/start', {
      method: 'POST',
      body: JSON.stringify({ appleId, password })
    })
    if (data?.status === '2fa') {
      appleLoginId = data.loginId || ''
      $('apple-password').value = ''
      $('apple-credentials-step').hidden = true
      $('apple-2fa-panel').hidden = false
      $('apple-login-hint').hidden = true
      $('apple-2fa-code').focus()
      return
    }
    finishAppleLogin(data)
  } catch (error) {
    showAppleLoginError(error.message)
  } finally {
    setButtonBusy('apple-login-next', false)
  }
}

async function verifyAppleNativeLogin() {
  const code = $('apple-2fa-code').value.trim()
  if (!code) {
    showAppleLoginError('请输入双重认证验证码')
    return
  }
  setButtonBusy('apple-verify', true)
  try {
    const data = await request('/apple/native/login/verify', {
      method: 'POST',
      body: JSON.stringify({ loginId: appleLoginId, code })
    })
    finishAppleLogin(data)
  } catch (error) {
    showAppleLoginError(error.message)
  } finally {
    setButtonBusy('apple-verify', false)
  }
}

async function cancelAppleNativeLogin() {
  try {
    await request('/apple/native/login/cancel', {
      method: 'POST',
      body: JSON.stringify({ loginId: appleLoginId })
    })
  } catch {
    // 取消只做本地清理；会话超时后助手端也会自动失效。
  }
  clearAppleLoginForm()
  $('apple-native-panel').hidden = true
}

async function saveAppleToken() {
  const token = $('apple-token').value.trim()
  if (!token) {
    setMessage('请粘贴 media-user-token 或包含它的完整 Cookie', true)
    return
  }
  try {
    const settings = await request('/settings', {
      method: 'PUT',
      body: JSON.stringify({
        values: {
          'apple_music_search_fill.enabled': String($('apple-enabled').checked),
          'apple_music_search_fill.media_user_token': token,
          'apple_music_search_fill.storefront': $('apple-storefront').value
        }
      })
    })
    applySettings(settings)
    const status = await request('/apple/status')
    applyAccount('apple', status)
    if (status.loggedIn) {
      $('apple-token').value = ''
      $('apple-credential-panel').hidden = true
      setMessage(`Apple Music 凭据已保存（${String(status.storefront || '').toUpperCase()}）`)
    } else {
      setMessage('凭据已保存，但 Apple Music 暂未确认在线', true)
    }
  } catch (error) {
    setMessage(error.message, true)
  }
}

// ---------------------------------------------------------------------------
// 网易云浏览
// ---------------------------------------------------------------------------

const NETEASE_KIND_LABELS = {
  song: '单曲',
  album: '专辑',
  playlist: '歌单',
  artist: '歌手',
  comment: '评论'
}

let currentNeteaseKind = 'song'
let currentNeteaseTitle = '搜索结果'

function node(tag, className, text) {
  const element = document.createElement(tag)
  if (className) element.className = className
  if (text !== undefined && text !== null) element.textContent = String(text)
  return element
}

function clearNode(element) {
  while (element.firstChild) element.removeChild(element.firstChild)
}

async function apiGet(path, params = {}) {
  const query = new URLSearchParams()
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== null && String(value) !== '') {
      query.set(key, String(value))
    }
  })
  const suffix = query.toString()
  return request(path + (suffix ? `?${suffix}` : ''))
}

function setNeteaseEmpty(title, description) {
  const results = $('netease-results')
  clearNode(results)
  const empty = node('div', 'netease-empty')
  empty.appendChild(node('span', 'netease-empty__icon', '♫'))
  empty.appendChild(node('strong', '', title))
  empty.appendChild(node('p', '', description))
  results.appendChild(empty)
  $('netease-results-title').textContent = currentNeteaseTitle
  $('netease-results-count').textContent = '—'
}

function setNeteaseLoading() {
  const results = $('netease-results')
  clearNode(results)
  const loading = node('div', 'result-message', '正在连接网易云…')
  results.appendChild(loading)
  $('netease-results-title').textContent = currentNeteaseTitle
  $('netease-results-count').textContent = '加载中'
}

function requireNeteaseSuccess(payload, fallback = '网易云返回异常') {
  const code = Number(payload?.code)
  if (payload && payload.code !== undefined && payload.code !== null
      && Number.isFinite(code) && code !== 200) {
    throw new Error(payload.message || payload.msg || fallback)
  }
  return payload
}

function neteaseImageUrl(item, kind) {
  if (!item) return ''
  if (kind === 'song') return item.al?.picUrl || item.album?.picUrl || item.picUrl || ''
  if (kind === 'playlist') return item.coverImgUrl || item.picUrl || ''
  if (kind === 'artist') return item.img1v1Url || item.picUrl || item.avatarUrl || ''
  return item.picUrl || item.blurPicUrl || item.coverImgUrl || ''
}

function neteaseTitle(item, kind) {
  return item?.name || item?.title || item?.nickname || '未命名'
}

function neteaseSubtitle(item, kind) {
  if (!item) return ''
  if (kind === 'song') {
    const artists = item.ar || item.artists || []
    const artist = artists.map((entry) => entry?.name).filter(Boolean).join(' / ')
    const album = item.al?.name || item.album?.name || ''
    return [artist, album].filter(Boolean).join(' · ') || `歌曲 ID ${item.id || ''}`
  }
  if (kind === 'album') {
    const artist = item.artist?.name || (item.artists || []).map((entry) => entry?.name).filter(Boolean).join(' / ')
    return [artist, item.publishTime ? new Date(item.publishTime).getFullYear() : ''].filter(Boolean).join(' · ')
  }
  if (kind === 'playlist') {
    return [item.creator?.nickname, item.trackCount ? `${item.trackCount} 首` : ''].filter(Boolean).join(' · ')
  }
  if (kind === 'artist') {
    return [item.alias?.join(' / '), item.albumSize ? `${item.albumSize} 张专辑` : ''].filter(Boolean).join(' · ')
  }
  return ''
}

function makeNeteaseCard(item, kind) {
  const card = node('button', 'result-card')
  card.type = 'button'
  card.dataset.kind = kind
  card.dataset.id = String(item.id || '')

  const cover = node('span', 'result-card__cover')
  const imageUrl = neteaseImageUrl(item, kind)
  if (imageUrl) {
    const img = node('img')
    img.src = imageUrl
    img.alt = ''
    img.loading = 'lazy'
    img.referrerPolicy = 'no-referrer'
    cover.appendChild(img)
  } else {
    cover.textContent = kind === 'artist' ? '人' : kind === 'playlist' ? '单' : '♫'
  }

  const body = node('span', 'result-card__body')
  body.appendChild(node('strong', '', neteaseTitle(item, kind)))
  body.appendChild(node('span', '', neteaseSubtitle(item, kind)))
  card.append(cover, body, node('span', 'result-card__type', NETEASE_KIND_LABELS[kind]))
  card.addEventListener('click', () => {
    document.querySelectorAll('.result-card').forEach((entry) => entry.classList.remove('is-active'))
    card.classList.add('is-active')
    openNeteaseItem(kind, item.id)
  })
  return card
}

function firstArrayAt(root, paths) {
  for (const path of paths) {
    let value = root
    for (const part of path.split('.')) {
      if (!value || typeof value !== 'object') {
        value = null
        break
      }
      value = value[part]
    }
    if (Array.isArray(value)) return value
  }
  return null
}

function inferNeteaseKind(item, fallback) {
  if (!item || typeof item !== 'object') return fallback
  if ('coverImgUrl' in item || 'trackCount' in item) return 'playlist'
  if ('img1v1Url' in item || 'albumSize' in item || 'musicSize' in item) return 'artist'
  if ('ar' in item || 'al' in item) return 'song'
  if ('artist' in item || 'blurPicUrl' in item) return 'album'
  return fallback
}

function extractNeteaseItems(payload, fallbackKind) {
  if (Array.isArray(payload)) return payload
  const candidates = firstArrayAt(payload, [
    'result.songs',
    'result.albums',
    'result.playlists',
    'result.artists',
    'songs',
    'albums',
    'playlists',
    'playlist',
    'artists',
    'recommend',
    'data',
    'list',
    'result',
    'hotAlbums'
  ])
  if (candidates) return candidates
  const direct = payload?.result || payload?.data || payload
  return direct && typeof direct === 'object' && !direct.code ? [direct] : []
}

function renderNeteaseItems(items, fallbackKind, title) {
  currentNeteaseKind = fallbackKind
  currentNeteaseTitle = title || '搜索结果'
  const results = $('netease-results')
  clearNode(results)
  const valid = (items || []).filter((item) => item && item.id !== undefined)
  if (!valid.length) {
    setNeteaseEmpty('没有找到内容', '换一个关键词，或确认当前账号有权限访问该内容。')
    return
  }
  valid.forEach((item) => {
    results.appendChild(makeNeteaseCard(item, inferNeteaseKind(item, fallbackKind)))
  })
  $('netease-results-title').textContent = currentNeteaseTitle
  $('netease-results-count').textContent = `${valid.length} 项`
}

async function runNeteaseSearch() {
  const keywords = $('netease-query').value.trim()
  if (!keywords) {
    setMessage('请输入搜索关键词', true)
    $('netease-query').focus()
    return
  }
  const type = Number($('netease-search-type').value)
  const kind = type === 10 ? 'album' : type === 1000 ? 'playlist' : type === 100 ? 'artist' : 'song'
  currentNeteaseKind = kind
  currentNeteaseTitle = `搜索：${keywords}`
  setNeteaseLoading()
  try {
    const data = requireNeteaseSuccess(
      await apiGet('/netease/search', { keywords, type, limit: 30, offset: 0 }),
      '网易云搜索失败'
    )
    renderNeteaseItems(extractNeteaseItems(data, kind), kind, currentNeteaseTitle)
  } catch (error) {
    setNeteaseEmpty('搜索失败', error.message)
  }
}

async function runNeteaseDiscover(kind) {
  const labels = {
    'recommend-resource': '每日推荐歌单',
    personalized: '个性推荐',
    'new-songs': '新歌速递',
    toplist: '热门榜单',
    'top-artists': '热门歌手'
  }
  currentNeteaseKind = kind === 'top-artists' ? 'artist' : kind === 'new-songs' ? 'song' : 'playlist'
  currentNeteaseTitle = labels[kind] || '发现'
  setNeteaseLoading()
  try {
    const data = requireNeteaseSuccess(
      await apiGet('/netease/discover', { kind, limit: 30, offset: 0 }),
      '网易云推荐内容需要登录后访问'
    )
    renderNeteaseItems(extractNeteaseItems(data, currentNeteaseKind), currentNeteaseKind, currentNeteaseTitle)
  } catch (error) {
    setNeteaseEmpty('加载失败', error.message)
  }
}

async function runNeteaseLibrary(kind) {
  const labels = {
    playlists: '我的歌单',
    'collected-playlists': '收藏歌单',
    liked: '我喜欢的音乐',
    records: '听歌排行',
    cloud: '音乐云盘'
  }
  if (!neteaseAccount?.userId) {
    setMessage('请先在「账号与下载」中登录网易云账号', true)
    setNeteaseEmpty('需要网易云账号', '登录后即可查看个人歌单、喜欢的音乐、听歌排行和云盘。')
    return
  }
  currentNeteaseKind = kind === 'playlists' || kind === 'collected-playlists' ? 'playlist' : 'song'
  currentNeteaseTitle = labels[kind] || '我的网易云'
  setNeteaseLoading()
  try {
    const data = requireNeteaseSuccess(
      await apiGet('/netease/library', {
        uid: neteaseAccount.userId,
        kind,
        limit: 50,
        offset: 0
      }),
      '账号内容加载失败'
    )
    renderNeteaseItems(extractNeteaseItems(data, currentNeteaseKind), currentNeteaseKind, currentNeteaseTitle)
  } catch (error) {
    setNeteaseEmpty('加载失败', error.message)
  }
}

function setDetailLoading(title) {
  $('netease-detail').hidden = false
  $('netease-detail-title').textContent = title || '正在加载'
  $('netease-detail-subtitle').textContent = '请稍候…'
  $('netease-detail-cover').textContent = '♫'
  clearNode($('netease-detail-actions'))
  clearNode($('netease-detail-body'))
}

function setDetailHeader(item, kind, titleOverride) {
  const imageUrl = neteaseImageUrl(item, kind)
  const cover = $('netease-detail-cover')
  clearNode(cover)
  if (imageUrl) {
    const img = node('img')
    img.src = imageUrl
    img.alt = ''
    img.referrerPolicy = 'no-referrer'
    cover.appendChild(img)
  } else {
    cover.textContent = kind === 'artist' ? '人' : kind === 'playlist' ? '单' : '♫'
  }
  $('netease-detail-title').textContent = titleOverride || neteaseTitle(item, kind)
  $('netease-detail-subtitle').textContent = neteaseSubtitle(item, kind)
}

function detailBlock(title, content) {
  const block = node('div', 'detail-block')
  block.appendChild(node('h3', '', title))
  if (typeof content === 'string') {
    block.appendChild(node('p', '', content))
  } else if (content) {
    block.appendChild(content)
  }
  $('netease-detail-body').appendChild(block)
  return block
}

function detailList(items, kind, onSelect) {
  const list = node('ol', 'detail-list')
  items.slice(0, 100).forEach((item, index) => {
    const row = node('li')
    row.appendChild(node('span', 'detail-list__index', String(index + 1).padStart(2, '0')))
    const body = node('span')
    const title = kind === 'song' ? item.name : neteaseTitle(item, kind)
    body.appendChild(node('strong', '', title || '未命名'))
    body.appendChild(node('small', '', neteaseSubtitle(item, kind)))
    row.appendChild(body)
    if (onSelect && item.id) {
      row.style.cursor = 'pointer'
      row.addEventListener('click', () => onSelect(item))
    }
    list.appendChild(row)
  })
  return list
}

function addDetailAction(label, handler) {
  const button = node('button', 'button', label)
  button.type = 'button'
  button.addEventListener('click', handler)
  $('netease-detail-actions').appendChild(button)
}

async function openNeteaseItem(kind, id) {
  if (!id) return
  setDetailLoading(`${NETEASE_KIND_LABELS[kind] || '内容'}详情`)
  try {
    if (kind === 'song') return await openNeteaseSong(id)
    if (kind === 'playlist') return await openNeteasePlaylist(id)
    if (kind === 'album') return await openNeteaseAlbum(id)
    if (kind === 'artist') return await openNeteaseArtist(id)
  } catch (error) {
    clearNode($('netease-detail-body'))
    detailBlock('加载失败', error.message)
  }
}

async function openNeteaseSong(id) {
  const data = await apiGet('/netease/song', { id, withUrl: 1, withLyric: 1, level: 'hires' })
  requireNeteaseSuccess(data?.detail, '歌曲详情加载失败')
  const song = data?.detail?.songs?.[0]
  if (!song) throw new Error('没有返回歌曲信息')
  setDetailHeader(song, 'song')
  const play = data?.url?.data?.[0]
  detailBlock('歌曲信息', [
    `歌曲 ID：${song.id}`,
    `专辑：${song.al?.name || '未知'}`,
    `时长：${formatDuration(song.dt)}`,
    play?.url ? `可用音质：${play.level || '默认'} · ${play.type || 'mp3'}` : '当前账号暂无可用播放地址'
  ].join('\n'))
  addDetailAction('加载热门评论', () => loadNeteaseComments('song', song.id))
  const lyric = data?.lyric?.lrc?.lyric || data?.lyric?.yrc?.lyric || ''
  if (lyric) detailBlock('歌词预览', node('pre', 'lyric-preview', lyric.slice(0, 12000)))
}

async function openNeteasePlaylist(id) {
  const data = await apiGet('/netease/playlist', { id, tracks: 1, limit: 200, offset: 0 })
  requireNeteaseSuccess(data?.detail, '歌单详情加载失败')
  const playlist = data?.detail?.playlist
  if (!playlist) throw new Error('没有返回歌单信息')
  setDetailHeader(playlist, 'playlist')
  detailBlock('歌单信息', [
    `创建者：${playlist.creator?.nickname || '未知'}`,
    `歌曲数：${playlist.trackCount || 0}`,
    `播放量：${playlist.playCount || 0}`,
    playlist.description ? `简介：${playlist.description.slice(0, 500)}` : ''
  ].filter(Boolean).join('\n'))
  addDetailAction('加载歌单评论', () => loadNeteaseComments('playlist', playlist.id))
  const tracks = data?.tracks?.songs || []
  if (tracks.length) {
    detailBlock('歌曲列表', detailList(tracks, 'song', (song) => openNeteaseSong(song.id)))
  }
}

async function openNeteaseAlbum(id) {
  const data = await apiGet('/netease/album', { id })
  requireNeteaseSuccess(data, '专辑详情加载失败')
  const album = data?.album
  if (!album) throw new Error('没有返回专辑信息')
  setDetailHeader(album, 'album')
  detailBlock('专辑信息', [
    `歌手：${album.artist?.name || (album.artists || []).map((artist) => artist.name).join(' / ') || '未知'}`,
    `发行时间：${album.publishTime ? new Date(album.publishTime).toLocaleDateString() : '未知'}`,
    album.description ? `简介：${album.description.slice(0, 500)}` : ''
  ].filter(Boolean).join('\n'))
  addDetailAction('加载专辑评论', () => loadNeteaseComments('album', album.id))
  const songs = album.songs || []
  if (songs.length) detailBlock('歌曲列表', detailList(songs, 'song', (song) => openNeteaseSong(song.id)))
}

async function openNeteaseArtist(id) {
  const data = await apiGet('/netease/artist', { id, songs: 1, albums: 1, songLimit: 50, albumLimit: 30 })
  requireNeteaseSuccess(data?.detail, '歌手详情加载失败')
  const detail = data?.detail
  const artist = detail?.artist || detail?.data?.artist || detail?.data || detail
  if (!artist || !artist.id) throw new Error('没有返回歌手信息')
  setDetailHeader(artist, 'artist')
  detailBlock('歌手信息', [
    `歌手 ID：${artist.id}`,
    `专辑：${artist.albumSize || 0} 张`,
    `单曲：${artist.musicSize || 0} 首`,
    artist.briefDesc ? artist.briefDesc.slice(0, 800) : ''
  ].filter(Boolean).join('\n'))
  const songs = data?.songs?.songs || []
  if (songs.length) detailBlock('热门歌曲', detailList(songs, 'song', (song) => openNeteaseSong(song.id)))
  const albums = data?.albums?.hotAlbums || []
  if (albums.length) detailBlock('专辑', detailList(albums, 'album', (album) => openNeteaseAlbum(album.id)))
}

async function loadNeteaseComments(resource, id) {
  const resourceKey = resource === 'song' ? 'R_SO_4_' : resource === 'album' ? 'R_AL_3_' : 'A_PL_0_'
  const data = await apiGet('/netease/comments', {
    resource: resourceKey,
    id,
    limit: 12,
    offset: 0
  })
  requireNeteaseSuccess(data, '评论加载失败')
  const comments = data?.hotComments || data?.comments || []
  if (!comments.length) {
    detailBlock('评论', '暂无评论')
    return
  }
  const list = node('div')
  comments.forEach((comment) => {
    const item = node('div', 'comment-item')
    item.appendChild(node('strong', '', comment.user?.nickname || '匿名用户'))
    item.appendChild(node('p', '', comment.content || ''))
    list.appendChild(item)
  })
  detailBlock('评论', list)
}

function formatDuration(milliseconds) {
  const total = Math.max(0, Math.floor(Number(milliseconds || 0) / 1000))
  const minutes = Math.floor(total / 60)
  const seconds = String(total % 60).padStart(2, '0')
  return `${minutes}:${seconds}`
}

function closeNeteaseDetail() {
  $('netease-detail').hidden = true
}

$('save').addEventListener('click', saveSettings)
$('apple-login').addEventListener('click', openAppleLogin)
$('apple-login-next').addEventListener('click', startAppleNativeLogin)
$('apple-verify').addEventListener('click', verifyAppleNativeLogin)
$('apple-login-cancel').addEventListener('click', cancelAppleNativeLogin)
$('apple-use-token').addEventListener('click', openAppleTokenPanel)
$('apple-use-native').addEventListener('click', openAppleLogin)
$('apple-save-token').addEventListener('click', saveAppleToken)
$('apple-logout').addEventListener('click', () => logout('apple', '/apple/logout'))
$('apple-password').addEventListener('keydown', (event) => {
  if (event.key === 'Enter') startAppleNativeLogin()
})
$('apple-2fa-code').addEventListener('keydown', (event) => {
  if (event.key === 'Enter') verifyAppleNativeLogin()
})
$('netease-login').addEventListener('click', startNeteaseLogin)
$('qq-login').addEventListener('click', startQqLogin)
$('netease-logout').addEventListener('click', () => logout('netease', '/netease/logout'))
$('qq-logout').addEventListener('click', () => logout('qq', '/qq/logout'))
$('content-blacklist').addEventListener('input', () => {
  updateFilterCount()
  $('save-state').textContent = '有未保存修改'
})
$('apple-enabled').addEventListener('change', updateOverview)
$('netease-enabled').addEventListener('change', updateOverview)
$('qq-enabled').addEventListener('change', updateOverview)
$('netease-search-button').addEventListener('click', runNeteaseSearch)
$('netease-query').addEventListener('keydown', (event) => {
  if (event.key === 'Enter') runNeteaseSearch()
})
document.querySelectorAll('[data-netease-discover]').forEach((button) => {
  button.addEventListener('click', () => runNeteaseDiscover(button.dataset.neteaseDiscover))
})
document.querySelectorAll('[data-netease-library]').forEach((button) => {
  button.addEventListener('click', () => runNeteaseLibrary(button.dataset.neteaseLibrary))
})
$('netease-detail-close').addEventListener('click', closeNeteaseDetail)

loadSettings()
