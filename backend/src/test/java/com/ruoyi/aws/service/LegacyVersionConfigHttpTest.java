package com.ruoyi.aws.service;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LegacyVersionConfigHttpTest extends ProjectHttpFixture {
    private static final String API="/version/config";
    long file(long project) {
        jdbc.update("""
            INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,origin,external_url,status,md5,size_bytes,created_by,updated_by)
            SELECT p.id,f.id,p.storage_config_id,'legacy.apk','EXTERNAL','https://cdn.example/legacy.apk','AVAILABLE','abcd',12,'fixture','fixture'
            FROM tb_storage_project p JOIN tb_file_folder f ON f.root_project=p.id WHERE p.id=?
            """,project);
        return jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=?",Long.class,project);
    }
    Map<String,Object> body(long project,long file) {
        return new HashMap<>(Map.of("projectId",project,"platform","android","channel","stable","configType","package",
            "version","2.0","minVersion","1.0","fileId",file));
    }
    @Test void legacyRoutesUseCurrentRecordsAndClientPublication() throws Exception {
        long project=created().get("id").asLong(), file=file(project);
        var response=mvc.perform(post(API).header("Authorization",token).contentType("application/json")
            .content(json.writeValueAsBytes(body(project,file)))).andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.status").value("draft"))
            .andExpect(jsonPath("$.data.configType").value("package")).andExpect(jsonPath("$.data.files[0].fileId").value(file))
            .andReturn();
        var data=json.readTree(response.getResponse().getContentAsByteArray()).get("data");
        long id=data.get("id").asLong(), release=data.get("releaseId").asLong();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_version_release WHERE id=?",Long.class,release)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_version_config WHERE merchant_no=?",Long.class,merchant)).isZero();
        mvc.perform(get(API+"/list").header("Authorization",token).param("projectId",""+project).param("pageNum","1")
            .param("pageSize","1").param("status","draft")).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.rows[0].id").value(id));
        mvc.perform(put(API+"/"+id+"/publish").header("Authorization",token)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("published"));
        mvc.perform(get("/api/v1/version").param("merchantNo",merchant).param("platform","android").param("channel","stable"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.package.version").value("2.0"));
        mvc.perform(post(API+"/"+id+"/copy").header("Authorization",token)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data").isNumber());
        mvc.perform(post(API+"/"+id+"/offline").header("Authorization",token)).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.status").value("offline"));
        jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
        mvc.perform(get(API+"/"+id).header("Authorization",token)).andExpect(status().isNotFound());
    }
    @Test void canonicalIdsNeverFallThroughToUnrelatedReleaseIdsAndDraftDeletionIsAudited() throws Exception {
        long project=created().get("id").asLong(), file=file(project);
        var payload=body(project,file);
        var created=mvc.perform(post(API).header("Authorization",token).contentType("application/json")
            .content(json.writeValueAsBytes(payload))).andExpect(status().isOk()).andReturn();
        var data=json.readTree(created.getResponse().getContentAsByteArray()).get("data");
        long id=data.get("id").asLong(), release=data.get("releaseId").asLong();
        jdbc.update("INSERT INTO tb_version_config(id,merchant_no,platform,channel,config_type,version,status) VALUES (900000000,?,'android','reserved','package','old','draft')",merchant);
        jdbc.update("INSERT INTO tb_version_config_api_id(id,legacy_config_id) VALUES (?,?)",900000000L,900000000L);
        mvc.perform(put(API+"/900000000/publish").header("Authorization",token)).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT status FROM tb_version_release WHERE id=?",String.class,release)).isEqualTo("DRAFT");
        mvc.perform(delete(API+"/"+id).header("Authorization",token)).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        mvc.perform(get(API+"/"+id).header("Authorization",token)).andExpect(status().isNotFound());
        mvc.perform(get("/api/aws/releases/"+release).header("Authorization",token)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT deleted_by FROM tb_version_release WHERE id=?",String.class,release)).isEqualTo("user:"+user);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_version_release_file WHERE release_id=? AND active",Long.class,release)).isZero();
        assertThat(jdbc.queryForObject("SELECT unlinked_by FROM tb_version_release_file WHERE release_id=?",String.class,release)).isEqualTo("user:"+user);
    }
    @Test void conflictingAliasesForeignFilesAndAmbiguityAreRejected() throws Exception {
        long project=created().get("id").asLong(), file=file(project);
        var conflict=body(project,file); conflict.put("releaseType","hot");
        mvc.perform(post(API).header("Authorization",token).contentType("application/json").content(json.writeValueAsBytes(conflict)))
            .andExpect(status().isBadRequest());
        long other=json.readTree(createProject(merchant,"other").andReturn().getResponse().getContentAsByteArray()).get("data").get("id").asLong();
        mvc.perform(post(API).header("Authorization",token).contentType("application/json").content(json.writeValueAsBytes(body(other,file))))
            .andExpect(status().isConflict());
        mvc.perform(get(API+"/list").header("Authorization",token).param("merchantNo",merchant)).andExpect(status().isBadRequest());
    }
}
