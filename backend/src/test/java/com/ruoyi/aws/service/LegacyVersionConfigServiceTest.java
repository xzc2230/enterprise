package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.domain.AwsValues.*;
import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.mapper.*;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LegacyVersionConfigServiceTest {
    final AwsReleaseService releases=mock(AwsReleaseService.class);
    final LegacyProjectResolver resolver=mock(LegacyProjectResolver.class);
    final LegacyReleaseIdMapper ids=mock(LegacyReleaseIdMapper.class);
    final StorageProjectMapper projects=mock(StorageProjectMapper.class);
    final FileObjectMapper files=mock(FileObjectMapper.class);
    final AwsDownloadTokenService tokens=mock(AwsDownloadTokenService.class);
    final LegacyVersionConfigService service=new LegacyVersionConfigService(releases,resolver,ids,projects,
        new MetadataAccess(null,null,null,files,null,null),tokens);
    final ReleaseRequest fields=new ReleaseRequest(7L,"android","stable","package","2","1",false,false,"title","content",
        List.of(new ReleaseRequest.File(9L,FileRole.PACKAGE,0,true)));
    final AwsReleaseService.View current=new AwsReleaseService.View(42,"uuid",fields,ReleaseStatus.DRAFT,null);
    @BeforeEach void setup() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(1L,"test",Set.of()),null,List.of()));
        var project=new StorageProject();project.setId(7L);project.setMerchantNo("m");
        when(projects.selectById(7)).thenReturn(project);
        when(resolver.project(eq(7L),any(),eq(true))).thenReturn(7L);
        when(resolver.project(eq(7L),any(),eq(false))).thenReturn(7L);
        var file=new FileObject();file.setId(9L);file.setProjectId(7L);file.setStatus(FileStatus.AVAILABLE);file.setMd5("abcd");file.setSizeBytes(12L);
        when(files.selectById(9)).thenReturn(file);
        when(ids.apiId(42)).thenReturn(100L);
        when(ids.find(100)).thenReturn(new LegacyReleaseIdMapper.Mapping(100,42L));
        when(releases.get(42)).thenReturn(current);
        when(releases.create(any())).thenReturn(current);
        when(tokens.link(7,9,null)).thenReturn("/api/aws/files/9/download?token=signed");
    }
    @AfterEach void cleanup(){SecurityContextHolder.clearContext();}
    LegacyVersionConfigRequest input() {
        var value=new LegacyVersionConfigRequest();value.setProjectId(7L);value.setConfigType("package");
        value.setPlatform("android");value.setChannel("stable");value.setVersion("2");value.setMinVersion("1");value.setFileId(9L);
        return value;
    }
    @Test void mapsLegacyFieldsToCurrentReleaseAndReturnsEnrichedEnvelopeFields() throws Exception {
        var found=service.create(input());
        assertThat(found.id()).isEqualTo(100);assertThat(found.releaseId()).isEqualTo(42);
        assertThat(found.merchantNo()).isEqualTo("m");assertThat(found.configType()).isEqualTo("package");
        assertThat(found.status()).isEqualTo("draft");assertThat(found.fileMd5()).isEqualTo("abcd");assertThat(found.fileSize()).isEqualTo(12);
        verify(releases).create(argThat(r->r.projectId()==7 && r.releaseType().equals("package") && r.files().equals(fields.files())));
        var json=new ObjectMapper().valueToTree(found);
        assertThat(json.get("projectId").asLong()).isEqualTo(7);assertThat(json.get("releaseType").asText()).isEqualTo("package");
        assertThat(json.get("files").get(0).get("fileId").asLong()).isEqualTo(9);
    }
    @Test void rejectsAliasConflictsBeforeCreatingAnything() {
        var input=input();input.setReleaseType("hot");
        assertThatThrownBy(()->service.create(input)).isInstanceOf(StorageFailure.class);
        verifyNoInteractions(releases);
    }
    @Test void rejectsForeignUnavailableAndUnknownFiles() {
        var input=input();input.setFileId(99L);
        assertThatThrownBy(()->service.create(input)).isInstanceOf(StorageFailure.class);
        var foreign=files.selectById(9);foreign.setProjectId(8L);
        assertThatThrownBy(()->service.create(input())).isInstanceOf(StorageFailure.class);
        foreign.setProjectId(7L);foreign.setStatus(FileStatus.UPLOADING);
        assertThatThrownBy(()->service.create(input())).isInstanceOf(StorageFailure.class);
        verifyNoInteractions(releases);
    }
    @Test void rejectsUnverifiedRemoteUrlAndConflictingFileMetadata() {
        var input=input();input.setDownloadUrl("https://external.example/private");
        assertThatThrownBy(()->service.create(input)).isInstanceOf(StorageFailure.class);
        input.setDownloadUrl(null);input.setFileMd5("different");
        assertThatThrownBy(()->service.create(input)).isInstanceOf(StorageFailure.class);
        input.setFileMd5(null);input.setFileSize(999L);
        assertThatThrownBy(()->service.create(input)).isInstanceOf(StorageFailure.class);
        verifyNoInteractions(releases);
    }
    @Test void resolvesOnlySignedScopedExistingFileUrls() {
        var input=input();input.setFileId(null);input.setDownloadUrl("/api/aws/files/9/download?token=signed");
        when(tokens.verify("signed",9)).thenReturn(new AwsDownloadTokenService.DownloadGrant(UUID.randomUUID(),9,null,7,
            java.time.Instant.now(),java.time.Instant.now().plusSeconds(300)));
        service.create(input);
        verify(tokens).verify("signed",9);
        verify(releases).create(argThat(r->r.files().getFirst().fileId()==9));
    }
    @Test void rejectsFileIdVersusFileArrayConflicts() {
        var input=input();input.setFiles(List.of(new ReleaseRequest.File(8L,FileRole.PACKAGE,0,true)));
        assertThatThrownBy(()->service.create(input)).isInstanceOf(StorageFailure.class);
        verifyNoInteractions(releases);
    }
    @Test void missingProjectNeverTriggersGlobalReleaseQuery() {
        when(resolver.project(null,null,false)).thenThrow(StorageFailure.invalidUpload("LEGACY_PROJECT_AMBIGUOUS","Provide projectId"));
        assertThatThrownBy(()->service.list(null,null,null,null,null,null,1,20)).isInstanceOf(StorageFailure.class);
        verifyNoInteractions(releases);
    }
    @Test void listUsesScopedPagingAndLegacyTypeAndStatusFilters() {
        when(releases.list(7,null,null,2,3,"package","PUBLISHED")).thenReturn(new AwsReleaseService.Page(List.of(current),4));
        var page=service.list(7L,null,"","","package","published",2,3);
        assertThat(page.total()).isEqualTo(4);assertThat(page.items()).hasSize(1);
        verify(resolver).project(7L,null,false);
    }
    @Test void idResolutionNeverFallsThroughToNativeReleaseId() {
        assertThatThrownBy(()->service.publish(42)).isInstanceOf(StorageFailure.class);
        verify(releases,never()).publish(anyLong());
        when(ids.find(5)).thenReturn(new LegacyReleaseIdMapper.Mapping(5,null));
        when(ids.unimportedAccessible(5,1)).thenReturn(true);
        assertThatThrownBy(()->service.publish(5)).isInstanceOfSatisfying(StorageFailure.class,e->assertThat(e.detail().reason()).isEqualTo("LEGACY_CONFIG_NOT_IMPORTED"));
        verify(releases,never()).publish(anyLong());
    }
    @Test void foreignUnimportedIdsRemainUndiscoverable() {
        when(ids.find(5)).thenReturn(new LegacyReleaseIdMapper.Mapping(5,null));
        assertThatThrownBy(()->service.get(5)).isInstanceOfSatisfying(StorageFailure.class,e->assertThat(e.status().value()).isEqualTo(404));
    }
    @Test void failedAuthorizationDoesNotCreateApiMapping() {
        when(releases.get(42)).thenThrow(StorageFailure.missingProject());
        assertThatThrownBy(()->service.get(100)).isInstanceOf(StorageFailure.class);
        verify(ids,never()).ensure(anyLong());
    }
    @Test void transitionsAndCopyDelegateToSameReleaseAndPreserveMappedIds() {
        when(releases.publish(42)).thenReturn(new AwsReleaseService.View(42,"uuid",fields,ReleaseStatus.PUBLISHED,null));
        when(releases.offline(42)).thenReturn(new AwsReleaseService.View(42,"uuid",fields,ReleaseStatus.OFFLINE,null));
        when(releases.copy(42)).thenReturn(current);
        assertThat(service.publish(100).status()).isEqualTo("published");
        assertThat(service.offline(100).status()).isEqualTo("offline");assertThat(service.copy(100)).isEqualTo(100);
    }
    @Test void editUsesExistingScopedProjectAndCannotChangeStatusByPayload() {
        var input=input();input.setId(100L);input.setProjectId(null);
        when(releases.edit(eq(42L),any())).thenReturn(current);
        service.edit(input);verify(resolver).project(7L,null,true);
        input.setStatus("published");assertThatThrownBy(()->service.edit(input)).isInstanceOf(StorageFailure.class);
    }
    @Test void deletionOnlyDelegatesResolvedIdsToAuditedDraftDeletion() {
        service.delete(new Long[]{100L});verify(releases).deleteDrafts(List.of(42L));
        assertThatThrownBy(()->service.delete(new Long[]{42L})).isInstanceOf(StorageFailure.class);
    }
}
