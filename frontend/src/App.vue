<template>
  <div class="app-theme app-shell" :class="{ dark: theme === 'dark', 'rail-collapsed': railCollapsed && !isMobile }">
    <aside class="aside" aria-label="侧栏">
      <div class="aside-top">
        <div class="brand" :title="railCollapsed ? 'MutiDataAgent' : undefined">
          <span class="brand-mark" aria-hidden="true">
            <img class="brand-mascot" :src="iconBrand" alt="" width="28" height="28" />
          </span>
          <div v-show="!railCollapsed" class="brand-text">
            <strong>MutiDataAgent</strong>
            <span>多模态精准问数</span>
          </div>
        </div>
      </div>

      <nav class="side-nav">
        <button
          v-for="item in navItems"
          :key="item.id"
          type="button"
          class="nav-item"
          :class="{ active: page === item.id }"
          :title="item.label"
          @click="go(item.id)"
        >
          <img class="nav-mascot" :src="item.icon" :alt="item.label" width="28" height="28" />
          <span v-show="!railCollapsed || isMobile" class="label">{{ item.label }}</span>
        </button>
      </nav>

      <div class="aside-foot">
        <button
          v-if="!isMobile"
          type="button"
          class="rail-btn"
          :title="railCollapsed ? '展开侧栏' : '收起侧栏'"
          @click="toggleRail"
        >
          <el-icon class="nav-ico" :size="20">
            <Expand v-if="railCollapsed" />
            <Fold v-else />
          </el-icon>
          <span v-show="!railCollapsed" class="label">{{ railCollapsed ? '展开' : '收起' }}</span>
        </button>
        <button type="button" class="rail-btn" :title="theme === 'dark' ? '浅色模式' : '深色模式'" @click="toggleTheme">
          <el-icon class="nav-ico" :size="20">
            <Sunny v-if="theme === 'dark'" />
            <Moon v-else />
          </el-icon>
          <span v-show="!railCollapsed || isMobile" class="label">{{ theme === 'dark' ? '浅色' : '深色' }}</span>
        </button>
      </div>
    </aside>

    <el-drawer v-model="drawerOpen" direction="ltr" size="260px" :with-header="false" append-to-body>
      <div class="drawer-inner">
        <div class="brand">
          <span class="brand-mark"><img class="brand-mascot" :src="iconBrand" alt="" width="28" height="28" /></span>
          <div class="brand-text">
            <strong>MutiDataAgent</strong>
            <span>多模态精准问数</span>
          </div>
        </div>
        <button
          v-for="item in navItems"
          :key="'d-' + item.id"
          type="button"
          class="nav-item"
          :class="{ active: page === item.id }"
          @click="go(item.id)"
        >
          <img class="nav-mascot" :src="item.icon" :alt="item.label" width="28" height="28" />
          <span class="label">{{ item.label }}</span>
        </button>
        <button type="button" class="rail-btn drawer-theme" @click="toggleTheme">
          <el-icon class="nav-ico" :size="20">
            <Sunny v-if="theme === 'dark'" />
            <Moon v-else />
          </el-icon>
          <span class="label">{{ theme === 'dark' ? '浅色模式' : '深色模式' }}</span>
        </button>
      </div>
    </el-drawer>

    <el-dialog v-model="tokenOpen" title="访问令牌" width="420px" append-to-body>
      <p class="token-hint">访问后端接口需要 Bearer 令牌。填入 <code>.env</code> 中的 <code>API_TOKEN</code>；管理员操作（模型配置、上传/删除文档）请填 <code>ADMIN_TOKEN</code>。</p>
      <el-input v-model="tokenInput" type="password" show-password placeholder="输入访问令牌" clearable />
      <template #footer>
        <el-button @click="removeToken">清除</el-button>
        <el-button type="primary" @click="saveToken">保存</el-button>
      </template>
    </el-dialog>

    <div class="main-wrap">
      <header class="topbar">
        <div class="topbar-left">
          <button v-if="isMobile" type="button" class="icon-btn" aria-label="菜单" @click="drawerOpen = true">
            <el-icon :size="22"><Menu /></el-icon>
          </button>
          <div class="topbar-title">{{ pageTitle }}</div>
        </div>
        <div class="topbar-right">
          <button v-if="page === 'ask'" type="button" class="text-btn" @click="askKey += 1">新对话</button>
          <button type="button" class="text-btn" @click="openTokenDialog">
            {{ hasToken ? '访问令牌已设置' : '设置访问令牌' }}
          </button>
        </div>
      </header>

      <main class="content" :class="{ 'chat-col': page === 'ask' }">
        <Ask :key="askKey" v-show="page === 'ask'" />
        <Home v-if="page === 'health'" />
        <Nl2Sql v-if="page === 'nl2sql'" />
        <Documents v-if="page === 'documents'" />
        <Rag v-if="page === 'rag'" />
        <Settings v-if="page === 'settings'" />
      </main>
    </div>
  </div>
