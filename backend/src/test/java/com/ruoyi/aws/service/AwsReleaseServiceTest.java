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
    @Autowired org.springframework.transaction.support.TransactionTemplate tx;
    @SpyBean com.ruoyi.aws.mapper.ProjectManagementMapper access;
    @Autowired org.mybatis.spring.SqlSessionTemplate session;
    @SpyBean com.ruoyi.version.mapper.VersionConfigMapper configs;
    @Autowired com.ruoyi.version.service.IVersionConfigService legacy;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate rawRedis;
    @Autowired org.springframework.core.env.Environment env;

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

    ResultActions version(String owner,String platform,String channel) throws Exception {
        return mvc.perform(get("/api/v1/version").param("merchantNo",owner).param("platform",platform).param("channel",channel));
    }

    long legacyRow(String owner,String platform,String channel,String value,String status) {
        jdbc.update("""
                INSERT INTO tb_version_config(merchant_no,platform,channel,config_type,version,min_version,download_url,status)
                VALUES (?,?,?,'package',?,'1','/legacy',?)
                """,owner,platform,channel,value,status);
        return jdbc.queryForObject("SELECT id FROM tb_version_config WHERE merchant_no=? AND version=?",Long.class,owner,value);
    }

    private void awaitCacheDelivery() {
        org.awaitility.Awaitility.await().atMost(10,TimeUnit.SECONDS).until(()->jdbc.queryForObject("""
                SELECT COUNT(*) FROM tb_file_operation_task WHERE merchant_no=? AND task_type='CACHE_EVICT' AND status IN ('PENDING','RUNNING')
                """,Integer.class,merchant)==0);
    }

    @Test void tenConcurrentCommitsReturnWhileCacheDeliveryIsBlocked() throws Exception {
        var pool=(com.zaxxer.hikari.HikariDataSource)jdbc.getDataSource();
        assertThat(pool.getMaximumPoolSize()).isEqualTo(10);
        var writers=new CyclicBarrier(10);
        var release=new CountDownLatch(1);
        doAnswer(call->{ release.await(30,TimeUnit.SECONDS); return null; }).when(cache).evictAllClientVersionsByMerchant(merchant);
        try(var executor=Executors.newFixedThreadPool(10)) {
            var results=new java.util.ArrayList<Future<?>>();
            for(int i=0;i<10;i++) results.add(executor.submit(()->tx.executeWithoutResult(status->{
                evictions.enqueueLegacyMerchant(merchant);
                try { writers.await(10,TimeUnit.SECONDS); } catch(Exception failed) { throw new AssertionError(failed); }
            })));
            try {
                for(var result:results) result.get(8,TimeUnit.SECONDS);
            } finally { release.countDown(); }
        }
        org.awaitility.Awaitility.await().atMost(15,TimeUnit.SECONDS).untilAsserted(()->assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_file_operation_task WHERE merchant_no=? AND operation='legacy.merchant.evict' AND status='SUCCEEDED'",
                Integer.class,merchant)).isEqualTo(10));
        verify(cache,times(10)).evictAllClientVersionsByMerchant(merchant);
    }

    @Test void slowEvictionRenewsItsClaimUntilRedisDeliveryCompletes() throws Exception {
        jdbc.update("""
                INSERT INTO tb_file_operation_task(merchant_no,task_type,operation,subject_id,key_hash,payload_hash,payload,status,created_by,updated_by)
                VALUES (?,'CACHE_EVICT','legacy.merchant.evict','service:test',REPEAT('1',64),REPEAT('2',64),JSON_OBJECT(),'PENDING','test','test')
                """,merchant);
        var started=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var deliveries=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(call->{
            if(deliveries.incrementAndGet()==1) { started.countDown(); release.await(45,TimeUnit.SECONDS); }
            return null;
        }).when(cache).evictAllClientVersionsByMerchant(merchant);
        try(var executor=Executors.newSingleThreadExecutor()) {
            var first=executor.submit((Runnable)evictions::retry);
            try {
                assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
                Thread.sleep(31000);
                assertThat(jdbc.queryForObject("SELECT lease_until>CURRENT_TIMESTAMP(6) FROM tb_file_operation_task WHERE merchant_no=? AND task_type='CACHE_EVICT'",
                        Boolean.class,merchant)).isTrue();
                // Even if a heartbeat stops, the unfinished delivery still owns its session mutex.
                jdbc.update("UPDATE tb_file_operation_task SET lease_until=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE merchant_no=? AND task_type='CACHE_EVICT'",merchant);
                evictions.retry();
                assertThat(deliveries.get()).isOne();
            } finally { release.countDown(); }
            first.get(10,TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForMap("SELECT status,attempts FROM tb_file_operation_task WHERE merchant_no=? AND task_type='CACHE_EVICT'",merchant))
                .containsEntry("status","SUCCEEDED").containsEntry("attempts",1);
    }

    @Test void publisherReadsTheDraftCommittedWhileItWaitedForProjectLock() throws Exception {
        long p=created().get("id").asLong(), f=external(p,"f");
        var input=draft(p,List.of(file(f,"PACKAGE")));
        long current=result(create(input)).get("id").asLong();
        transition(current,"publish").andExpect(status().isOk());
        long waiting=result(create(input)).get("id").asLong();
        var hinted=new CountDownLatch(1);
        doAnswer(call->{hinted.countDown(); return session.getMapper(com.ruoyi.aws.mapper.ProjectManagementMapper.class)
                .scopedProject(p,user,true);}).when(access).scopedProject(p,user,true);
        try(var pool=Executors.newSingleThreadExecutor()) {
            var publisher=tx.execute(s->{
                jdbc.queryForObject("SELECT id FROM tb_storage_project WHERE id=? FOR UPDATE",Long.class,p);
                var task=pool.submit(()->transition(waiting,"publish").andReturn().getResponse().getStatus());
                try { assertThat(hinted.await(5,TimeUnit.SECONDS)).isTrue(); } catch(InterruptedException e){ throw new IllegalStateException(e); }
                jdbc.update("UPDATE tb_version_release SET channel='beta',version='edited' WHERE id=?",waiting);
                return task;
            });
            assertThat(publisher.get(10,TimeUnit.SECONDS)).isEqualTo(200);
        }
        assertThat(jdbc.queryForObject("SELECT version FROM tb_version_release WHERE id=?",String.class,waiting)).isEqualTo("edited");
        assertThat(jdbc.queryForObject("SELECT status FROM tb_version_release WHERE id=?",String.class,current)).isEqualTo("PUBLISHED");
    }

    @Test void releaseTransitionsHaveDurableActorPriorAndNewStatus() throws Exception {
        long p=created().get("id").asLong(),f=external(p,"f");
        long a=result(create(draft(p,List.of(file(f,"PACKAGE"))))).get("id").asLong();
        long b=result(transition(a,"copy")).get("id").asLong();
        transition(a,"publish").andExpect(status().isOk());
        transition(b,"publish").andExpect(status().isOk());
        transition(b,"offline").andExpect(status().isOk());
        assertThat(jdbc.queryForList("""
                SELECT CONCAT(action,'/',release_id,'/',prior_status,'/',new_status) FROM tb_version_release_audit
                WHERE project_id=? AND actor=? ORDER BY id
                """,String.class,p,"user:"+user)).containsExactly("PUBLISH/"+a+"/DRAFT/PUBLISHED",
                "AUTO_RETIRE/"+a+"/PUBLISHED/OFFLINE","PUBLISH/"+b+"/DRAFT/PUBLISHED","OFFLINE/"+b+"/PUBLISHED/OFFLINE");
        assertThat(jdbc.queryForObject("""
                SELECT replacement_release_id FROM tb_version_release_audit WHERE release_id=? AND action='AUTO_RETIRE'
                """,Long.class,a)).isEqualTo(b);
    }

    @Test void failedEvictionsBackOffWithRedactedReasonAndStopAtTen() throws Exception {
        long p=created().get("id").asLong(),f=external(p,"f");
        long a=result(create(draft(p,List.of(file(f,"PACKAGE"))))).get("id").asLong();
        doThrow(new IllegalStateException("sensitive detail")).when(cache).evictClientVersion(merchant,"android","stable");
        transition(a,"publish").andExpect(status().isOk());
        awaitCacheDelivery();
        long task=jdbc.queryForObject("SELECT id FROM tb_file_operation_task WHERE business_id=? AND operation='release.evict'",Long.class,a);
        for(int n=1;n<=10;n++){
            var row=jdbc.queryForMap("SELECT status,error_summary,attempts,TIMESTAMPDIFF(SECOND,updated_at,next_retry_at) AS delay_s FROM tb_file_operation_task WHERE id=?",task);
            assertThat(row.get("attempts")).isEqualTo(n);
            assertThat((String)row.get("error_summary")).isNotBlank().doesNotContain("sensitive");
            if(n==10){ assertThat(row.get("status")).isEqualTo("ALERT"); assertThat(row.get("delay_s")).isNull(); break; }
            long seconds=Math.min(3600,30L<<(n-1));
            assertThat(((Number)row.get("delay_s")).longValue()).isBetween(seconds-1,seconds);
            jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=NOW() WHERE id=?",task);
            evictions.retry();
        }
        jdbc.update("UPDATE tb_file_operation_task SET status='RUNNING',lease_until=NOW()-INTERVAL 1 SECOND WHERE id=?",task);
        evictions.retry();
        assertThat(jdbc.queryForObject("SELECT attempts FROM tb_file_operation_task WHERE id=? AND status='ALERT'",Integer.class,task)).isEqualTo(10);
    }

    @Test void legacyNodeNeverSeesNewCachePayloadAndBothGenerationsEvict() throws Exception {
        legacyRow(merchant,"ios","stable","v1","published");
        String prefix="app:"+env.getProperty("spring.profiles.active","dev")+":";
        String oldKey=prefix+"version:cfg:"+merchant+":ios:stable";
        record OldEntry(@com.fasterxml.jackson.annotation.JsonProperty("@class") String type,boolean nullValue,JsonNode data) {}
        var oldReader=json.readerFor(OldEntry.class).with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        var entry=new OldEntry("com.ruoyi.version.domain.vo.VersionCacheEntry",false,null);
        String oldJson=json.writeValueAsString(entry);
        rawRedis.opsForValue().set(oldKey,oldJson);
        String oldAlias=prefix+"version:cfg:"+merchant+":IOS:STABLE";
        rawRedis.opsForValue().set(oldAlias,oldJson);
        version(merchant,"ios","stable").andExpect(jsonPath("$.data.package.version").value("v1"));
        assertThat(rawRedis.opsForValue().get(oldKey)).isEqualTo(oldJson);
        assertThat(oldReader.<OldEntry>readValue(rawRedis.opsForValue().get(oldKey)).type()).isEqualTo(entry.type());
        String encoded=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(merchant.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var keys=rawRedis.keys(prefix+"version:v2:cfg:"+encoded+":*");
        assertThat(keys).hasSize(1);
        cache.evictClientVersion(merchant,"ios","stable");
        assertThat(rawRedis.hasKey(oldKey)).isFalse();
        assertThat(rawRedis.hasKey(oldAlias)).isFalse();
        assertThat(rawRedis.hasKey(keys.iterator().next())).isFalse();
        jdbc.update("UPDATE tb_version_config SET version='v2' WHERE merchant_no=?",merchant);
        version(merchant,"ios","stable").andExpect(jsonPath("$.data.package.version").value("v2"));
        // An older publisher knows only its original cache key, and cannot explicitly clear V2.
        jdbc.update("UPDATE tb_version_config SET version='old-writer' WHERE merchant_no=?",merchant);
        rawRedis.delete(oldKey);
        version(merchant,"ios","stable").andExpect(jsonPath("$.data.package.version").value("old-writer"));
    }

    @Test void distinctTuplesCannotShareAValueAndCaseAliasesEvictTogether() throws Exception {
        String owner=merchant.substring(0,12);
        jdbc.update("INSERT INTO tb_version_merchant(merchant_no) VALUES (?),(?)",owner,owner+":p");
        legacyRow(owner,"p:c","s","first","published");
        legacyRow(owner+":p","c","s","second","published");
        version(owner,"p:c","s").andExpect(jsonPath("$.data.package.version").value("first"));
        version(owner+":p","c","s").andExpect(jsonPath("$.data.package.version").value("second"));
        version(owner,"P:C","S").andExpect(jsonPath("$.data.package.version").value("first"));
        jdbc.update("UPDATE tb_version_config SET version='changed' WHERE merchant_no=?",owner);
        cache.evictClientVersion(owner,"p:c","s");
        version(owner,"P:C","S").andExpect(jsonPath("$.data.package.version").value("changed"));
    }

    @Test void dimensionCaseAliasesShareTheSameV2Eviction() {
        var first=new ClientVersionResponse(); first.setHot(new ClientVersionResponse.HotVersion());
        var next=new ClientVersionResponse();
        cache.getOrLoad(merchant,"ANDROID","Stable",()->first,()->false);
        cache.evictClientVersion(merchant,"android","stable");
        assertThat(cache.getOrLoad(merchant,"ANDROID","Stable",()->next,()->false).getHot()).isNull();
    }

    @Test void publicationInvalidatesOtherAliasesAcceptedByTheDatabaseCollation() throws Exception {
        long p=created().get("id").asLong(),f=external(p,"f");
        var write=new java.util.HashMap<>(draft(p,List.of(file(f,"PACKAGE"))));
        long a=result(create(write)).get("id").asLong();
        transition(a,"publish").andExpect(status().isOk());
        version(merchant,"ándroid","STABLE").andExpect(jsonPath("$.data.package.version").value("2"));
        write.put("version","3");
        long b=result(create(write)).get("id").asLong();
        transition(b,"publish").andExpect(status().isOk());
        awaitCacheDelivery();
        version(merchant,"ándroid","STABLE").andExpect(jsonPath("$.data.package.version").value("3"));
    }

    @Test void disablingMerchantWhileFillingCannotRestoreAPositiveOrMaskReenable() throws Exception {
        legacyRow(merchant,"ios","stable","live","published");
        var loading=new CountDownLatch(1);
        var finish=new CountDownLatch(1);
        doAnswer(call->{
            loading.countDown(); if(!finish.await(8,TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
            return session.getMapper(com.ruoyi.version.mapper.VersionConfigMapper.class)
                    .selectClientReleases(merchant,call.getArgument(1),"ios","stable");
        }).when(configs).selectClientReleases(eq(merchant),anyLong(),eq("ios"),eq("stable"));
        try(var pool=Executors.newSingleThreadExecutor()){
            var read=pool.submit(()->version(merchant,"ios","stable").andReturn());
            try {
                assertThat(loading.await(8,TimeUnit.SECONDS)).isTrue();
                jdbc.update("UPDATE tb_version_merchant SET status=0 WHERE merchant_no=?",merchant);
            } finally { finish.countDown(); }
            read.get(10,TimeUnit.SECONDS);
        }
        version(merchant,"ios","stable").andExpect(jsonPath("$.code").value(40401));
        jdbc.update("UPDATE tb_version_merchant SET status=1 WHERE merchant_no=?",merchant);
        version(merchant,"ios","stable").andExpect(jsonPath("$.data.package.version").value("live"));
    }

    @Test void fallbackPublicationClearsReaderRefillAfterOuterTransactionCommits() throws Exception {
        legacyRow(merchant,"ios","stable","old","published");
        long id=legacyRow(merchant,"ios","stable","new","draft");
        try(var pool=Executors.newSingleThreadExecutor()) {
            tx.executeWithoutResult(s->{
                legacy.publish(id,"review");
                verify(cache,never()).evictClientVersion(merchant,"ios","stable");
                try { pool.submit(()->version(merchant,"ios","stable").andExpect(jsonPath("$.data.package.version").value("old")))
                        .get(5,TimeUnit.SECONDS); } catch(Exception e){throw new IllegalStateException(e);}
            });
        }
        awaitCacheDelivery();
        verify(cache).evictClientVersion(merchant,"ios","stable");
        version(merchant,"ios","stable").andExpect(jsonPath("$.data.package.version").value("new"));
    }

    @Test void committedLegacyPublicationReturnsSuccessAndItsRetryClearsOldAccentAliases() throws Exception {
        long id=legacyRow(merchant,"ios","stable","new","draft");
        String stale="app:"+env.getProperty("spring.profiles.active","dev")+":version:cfg:"+merchant+":íos:stáble";
        rawRedis.opsForValue().set(stale,"old reader");
        doThrow(new IllegalStateException("private connection detail")).doCallRealMethod()
                .when(cache).evictClientVersion(merchant,"ios","stable");
        mvc.perform(put("/version/config/"+id+"/publish").header("Authorization",token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        awaitCacheDelivery();
        assertThat(configs.selectById(id).getStatus()).isEqualTo("published");
        long task=jdbc.queryForObject("""
                SELECT id FROM tb_file_operation_task WHERE merchant_no=? AND project_id IS NULL AND task_type='CACHE_EVICT'
                    AND status='RETRY' AND error_summary IS NOT NULL
                """,Long.class,merchant);
        assertThat(rawRedis.hasKey(stale)).isTrue();
        jdbc.update("UPDATE tb_file_operation_task SET next_retry_at=NOW() WHERE id=?",task);
        evictions.retry();
        assertThat(rawRedis.hasKey(stale)).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_operation_task WHERE id=?",String.class,task)).isEqualTo("SUCCEEDED");
    }

    @Test void committedMerchantDisableQueuesCleanupAndReturnsTheLegacySuccessEnvelope() throws Exception {
        long id=jdbc.queryForObject("SELECT id FROM tb_version_merchant WHERE merchant_no=?",Long.class,merchant);
        String stale="app:"+env.getProperty("spring.profiles.active","dev")+":version:cfg:"+merchant+":íos:stáble";
        rawRedis.opsForValue().set(stale,"published");
        doThrow(new IllegalStateException("private")).doCallRealMethod().when(cache).evictAllClientVersionsByMerchant(merchant);
        mvc.perform(put("/version/merchant").header("Authorization",token).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("id",id,"merchantNo",merchant,"status",0))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        awaitCacheDelivery();
        version(merchant,"íos","stáble").andExpect(jsonPath("$.code").value(40401));
        assertThat(jdbc.update("""
                UPDATE tb_file_operation_task SET next_retry_at=NOW() WHERE merchant_no=? AND task_type='CACHE_EVICT'
                    AND project_id IS NULL AND status='RETRY'
                """,merchant)).isOne();
        evictions.retry();
        assertThat(rawRedis.hasKey(stale)).isFalse();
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
        awaitCacheDelivery();
        client().andExpect(jsonPath("$.data.package").doesNotExist());
        long primary=external(project,"primary.apk");
        long id=result(create(draft(project,List.of(file(primary,"PACKAGE")))).andExpect(status().isCreated())).get("id").asLong();
        doThrow(new IllegalStateException("redis unavailable")).doCallRealMethod().when(cache)
                .evictClientVersion(merchant,"android","stable");
        transition(id,"publish").andExpect(status().isOk()).andExpect(jsonPath("$.data.files[0].fileId").value(primary));
        awaitCacheDelivery();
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
        client().andExpect(jsonPath("$.data.package.url").value(org.hamcrest.Matchers.startsWith("/api/aws/files/"+primary+"/download?token=")));
        edit(project,Map.of("projectName","App","status","DISABLED")).andExpect(status().isOk());
        client().andExpect(jsonPath("$.data.package").doesNotExist());
        edit(project,Map.of("projectName","App","status","ENABLED")).andExpect(status().isOk());
        client().andExpect(jsonPath("$.data.package.url").value(org.hamcrest.Matchers.startsWith("/api/aws/files/"+primary+"/download?token=")));
        transition(id,"offline").andExpect(status().isOk());
        awaitCacheDelivery();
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
