import { createWebHashHistory, createRouter } from 'vue-router'
import { sourceRoutes } from './sourceRouter'

const router = createRouter({
  //   history: createWebHistory(process.env.BASE_URL),
  history: createWebHashHistory(),
  routes: sourceRoutes,
})

export default router