</template>

<script setup>
import { computed, defineAsyncComponent, onMounted, onUnmounted, ref, watch } from 'vue'
import {
  Expand,
  Fold,
  Menu,
  Moon,
  Sunny
} from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { currentToken, rememberToken, onTokenChange, onUnauthorized } from './api/auth'
import Ask from './views/Ask.vue'
import iconAsk from './assets/nav/ask.png'
import iconHealth from './assets/nav/health.png'
import iconNl2Sql from './assets/nav/nl2sql.png'
import iconDocuments from './assets/nav/documents.png'
import iconRag from './assets/nav/rag.png'
import iconSettings from './assets/nav/settings.png'
import iconBrand from './assets/nav/brand.png'

const Home = defineAsyncComponent(() => import('./views/Home.vue'))
const Nl2Sql = defineAsyncComponent(() => import('./views/Nl2Sql.vue'))
const Documents = defineAsyncComponent(() => import('./views/Documents.vue'))
const Rag = defineAsyncComponent(() => import('./views/Rag.vue'))
const Settings = defineAsyncComponent(() => import('./views/Settings.vue'))

const navItems = [
  { id: 'ask', label: '智能问答', icon: iconAsk },
  { id: 'health', label: '系统状态', icon: iconHealth },
  { id: 'nl2sql', label: '问数', icon: iconNl2Sql },
  { id: 'documents', label: '文档入库', icon: iconDocuments },
  { id: 'rag', label: '文档问答', icon: iconRag },
  { id: 'settings', label: '模型配置', icon: iconSettings }
]

const page = ref('ask')
const theme = ref(localStorage.getItem('mda-theme') === 'dark' ? 'dark' : 'light')
const drawerOpen = ref(false)
const railCollapsed = ref(localStorage.getItem('mda-rail') === '1')
const viewport = ref(typeof window !== 'undefined' ? window.innerWidth : 1440)
const askKey = ref(0)

const titles = {
  ask: '智能问答',
  health: '系统状态',
  nl2sql: '问数',
  documents: '文档入库',
  rag: '文档问答',
  settings: '模型配置'
}
const pageTitle = computed(() => titles[page.value] || 'MutiDataAgent')
const isMobile = computed(() => viewport.value < 768)

watch(theme, (value) => {
  localStorage.setItem('mda-theme', value)
  document.documentElement.classList.toggle('dark', value === 'dark')
}, { immediate: true })

function onResize() {
  viewport.value = window.innerWidth
  if (viewport.value >= 1280 && !localStorage.getItem('mda-rail')) {
    railCollapsed.value = false
  }
}

onMounted(() => {
  onResize()
  window.addEventListener('resize', onResize)
})
onUnmounted(() => window.removeEventListener('resize', onResize))

// --- 访问令牌 ---
const tokenOpen = ref(false)
const tokenInput = ref(currentToken())
const hasToken = ref(!!currentToken())

onTokenChange((value) => {
  hasToken.value = !!value
  tokenInput.value = value
})

onUnauthorized(() => {
  if (!tokenOpen.value) {
    ElMessage.warning('需要访问令牌（401）。请填入 .env 中的 API_TOKEN。')
  }
  tokenOpen.value = true
})

function openTokenDialog() {
  tokenInput.value = currentToken()
  tokenOpen.value = true
}

function saveToken() {
  rememberToken(tokenInput.value)
  tokenOpen.value = false
  ElMessage.success(hasToken.value ? '访问令牌已保存' : '访问令牌已清除')
}

function removeToken() {
  tokenInput.value = ''
  rememberToken('')
  ElMessage.success('访问令牌已清除')
}

function go(name) {
  page.value = name
  drawerOpen.value = false
}

