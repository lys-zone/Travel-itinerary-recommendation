<template>
  <div class="skeleton-card">
    <div class="skeleton-cover" />
    <div class="skeleton-body">
      <div class="skeleton-line w-70" />
      <div class="skeleton-line w-45" />
    </div>
  </div>
</template>

<style scoped>
.skeleton-card {
  background: var(--surface);
  border-radius: var(--r-card);
  box-shadow: var(--shadow-1);
  overflow: hidden;
}

.skeleton-cover {
  aspect-ratio: 16 / 10;
  background: var(--surface-muted);
  animation: pulse 1.4s ease-in-out infinite;
}

.skeleton-body {
  padding: 12px 16px 15px;
  display: grid;
  gap: 8px;
}

.skeleton-line {
  height: 10px;
  border-radius: var(--r-pill);
  background: var(--surface-muted);
  animation: pulse 1.4s ease-in-out infinite;
}

.w-70 {
  width: 70%;
}

.w-45 {
  width: 45%;
}

@keyframes pulse {
  0%,
  100% {
    opacity: 1;
  }
  50% {
    opacity: 0.55;
  }
}
</style>
