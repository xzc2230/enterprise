package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.ResultActions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public abstract class MetadataHttpFixture extends ProjectHttpFixture {
    protected long project;
    protected long root;

    @BeforeEach
    void initializeRoot() throws Exception {
        var row = created();
        project = row.path("id").asLong();
        root = row.path("rootFolderId").asLong();
    }

    protected ResultActions call(String method, String path, Map<String, ?> body) throws Exception {
        return send(method, path, body, "key-" + UUID.randomUUID());
    }

    ResultActions send(String method, String path, Map<String, ?> body, String key) throws Exception {
        var req = request(HttpMethod.valueOf(method), "/api/aws/" + path).header("Authorization", token);
        if (body != null) req.contentType("application/json").content(json.writeValueAsBytes(body));
        if (key != null) req.header("Idempotency-Key", key);
        return mvc.perform(req);
    }

    JsonNode data(ResultActions response) throws Exception {
        return json.readTree(response.andReturn().getResponse().getContentAsByteArray()).get("data");
    }

    long folder(long parent, String name) throws Exception {
        return data(call("POST", "folders", Map.of("projectId",project,"parentId",parent,"folderName",name))
                .andExpect(status().isCreated())).get("id").asLong();
    }

    protected long file(long parent, String name) {
        String key = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,object_key,origin,
                    size_bytes,content_type,sha256,status,created_by,updated_by)
                VALUES (?,?,?,?,?,'S3',10,'text/plain',REPEAT('a',64),'AVAILABLE','seed','seed')
                """,project,parent,config,name,key);
        return jdbc.queryForObject("SELECT id FROM tb_file_object WHERE object_key=?",Long.class,key);
    }

    protected long batch(long id) {
        return jdbc.queryForObject("SELECT recycle_batch_id FROM tb_file_object WHERE id=?",Long.class,id);
    }
}
