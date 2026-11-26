<script setup lang="ts">
withDefaults(defineProps<{ name: string; size?: number }>(), { size: 20 })
const paths: Record<string, string> = {
  home: 'm3 10 9-7 9 7v10H3z M9 20v-7h6v7',
  book: 'M4 3h16v18H4z M8 3v18 M11 7h6 M11 11h6',
  clipboard: 'M8 5H5v16h14V5h-3 M9 3h6v4H9z M8 12h8 M8 16h6',
  chart: 'M4 20V10 M10 20V4 M16 20v-8 M22 20H2',
  calendar: 'M3 5h18v16H3z M7 2v6 M17 2v6 M3 10h18',
  bell: 'M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9 M10 21h4',
  help: 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18 M9.5 9a2.5 2.5 0 1 1 3.8 2.1c-.8.5-1.3 1-1.3 1.9 M12 17h.01',
  menu: 'M4 6h16 M4 12h16 M4 18h16',
  panelLeftClose: 'M3 4h18v16H3z M9 4v16 M15 9l-3 3 3 3',
  panelLeftOpen: 'M3 4h18v16H3z M9 4v16 M12 9l3 3-3 3',
  logout: 'M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4 M16 17l5-5-5-5 M21 12H9',
  close: 'm6 6 12 12 M18 6 6 18',
  search: 'M15.5 15.5 21 21 M17 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0Z',
  grid: 'M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M14 14h6v6h-6z',
  list: 'M9 6h11 M9 12h11 M9 18h11 M4 6h1 M4 12h1 M4 18h1',
  arrowRight: 'M4 12h15m-6-6 6 6-6 6',
}
</script>
<template><svg :width="size" :height="size" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path :d="paths[name] || paths.book" /></svg></template>
