<template>
  <el-form ref="formRef" :model="form" :rules="rules" label-width="104px" class="release-form">
    <el-alert v-if="immutable" title="非草稿发布单不可修改；需要调整时请复制为新草稿。" type="info" :closable="false" />
    <div class="form-grid">
      <el-form-item label="平台" prop="platform"><el-select v-model="form.platform" :disabled="immutable"><el-option label="iOS" value="ios"/><el-option label="Android" value="android"/><el-option label="桌面端" value="desktop"/></el-select></el-form-item>
      <el-form-item label="渠道" prop="channel"><el-input v-model="form.channel" :disabled="immutable" maxlength="32"/></el-form-item>
      <el-form-item label="发布类型"><el-radio-group v-model="form.releaseType" :disabled="immutable" @change="normalizePrimaryRole"><el-radio value="package">整包</el-radio><el-radio value="hot">热更新</el-radio></el-radio-group></el-form-item>
      <el-form-item label="版本号" prop="version"><el-input v-model="form.version" :disabled="immutable" maxlength="32"/></el-form-item>
      <el-form-item label="最低版本" :prop="form.releaseType==='package'?'minVersion':''"><el-input v-model="form.minVersion" :disabled="immutable" maxlength="32"/></el-form-item>
      <el-form-item label="更新策略"><el-checkbox v-model="form.forceUpdate" :disabled="immutable">强制更新</el-checkbox><el-checkbox v-model="form.redirectToStore" :disabled="immutable">跳转商店</el-checkbox></el-form-item>
    </div>
    <el-form-item label="标题"><el-input v-model="form.title" :disabled="immutable" maxlength="128"/></el-form-item>
    <el-form-item label="更新说明"><el-input v-model="form.content" :disabled="immutable" type="textarea" :rows="3"/></el-form-item>
    <section class="file-picker">
      <header><div><strong>发布文件</strong><small>只展示当前项目中可用的文件；整包必须有一个安装包，热更新必须有一个清单。</small></div><AwsUpload v-if="canWrite" v-hasPermi="['version:config:edit','aws:file:upload']" :context="{projectId:props.projectId}" :upload-type="form.releaseType" button-text="上传发布文件" @uploaded="uploadedFile"/><el-button v-if="!immutable" :loading="loadingFiles" @click="loadFiles">刷新文件</el-button></header>
      <el-table :data="availableFiles" height="230" empty-text="当前项目没有可用于发布的文件">
        <el-table-column width="54"><template #default="{row}"><el-checkbox :model-value="!!selected(row.id)" :disabled="immutable||(!selected(row.id)&&row.status!=='AVAILABLE')" @change="toggleFile(row)"/></template></el-table-column>
        <el-table-column label="文件" min-width="200"><template #default="{row}"><strong>{{row.displayName}}</strong><small>#{{row.id}} · {{formatBytes(row.sizeBytes)}}</small><el-tag v-if="row.status!=='AVAILABLE'" size="small" type="danger">{{fileStatusLabel(row.status)}}</el-tag></template></el-table-column>
        <el-table-column label="角色" width="145"><template #default="{row}"><el-select v-if="selected(row.id)" :model-value="selected(row.id)?.fileRole" :disabled="immutable" @update:model-value="setRole(row.id,$event)"><el-option v-for="role in roles" :key="role" :label="roleLabels[role]" :value="role"/></el-select><span v-else>—</span></template></el-table-column>
        <el-table-column label="必须" width="84"><template #default="{row}"><el-switch v-if="selected(row.id)" :model-value="selected(row.id)?.requiredFlag" :disabled="immutable" @update:model-value="setRequired(row.id,$event)"/></template></el-table-column>
        <el-table-column label="现有引用" min-width="160"><template #default="{row}"><template v-if="row.references?.length"><el-tag v-for="reference in row.references" :key="`${reference.releaseId}-${reference.fileRole}`" size="small" class="reference-tag">{{reference.releaseNo}} · {{reference.fileRole}}</el-tag></template><span v-else>—</span></template></el-table-column>
      </el-table>
      <div class="pager"><el-pagination v-model:current-page="filePage" :page-size="filePageSize" :total="fileTotal" layout="prev, pager, next, total" @current-change="loadFiles"/></div>
    </section>
    <div class="actions"><el-button @click="$emit('cancelled')">关闭</el-button><el-button v-if="canWrite" type="primary" :loading="saving" @click="save(false)">保存草稿</el-button><el-button v-if="canPublish" type="success" :loading="saving" @click="save(true)">保存并发布</el-button></div>
  </el-form>
