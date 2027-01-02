<template>
  <div class="editor">
    <source-tab-form class="left" :config="config" />
    <tool-bar />
    <source-tab-tools class="right" />
  </div>
</template>
<script setup lang="ts">
import bookSourceConfig from '@/config/bookSourceEditConfig'
import rssSourceConfig from '@/config/rssSourceEditConfig'
import '@/assets/sourceeditor.css'
import { useDark } from '@vueuse/core'
import type { SourceConfig } from '@/config/sourceConfig'

useDark()

const route = useRoute()
const store = useSourceStore()
const isBookSource = computed(() => !/rssSource/i.test(route.path))
const config = computed<SourceConfig>(
  () => (isBookSource.value ? bookSourceConfig : rssSourceConfig) as SourceConfig,
)

watchEffect(() => {
  document.title = isBookSource.value ? '书源管理' : '订阅源管理'
})

watch(
  isBookSource,
  (val, old) => {
    const modeChanged = store.isBookSourceMode !== val
    store.setBookSourceMode(val)
    if (old !== undefined || modeChanged) {
      store.clearEdit()
      store.setPushReturnSources([])
    }
  },
  { immediate: true },
)
</script>
<style lang="scss" scoped>
.editor {
  display: flex;
  height: 100vh;
  overflow: hidden;
  .left {
    flex: 1;
    margin-left: 20px;
  }
  .right {
    flex: 1;
    width: 360px;
    margin-right: 20px;
  }
}
</style>
