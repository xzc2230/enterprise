package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.ruoyi.aws.mapper.FileFolderMapper;
import com.ruoyi.aws.mapper.StorageProjectMapper;
import com.ruoyi.auth.security.LoginUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

public class AwsProjectServiceTest extends ProjectHttpFixture {
    @SpyBean FileFolderMapper folders;
    @Autowired AwsProjectAccessService access;

    @Test
    void effectiveCurrencyResolvesOnFirstReadAfterUtcRollover(@Autowired StorageProjectMapper projects) throws Exception {
        long id = created().get("id").asLong();
        LocalDate month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
        jdbc.update("UPDATE tb_file_operation_task SET effective_month=? WHERE project_id=? AND task_type='CURRENCY_CHANGE'",month.minusMonths(1),id);
        jdbc.update("""
                INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,key_hash,payload_hash,
                    payload,status,effective_month,currency,created_by,updated_by)
                VALUES (?,?,'CURRENCY_CHANGE','project.currency','user:1',REPEAT('a',64),REPEAT('b',64),
                    '{}','SUCCEEDED',?,'EUR','fixture','fixture')
                """,merchant,id,month);
        mvc.perform(get(ROUTE + "/" + id).header("Authorization",token)).andExpect(jsonPath("$.data.currency").value("EUR"))
                .andExpect(jsonPath("$.data.pendingCurrency").doesNotExist());
        assertThat(projects.selectById(id).getCurrency()).isEqualTo("EUR");
        assertThat(jdbc.queryForObject("SELECT currency FROM tb_file_operation_task WHERE project_id=? AND effective_month=?",String.class,id,month.minusMonths(1)))
                .isEqualTo("USD");
    }


    @Test
    void deleteProjectRemovesItsEmptyFolderTree() throws Exception {
        JsonNode project = created();
        long id = project.get("id").asLong();
        long parent = project.get("rootFolderId").asLong();
        for (int depth = 1; depth <= 2; depth++) {
            jdbc.update("""
                    INSERT INTO tb_file_folder(project_id,parent_id,folder_name,path_cache,depth,status,created_by,updated_by)
                    VALUES (?,?,'empty','/empty',?,'ACTIVE','fixture','fixture')
                    """,id,parent,depth);
            parent = jdbc.queryForObject("SELECT id FROM tb_file_folder WHERE project_id=? AND depth=?",Long.class,id,depth);
        }
        mvc.perform(delete(ROUTE + "/" + id).header("Authorization",token)).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_folder WHERE project_id=?",Integer.class,id)).isZero();
    }

    @Test
    void newMigrationPinAfterProbeBlocksRebindAndProjectDeletion() throws Exception {
        long id = created().get("id").asLong();
        long target = newConfig();
        long generation = jdbc.queryForObject("SELECT config_version FROM tb_aws_storage_config WHERE id=?",Long.class,target);
        doAnswer(call -> {
            jdbc.update("""
                    INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,key_hash,
                        payload_hash,payload,status,created_by,updated_by)
                    VALUES (?,?,'STORAGE_MIGRATE','migrate','user:1',REPEAT('1',64),REPEAT('2',64),
                        JSON_OBJECT('sourceConfigId',?,'targetConfigId',?),'PENDING','fixture','fixture')
                    """,merchant,id,config,target);
            return generation;
        }).when(verifier).verifyForBinding(eq(target),anyString());
        edit(id,Map.of("projectName","Other","status","ENABLED","storageConfigId",target)).andExpect(status().isConflict());
        mvc.perform(delete(ROUTE + "/" + id).header("Authorization",token)).andExpect(status().isConflict());
        mvc.perform(get(ROUTE + "/" + id).header("Authorization",token))
                .andExpect(jsonPath("$.data.storageConfigId").value(config)).andExpect(jsonPath("$.data.projectName").value("App"));
    }

    @Test
    void staleRebindProofCannotSwitchStorage() throws Exception {
        long id = created().get("id").asLong();
        long target = newConfig();
        doReturn(-1L).when(verifier).verifyForBinding(eq(target),anyString());
        edit(id,Map.of("projectName","App","status","ENABLED","storageConfigId",target)).andExpect(status().isConflict());
        mvc.perform(get(ROUTE + "/" + id).header("Authorization",token)).andExpect(jsonPath("$.data.storageConfigId").value(config));
    }


