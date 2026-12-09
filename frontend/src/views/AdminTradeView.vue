<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import {
  fetchAdminOrders,
  fetchAdminPayments,
  fetchAdminRefunds,
  fetchAdminTickets,
  runReconciliation,
} from '@/api/admin'
import { yuan } from '@/utils/money'

const TABS = [
  { key: 'orders', label: '订单' },
  { key: 'payments', label: '支付' },
  { key: 'refunds', label: '退款' },
  { key: 'tickets', label: '核销码' },
  { key: 'reconciliation', label: '对账' },
]

const ORDER_STATUS = [
  { key: '', label: '全部' },
  { key: 'PENDING_PAY', label: '待支付' },
  { key: 'PAID', label: '已支付' },
  { key: 'COMPLETED', label: '已完成' },
  { key: 'REFUNDING', label: '退款中' },
  { key: 'REFUNDED', label: '已退款' },
  { key: 'CANCELLED', label: '已取消' },
  { key: 'CLOSED', label: '已关闭' },
]
const PAYMENT_STATUS = [
  { key: '', label: '全部' },
  { key: 'INIT', label: '初始化' },
  { key: 'PAYING', label: '支付中' },
  { key: 'SUCCESS', label: '成功' },
  { key: 'FAILED', label: '失败' },
  { key: 'CLOSED', label: '已关闭' },
]
const REFUND_STATUS = [
  { key: '', label: '全部' },
  { key: 'APPLIED', label: '已申请' },
  { key: 'PROCESSING', label: '处理中' },
  { key: 'SUCCESS', label: '成功' },
  { key: 'FAILED', label: '失败' },
]
const TICKET_STATUS = [
  { key: '', label: '全部' },
  { key: 'UNUSED', label: '未使用' },
  { key: 'USED', label: '已核销' },
  { key: 'REFUNDED', label: '已退款' },
]

const STATUS_TEXT = {
  PENDING_PAY: '待支付', PAID: '已支付', FULFILLING: '履约中', COMPLETED: '已完成',
  CANCELLED: '已取消', CLOSED: '已关闭', REFUNDING: '退款中', REFUNDED: '已退款',
  INIT: '初始化', PAYING: '支付中', SUCCESS: '成功', FAILED: '失败',
  APPLIED: '已申请', PROCESSING: '处理中', USED: '已核销', UNUSED: '未使用',
}

const auth = useAuthStore()
const isAdmin = computed(() => auth.user?.role === 'ADMIN')
const userReady = computed(() => Boolean(auth.user))

const tab = ref('orders')
const state = reactive({
  status: '',
  keyword: '',
  code: '',
  page: 1,
  size: 20,
  total: 0,
  rows: [],
  loading: false,
})

const statusOptions = computed(() => {
  switch (tab.value) {
    case 'payments': return PAYMENT_STATUS
    case 'refunds': return REFUND_STATUS
    case 'tickets': return TICKET_STATUS
    default: return ORDER_STATUS
  }
})

const keywordPlaceholder = computed(() => {
  switch (tab.value) {
    case 'payments': return '按支付单号搜索'
    case 'refunds': return '按退款单号搜索'
    case 'tickets': return '输入核销码精确查询'
    default: return '按订单号搜索'
  }
})

async function load() {
  if (!isAdmin.value) return
  state.loading = true
  try {
    const params = { page: state.page, size: state.size }
    if (state.status) params.status = state.status
    let res
    if (tab.value === 'orders') {
      if (state.keyword) params.keyword = state.keyword.trim()
      res = await fetchAdminOrders(params)
    } else if (tab.value === 'payments') {
      if (state.keyword) params.keyword = state.keyword.trim()
      res = await fetchAdminPayments(params)
    } else if (tab.value === 'refunds') {
      if (state.keyword) params.keyword = state.keyword.trim()
      res = await fetchAdminRefunds(params)
    } else {
      if (state.code) params.code = state.code.trim()
      res = await fetchAdminTickets(params)
    }
    state.rows = res.data.list
    state.total = res.data.total
  } catch (e) {
    state.rows = []
    state.total = 0
    ElMessage.error(e.message || '查询失败')
  } finally {
    state.loading = false
  }
}

function switchTab(key) {
  if (tab.value === key) return
  tab.value = key
  state.status = ''
  state.keyword = ''
  state.code = ''
  state.page = 1
  state.rows = []
  state.total = 0
  if (key !== 'reconciliation') load()
}

function switchStatus(key) {
  state.status = key
  state.page = 1
  load()
}

function search() {
  state.page = 1
  load()
}

function onPage(value) {
  state.page = value
  load()
}

function statusTone(status) {
  if (['PAID', 'COMPLETED', 'SUCCESS', 'USED'].includes(status)) return 'ok'
  if (['PENDING_PAY', 'INIT', 'PAYING', 'APPLIED', 'PROCESSING', 'REFUNDING'].includes(status)) return 'warn'
  if (status === 'FAILED') return 'bad'
  return 'muted'
}

function formatTime(value) {
  return value ? value.replace('T', ' ').slice(0, 16) : '—'
}

