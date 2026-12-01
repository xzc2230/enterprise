package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import com.ruoyi.version.service.VersionCacheService;
import com.ruoyi.version.domain.vo.ClientVersionResponse;
import org.springframework.test.web.servlet.ResultActions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AwsReleaseServiceTest extends ProjectHttpFixture {
    private static final String RELEASE = "/api/aws/releases";
    @SpyBean VersionCacheService cache;
    @Autowired ReleaseCacheEvictions evictions;

    long external(long project, String name) {
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,origin,external_url,status,created_by,updated_by)
                SELECT p.id,f.id,p.storage_config_id,?,'EXTERNAL',?,'AVAILABLE','fixture','fixture'
                FROM tb_storage_project p JOIN tb_file_folder f ON f.root_project=p.id WHERE p.id=?
                """,name,"https://cdn.example/" + name,project);
        return jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=? AND display_name=?",Long.class,project,name);
    }

    Map<String,Object> file(long id,String role) {
        return Map.of("fileId",id,"fileRole",role,"sortOrder",0,"requiredFlag",true);
    }

    Map<String,Object> draft(long project,List<?> files) {
        return Map.of("projectId",project,"platform","android","channel","stable","releaseType","package",
                "version","2","minVersion","1","files",files);
    }

    ResultActions create(Map<String,Object> body) throws Exception {
        return mvc.perform(post(RELEASE).header("Authorization",token).contentType("application/json")
                .content(json.writeValueAsBytes(body)));
    }

    JsonNode result(ResultActions action) throws Exception {
        return json.readTree(action.andReturn().getResponse().getContentAsByteArray()).get("data");
    }

    ResultActions transition(long id,String op) throws Exception {
        return mvc.perform(post(RELEASE + "/" + id + "/" + op).header("Authorization",token));
    }

    ResultActions client() throws Exception {
        return mvc.perform(get("/api/v1/version").param("merchantNo",merchant).param("platform","android").param("channel","stable"));
    }

    @Test void defaultProjectCreationAndDeletionImmediatelySwitchTheLegacyReadSource() throws Exception {
        jdbc.update("""
                INSERT INTO tb_version_config(merchant_no,platform,channel,config_type,version,download_url,status)
                VALUES (?,'android','stable','package','1','/old','published')
                """,merchant);
        client().andExpect(jsonPath("$.data.package.url").value("/old"));
        long project=created().get("id").asLong();
        client().andExpect(jsonPath("$.data.package").doesNotExist());
        mvc.perform(delete(ROUTE+"/"+project).header("Authorization",token)).andExpect(status().isNoContent());
        client().andExpect(jsonPath("$.data.package.url").value("/old"));
    }

    @Test void invalidationWaitsForAnAlreadyLoadingOldResponse() throws Exception {
        var loading=new CountDownLatch(1);
        var finishLoad=new CountDownLatch(1);
        try (var pool=Executors.newFixedThreadPool(2)) {
            var reader=pool.submit(()->cache.getOrLoad(merchant,"ios","race",()->{
                loading.countDown();
                try { finishLoad.await(5,TimeUnit.SECONDS); }
                catch (InterruptedException e) { throw new IllegalStateException(e); }
                return new ClientVersionResponse();
            },()->false));
            assertThat(loading.await(5,TimeUnit.SECONDS)).isTrue();
            var evicting=new CountDownLatch(1);
            var writer=pool.submit(()->{
                evicting.countDown();
                cache.evictClientVersion(merchant,"ios","race");
            });
            try {
                assertThat(evicting.await(5,TimeUnit.SECONDS)).isTrue();
                org.junit.jupiter.api.Assertions.assertThrows(TimeoutException.class,()->writer.get(250,TimeUnit.MILLISECONDS));
            } finally { finishLoad.countDown(); }
            reader.get(5,TimeUnit.SECONDS);
            writer.get(5,TimeUnit.SECONDS);
            var refreshed=new ClientVersionResponse();
            refreshed.setHot(new ClientVersionResponse.HotVersion());
            assertThat(cache.getOrLoad(merchant,"ios","race",()->refreshed,()->false).getHot()).isNotNull();
        }
    }

    @Test void clientReadsOnlyItsDefaultProjectAndRetriesFailedPostCommitEviction() throws Exception {
        long project=created().get("id").asLong();
        long other=result(createProject(merchant,"other").andExpect(status().isCreated())).get("id").asLong();
        long alternate=result(create(draft(other,List.of(file(external(other,"other.apk"),"PACKAGE"))))
                .andExpect(status().isCreated())).get("id").asLong();
        transition(alternate,"publish").andExpect(status().isOk());
        client().andExpect(jsonPath("$.data.package").doesNotExist());
        long primary=external(project,"primary.apk");
        long id=result(create(draft(project,List.of(file(primary,"PACKAGE")))).andExpect(status().isCreated())).get("id").asLong();
        doThrow(new IllegalStateException("redis unavailable")).doCallRealMethod().when(cache)
                .evictClientVersion(merchant,"android","stable");
        transition(id,"publish").andExpect(status().isOk()).andExpect(jsonPath("$.data.files[0].fileId").value(primary));
        assertThat(jdbc.queryForObject("""
                SELECT status FROM tb_file_operation_task WHERE business_id=? AND operation='release.evict'
                """,String.class,id)).isEqualTo("RETRY");
        jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=NOW() WHERE business_id=? AND operation='release.evict'",id);
        evictions.retry();
        // Deprecated administration keeps recording old-table edits. An imported/assigned
        // project has a single publication authority for client responses.
        jdbc.update("""
                INSERT INTO tb_version_config(merchant_no,platform,channel,config_type,version,download_url,status)
                VALUES (?,'android','stable','package','legacy-edit','/legacy-edit','published')
                """,merchant);
        client().andExpect(jsonPath("$.data.package.url").value("https://cdn.example/primary.apk"));
        edit(project,Map.of("projectName","App","status","DISABLED")).andExpect(status().isOk());
        client().andExpect(jsonPath("$.data.package").doesNotExist());
        edit(project,Map.of("projectName","App","status","ENABLED")).andExpect(status().isOk());
        client().andExpect(jsonPath("$.data.package.url").value("https://cdn.example/primary.apk"));
        transition(id,"offline").andExpect(status().isOk());
        client().andExpect(jsonPath("$.data.package").doesNotExist());
    }

    @Test void rolesAvailabilityAndScopeAreChecked() throws Exception {
        long p=created().get("id").asLong();
        long id=external(p,"a.apk");
        var incomplete=new java.util.HashMap<>(draft(p,List.of(file(id,"PACKAGE"))));
        incomplete.remove("minVersion");
        long incompleteId=result(create(incomplete).andExpect(status().isCreated())).get("id").asLong();
        transition(incompleteId,"publish").andExpect(status().isBadRequest());
        create(draft(p,List.of(file(id,"RESOURCE")))).andExpect(status().isBadRequest());
        create(draft(p,List.of(file(id,"PACKAGE"),file(id,"PACKAGE")))).andExpect(status().isBadRequest());
        long other=result(createProject(merchant,"other").andExpect(status().isCreated())).get("id").asLong();
        create(draft(other,List.of(file(id,"PACKAGE")))).andExpect(status().isConflict());
        long release=result(create(draft(p,List.of(file(id,"PACKAGE")))).andExpect(status().isCreated())).get("id").asLong();
        jdbc.update("UPDATE tb_file_object SET status='FAILED',failure_kind='RECONCILIATION' WHERE id=?",id);
        transition(release,"publish").andExpect(status().isConflict());
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        mvc.perform(get(RELEASE + "/" + release).header("Authorization",token)).andExpect(status().isNotFound());
        transition(release,"publish").andExpect(status().isNotFound());
    }

    @Test void competingPublishersReplaceOnlyTheirDimensionAndKeepAuditedReferences() throws Exception {
        long p=created().get("id").asLong(), id=external(p,"app.apk");
        var payload=draft(p,List.of(file(id,"PACKAGE")));
        long a=result(create(payload).andExpect(status().isCreated())).get("id").asLong();
        long b=result(transition(a,"copy").andExpect(status().isCreated())).get("id").asLong();
        mvc.perform(get(RELEASE).header("Authorization",token).param("projectId",""+p)
                .param("platform","android").param("channel","stable").param("pageSize","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].id").value(b))
                .andExpect(jsonPath("$.data.items[0].files[0].fileRole").value("PACKAGE"));
        var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var jobs=List.of(a,b).stream().map(r->pool.submit(()->{
                start.await();
                return transition(r,"publish").andReturn().getResponse().getStatus();
            })).toList();
            start.countDown();
            for(var job:jobs) assertThat(job.get(20,TimeUnit.SECONDS)).isEqualTo(200);
        }
        long published=jdbc.queryForObject("SELECT id FROM tb_version_release WHERE project_id=? AND status='PUBLISHED'",Long.class,p);
        long old=published==a?b:a;
        mvc.perform(get(RELEASE + "/" + old).header("Authorization",token)).andExpect(jsonPath("$.data.status").value("OFFLINE"));
        mvc.perform(delete("/api/aws/files/"+id).header("Authorization",token).header("Idempotency-Key","referenced"))
                .andExpect(status().isConflict());
        transition(published,"offline").andExpect(status().isOk());
        mvc.perform(put(RELEASE + "/" + old).header("Authorization",token).contentType("application/json")
                .content(json.writeValueAsBytes(draft(p,List.of())))).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT unlinked_by FROM tb_version_release_file WHERE release_id=? AND NOT active",String.class,old)).isEqualTo("user:"+user);
    }
}
