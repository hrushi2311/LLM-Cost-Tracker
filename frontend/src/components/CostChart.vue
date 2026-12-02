<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { BarController, BarElement, CategoryScale, Chart, LinearScale, Tooltip } from 'chart.js'
import { money } from '../lib/format'

Chart.register(BarController, BarElement, CategoryScale, LinearScale, Tooltip)

export interface ChartSeries {
  label: string
  color: string
  values: number[]
}

const props = defineProps<{ labels: string[]; series: ChartSeries[]; title: string }>()

const canvas = ref<HTMLCanvasElement | null>(null)
let chart: Chart | null = null

function render() {
  if (!canvas.value) return
  const data = {
    labels: props.labels,
    datasets: props.series.map((s) => ({
      label: s.label,
      data: s.values,
      backgroundColor: s.color,
      borderColor: '#ffffff',
      borderWidth: { top: 1, bottom: 0, left: 0, right: 0 },
      borderSkipped: false,
      borderRadius: 2,
      maxBarThickness: 64,
    })),
  }
  if (chart) {
    chart.data = data
    chart.update()
    return
  }
  chart = new Chart(canvas.value, {
    type: 'bar',
    data,
    options: {
      responsive: true,
      maintainAspectRatio: false,
      animation: false,
      interaction: { mode: 'index', intersect: false },
      scales: {
        x: { stacked: true, grid: { display: false }, ticks: { color: '#5f5e5a', font: { size: 11 } } },
        y: {
          stacked: true,
          border: { display: false },
          grid: { color: '#eceae4' },
          ticks: { color: '#5f5e5a', font: { size: 11 }, callback: (v) => money(Number(v)) },
        },
      },
      plugins: {
        legend: { display: false },
        tooltip: {
          callbacks: { label: (ctx) => ` ${ctx.dataset.label}: ${money(Number(ctx.raw))}` },
          filter: (item) => Number(item.raw) > 0,
        },
      },
    },
  })
}

onMounted(render)
watch(() => [props.labels, props.series], render, { deep: true })
onBeforeUnmount(() => chart?.destroy())
</script>

<template>
  <div class="chart" role="img" :aria-label="title">
    <canvas ref="canvas"></canvas>
  </div>
</template>

<style scoped>
.chart { position: relative; height: 240px; }
</style>
