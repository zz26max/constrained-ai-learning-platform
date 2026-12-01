<script setup lang="ts">
import AppIcon from '../../components/AppIcon.vue'
</script>

<template>
  <div class="auth-layout">
    <header class="auth-brand"><AppIcon name="book" :size="22" />知学 LMS</header>
    <div class="auth-content"><slot /></div>
  </div>
</template>

<style scoped>
.auth-layout {
  display: flex;
  flex-direction: column;
  min-height: 100svh;
  background: var(--canvas);
  color: var(--ink);
}
.auth-brand {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 24px clamp(20px, 4vw, 64px);
  font-size: 19px;
  font-weight: 700;
}
.auth-content {
  width: min(380px, calc(100% - 40px));
  margin: auto;
  padding: 28px 0 clamp(40px, 12vh, 120px);
}
</style>
