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
/* 生成式封面：学科色相的坐标纸 + 右上光晕 + 左侧色脊，标本签承载图形 */
.course-cover {
  --cover-ink: var(--subject-neutral);
  --cover-surface: var(--subject-neutral-soft);
  position: relative;
  display: grid;
  place-items: center;
  overflow: hidden;
  aspect-ratio: 16 / 9;
  color: var(--cover-ink);
  background:
    radial-gradient(120% 95% at 88% -12%, color-mix(in srgb, var(--cover-ink) 22%, transparent), transparent 62%),
    repeating-linear-gradient(0deg, transparent 0 22px, color-mix(in srgb, var(--cover-ink) 9%, transparent) 22px 23px),
    repeating-linear-gradient(90deg, transparent 0 22px, color-mix(in srgb, var(--cover-ink) 9%, transparent) 22px 23px),
    var(--cover-surface);
}
.course-cover[data-family="code"] { --cover-ink: var(--subject-code); --cover-surface: var(--subject-code-soft); }
.course-cover[data-family="data"] { --cover-ink: var(--subject-data); --cover-surface: var(--subject-data-soft); }
.course-cover[data-family="systems"] { --cover-ink: var(--subject-systems); --cover-surface: var(--subject-systems-soft); }
.course-cover[data-family="explore"] { --cover-ink: var(--subject-explore); --cover-surface: var(--subject-explore-soft); }
.course-cover::after {
  position: absolute;
  inset-block: 0;
  inset-inline-start: 0;
  width: 4px;
  background: var(--cover-ink);
  content: '';
}
.course-cover :deep(.vx-glyph) {
  position: relative;
  display: grid;
  justify-items: center;
  gap: var(--space-2);
  padding: 10px 16px;
  border: 1px solid color-mix(in srgb, var(--cover-ink) 28%, transparent);
  border-radius: var(--radius-control);
  background: var(--surface);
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
.course-cover--thumbnail::after { width: 3px; }
.course-cover--thumbnail :deep(svg) { width: 23px; height: 23px; }
.course-cover--thumbnail :deep(.vx-glyph) { padding: 0; border: 0; background: none; }
.course-cover--thumbnail :deep(.vx-glyph > span) { display: none; }
</style>