/* 对账 */
const reconDate = ref('')
const reconResult = ref(null)
const reconLoading = ref(false)

async function doReconciliation() {
  reconLoading.value = true
  try {
    const params = {}
    if (reconDate.value) params.billDate = reconDate.value
    const res = await runReconciliation(params)
    reconResult.value = res.data
    ElMessage.success('对账完成')
  } catch (e) {
    ElMessage.error(e.message || '对账失败')
  } finally {
    reconLoading.value = false
  }
}

watch(isAdmin, (value) => {
  if (value && tab.value !== 'reconciliation') load()
})

onMounted(async () => {
  if (auth.token && !auth.user && !auth.restoring) {
    await auth.restore()
  }
  if (isAdmin.value) load()
})
</script>

<template>
  <section class="page">
    <header class="head">
      <h1 class="display">交易管理</h1>
      <p class="meta">订单、支付、退款、核销与对账的只读视图。</p>
    </header>

    <div v-if="!userReady" class="card pad">加载中…</div>

    <div v-else-if="!isAdmin" class="card pad center">
      <p class="h3">需要管理员权限</p>
      <p class="meta">当前账号无权访问交易管理，请使用管理员账号登录。</p>
      <router-link to="/" class="btn btn--ghost">返回首页</router-link>
    </div>

    <template v-else>
      <nav class="tabs">
        <button
          v-for="item in TABS"
          :key="item.key"
          type="button"
          class="pill"
          :class="{ 'pill--active': tab === item.key }"
          @click="switchTab(item.key)"
        >
          {{ item.label }}
        </button>
      </nav>

      <template v-if="tab !== 'reconciliation'">
        <div class="filters">
          <nav class="status-tabs">
            <button
              v-for="item in statusOptions"
              :key="item.key"
              type="button"
              class="pill pill--soft"
              :class="{ 'pill--active': state.status === item.key }"
              @click="switchStatus(item.key)"
            >
              {{ item.label }}
            </button>
          </nav>
          <div class="search">
            <el-input
              v-if="tab === 'tickets'"
              v-model="state.code"
              :placeholder="keywordPlaceholder"
              clearable
              class="search-input"
              @keyup.enter="search"
              @clear="search"
            />
            <el-input
              v-else
              v-model="state.keyword"
              :placeholder="keywordPlaceholder"
              clearable
              class="search-input"
              @keyup.enter="search"
              @clear="search"
            />
            <button class="btn btn--primary" type="button" @click="search">查询</button>
          </div>
        </div>

        <div class="card table-card">
          <el-table :data="state.rows" v-loading="state.loading" empty-text="暂无数据" size="small">
            <template v-if="tab === 'orders'">
              <el-table-column prop="orderNo" label="订单号" min-width="180" />
              <el-table-column prop="userName" label="用户" min-width="120" />
              <el-table-column label="金额" width="100">
                <template #default="{ row }">¥{{ yuan(row.payAmountCent) }}</template>
              </el-table-column>
              <el-table-column label="状态" width="96">
                <template #default="{ row }">
                  <span class="status" :class="`status--${statusTone(row.status)}`">
                    {{ STATUS_TEXT[row.status] || row.status }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column prop="itemTitle" label="商品" min-width="160" show-overflow-tooltip />
              <el-table-column prop="itemCount" label="件数" width="70" />
              <el-table-column label="创建时间" width="150">
                <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
              </el-table-column>
            </template>

            <template v-else-if="tab === 'payments'">
              <el-table-column prop="paymentNo" label="支付单号" min-width="180" />
              <el-table-column prop="orderNo" label="订单号" min-width="180" />
              <el-table-column prop="userName" label="用户" min-width="100" />
              <el-table-column prop="channel" label="渠道" width="120" />
              <el-table-column label="金额" width="100">
                <template #default="{ row }">¥{{ yuan(row.amountCent) }}</template>
              </el-table-column>
              <el-table-column label="状态" width="96">
                <template #default="{ row }">
                  <span class="status" :class="`status--${statusTone(row.status)}`">
                    {{ STATUS_TEXT[row.status] || row.status }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="支付时间" width="150">
                <template #default="{ row }">{{ formatTime(row.paidAt) }}</template>
              </el-table-column>
            </template>

            <template v-else-if="tab === 'refunds'">
              <el-table-column prop="refundNo" label="退款单号" min-width="180" />
              <el-table-column prop="orderNo" label="订单号" min-width="180" />
              <el-table-column prop="userName" label="用户" min-width="100" />
              <el-table-column label="金额" width="100">
                <template #default="{ row }">¥{{ yuan(row.amountCent) }}</template>
              </el-table-column>
              <el-table-column prop="reason" label="原因" min-width="160" show-overflow-tooltip />
              <el-table-column label="状态" width="96">
                <template #default="{ row }">
                  <span class="status" :class="`status--${statusTone(row.status)}`">
                    {{ STATUS_TEXT[row.status] || row.status }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="退款时间" width="150">
                <template #default="{ row }">{{ formatTime(row.refundedAt) }}</template>
              </el-table-column>
            </template>

            <template v-else>
              <el-table-column prop="code" label="核销码" min-width="180" />
              <el-table-column prop="orderNo" label="订单号" min-width="180" />
              <el-table-column prop="userName" label="用户" min-width="100" />
              <el-table-column prop="productTitle" label="商品" min-width="150" show-overflow-tooltip />
              <el-table-column label="状态" width="96">
                <template #default="{ row }">
                  <span class="status" :class="`status--${statusTone(row.status)}`">
                    {{ STATUS_TEXT[row.status] || row.status }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="核销时间" width="150">
                <template #default="{ row }">{{ formatTime(row.verifiedAt) }}</template>
              </el-table-column>
            </template>
          </el-table>
        </div>

        <div v-if="state.total > state.size" class="pager">
          <el-pagination
            layout="prev, pager, next"
            :total="state.total"
            :page-size="state.size"
            :current-page="state.page"
            background
            @current-change="onPage"
          />
        </div>
      </template>

      <template v-else>
        <div class="card recon">
          <p class="h3">运行对账</p>
          <p class="meta">默认对当天 Mock 渠道账单执行，重复执行覆盖同一批次。</p>
          <div class="recon-bar">
            <el-date-picker
              v-model="reconDate"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="默认当天"
              class="recon-date"
            />
            <button class="btn btn--primary" type="button" :disabled="reconLoading" @click="doReconciliation">
              {{ reconLoading ? '对账中…' : '开始对账' }}
            </button>
          </div>
        </div>

        <div v-if="reconResult" class="recon-result">
          <div class="summary">
            <div class="card stat">
              <span class="meta">批次</span>
              <strong class="num">#{{ reconResult.id }}</strong>
            </div>
            <div class="card stat">
              <span class="meta">账单日期</span>
              <strong class="num">{{ reconResult.billDate }}</strong>
            </div>
            <div class="card stat">
              <span class="meta">支付笔数</span>
              <strong class="num">{{ reconResult.totalCount }}</strong>
            </div>
            <div class="card stat">
              <span class="meta">金额</span>
              <strong class="num">¥{{ yuan(reconResult.totalAmountCent) }}</strong>
            </div>
            <div class="card stat">
              <span class="meta">差异</span>
              <strong class="num" :class="{ 'stat-bad': reconResult.diffCount > 0 }">{{ reconResult.diffCount }}</strong>
            </div>
          </div>

          <div class="card table-card">
            <el-table :data="reconResult.diffs || []" empty-text="无差异" size="small">
              <el-table-column prop="paymentNo" label="支付单号" min-width="180" />
              <el-table-column prop="type" label="差异类型" width="140" />
              <el-table-column label="本地金额" width="110">
                <template #default="{ row }">¥{{ yuan(row.localAmountCent) }}</template>
              </el-table-column>
              <el-table-column label="渠道金额" width="110">
                <template #default="{ row }">¥{{ yuan(row.channelAmountCent) }}</template>
              </el-table-column>
              <el-table-column prop="remark" label="说明" min-width="200" show-overflow-tooltip />
            </el-table>
          </div>
        </div>
      </template>
    </template>
  </section>
</template>

<style scoped>
.head { padding: var(--sp-4) 0 var(--sp-4); }
.head .meta { margin-top: var(--sp-2); }

.tabs { display: flex; gap: var(--sp-2); margin-bottom: var(--sp-4); overflow-x: auto; }

.filters {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--sp-3);
  margin-bottom: var(--sp-3);
  flex-wrap: wrap;
}

.status-tabs { display: flex; gap: var(--sp-2); flex-wrap: wrap; }

.search { display: flex; align-items: center; gap: var(--sp-2); }
.search-input { width: 220px; }

.table-card { padding: var(--sp-3); overflow-x: auto; }

.status {
  display: inline-flex;
  padding: 2px 9px;
  border-radius: var(--r-pill);
  font-size: var(--fs-micro);
  background: var(--surface-muted);
  color: var(--ink-2);
}

.status--ok { background: #e8f7ee; color: #1d8f4e; }
.status--warn { background: #fdf3e3; color: #a86a12; }
.status--bad { background: #fbeceb; color: #b3392e; }
.status--muted { background: var(--surface-muted); color: var(--ink-3); }

.pad { padding: var(--sp-6); }
.center { display: flex; flex-direction: column; align-items: center; gap: var(--sp-4); text-align: center; }

.pager { margin-top: var(--sp-5); display: flex; justify-content: center; }

.recon { padding: var(--sp-5); display: flex; flex-direction: column; gap: var(--sp-3); }
.recon-bar { display: flex; align-items: center; gap: var(--sp-3); flex-wrap: wrap; margin-top: var(--sp-2); }
.recon-date { width: 180px; }

.recon-result { margin-top: var(--sp-4); display: flex; flex-direction: column; gap: var(--sp-3); }

.summary {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: var(--sp-3);
}

.stat { padding: var(--sp-4); display: flex; flex-direction: column; gap: 4px; }
.stat strong { font-size: 18px; }
.stat-bad { color: #b3392e; }

@media (max-width: 900px) {
  .summary { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .search-input { width: 160px; }
}
</style>
