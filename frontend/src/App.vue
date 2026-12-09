<script setup>
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import AppHeader from '@/components/AppHeader.vue'
import AssistantWidget from '@/components/AssistantWidget.vue'

const route = useRoute()
/** 公开分享页等场景使用独立布局，不渲染全站顶栏 */
const bare = computed(() => Boolean(route.meta.bare))
</script>

<template>
  <AppHeader v-if="!bare" />
  <main class="app-main" :class="{ 'app-main--bare': bare }">
    <router-view v-slot="{ Component }">
      <transition name="page" mode="out-in">
        <component :is="Component" />
      </transition>
    </router-view>
  </main>
  <AssistantWidget v-if="!bare" />
</template>

<style scoped>
.app-main {
  min-height: calc(100vh - var(--nav-h));
}

.app-main--bare {
  min-height: 100vh;
}
</style>
