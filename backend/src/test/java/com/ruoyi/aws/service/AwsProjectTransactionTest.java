package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.mapper.ProjectManagementMapper;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AwsProjectTransactionTest extends ProjectHttpFixture {
    @Autowired SqlSessionTemplate session;
    @Autowired DataSource dataSource;
    @Autowired TransactionTemplate tx;
    @Autowired AwsProjectAccessService access;
    @SpyBean ProjectManagementMapper management;

    @Test
    void writeGuardRequiresBusinessTransaction() throws Exception {
        long id = created().get("id").asLong();
        var principal = new LoginUser(user,merchant,Set.of());
        assertThatThrownBy(() -> access.requireWritable(id,principal))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void guardedBusinessWritePrecedesConcurrentProjectDisable() throws Exception {
        var project = created();
        long id = project.get("id").asLong();
        long root = project.get("rootFolderId").asLong();
        var principal = new LoginUser(user,merchant,Set.of());
        String projectLock = "SELECT id FROM tb_storage_project WHERE id=? FOR UPDATE NOWAIT";
        tx.executeWithoutResult(transaction -> {
            access.requireWritable(id,principal);
            assertThat(canLockNow(projectLock,id)).as("project disable waits for the business transaction").isFalse();
            jdbc.update("""
                    INSERT INTO tb_file_folder(project_id,parent_id,folder_name,path_cache,depth,status,created_by,updated_by)
                    VALUES (?,?,'business','/business',1,'ACTIVE','fixture','fixture')
                    """,id,root);
            assertThat(canLockNow(projectLock,id)).isFalse();
        });
        assertThat(canLockNow(projectLock,id)).isTrue();
        edit(id,Map.of("status","DISABLED","projectName","App")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_file_folder WHERE project_id=? AND parent_id=?",Integer.class,id,root)).isOne();
    }

    @ParameterizedTest(name = "admission holds supporting scopes until commit, rebind={0}")
    @ValueSource(booleans = {false,true})
    void bindingHoldsOtherMerchantsAndProjectsGrantsThroughCommit(boolean rebind) throws Exception {
        long sourceProject = rebind ? created().get("id").asLong() : 0;
        long target = rebind ? newConfig() : config;
        String otherMerchant = newMerchant();
        boundProject(otherMerchant,target);
        jdbc.update("INSERT INTO sys_user_merchant_scope VALUES (?,?)",user,otherMerchant);
        long otherProject = boundProject(newMerchant(),target);
        jdbc.update("INSERT INTO sys_user_project_scope VALUES (?,?)",user,otherProject);

        // detail runs after the membership write and before commit. An independent grant administrator
        // attempts the exclusive row locks required for revocation while the admission is still open.
        var available = new AtomicReference<List<Boolean>>();
        String merchantLock = "SELECT user_id FROM sys_user_merchant_scope WHERE user_id=? AND merchant_no=? FOR UPDATE NOWAIT";
        String projectLock = "SELECT user_id FROM sys_user_project_scope WHERE user_id=? AND project_id=? FOR UPDATE NOWAIT";
        doAnswer(invocation -> {
            available.set(List.of(canLockNow(merchantLock,user,otherMerchant),canLockNow(projectLock,user,otherProject)));
            return session.getMapper(ProjectManagementMapper.class).detail(invocation.getArgument(0));
        }).when(management).detail(anyLong());

        if (rebind) edit(sourceProject,Map.of("status","ENABLED","projectName","App","storageConfigId",target))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.storageConfigId").value(target));
        else createProject(merchant,"new").andExpect(status().isCreated());
        assertThat(available.get()).as("exclusive access to grants during admission").containsExactly(false,false);
        assertThat(jdbc.update("DELETE FROM sys_user_merchant_scope WHERE user_id=? AND merchant_no=?",user,otherMerchant)).isOne();
        assertThat(jdbc.update("DELETE FROM sys_user_project_scope WHERE user_id=? AND project_id=?",user,otherProject)).isOne();
    }

    @ParameterizedTest(name = "completed grant revocation precedes admission, rebind={0}")
    @ValueSource(booleans = {false,true})
    void earlierRevocationOfOtherProjectGrantPreventsMembershipWrite(boolean rebind) throws Exception {
        long source = rebind ? created().get("id").asLong() : 0;
        long target = rebind ? newConfig() : config;
        long otherProject = boundProject(newMerchant(),target);
        jdbc.update("INSERT INTO sys_user_project_scope VALUES (?,?)",user,otherProject);
        doAnswer(call -> {
            jdbc.update("DELETE FROM sys_user_project_scope WHERE user_id=? AND project_id=?",user,otherProject);
            return jdbc.queryForObject("SELECT config_version FROM tb_aws_storage_config WHERE id=?",Long.class,target);
        }).when(verifier).verifyForBinding(eq(target),anyString());
        if (rebind) {
            edit(source,Map.of("status","ENABLED","projectName","App","storageConfigId",target)).andExpect(status().isNotFound());
            assertThat(jdbc.queryForObject("SELECT storage_config_id FROM tb_storage_project WHERE id=?",Long.class,source)).isEqualTo(config);
        } else {
            createProject(merchant,"new").andExpect(status().isNotFound());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_storage_project WHERE merchant_no=?",Integer.class,merchant)).isZero();
        }
    }


    private String newMerchant() {
        String number = UUID.randomUUID().toString().replace("-","");
        jdbc.update("INSERT INTO tb_version_merchant(merchant_no) VALUES (?)",number);
        return number;
    }

    private long boundProject(String number, long target) {
        jdbc.update("""
                INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,
                    created_by,updated_by) VALUES (?,'other','Other',?,?,'USD','fixture','fixture')
                """,number,target,"merchant/" + number + "/project/other");
        return jdbc.queryForObject("SELECT id FROM tb_storage_project WHERE merchant_no=?",Long.class,number);
    }

    /** A second physical connection overlaps the application's transaction without timing-based assertions. */
    private boolean canLockNow(String sql, Object... bindings) {
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var query = connection.prepareStatement(sql)) {
                for (int i = 0; i < bindings.length; i++) query.setObject(i + 1,bindings[i]);
                try (var row = query.executeQuery()) {
                    assertThat(row.next()).isTrue();
                    return true;
                }
            } catch (SQLException failure) {
                if (failure.getErrorCode() == 3572) return false; // MySQL ER_LOCK_NOWAIT
                throw failure;
            } finally {
                connection.rollback();
            }
        } catch (SQLException failure) {
            throw new AssertionError("Could not inspect transactional lock",failure);
        }
    }
}
