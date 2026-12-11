const API_BASE = '/api/plugin/fetch'
const token = localStorage.getItem('userToken') || ''

const $ = (id) => document.getElementById(id)
const message = $('message')

const PAGE_META = {
  overview: ['概览', '查看下载服务和账号状态。'],
  download: ['下载设置', '控制第三方来源的启用状态、音质和请求参数。'],
  accounts: ['账号登录', '登录凭据仅保存在插件自己的数据表中。'],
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
  $('netease-enabled').checked = values['netease_search_fill.enabled'] === 'true'
  $('netease-quality').value = values['netease_search_fill.quality'] || 'hires'
  $('netease-timeout').value = values['netease_search_fill.http_timeout_seconds'] || '45'
  $('netease-parallel').value = values['netease_search_fill.max_parallel_fills'] || '10'
  $('qq-enabled').checked = values['qq_search_fill.enabled'] === 'true'
  $('content-blacklist').value = values['content_filter.blacklist'] || ''
  updateOverview()
}

function updateOverview() {
  const netease = $('netease-enabled').checked
  const qq = $('qq-enabled').checked
  $('overview-netease').textContent = netease ? '已启用' : '已停用'
  $('overview-qq').textContent = qq ? '已启用' : '已停用'
  $('sidebar-state').style.background = netease || qq ? '#53d59a' : '#8a6b3d'
  $('sidebar-state-text').textContent = netease || qq ? '下载服务运行中' : '下载源未启用'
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

function applyAccount(prefix, data) {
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
  }
}

async function loadSettings() {
  try {
    const [settings, netease, qq] = await Promise.all([
      request('/settings'),
      request('/netease/status'),
      request('/qq/status')
    ])
    applySettings(settings)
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
  if (!confirm(`确定退出${prefix === 'netease' ? '网易云' : ' QQ 音乐'}登录吗？`)) return
  try {
    await request(path, { method: 'POST' })
    applyAccount(prefix, { configured: false, loggedIn: false })
    setMessage('已退出登录')
  } catch (error) {
    setMessage(error.message, true)
  }
}

$('save').addEventListener('click', saveSettings)
$('netease-login').addEventListener('click', startNeteaseLogin)
$('qq-login').addEventListener('click', startQqLogin)
$('netease-logout').addEventListener('click', () => logout('netease', '/netease/logout'))
$('qq-logout').addEventListener('click', () => logout('qq', '/qq/logout'))
$('content-blacklist').addEventListener('input', () => {
  updateFilterCount()
  $('save-state').textContent = '有未保存修改'
})
$('netease-enabled').addEventListener('change', updateOverview)
$('qq-enabled').addEventListener('change', updateOverview)

loadSettings()