function toggleRail() {
  railCollapsed.value = !railCollapsed.value
  localStorage.setItem('mda-rail', railCollapsed.value ? '1' : '0')
}

function toggleTheme() {
  theme.value = theme.value === 'dark' ? 'light' : 'dark'
}
</script>

<style>
.app-shell {
  position: relative;
  display: flex;
  min-height: 100vh;
  min-width: 0;
  background: var(--mda-bg);
  color: var(--mda-text);
  isolation: isolate;
}

/* CSS-only ambient blobs — no DOM hit targets */
.app-shell::before,
.app-shell::after {
  content: "";
  position: fixed;
  inset: 0;
  z-index: -1;
  pointer-events: none;
}

.app-shell::before {
  background:
    radial-gradient(circle at 28% 8%, rgba(91, 108, 255, 0.42) 0%, transparent 42%),
    radial-gradient(circle at 92% 36%, rgba(139, 92, 246, 0.32) 0%, transparent 40%),
    radial-gradient(circle at 16% 92%, rgba(56, 189, 248, 0.22) 0%, transparent 38%);
}

.app-shell::after {
  opacity: 0.035;
  background-image: url("data:image/svg+xml,%3Csvg viewBox='0 0 200 200' xmlns='http://www.w3.org/2000/svg'%3E%3Cfilter id='n'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='0.85' numOctaves='3' stitchTiles='stitch'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23n)'/%3E%3C/svg%3E");
  mix-blend-mode: overlay;
}

.app-theme.dark.app-shell::before {
  background:
    radial-gradient(circle at 28% 8%, rgba(139, 149, 255, 0.45) 0%, transparent 42%),
    radial-gradient(circle at 92% 36%, rgba(167, 139, 250, 0.36) 0%, transparent 40%),
    radial-gradient(circle at 16% 92%, rgba(56, 189, 248, 0.2) 0%, transparent 38%);
}

.aside,
.main-wrap {
  position: relative;
  z-index: 1;
  pointer-events: auto;
  /* ensure hit-testing above fixed ambient even if a child re-enables events */
  isolation: isolate;
}

.topbar,
.content,
.side-nav,
.nav-item,
.rail-btn,
.icon-btn,
.text-btn {
  pointer-events: auto;
}

.aside {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  flex-direction: column;
  width: var(--mda-aside);
  min-width: var(--mda-aside);
  height: 100vh;
  padding: 16px 10px;
  background: color-mix(in srgb, var(--mda-bg-aside) 92%, transparent);
  backdrop-filter: blur(14px);
  border-right: 1px solid var(--mda-border);
  transition: width var(--mda-ease), min-width var(--mda-ease), padding var(--mda-ease);
}

.app-shell.rail-collapsed .aside {
  width: var(--mda-rail);
  min-width: var(--mda-rail);
  padding: 12px 8px;
  align-items: center;
}

.aside-top { width: 100%; margin-bottom: 12px; }

.brand {
  display: flex;
  gap: 10px;
  align-items: center;
  min-width: 0;
  padding: 4px 6px;
}

.app-shell.rail-collapsed .brand {
  justify-content: center;
  padding: 4px 0;
}

