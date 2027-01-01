<script setup lang="ts">
defineProps<{name: string}>()
const icons = import.meta.glob<string>('../../assets/m2/icons/*.png', {eager: true, import: 'default'})
</script>
<template>
  <img class="icon" :src="icons[`../../assets/m2/icons/${name}.png`]" alt="">
</template>
