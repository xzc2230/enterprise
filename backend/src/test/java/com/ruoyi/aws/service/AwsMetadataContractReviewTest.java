package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AwsMetadataContractReviewTest extends MetadataHttpFixture {
    @org.springframework.boot.test.mock.mockito.MockBean com.ruoyi.aws.storage.S3ObjectGateway s3;
    @Test void fileRestoreReplaysOriginalResponseAfterNameAndLocationChange() throws Exception {
        long id = file(root,"doc"), target = folder(root,"saved");
        String path = "files/"+id;
        call("DELETE",path,null).andExpect(status().isNoContent());
        var request = Map.of("recycleBatchId",batch(id),"targetFolderId",target,"displayName","restored");
        var original = data(call("POST",path+"/restore",request).andExpect(status().isOk()));
        call("PUT",path+"/rename",Map.of("displayName","live")).andExpect(status().isOk());
        call("POST",path+"/move",Map.of("targetFolderId",root)).andExpect(status().isOk());
        jdbc.update("UPDATE tb_file_object SET etag='later' WHERE id=?",id);
        assertThat(data(call("POST",path+"/restore",request).andExpect(status().isOk()))).isEqualTo(original);
        call("GET",path,null).andExpect(jsonPath("$.data.displayName").value("live"))
                .andExpect(jsonPath("$.data.folderId").value(root)).andExpect(jsonPath("$.data.etag").value("later"));
        call("DELETE",path,null).andExpect(status().isNoContent());
        call("POST",path+"/restore",request).andExpect(status().isConflict());
    }

    @Test void folderRestoreReplaysOriginalResponseAfterDepthAndNameChange() throws Exception {
        long target = folder(root,"target"), sub = folder(target,"sub"), id = folder(root,"from"), file = file(id,"doc");
        String path = "folders/"+id;
        call("DELETE",path,null).andExpect(status().isNoContent());
        var request = Map.of("restore",true,"recycleBatchId",batch(file),"parentId",sub,"folderName","restored");
        var original = data(call("PUT",path,request).andExpect(status().isOk()));
        call("PUT",path,Map.of("folderName","live")).andExpect(status().isOk());
        call("POST",path+"/move",Map.of("targetFolderId",root)).andExpect(status().isOk());
        assertThat(data(call("PUT",path,request).andExpect(status().isOk()))).isEqualTo(original);
        call("GET","folders/tree?projectId="+project+"&parentId="+root,null)
                .andExpect(jsonPath("$.data[?(@.folderName == 'live')].depth").value(org.hamcrest.Matchers.contains(1)));
        call("DELETE",path,null).andExpect(status().isNoContent());
        call("PUT",path,request).andExpect(status().isConflict());
    }

    @Test void memberRestoreResponseSurvivesSubsequentParentBatchRestore() throws Exception {
        long parent = folder(root,"parent"), early = file(parent,"early"), inherited = file(parent,"inherited");
        call("DELETE","folders/"+parent,null).andExpect(status().isNoContent());
        long observed = batch(early);
        var earlyRequest = Map.of("recycleBatchId",observed,"targetFolderId",root);
        var earlyResult = data(call("POST","files/"+early+"/restore",earlyRequest).andExpect(status().isOk()));
        call("PUT","folders/"+parent,Map.of("restore",true,"recycleBatchId",observed)).andExpect(status().isOk());
        call("PUT","files/"+early+"/rename",Map.of("displayName","later")).andExpect(status().isOk());
        call("PUT","files/"+inherited+"/rename",Map.of("displayName","later")).andExpect(status().isOk());
        assertThat(data(call("POST","files/"+early+"/restore",earlyRequest).andExpect(status().isOk()))).isEqualTo(earlyResult);
        call("POST","files/"+inherited+"/restore",Map.of("recycleBatchId",observed))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.displayName").value("inherited"));
    }

    @Test void requestBodyIdsRejectFractionsAcrossEveryMutation() throws Exception {
        long parent = folder(root,"parent"), target = folder(root,"target"), doc = file(root,"doc");
        long trash = file(root,"trash"), tree = folder(root,"tree"), member = file(tree,"member");
        call("DELETE","files/"+trash,null).andExpect(status().isNoContent());
        call("DELETE","folders/"+tree,null).andExpect(status().isNoContent());
        long observed = batch(trash), treeBatch = batch(member);
        assertAll(
            () -> call("POST","folders",Map.of("projectId",project+0.9,"parentId",root,"folderName","bad1")).andExpect(status().isBadRequest()),
            () -> call("POST","folders",Map.of("projectId",project,"parentId",root+0.9,"folderName","bad2")).andExpect(status().isBadRequest()),
            () -> call("POST","folders/"+parent+"/move",Map.of("targetFolderId",target+0.9)).andExpect(status().isBadRequest()),
            () -> call("POST","files/"+doc+"/move",Map.of("targetFolderId",target+0.9)).andExpect(status().isBadRequest()),
            () -> call("PUT","folders/"+tree,Map.of("restore",true,"recycleBatchId",treeBatch+0.9)).andExpect(status().isBadRequest()),
            () -> call("PUT","folders/"+tree,Map.of("restore",true,"recycleBatchId",treeBatch,"parentId",root+0.9)).andExpect(status().isBadRequest()),
            () -> call("POST","files/"+trash+"/restore",Map.of("recycleBatchId",observed+0.9)).andExpect(status().isBadRequest()),
            () -> call("POST","files/"+trash+"/restore",Map.of("recycleBatchId",observed,"targetFolderId",root+0.9)).andExpect(status().isBadRequest())
        );
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_folder WHERE project_id=? AND folder_name LIKE 'bad%'",Integer.class,project)).isZero();
        assertThat(jdbc.queryForObject("SELECT parent_id FROM tb_file_folder WHERE id=?",Long.class,parent)).isEqualTo(root);
        assertThat(jdbc.queryForObject("SELECT folder_id FROM tb_file_object WHERE id=?",Long.class,doc)).isEqualTo(root);
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_folder WHERE id=?",String.class,tree)).isEqualTo("RECYCLED");
        assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,trash)).isEqualTo("RECYCLED");
    }

    @Test void idValidationRejectsStringsNullAndValuesOutsideInt64() throws Exception {
        long parent = folder(root,"input");
        for (Object invalid : new Object[]{String.valueOf(root),new java.math.BigInteger("9223372036854775808"),0,-1,null}) {
            call("POST","folders/"+parent+"/move",java.util.Collections.singletonMap("targetFolderId",invalid))
                    .andExpect(status().isBadRequest());
        }
        assertThat(jdbc.queryForObject("SELECT parent_id FROM tb_file_folder WHERE id=?",Long.class,parent)).isEqualTo(root);
    }

    @Test void folderRestoreRequiresLiteralTrueAndLeavesEveryMemberRecycledOnBadInput() throws Exception {
        long parent = folder(root,"parent"), child = folder(parent,"child"), doc = file(child,"doc");
        String route = "folders/"+parent;
        call("DELETE",route,null).andExpect(status().isNoContent());
        long observed = batch(doc);
        for (Object invalid : new Object[]{1,"true","1",1.0}) {
            call("PUT",route,Map.of("restore",invalid,"recycleBatchId",observed))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM tb_file_folder WHERE id IN (?,?) AND status='RECYCLED' AND recycle_batch_id=?
                    """,Integer.class,parent,child,observed)).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT status FROM tb_file_object WHERE id=?",String.class,doc)).isEqualTo("RECYCLED");
            assertThat(batch(doc)).isEqualTo(observed);
        }
        call("PUT",route,Map.of("restore",true,"recycleBatchId",observed)).andExpect(status().isOk());
    }

    @Test void invalidRestoreFlagCannotBeCoercedIntoARename() throws Exception {
        long id = folder(root,"original");
        String route = "folders/"+id;
        for (Object invalid : new Object[]{0,"false","0","",null}) {
            var body = new java.util.HashMap<String,Object>();
            body.put("restore",invalid);
            body.put("folderName","wrong");
            call("PUT",route,body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
            assertThat(jdbc.queryForObject("SELECT folder_name FROM tb_file_folder WHERE id=?",String.class,id)).isEqualTo("original");
        }
        call("PUT",route,Map.of("restore",false,"folderName","explicit")).andExpect(status().isOk());
        call("PUT",route,Map.of("folderName","implicit")).andExpect(status().isOk());
    }

    @Test void legacyFolderReceiptWithoutSnapshotRejectsSameBatchReplay() throws Exception {
        long parent = folder(root,"legacy"), doc = file(parent,"doc");
        String route = "folders/"+parent;
        call("DELETE",route,null).andExpect(status().isNoContent());
        long observed = batch(doc);
        var request = Map.of("restore",true,"recycleBatchId",observed);
        call("PUT",route,request).andExpect(status().isOk());
        jdbc.update("UPDATE tb_file_operation_task SET result=JSON_REMOVE(result,'$.response') WHERE id=?",observed);
        call("PUT",route,Map.of("folderName","live")).andExpect(status().isOk());
        call("PUT",route,request).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        assertThat(jdbc.queryForObject("SELECT folder_name FROM tb_file_folder WHERE id=?",String.class,parent)).isEqualTo("live");
    }

    @Test void legacyAuditWithoutAResponseCannotReturnLaterLiveMetadata() throws Exception {
        long id = file(root,"legacy");
        String path = "files/"+id;
        call("DELETE",path,null).andExpect(status().isNoContent());
        long observed = batch(id);
        var request = Map.of("recycleBatchId",observed);
        call("POST",path+"/restore",request).andExpect(status().isOk());
        jdbc.update("UPDATE tb_file_operation_task SET result=JSON_REMOVE(result,'$.response') WHERE id=?",observed);
        call("PUT",path+"/rename",Map.of("displayName","new")).andExpect(status().isOk());
        call("POST",path+"/restore",request).andExpect(status().isConflict());
        call("GET",path,null).andExpect(jsonPath("$.data.displayName").value("new"));
    }

    @Test void rootCacheIsPersistentlyRepairedWithoutChangingRootIdentity() throws Exception {
        long a = folder(root,"a");
        jdbc.update("UPDATE tb_file_folder SET depth=90,path_cache='/obsolete' WHERE id=?",root);
        call("PUT","folders/"+a,Map.of("folderName","b")).andExpect(status().isOk());
        call("GET","folders/tree?projectId="+project,null).andExpect(jsonPath("$.data[0].id").value(root))
                .andExpect(jsonPath("$.data[0].depth").value(0)).andExpect(jsonPath("$.data[0].folderName").value("/"));
        assertThat(jdbc.queryForObject("SELECT path_cache FROM tb_file_folder WHERE id=?",String.class,root)).isEqualTo("/");
        call("PUT","folders/"+root,Map.of("folderName","bad")).andExpect(status().isConflict());
    }

    @Test void missingLegacyMetadataUsesExplicitNullAcrossFileResponsesAndSchema() throws Exception {
        long s3 = file(root,"s3");
        jdbc.update("UPDATE tb_file_object SET content_type=NULL WHERE id=?",s3);
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,origin,external_url,status,created_by,updated_by)
                VALUES (?,?,?,'external','EXTERNAL','https://example.test/file','AVAILABLE','seed','seed')
                """,project,root,config);
        long external = jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=? AND display_name='external'",Long.class,project);
        for (long id : new long[]{s3,external}) {
            String name = id==s3 ? "s3" : "external";
            var list = data(call("GET","files?projectId="+project+"&search="+name,null).andExpect(status().isOk())).get("items").get(0);
            var detail = data(call("GET","files/"+id,null).andExpect(status().isOk()));
            var rename = data(call("PUT","files/"+id+"/rename",Map.of("displayName",name+"2")).andExpect(status().isOk()));
            for (JsonNode row : new JsonNode[]{list,detail,rename}) {
                assertThat(row.path("contentType").isNull()).isTrue();
                if (id==s3) assertThat(row.path("sizeBytes").asLong()).isEqualTo(10);
                else assertThat(row.path("sizeBytes").isNull()).isTrue();
                assertThat(row.has("etag")).isFalse();
            }
        }
        var spec = Path.of("..",".ai-factory","api","openapi","aws-file-center-api.yaml");
        JsonNode schemas = json.valueToTree(new Yaml().load(Files.readString(spec)));
        for (String name : new String[]{"File","FileDetail"}) {
            JsonNode schema = schemas.path("components").path("schemas").path(name);
            for (String property : new String[]{"contentType","sizeBytes"}) {
                assertThat(schema.path("required")).contains(json.getNodeFactory().textNode(property));
                assertThat(schema.path("properties").path(property).path("nullable").asBoolean()).isTrue();
            }
        }
    }
}
