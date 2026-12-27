<template>
  <section class="chart-samples" data-testid="chart-samples">
    <p class="hint" data-testid="chart-boundary">
      下面三张图是查询结果的展示样例，不是从文档图片里识别出的柱状图、折线图或饼图。
    </p>
    <div class="sample-grid">
      <figure data-testid="chart-sample-bar" class="chart-card">
        <figcaption>柱状图样例</figcaption>
        <v-chart class="chart" :option="barOption" autoresize />
      </figure>
      <figure data-testid="chart-sample-line" class="chart-card">
        <figcaption>折线图样例</figcaption>
        <v-chart class="chart" :option="lineOption" autoresize />
      </figure>
      <figure data-testid="chart-sample-pie" class="chart-card">
        <figcaption>饼图样例</figcaption>
        <v-chart class="chart" :option="pieOption" autoresize />
      </figure>
    </div>
  </section>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import * as echarts from 'echarts'
import VChart from 'vue-echarts'

// Ensure full echarts build is linked (avoids Vite "echarts/core" resolve misses)
void echarts

const dark = ref(document.documentElement.classList.contains('dark'))
let observer
onMounted(() => {
  observer = new MutationObserver(() => {
    dark.value = document.documentElement.classList.contains('dark')
  })
  observer.observe(document.documentElement, { attributes: true, attributeFilter: ['class'] })
})
onUnmounted(() => observer?.disconnect())

const axisColor = computed(() => (dark.value ? '#8490a8' : '#8b93a7'))
const splitColor = computed(() => (dark.value ? 'rgba(52,59,80,0.8)' : 'rgba(213,218,230,0.9)'))
const textColor = computed(() => (dark.value ? '#f4f6fb' : '#1a1d26'))

const barOption = computed(() => ({
  backgroundColor: 'transparent',
  tooltip: { trigger: 'axis' },
  grid: { left: 36, right: 12, top: 24, bottom: 28 },
  xAxis: {
    type: 'category',
    data: ['甲', '乙', '丙'],
    axisLabel: { color: axisColor.value },
    axisLine: { lineStyle: { color: splitColor.value } }
  },
  yAxis: {
    type: 'value',
    axisLabel: { color: axisColor.value },
    splitLine: { lineStyle: { color: splitColor.value, type: 'dashed' } }
  },
  series: [
    {
      type: 'bar',
      data: [30, 50, 20],
      barWidth: '42%',
      itemStyle: {
        borderRadius: [6, 6, 0, 0],
        color: {
          type: 'linear',
          x: 0, y: 0, x2: 0, y2: 1,
          colorStops: [
            { offset: 0, color: '#8b95ff' },
            { offset: 1, color: '#5b6cff' }
          ]
        }
      }
    }
  ]
}))

const lineOption = computed(() => ({
  backgroundColor: 'transparent',
  tooltip: { trigger: 'axis' },
  grid: { left: 36, right: 12, top: 24, bottom: 28 },
  xAxis: {
    type: 'category',
    data: ['一月', '二月', '三月', '四月'],
    boundaryGap: false,
    axisLabel: { color: axisColor.value },
    axisLine: { lineStyle: { color: splitColor.value } }
  },
  yAxis: {
    type: 'value',
    axisLabel: { color: axisColor.value },
    splitLine: { lineStyle: { color: splitColor.value, type: 'dashed' } }
  },
  series: [
    {
      type: 'line',
      smooth: true,
      symbol: 'circle',
      symbolSize: 7,
      data: [10, 18, 14, 22],
      lineStyle: { width: 2.5, color: '#8b5cf6' },
      itemStyle: { color: '#8b5cf6' },
      areaStyle: {
        color: {
          type: 'linear',
          x: 0, y: 0, x2: 0, y2: 1,
          colorStops: [
            { offset: 0, color: 'rgba(139,92,246,0.35)' },
            { offset: 1, color: 'rgba(139,92,246,0.02)' }
          ]
        }
      }
    }
  ]
}))

const pieOption = computed(() => ({
  backgroundColor: 'transparent',
  tooltip: { trigger: 'item' },
  legend: {
    bottom: 0,
    textStyle: { color: textColor.value, fontSize: 11 }
  },
  series: [
    {
      type: 'pie',
      radius: ['42%', '68%'],
      center: ['50%', '44%'],
      avoidLabelOverlap: true,
      itemStyle: { borderRadius: 6, borderColor: dark.value ? '#1c2030' : '#fff', borderWidth: 2 },
      label: { show: false },
      data: [
        { name: '甲', value: 50, itemStyle: { color: '#5b6cff' } },
        { name: '乙', value: 30, itemStyle: { color: '#34d399' } },
        { name: '丙', value: 20, itemStyle: { color: '#fbbf24' } }
      ]
    }
  ]
}))
</script>

<style scoped>
.chart-samples { margin-top: 0; padding-top: 4px; }
.hint { color: var(--mda-text-muted); margin: 0 0 10px; font-size: 12px; }
.sample-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}
.chart-card {
  margin: 0;
  padding: 10px 10px 6px;
  background: var(--mda-bg-elevated);
  border: 1px solid var(--mda-border);
  border-radius: 12px;
  box-shadow: var(--mda-shadow-sm);
}
figcaption {
  margin: 0 0 4px;
  font-weight: 650;
  font-size: 12px;
  color: var(--mda-text-secondary);
}
.chart { height: 160px; width: 100%; }
@media (max-width: 800px) {
  .sample-grid { grid-template-columns: 1fr; }
  .chart { height: 180px; }
}
</style>