    @Test
    void rootFailureRollsBackAdmissionAndConfigGeneration() throws Exception {
        long before = jdbc.queryForObject("SELECT config_version FROM tb_aws_storage_config WHERE id=?",Long.class,config);
        doReturn(0).when(folders).insert(any());
        createProject(merchant,"app").andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_storage_project WHERE merchant_no=?",Integer.class,merchant)).isZero();
        assertThat(jdbc.queryForObject("SELECT config_version FROM tb_aws_storage_config WHERE id=?",Long.class,config)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT first_bound_at IS NULL FROM tb_aws_storage_config WHERE id=?",Boolean.class,config)).isTrue();
    }

    @Test
    void admissionRechecksAuthorizationAfterRemoteVerification() throws Exception {
        doAnswer(call -> {
            jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=?",user);
            return 0L;
        }).when(verifier).verifyForBinding(eq(config),anyString());
        createProject(merchant,"app").andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_storage_project WHERE merchant_no=?",Integer.class,merchant)).isZero();
    }

    @Test
    void disabledProjectRemainsReadableAndCanBeReenabledByItsManager(@Autowired TransactionTemplate tx) throws Exception {
        long id = created().get("id").asLong();
        var principal = new LoginUser(user,merchant,Set.of());
        edit(id,Map.of("status","DISABLED","projectName","App")).andExpect(status().isOk());
        assertThat(access.requireReadable(id,principal).getId()).isEqualTo(id);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tx.execute(status -> access.requireWritable(id,principal)))
                .isInstanceOf(StorageFailure.class);
        edit(id,Map.of("status","ENABLED","projectName","App")).andExpect(status().isOk());
        long authorizedId = tx.execute(status -> access.requireWritable(id,principal).getId());
        assertThat(authorizedId).isEqualTo(id);
    }

    @Test
    void atomicallyCreatesUniqueRootAndRejectsDuplicate() throws Exception {
        JsonNode project = created();
        long id = project.get("id").asLong();
        assertThat(jdbc.queryForObject("SELECT id FROM tb_file_folder WHERE project_id=? AND parent_id IS NULL AND depth=0",Long.class,id))
                .isEqualTo(project.get("rootFolderId").asLong());
        String root = jdbc.queryForObject("SELECT root_prefix FROM tb_storage_project WHERE id=?",String.class,id);
        assertThat(root).isEqualTo("merchant/" + merchant + "/project/app");
        verify(verifier).verifyForBinding(config,root);
        createProject(merchant,"app").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_storage_project WHERE merchant_no=?",Integer.class,merchant)).isOne();
        mvc.perform(delete(ROUTE + "/" + id).header("Authorization",token)).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_folder WHERE project_id=?",Integer.class,id)).isZero();
    }

    @Test
    void rejectsAnotherProjectForAMerchantBeforeProbingStorage() throws Exception {
        long id = created().get("id").asLong();
        edit(id,Map.of("projectName","App","status","DISABLED")).andExpect(status().isOk());
        config = newConfig();

        createProject(merchant.toUpperCase(java.util.Locale.ROOT),"different-code")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail.reason").value("PROJECT_MERCHANT_EXISTS"));

        verify(verifier,never()).verifyForBinding(eq(config),anyString());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_storage_project WHERE merchant_no=?",Integer.class,merchant)).isOne();
    }

