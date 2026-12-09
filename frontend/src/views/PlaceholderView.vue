<script setup>
import { useRoute } from 'vue-router'

const route = useRoute()
</script>

<template>
  <section class="page placeholder">
    <p class="meta step">{{ route.meta.step }} · 待实现</p>
    <h1 class="display">{{ route.meta.title }}</h1>
    <p class="body desc">{{ route.meta.desc }}</p>
  </section>
</template>

<style scoped>
.placeholder {
  padding-top: 64px;
}

.step {
  color: var(--ink-3);
  margin-bottom: var(--sp-3);
}

.desc {
  margin-top: var(--sp-3);
  max-width: 560px;
}
</style>