</template>

<script setup lang="ts">
import AwsUpload from '@/components/AwsUpload/index.vue'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch, type PropType } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { createRelease, listReleases, publishRelease, updateRelease } from '@/api/aws/release'
import { getReleaseFile as getFile, listReleaseFiles as listFiles } from '@/api/version/workspace'
import { useAuthStore } from '@/stores/auth'
import type { AwsFileObject, AwsRelease, AwsReleaseInput, FileReference, FileRole, FileStatus } from '@/types/aws'

const props=defineProps({projectId:{type:Number,required:true},release:{type:Object as PropType<AwsRelease>}})
const emit=defineEmits<{saved:[releaseId:number];published:[releaseId:number];cancelled:[]}>()
const auth=useAuthStore()
interface ReleaseCandidate extends AwsFileObject { references?: FileReference[]; unavailableReason?: string }
const formRef=ref<FormInstance>(),saving=ref(false),loadingFiles=ref(false),availableFiles=ref<ReleaseCandidate[]>([]),candidateCache=ref(new Map<number,ReleaseCandidate>()),filePage=ref(1),filePageSize=ref(20),fileTotal=ref(0),persistedId=ref<number>()
let filesController:AbortController|undefined,saveController:AbortController|undefined,generation=0,saveGeneration=0,disposed=false
const blank=():AwsReleaseInput=>({projectId:props.projectId,platform:'android',channel:'stable',releaseType:'package',version:'',minVersion:'',forceUpdate:false,redirectToStore:false,title:'',content:'',files:[]})
const form=reactive<AwsReleaseInput>(blank())
const immutable=computed(()=>!!props.release&&props.release.status!=='DRAFT')
const canWrite=computed(()=>!immutable.value&&(auth.hasPermission(props.release?'aws:release:edit':'aws:release:add')||auth.hasPermission(props.release?'version:config:edit':'version:config:add')))
const canPublish=computed(()=>canWrite.value&&(auth.hasPermission('aws:release:publish')||auth.hasPermission('version:config:publish')))
const roles:FileRole[]=['PACKAGE','MANIFEST','RESOURCE','ATTACHMENT']
const roleLabels:Record<FileRole,string>={PACKAGE:'安装包',MANIFEST:'清单',RESOURCE:'资源',ATTACHMENT:'附件'}
const rules:FormRules={platform:[{required:true,message:'请选择平台'}],channel:[{required:true,message:'请输入渠道'}],version:[{required:true,message:'请输入版本号'}],minVersion:[{validator:(_:unknown,value:string|undefined,done:(error?:Error)=>void)=>form.releaseType==='package'&&!value?.trim()?done(new Error('整包发布必须填写最低版本')):done()}]}