    @Test
    void concurrentCreationAllowsOnlyOneProjectForTheMerchant() throws Exception {
        long otherConfig = newConfig();
        var bothProbing = new CyclicBarrier(2);
        doAnswer(call -> {
            bothProbing.await(15,TimeUnit.SECONDS);
            return jdbc.queryForObject("SELECT config_version FROM tb_aws_storage_config WHERE id=?",
                    Long.class,(Long)call.getArgument(0));
        }).when(verifier).verifyForBinding(anyLong(),anyString());
        try (var requests = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = requests.submit(() -> createProject(merchant,"first",config).andReturn().getResponse());
            var second = requests.submit(() -> createProject(merchant,"second",otherConfig).andReturn().getResponse());
            var responses = List.of(first.get(30,TimeUnit.SECONDS),second.get(30,TimeUnit.SECONDS));
            assertThat(responses).extracting(response -> response.getStatus()).containsExactlyInAnyOrder(201,409);
            var conflict = responses.stream().filter(response -> response.getStatus()==409).findFirst().orElseThrow();
            assertThat(json.readTree(conflict.getContentAsByteArray()).at("/detail/reason").asText())
                    .isEqualTo("PROJECT_MERCHANT_EXISTS");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_storage_project WHERE merchant_no=?",Integer.class,merchant)).isOne();
    }

    @Test
    void disabledOrStaleConfigurationPreventsCreation() throws Exception {
        jdbc.update("UPDATE tb_aws_storage_config SET status='DISABLED' WHERE id=?",config);
        createProject(merchant,"app").andExpect(status().isConflict());
        jdbc.update("UPDATE tb_aws_storage_config SET status='ENABLED' WHERE id=?",config);
        doReturn(-1L).when(verifier).verifyForBinding(eq(config),anyString());
        createProject(merchant,"app").andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_storage_project WHERE merchant_no=?",Integer.class,merchant)).isZero();
    }

    @Test
    void rebindConsumesVerifiedVersionAndBlocksExistingFilesAndBills() throws Exception {
        var project = created();
        long id = project.get("id").asLong();
        long target = newConfig();
        var change = Map.of("projectName","New", "status","ENABLED", "storageConfigId",target);
        edit(id,change).andExpect(status().isOk()).andExpect(jsonPath("$.data.storageConfigId").value(target));
        var undo = Map.of("projectName","Changed", "status","ENABLED", "storageConfigId",config);
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,object_key,size_bytes,sha256,origin,status,created_by,updated_by)
                VALUES (?, ?, ?, 'file', 'object', 1, REPEAT('0',64), 'S3', 'UPLOADING', 'fixture', 'fixture')
                """, id,project.get("rootFolderId").asLong(),target);
        edit(id,undo).andExpect(status().isConflict());
        mvc.perform(get(ROUTE + "/" + id).header("Authorization",token)).andExpect(jsonPath("$.data.storageBindingLocked").value(true));
        jdbc.update("INSERT INTO tb_project_bill(project_id,period_type,period_start,period_end,currency,status,total_amount,created_by,updated_by) VALUES (?,'DAY','2026-01-01','2026-01-02','USD','OPEN',0,'fixture','fixture')",id);
        jdbc.update("DELETE FROM tb_file_object WHERE project_id=?",id);
        edit(id,undo).andExpect(status().isConflict());
        mvc.perform(delete(ROUTE + "/" + id).header("Authorization",token)).andExpect(status().isConflict());
    }

    @Test
    void currencyChangesUseNextUtcMonthAndRespectEveryEstablishedBillInMonth() throws Exception {
        long id = created().get("id").asLong();
        LocalDate nextMonth = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).plusMonths(1);
        var edit = Map.of("projectName","App","status","ENABLED","currency","EUR","currencyEffectiveFrom",nextMonth.toString());
        edit(id,edit).andExpect(status().isOk()).andExpect(jsonPath("$.data.currency").value("USD"))
                .andExpect(jsonPath("$.data.pendingCurrency").value("EUR"))
                .andExpect(jsonPath("$.data.currencyEffectiveFrom").value(nextMonth.toString()));
        jdbc.update("INSERT INTO tb_project_bill(project_id,period_type,period_start,period_end,currency,status,total_amount,created_by,updated_by) VALUES (?,'DAY',?,?,'EUR','OPEN',0,'fixture','fixture')",
                id,nextMonth.plusDays(5),nextMonth.plusDays(6));
        edit(id,Map.of("projectName","App","status","ENABLED","currency","CNY","currencyEffectiveFrom",nextMonth.toString()))
                .andExpect(status().isConflict());
    }
}
