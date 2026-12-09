import { createRouter, createWebHistory } from 'vue-router'
import PlaceholderView from '@/views/PlaceholderView.vue'
import { TOKEN_KEY } from '@/api/http'

const routes = [
  {
    path: '/',
    name: 'home',
    component: () => import('@/views/HomeView.vue'),
    meta: { title: '发现' },
  },
  {
    path: '/search',
    name: 'search',
    component: () => import('@/views/SearchView.vue'),
    meta: { title: '搜索' },
  },
  {
    path: '/community',
    name: 'community',
    component: () => import('@/views/CommunityView.vue'),
    meta: { title: '旅行社区' },
  },
  {
    path: '/community/new',
    name: 'post-editor',
    component: () => import('@/views/PostEditorView.vue'),
    meta: { title: '发布游记', requiresAuth: true },
  },
  {
    path: '/community/:id/edit',
    name: 'post-edit',
    component: () => import('@/views/PostEditorView.vue'),
    meta: { title: '编辑游记', requiresAuth: true },
  },
  {
    path: '/community/:id',
    name: 'post-detail',
    component: () => import('@/views/PostDetailView.vue'),
    meta: { title: '游记详情' },
  },
  {
    path: '/poi/:id',
    name: 'poi-detail',
    component: () => import('@/views/PoiDetailView.vue'),
    meta: { title: '地点详情' },
  },
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/LoginView.vue'),
    meta: { title: '登录 / 注册', guestOnly: true },
  },
  {
    path: '/profile',
    name: 'profile',
    component: () => import('@/views/ProfileView.vue'),
    meta: { title: '个人中心', requiresAuth: true },
  },
  {
    path: '/itinerary/plan',
    name: 'itinerary-plan',
    component: () => import('@/views/ItineraryPlanView.vue'),
    meta: { title: '规划行程', requiresAuth: true },
  },
  {
    path: '/itinerary',
    name: 'itinerary-list',
    component: () => import('@/views/ItineraryListView.vue'),
    meta: { title: '我的行程', requiresAuth: true },
  },
  {
    path: '/itinerary/:id',
    name: 'itinerary-detail',
    component: () => import('@/views/ItineraryDetailView.vue'),
    meta: { title: '行程详情', requiresAuth: true },
  },
  {
    // 服务端分享入口页（/share/:token）抓完 OG 后跳到这里渲染只读页；alias 兼容直达
    path: '/share-view/:token',
    alias: '/share/:token',
    name: 'share',
    component: () => import('@/views/SharedItineraryView.vue'),
    // bare：公开分享页使用独立布局，不渲染全站顶栏
    meta: { title: '分享的行程', bare: true },
  },
  {
    path: '/products',
    name: 'product-list',
    component: () => import('@/views/ProductListView.vue'),
    meta: { title: '门票与套餐' },
  },
  {
    path: '/products/:id',
    name: 'product-detail',
    component: () => import('@/views/ProductDetailView.vue'),
    meta: { title: '商品详情' },
  },
  {
    path: '/orders/confirm',
    name: 'order-confirm',
    component: () => import('@/views/OrderConfirmView.vue'),
    meta: { title: '确认订单', requiresAuth: true },
  },
  {
    path: '/orders',
    name: 'order-list',
    component: () => import('@/views/OrderListView.vue'),
    meta: { title: '我的订单', requiresAuth: true },
  },
  {
    path: '/orders/:orderNo',
    name: 'order-detail',
    component: () => import('@/views/OrderDetailView.vue'),
    meta: { title: '订单详情', requiresAuth: true },
  },
  {
    path: '/pay/:orderNo',
    name: 'cashier',
    component: () => import('@/views/CashierView.vue'),
    meta: { title: '收银台', requiresAuth: true },
  },
  {
    path: '/pay/:orderNo/result',
    name: 'payment-result',
    component: () => import('@/views/PaymentResultView.vue'),
    meta: { title: '支付结果', requiresAuth: true },
  },
  {
    path: '/my/assets',
    name: 'my-assets',
    component: () => import('@/views/MyAssetsView.vue'),
    meta: { title: '我的权益与核销码', requiresAuth: true },
  },
  {
    path: '/admin/trade',
    name: 'admin-trade',
    component: () => import('@/views/AdminTradeView.vue'),
    meta: { title: '交易管理', requiresAuth: true },
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: PlaceholderView,
    meta: { title: '页面不存在', desc: '地址可能已经失效。', step: '404' },
  },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  // 浏览器前进/后退时还原原滚动位置；同一页面仅 query 变化（如表单同步 URL）保持不动；其余导航回到顶部
  scrollBehavior: (to, from, savedPosition) => {
    if (savedPosition) return savedPosition
    if (to.path === from.path) return false
    return { top: 0 }
  },
})

router.beforeEach((to) => {
  const hasToken = Boolean(localStorage.getItem(TOKEN_KEY))
  if (to.meta.requiresAuth && !hasToken) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (to.meta.guestOnly && hasToken) {
    return { path: '/' }
  }
  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 旅荐` : '旅荐 · 杭州个性化行程'
})

export default router
