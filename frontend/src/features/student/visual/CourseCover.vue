<script setup lang="ts">
import SubjectGlyph from './SubjectGlyph.vue'
import { subject } from './presentation'

defineProps<{ mark: string; thumbnail?: boolean }>()
</script>

<template>
  <div class="course-cover" :class="{ 'course-cover--thumbnail': thumbnail }" :data-family="subject(mark).family" aria-hidden="true">
    <SubjectGlyph :mark="mark" />
  </div>
</template>

<style scoped>
.course-cover {
  --cover-ink: var(--subject-neutral);
  --cover-surface: var(--subject-neutral-soft);
  position: relative;
  display: grid;
  place-items: center;
  overflow: hidden;
  aspect-ratio: 16 / 9;
  color: var(--cover-ink);
  background: var(--cover-surface);
}
.course-cover[data-family="code"] { --cover-ink: var(--subject-code); --cover-surface: var(--subject-code-soft); }
.course-cover[data-family="data"] { --cover-ink: var(--subject-data); --cover-surface: var(--subject-data-soft); }
.course-cover[data-family="systems"] { --cover-ink: var(--subject-systems); --cover-surface: var(--subject-systems-soft); }
.course-cover[data-family="explore"] { --cover-ink: var(--subject-explore); --cover-surface: var(--subject-explore-soft); }
.course-cover::before {
  position: absolute;
  inset: 0;
  background:
    radial-gradient(ellipse at center, var(--cover-surface) 15%, transparent 72%),
    repeating-linear-gradient(0deg, transparent 0 23px, var(--line) 23px 24px),
    repeating-linear-gradient(90deg, transparent 0 23px, var(--line) 23px 24px);
  content: '';
}
.course-cover :deep(.vx-glyph) {
  position: relative;
  display: grid;
  justify-items: center;
  gap: var(--space-2);
  color: inherit;
  font: 600 var(--fs-micro) var(--font-mono);
  letter-spacing: .08em;
}
.course-cover :deep(svg) { width: 44px; height: 44px; }
.course-cover--thumbnail {
  width: 52px;
  height: 34px;
  border-radius: var(--radius-control);
}
.course-cover--thumbnail :deep(svg) { width: 23px; height: 23px; }
.course-cover--thumbnail :deep(.vx-glyph > span) { display: none; }
</style>
