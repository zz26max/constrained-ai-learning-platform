<script setup lang="ts">
import { computed } from 'vue'
import AlignLeft from 'kubai-icons-vue/line/icons/align-left'
import ArrowRight from 'kubai-icons-vue/line/icons/arrow-right'
import Bell from 'kubai-icons-vue/line/icons/bell'
import BookOpen from 'kubai-icons-vue/line/icons/book-open'
import Braces from 'kubai-icons-vue/line/icons/braces'
import CalendarDays from 'kubai-icons-vue/line/icons/calendar-days'
import ChartBar from 'kubai-icons-vue/line/icons/chart-bar'
import CircleHelp from 'kubai-icons-vue/line/icons/circle-help'
import Clipboard from 'kubai-icons-vue/line/icons/clipboard'
import Code from 'kubai-icons-vue/line/icons/code'
import FileText from 'kubai-icons-vue/line/icons/file-text'
import Grid from 'kubai-icons-vue/line/icons/grid'
import Home from 'kubai-icons-vue/line/icons/home'
import List from 'kubai-icons-vue/line/icons/list'
import LogOut from 'kubai-icons-vue/line/icons/log-out'
import Menu from 'kubai-icons-vue/line/icons/menu'
import Palette from 'kubai-icons-vue/line/icons/palette'
import Search from 'kubai-icons-vue/line/icons/search'
import X from 'kubai-icons-vue/line/icons/x'

const props = withDefaults(defineProps<{
  name: string
  size?: number
  trigger?: 'hover' | 'parent' | 'none'
}>(), { size: 20, trigger: 'none' })

const icons = {
  alignLeft: AlignLeft,
  home: Home,
  book: BookOpen,
  braces: Braces,
  clipboard: Clipboard,
  code: Code,
  fileText: FileText,
  palette: Palette,
  chart: ChartBar,
  calendar: CalendarDays,
  bell: Bell,
  help: CircleHelp,
  menu: Menu,
  logout: LogOut,
  close: X,
  search: Search,
  grid: Grid,
  list: List,
  arrowRight: ArrowRight,
}
const activeIcon = computed(() => icons[props.name as keyof typeof icons] ?? BookOpen)
const panelPaths: Record<string, string> = {
  plus: 'M12 5v14 M5 12h14',
  spark: 'm12 3 1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8L12 3Z M19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8L19 16Z',
  panelLeftClose: 'M3 4h18v16H3z M9 4v16 M15 9l-3 3 3 3',
  panelLeftOpen: 'M3 4h18v16H3z M9 4v16 M12 9l3 3-3 3',
  play: 'm9 6 9 6-9 6V6Z',
  expand: 'M8 4H4v4 M16 4h4v4 M20 16v4h-4 M4 16v4h4',
  shrink: 'M4 8h4V4 M20 8h-4V4 M16 20v-4h4 M8 20v-4H4',
}
</script>

<template>
  <component v-if="!panelPaths[name]" :is="activeIcon" :size="size" :stroke-width="1.6" :trigger="trigger" />
  <svg v-else :width="size" :height="size" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <path :d="panelPaths[name]" />
  </svg>
</template>
