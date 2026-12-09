<script setup>
import { computed } from 'vue'

const props = defineProps({
  page: { type: Number, required: true },
  pageCount: { type: Number, required: true },
  total: { type: Number, default: 0 },
  disabled: { type: Boolean, default: false },
})

const emit = defineEmits(['change'])

const canPrev = computed(() => props.page > 1 && !props.disabled)
const canNext = computed(() => props.page < props.pageCount && !props.disabled)

function go(next) {
  const target = Math.min(Math.max(1, next), props.pageCount)
  if (target === props.page) return
  emit('change', target)
}
</script>

<template>
  <nav v-if="pageCount > 1" class="pager" aria-label="分页">
    <button class="btn btn--ghost" type="button" :disabled="!canPrev" @click="go(page - 1)">
      上一页
    </button>
    <span class="meta num pager-info">
      第 {{ page }} / {{ pageCount }} 页<span v-if="total"> · 共 {{ total }} 条</span>
    </span>
    <button class="btn btn--ghost" type="button" :disabled="!canNext" @click="go(page + 1)">
      下一页
    </button>
  </nav>
</template>

<style scoped>
.pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--sp-4);
  margin-top: var(--sp-6);
}

.pager .btn {
  height: 34px;
  padding: 0 var(--sp-4);
}

.pager .btn:disabled {
  opacity: 0.4;
  cursor: default;
}

.pager-info {
  min-width: 130px;
  text-align: center;
}

@media (pointer: coarse) {
  .pager .btn {
    height: 44px;
  }
}
</style>