.brand-mark {
  flex: 0 0 auto;
  display: grid;
  place-items: center;
  width: 40px;
  height: 40px;
  border-radius: 11px;
  background: linear-gradient(145deg, var(--mda-primary), #8b5cf6);
  color: #fff;
  box-shadow: 0 4px 14px rgba(91, 108, 255, 0.35);
}

.brand-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.brand-text strong { font-size: 13.5px; letter-spacing: -0.02em; }
.brand-text span { color: var(--mda-text-muted); font-size: 11px; }

.side-nav {
  display: flex;
  flex-direction: column;
  gap: 6px;
  flex: 1;
  width: 100%;
  min-width: 0;
}

.app-shell.rail-collapsed .side-nav { align-items: center; }

.nav-item,
.rail-btn {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-height: 44px;
  padding: 0 12px;
  border: 0;
  border-radius: 11px;
  background: transparent;
  color: var(--mda-text-secondary);
  font: inherit;
  font-weight: 500;
  text-align: left;
  cursor: pointer;
  transition: background var(--mda-ease), color var(--mda-ease), box-shadow var(--mda-ease);
}

.app-shell.rail-collapsed .nav-item,
.app-shell.rail-collapsed .rail-btn {
  width: 44px;
  min-width: 44px;
  height: 44px;
  padding: 0;
  justify-content: center;
}

.nav-item:hover,
.rail-btn:hover {
  background: var(--mda-bg-muted);
  color: var(--mda-text);
}

.nav-item.active {
  background: var(--mda-primary-soft);
  color: var(--mda-primary);
  font-weight: 700;
  box-shadow: inset 3px 0 0 var(--mda-primary), 0 0 0 1px color-mix(in srgb, var(--mda-primary) 28%, transparent);
}

.app-shell.rail-collapsed .nav-item.active {
  box-shadow:
    0 0 0 2px var(--mda-primary),
    0 0 16px rgba(91, 108, 255, 0.35);
}

.nav-ico {
  flex: 0 0 auto;
  display: inline-flex;
  color: inherit;
}

.brand-mascot {
  width: 28px;
  height: 28px;
  object-fit: contain;
  display: block;
  filter: drop-shadow(0 1px 2px rgba(0,0,0,0.15));
}

.nav-mascot {
  flex: 0 0 auto;
  width: 28px;
  height: 28px;
  object-fit: contain;
  display: block;
  border-radius: 8px;
  transition: transform 0.35s cubic-bezier(0.34, 1.56, 0.64, 1);
  filter: drop-shadow(0 1px 2px rgba(91, 108, 255, 0.2));
}

.nav-item:hover .nav-mascot {
  transform: translateY(-2px) scale(1.08);
  animation: mascot-bounce 0.7s ease-in-out infinite;
}

.nav-item.active .nav-mascot {
  transform: scale(1.06);
  filter: drop-shadow(0 0 6px rgba(91, 108, 255, 0.55));
}

@keyframes mascot-bounce {
  0%, 100% { transform: translateY(-2px) scale(1.08); }
  50% { transform: translateY(-5px) scale(1.1); }
}

@media (prefers-reduced-motion: reduce) {
  .nav-item:hover .nav-mascot { animation: none; }
}


.label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.aside-foot {
  display: flex;
  flex-direction: column;
  gap: 6px;
  width: 100%;
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--mda-border);
}

.app-shell.rail-collapsed .aside-foot { align-items: center; }

.rail-btn {
  color: var(--mda-text-muted);
  border: 1px solid transparent;
}

.rail-btn:hover { border-color: var(--mda-border); }

.main-wrap {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.topbar {
  position: sticky;
  top: 0;
  z-index: 15;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-height: 52px;
  padding: 8px 20px;
  padding-top: max(8px, env(safe-area-inset-top));
  background: color-mix(in srgb, var(--mda-bg) 78%, transparent);
  backdrop-filter: blur(14px);
  border-bottom: 1px solid var(--mda-border);
}

.topbar-left,
.topbar-right {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.topbar-title {
  font-weight: 700;
  letter-spacing: -0.02em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border: 0;
  border-radius: 10px;
  background: transparent;
  color: var(--mda-text);
  cursor: pointer;
}

.icon-btn:hover { background: var(--mda-bg-muted); }

.text-btn {
  min-height: 36px;
  padding: 0 12px;
  border: 1px solid var(--mda-border);
  border-radius: 999px;
  background: color-mix(in srgb, var(--mda-bg-elevated) 88%, transparent);
  color: var(--mda-text-secondary);
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}

.text-btn:hover {
  border-color: var(--mda-primary);
  color: var(--mda-primary);
}

.content {
  flex: 1;
  min-width: 0;
  width: 100%;
  margin: 0 auto;
  padding: 16px 20px 24px;
}

.content.chat-col {
  max-width: var(--mda-main-max);
  display: flex;
  flex-direction: column;
  padding-bottom: 0;
}

/* Keep surfaces readable over CSS ambient */
.content :deep(.surface),
.content :deep(.composer-card),
.content :deep(.el-card),
.content :deep(.bubble) {
  backdrop-filter: none;
}

.drawer-inner {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 12px;
}

.drawer-theme { margin-top: 16px; width: 100%; }

@media (max-width: 767px) {
  .aside { display: none; }
  .content {
    padding: 12px;
    padding-bottom: calc(12px + env(safe-area-inset-bottom));
  }
  .content.chat-col { max-width: none; }
}
</style>
