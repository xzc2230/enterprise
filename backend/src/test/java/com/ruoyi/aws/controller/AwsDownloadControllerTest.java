package com.ruoyi.aws.controller;

import com.ruoyi.aws.service.ProjectHttpFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.net.URI;
import java.util.concurrent.Executors;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@org.springframework.test.context.TestPropertySource(properties="aws.download.external-origins=https://cdn.example")
class AwsDownloadControllerTest extends ProjectHttpFixture {
    @Autowired StringRedisTemplate redis;
    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;
    @Autowired com.ruoyi.aws.service.AwsDownloadTokenService downloads;
    private long project, file, release;

    private void publish() throws Exception {
        project=created().get("id").asLong();
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,origin,external_url,status,created_by,updated_by)
                SELECT ?,id,?,'app','EXTERNAL','/legacy/app','AVAILABLE','fixture','fixture' FROM tb_file_folder WHERE root_project=?
                """,project,config,project);
        file=jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=?",Long.class,project);
        jdbc.update("""
                INSERT INTO tb_version_release(release_no,project_id,merchant_no,platform,channel,release_type,version,status,created_by,updated_by)
                VALUES (?,?,?,'ios','stable','package','1','PUBLISHED','fixture','fixture')
                """,merchant,project,merchant);
        release=jdbc.queryForObject("SELECT id FROM tb_version_release WHERE project_id=?",Long.class,project);
        jdbc.update("""
                INSERT INTO tb_version_release_file(project_id,release_id,file_id,file_role,sort_order,required_flag,created_by,updated_by)
                VALUES (?,?,?,'PACKAGE',0,true,'fixture','fixture')
                """,project,release,file);
    }

    private String versionUrl() throws Exception {
        var response=mvc.perform(get("/api/v1/version").param("merchantNo",merchant).param("platform","ios").param("channel","stable"))
                .andExpect(status().isOk()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).at("/data/package/url").asText();
    }

    private int count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM tb_download_record WHERE file_id=?",Integer.class,file);
    }

    @Test void missingOrMalformedGrantUsesPublicErrorEnvelope() throws Exception {
        mvc.perform(get("/api/aws/files/123/download")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED")).andExpect(jsonPath("$.requestId").isString());
        mvc.perform(get("/api/aws/files/123/download").param("token","bad","second"))
                .andExpect(status().isUnauthorized());
    }

    @Test void directoryDownloadLocationsUseRecordedObjectsAndRequireDownloadPermission() throws Exception {
        var created=created();
        long projectId=created.get("id").asLong(),folderId=created.get("rootFolderId").asLong();
        String root="merchant/"+merchant+"/project/app/";
        String original=root+"objects/by-folder/original.docx";
        String snapshot=root+".file-center/published/test/snapshot";
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,origin,status,
                    object_key,published_object_key,object_version_id,size_bytes,sha256,created_by,updated_by)
                VALUES (?,?,?,'renamed.docx','S3','AVAILABLE',?,?,?,3,REPEAT('a',64),'fixture','fixture'),
                       (?,?,?,'new.docx','S3','AVAILABLE',?,NULL,?,3,REPEAT('b',64),'fixture','fixture')
                """,projectId,folderId,config,original,snapshot,"snapshot-version",
                projectId,folderId,config,root+"objects/by-folder/new.docx","original-version");
        String route="/api/aws/files/download-locations";
        var request=get(route).header("Authorization",token).param("projectId",Long.toString(projectId))
                .param("folderId",Long.toString(folderId));
        var response=mvc.perform(request.param("limit","1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].displayName").value("renamed.docx"))
                .andExpect(jsonPath("$.data.items[0].bucket").value("bucket"))
                .andExpect(jsonPath("$.data.items[0].key").value(snapshot))
                .andExpect(jsonPath("$.data.items[0].versionId").value("snapshot-version"))
                .andExpect(jsonPath("$.data.items.length()").value(1)).andReturn().getResponse();
        var next=json.readTree(response.getContentAsByteArray()).at("/data/nextAfterId").asText();
        mvc.perform(get(route).header("Authorization",token).param("projectId",Long.toString(projectId))
                        .param("folderId",Long.toString(folderId)).param("afterId",next))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].key").value(root+"objects/by-folder/new.docx"))
                .andExpect(jsonPath("$.data.items[0].versionId").value("original-version"));
        jdbc.update("UPDATE sys_role_permission SET permission='aws:file:list' WHERE role_id IN (SELECT role_id FROM sys_user_role WHERE user_id=?)",user);
        mvc.perform(get(route).header("Authorization",token).param("projectId",Long.toString(projectId))
                        .param("folderId",Long.toString(folderId))).andExpect(status().isForbidden());
    }

    @Test void cachedVersionGetsFreshGrantsAndRetriesOfOneDispatchCountOnce() throws Exception {
        publish();
        var url=versionUrl();
        assertThat(url).startsWith("/api/aws/files/"+file+"/download?token=");
        assertThat(versionUrl()).startsWith("/api/aws/files/"+file+"/download?token=").isNotEqualTo(url);
        var tuple=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(merchant.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var keys=redis.keys("*version:v2:cfg:"+tuple+":*");
        assertThat(keys).hasSize(1);
        assertThat(redis.opsForValue().get(keys.iterator().next())).doesNotContain("?token=",url);
        var requestId=java.util.UUID.randomUUID().toString();
        try(var pool=Executors.newFixedThreadPool(2)) {
            var requests=pool.invokeAll(java.util.Collections.nCopies(2,()->mvc.perform(get(URI.create(url))
                    .requestAttr("requestId",requestId).header("User-Agent","fixture-browser"))
                    .andExpect(status().isFound()).andExpect(header().string("Location","/legacy/app"))
                    .andExpect(header().string("Cache-Control","no-store")).andReturn()));
            for(var result:requests) result.get();
        }
        assertThat(count()).isOne();
        var row=jdbc.queryForMap("SELECT * FROM tb_download_record WHERE file_id=?",file);
        assertThat(row.get("token_id").toString()).matches("[0-9a-f]{64}");
        assertThat(row.get("client_ip_hash").toString()).matches("[0-9a-f]{64}");
        assertThat(row.get("user_agent_hash").toString()).matches("[0-9a-f]{64}");
        assertThat(row.get("release_id")).isEqualTo(release);
        mvc.perform(get(URI.create(url)).header("X-Request-Id",requestId)).andExpect(status().isFound());
        assertThat(count()).isEqualTo(2);
    }

    @Test void changedReleaseProjectMerchantOrExternalDestinationRevokesGrant() throws Exception {
        publish();
        var url=URI.create(versionUrl());
        jdbc.update("UPDATE tb_file_object SET external_url='https://untrusted.invalid/private' WHERE id=?",file);
        mvc.perform(get(url)).andExpect(status().isForbidden());
        jdbc.update("UPDATE tb_file_object SET external_url='/legacy/app' WHERE id=?",file);
        jdbc.update("UPDATE tb_version_release SET status='OFFLINE' WHERE id=?",release);
        mvc.perform(get(url)).andExpect(status().isForbidden());
        jdbc.update("UPDATE tb_version_release SET status='PUBLISHED' WHERE id=?",release);
        jdbc.update("UPDATE tb_storage_project SET status='DISABLED' WHERE id=?",project);
        mvc.perform(get(url)).andExpect(status().isForbidden());
        jdbc.update("UPDATE tb_storage_project SET status='ENABLED' WHERE id=?",project);
        jdbc.update("UPDATE tb_version_merchant SET status=0 WHERE merchant_no=?",merchant);
        mvc.perform(get(url)).andExpect(status().isForbidden());
        assertThat(count()).isZero();
    }

    @Test void downloadWaitsForReleaseWriterAndObservesItsCommittedState() throws Exception {
        publish();
        var url=URI.create(versionUrl());
        try (var pool=Executors.newSingleThreadExecutor()) {
            var result=transactions.execute(tx->{
                jdbc.queryForObject("SELECT id FROM tb_storage_project WHERE id=? FOR UPDATE",Long.class,project);
                var response=pool.submit(()->mvc.perform(get(url)).andReturn().getResponse().getStatus());
                org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.TimeoutException.class,
                        ()->response.get(400,java.util.concurrent.TimeUnit.MILLISECONDS));
                jdbc.update("UPDATE tb_version_release SET status='OFFLINE' WHERE id=?",release);
                return response;
            });
            assertThat(result.get(5,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(403);
            assertThat(count()).isZero();
        }
    }

    @Test void manifestHasReleaseGrantAndListPermissionAloneCannotIssueUnboundLinks() throws Exception {
        publish();
        jdbc.update("UPDATE tb_version_release SET release_type='hot' WHERE id=?",release);
        jdbc.update("UPDATE tb_version_release_file SET file_role='MANIFEST' WHERE file_id=?",file);
        var version=mvc.perform(get("/api/v1/version").param("merchantNo",merchant).param("platform","ios").param("channel","stable"))
                .andReturn().getResponse();
        var hot=json.readTree(version.getContentAsByteArray()).at("/data/hot");
        assertThat(hot.size()).isEqualTo(6);
        var url=URI.create(hot.path("manifestUrl").asText());
        assertThat(url.getPath()).isEqualTo("/api/aws/files/"+file+"/download");
        mvc.perform(get(url)).andExpect(status().isFound());
        jdbc.update("UPDATE sys_role_permission SET permission='aws:file:list' WHERE role_id IN (SELECT role_id FROM sys_user_role WHERE user_id=?)",user);
        mvc.perform(get("/api/aws/files/"+file).header("Authorization",token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.downloadUrl").doesNotExist());
        jdbc.update("UPDATE tb_version_release_file SET active=false,unlinked_at=NOW(),unlinked_by='fixture' WHERE release_id=?",release);
        mvc.perform(get(url)).andExpect(status().isForbidden());
    }

    @Test void importedExternalFilesRequireAnExactOriginAndFileReleaseMembership() throws Exception {
        publish();
        var url=URI.create(versionUrl());
        jdbc.update("UPDATE tb_file_object SET external_url='https://cdn.example/download.apk' WHERE id=?",file);
        mvc.perform(get(url)).andExpect(status().isFound()).andExpect(header().string("Location","https://cdn.example/download.apk"));
        var other=seedHistoricalProject("other");
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,origin,external_url,status,created_by,updated_by)
                SELECT ?,id,?,'other','EXTERNAL','/other','AVAILABLE','fixture','fixture' FROM tb_file_folder WHERE root_project=?
                """,other,config,other);
        var otherFile=jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=?",Long.class,other);
        org.assertj.core.api.Assertions.assertThatThrownBy(()->downloads.issue(otherFile,release,java.time.Duration.ofMinutes(1)))
                .isInstanceOf(com.ruoyi.aws.service.StorageFailure.class);
        mvc.perform(get("/api/aws/files/"+otherFile+"/download").param("token",url.getQuery().substring("token=".length())))
                .andExpect(status().isForbidden());
        for (String untrusted:new String[]{"//cdn.example/file","https://cdn.example:8443/file","https://cdn.example.invalid/file",
                "https://name@cdn.example/file","http://cdn.example/file"}) {
            jdbc.update("UPDATE tb_file_object SET external_url=? WHERE id=?",untrusted,file);
            mvc.perform(get(url)).andExpect(status().isForbidden());
        }
        assertThat(count()).isOne();
    }
}
