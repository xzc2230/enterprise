package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.mapper.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyProjectResolverTest {
    final ProjectManagementMapper projects=mock(ProjectManagementMapper.class);
    final FileFolderMapper folders=mock(FileFolderMapper.class);
    final AwsProjectAccessService access=mock(AwsProjectAccessService.class);
    final LegacyProjectResolver resolver=new LegacyProjectResolver(projects,folders,access);
    final LoginUser user=new LoginUser(7L,"test",Set.of("version:config:edit"));
    @BeforeEach void login(){SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,List.of()));}
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    ProjectResponse project(long id){return new ProjectResponse(id,"merchant", "code", "name", 1,"USD",AwsValues.EnabledStatus.ENABLED,10,false,null,null);}
    StorageProject row(long id){var p=new StorageProject();p.setId(id);p.setMerchantNo("merchant");return p;}
    @Test void missingProjectRejectsAmbiguityRatherThanTakingFirst(){
        when(projects.page(null,7,0,200)).thenReturn(List.of(project(1),project(2)));
        assertThatThrownBy(()->resolver.project(null,null,true)).isInstanceOfSatisfying(StorageFailure.class,e->assertThat(e.detail().reason()).isEqualTo("LEGACY_PROJECT_AMBIGUOUS"));
        verifyNoInteractions(access);
    }
    @Test void explicitProjectStillChecksScopeAndMerchant(){
        when(access.requireWritable(5,user)).thenReturn(row(5));
        assertThat(resolver.project(5L,"merchant",true)).isEqualTo(5);
        assertThatThrownBy(()->resolver.project(5L,"other",true)).isInstanceOf(StorageFailure.class);
        when(access.requireWritable(6,user)).thenThrow(StorageFailure.missingProject());
        assertThatThrownBy(()->resolver.project(6L,null,true)).isInstanceOf(StorageFailure.class);
    }
    @Test void absentOrDisabledCandidateHasPreciseReason(){
        when(projects.page(null,7,0,200)).thenReturn(List.of());
        assertThatThrownBy(()->resolver.project(null,null,true)).isInstanceOfSatisfying(StorageFailure.class,e->assertThat(e.detail().reason()).isEqualTo("LEGACY_PROJECT_REQUIRED"));
    }
    @Test void missingFolderChoosesOnlyActiveRootAndRejectsForeignFolder(){
        when(access.requireReadable(1,user)).thenReturn(row(1));
        var f=new FileFolder();f.setId(10L);f.setProjectId(1L);f.setStatus(AwsValues.FolderStatus.ACTIVE);
        when(folders.selectList(1,null)).thenReturn(List.of(f));when(folders.selectById(10)).thenReturn(f);
        assertThat(resolver.folder(1,null)).isEqualTo(10);
        f.setProjectId(2L);when(folders.selectById(10)).thenReturn(f);
        assertThatThrownBy(()->resolver.folder(1,10L)).isInstanceOf(StorageFailure.class);
    }
}