function hydrate(){persistedId.value=props.release?.id;candidateCache.value=new Map();Object.assign(form,blank(),props.release?{projectId:props.release.projectId,platform:props.release.platform,channel:props.release.channel,releaseType:props.release.releaseType,version:props.release.version,minVersion:props.release.minVersion||'',forceUpdate:props.release.forceUpdate,redirectToStore:props.release.redirectToStore,title:props.release.title||'',content:props.release.content||'',files:props.release.files.map(x=>({...x}))}:{})}
function selected(id:number){return form.files.find(x=>x.fileId===id)}
function toggleFile(file:AwsFileObject){const at=form.files.findIndex(x=>x.fileId===file.id);if(at>=0){form.files.splice(at,1);return}if(file.status!=='AVAILABLE'){ElMessage.warning('回收、删除或失败的文件不能加入发布单');return}const primary=form.releaseType==='package'?'PACKAGE':'MANIFEST';form.files.push({fileId:file.id,fileRole:form.files.some(x=>x.fileRole===primary)?'RESOURCE':primary,sortOrder:form.files.length,requiredFlag:true})}
function setRole(fileId:number,role:FileRole){const link=selected(fileId);if(link){link.fileRole=role;enforceSinglePrimary(fileId)}}
function setRequired(fileId:number,value:boolean){const link=selected(fileId);if(link)link.requiredFlag=value}
function enforceSinglePrimary(fileId:number){const current=selected(fileId),primary=form.releaseType==='package'?'PACKAGE':'MANIFEST';if(current?.fileRole!==primary)return;form.files.forEach(x=>{if(x.fileId!==fileId&&x.fileRole===primary)x.fileRole='RESOURCE'})}
function normalizePrimaryRole(){const primary:FileRole=form.releaseType==='package'?'PACKAGE':'MANIFEST',other:FileRole=form.releaseType==='package'?'MANIFEST':'PACKAGE';form.files.forEach(x=>{if(x.fileRole===other)x.fileRole='RESOURCE'});if(form.files.length&&!form.files.some(x=>x.fileRole===primary))form.files[0].fileRole=primary}
async function loadFiles(){filesController?.abort();const controller=new AbortController(),run=++generation;filesController=controller;loadingFiles.value=true;try{const response=await listFiles({projectId:props.projectId,status:'AVAILABLE',page:filePage.value,pageSize:filePageSize.value},controller.signal);const currentIds=(props.release?.files||[]).map(link=>link.fileId),pageById=new Map(response.data.items.map(file=>[file.id,file])),ids=[...new Set([...currentIds,...response.data.items.map(file=>file.id)])];const details=await Promise.allSettled(ids.map(id=>getFile(id,controller.signal)));if(disposed||controller.signal.aborted||run!==generation)return;const cache=new Map(candidateCache.value);details.forEach((result,index)=>{const id=ids[index],fallback=pageById.get(id),candidate:ReleaseCandidate=result.status==='fulfilled'?{...result.value.data}:{id,projectId:props.projectId,folderId:fallback?.folderId??0,displayName:fallback?.displayName||`文件 #${id}（详情不可用）`,contentType:fallback?.contentType??null,sizeBytes:fallback?.sizeBytes??null,status:'FAILED',unavailableReason:'文件详情读取失败'};cache.set(id,candidate)});candidateCache.value=cache;const visibleIds=[...new Set([...currentIds,...form.files.map(link=>link.fileId),...response.data.items.map(file=>file.id)])];availableFiles.value=visibleIds.map(id=>cache.get(id)).filter((file):file is ReleaseCandidate=>!!file);fileTotal.value=response.data.total}catch(error){if(!controller.signal.aborted)throw error}finally{if(run===generation)loadingFiles.value=false}}
function validateFiles(){const primary=form.releaseType==='package'?'PACKAGE':'MANIFEST';if(form.files.filter(x=>x.fileRole===primary).length!==1){ElMessage.warning(`请选择且仅选择一个${roleLabels[primary]}`);return false}const unavailable=form.files.find(link=>candidateCache.value.get(link.fileId)?.status!=='AVAILABLE');if(unavailable){ElMessage.warning(`文件 #${unavailable.fileId} 已回收、删除或不可访问，请移除后再保存或发布`);return false}return true}
function dialogCancelled(error:unknown){return error==='cancel'||error==='close'}
async function confirmReplacement(id:number|undefined,signal:AbortSignal){let page=1,total=0;do{const active=await listReleases({projectId:props.projectId,platform:form.platform,channel:form.channel,page,pageSize:200},signal);total=active.data.total;const replaced=active.data.items.find(x=>x.status==='PUBLISHED'&&x.releaseType===form.releaseType&&x.id!==id);if(replaced){try{await ElMessageBox.confirm(`发布后将下线同平台、同渠道、同发布类型的活动版本 ${replaced.version}。继续发布？`,'替换活动发布维度',{type:'warning',confirmButtonText:'确认替换并发布'});return true}catch(error){if(dialogCancelled(error))return false;throw error}}if(!active.data.items.length)return true;page++}while((page-1)*200<total&&!signal.aborted);return true}
async function save(andPublish:boolean){if(saving.value||!await formRef.value?.validate().catch(()=>false)||disposed||!validateFiles())return;saveController?.abort();const controller=new AbortController(),run=++saveGeneration;saveController=controller;saving.value=true;try{form.projectId=props.projectId;form.files.forEach((x,index)=>x.sortOrder=index);if(andPublish&&!await confirmReplacement(persistedId.value,controller.signal))return;if(disposed||controller.signal.aborted||run!==saveGeneration)return;const response=persistedId.value?await updateRelease(persistedId.value,{...form,files:form.files.map(x=>({...x}))},controller.signal):await createRelease({...form,files:form.files.map(x=>({...x}))},controller.signal);if(disposed||controller.signal.aborted||run!==saveGeneration)return;persistedId.value=response.data.id;if(andPublish){const published=await publishRelease(response.data.id,controller.signal);if(disposed||controller.signal.aborted||run!==saveGeneration)return;emit('published',published.data.id);ElMessage.success('发布成功')}else{emit('saved',response.data.id);ElMessage.success('草稿已保存')}}catch(error){if(!controller.signal.aborted)throw error}finally{if(run===saveGeneration)saving.value=false}}
let uploadSelectionController:AbortController|undefined
async function uploadedFile(result:{fileId:number;projectId:number}){
  if(disposed||!canWrite.value||result.projectId!==props.projectId)return
  uploadSelectionController?.abort()
  const controller=new AbortController();uploadSelectionController=controller
  try{
    const response=await getFile(result.fileId,controller.signal)
    if(disposed||controller.signal.aborted||!canWrite.value||result.projectId!==props.projectId)return
    const file=response.data
    if(file.projectId!==props.projectId||file.status!=='AVAILABLE'){ElMessage.warning('上传文件尚不可用，请刷新文件列表');return}
    const cache=new Map(candidateCache.value);cache.set(file.id,file);candidateCache.value=cache
    const primary=form.releaseType==='package'?'PACKAGE':'MANIFEST'
    form.files=form.files.filter(link=>link.fileRole!==primary&&link.fileId!==file.id)
    form.files.push({fileId:file.id,fileRole:primary,sortOrder:form.files.length,requiredFlag:true})
    availableFiles.value=[file,...availableFiles.value.filter(item=>item.id!==file.id)]
    filePage.value=1
    await loadFiles()
  }catch(error){if(!controller.signal.aborted)ElMessage.error(error instanceof Error?error.message:'文件已上传，请刷新后选择文件')}
}
function formatBytes(value:number|null){if(value==null)return '待确认';if(value<1024)return `${value} B`;if(value<1024*1024)return `${(value/1024).toFixed(1)} KiB`;return `${(value/1024/1024).toFixed(1)} MiB`}
function fileStatusLabel(status:FileStatus){return ({UPLOADING:'上传中',AVAILABLE:'可用',RECYCLED:'回收站',DELETING:'删除中',DELETED:'已删除',FAILED:'失败'} as Record<FileStatus,string>)[status]||status}
watch(()=>props.release,hydrate,{deep:true});watch(()=>props.projectId,()=>{hydrate();filePage.value=1;void loadFiles()})
onMounted(()=>{hydrate();void loadFiles()});onBeforeUnmount(()=>{disposed=true;uploadSelectionController?.abort();generation++;saveGeneration++;filesController?.abort();saveController?.abort()})
defineExpose({form,persistedId,candidateCache,filePage,save,loadFiles,uploadedFile,selected,toggleFile,normalizePrimaryRole})
</script>

<style scoped>
.release-form{padding-top:4px}.form-grid{display:grid;grid-template-columns:1fr 1fr;gap:0 20px;margin-top:16px}.form-grid :deep(.el-select){width:100%}.file-picker{border:1px solid #d9e2ef;border-radius:10px;overflow:hidden}.file-picker>header{display:flex;justify-content:space-between;align-items:center;padding:14px 16px;background:#f6f9fd}.file-picker small,.el-table small{display:block;color:#708197;margin-top:4px}.pager{display:flex;justify-content:flex-end;padding:10px}.actions{display:flex;justify-content:flex-end;gap:8px;margin-top:18px}@media(max-width:760px){.form-grid{grid-template-columns:1fr}}
</style>
