import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'
import App from './App.vue'
import router from './router'
import { setupDirectives } from './directives/permission'
import Pagination from './components/Pagination/index.vue'
import RightToolbar from './components/RightToolbar/index.vue'

const app = createApp(App)
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}
app.component('Pagination', Pagination)
app.component('RightToolbar', RightToolbar)
setupDirectives(app)
app.use(ElementPlus)
app.use(router)
app.mount('#app')
