<script setup>
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { applyRefund } from '@/api/order'
import { yuan } from '@/utils/money'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  orderNo: { type: String, required: true },
  payAmountCent: { type: Number, default: 0 },
})
const emit = defineEmits(['update:modelValue', 'submitted'])

const reason = ref('')
const submitting = ref(false)

watch(() => props.modelValue, (visible) => {
  if (visible) {
    reason.value = ''
  }
})

function close() {
  emit('update:modelValue', false)
}

async function submit() {
  submitting.value = true
  try {
    await applyRefund(props.orderNo, { reason: reason.value.trim() || undefined })
    ElMessage.success('退款成功')
    emit('submitted')
    close()
  } catch (e) {
    ElMessage.error(e.message || '退款申请失败')
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    title="申请退款"
    width="420px"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="form">
      <p class="meta">本次退款将按实付金额全额退回，不支持修改金额。</p>
      <p class="amount num">退款金额 ¥{{ yuan(payAmountCent) }}</p>
      <label class="field">
        <span class="label">退款原因（选填）</span>
        <el-input v-model="reason" type="textarea" :rows="3" maxlength="255" show-word-limit
                  placeholder="例如：行程变更" />
      </label>
    </div>
    <template #footer>
      <button class="btn btn--ghost" type="button" @click="close">取消</button>
      <button class="btn btn--danger" type="button" :disabled="submitting" @click="submit">
        {{ submitting ? '提交中…' : '确认全额退款' }}
      </button>
    </template>
  </el-dialog>
</template>

<style scoped>
.form { display: flex; flex-direction: column; gap: var(--sp-3); }
.field { display: flex; flex-direction: column; gap: var(--sp-2); margin-top: var(--sp-2); }
.label { font-size: var(--fs-body); font-weight: 600; }
.amount { font-size: 22px; font-weight: 600; }
</style>
