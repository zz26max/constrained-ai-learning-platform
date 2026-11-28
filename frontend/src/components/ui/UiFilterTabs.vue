<script setup lang="ts">
defineProps<{
  items: readonly { key: string; label: string; count?: number }[]
  modelValue: string
  label: string
}>()

const emit = defineEmits<{ 'update:modelValue': [value: string] }>()

function select(item: { key: string }, event: MouseEvent): void {
  const button = event.currentTarget
  if (button instanceof HTMLElement && !window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
    button.classList.remove('is-tapping')
    void button.offsetWidth
    button.classList.add('is-tapping')
  }
  emit('update:modelValue', item.key)
}

function finishTap(event: AnimationEvent): void {
  if (event.animationName === 'filter-tab-tap') {
    (event.currentTarget as HTMLElement).classList.remove('is-tapping')
  }
}
</script>

<template>
  <nav class="filter-tabs" :aria-label="label">
    <button
      v-for="item in items"
      :key="item.key"
      type="button"
      :aria-pressed="modelValue === item.key"
      @click="select(item, $event)"
      @animationend="finishTap"
    >
      {{ item.label }}<span v-if="item.count !== undefined">{{ ` ${item.count}` }}</span>
    </button>
  </nav>
</template>
