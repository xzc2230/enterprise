package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.domain.AwsValues.*;
import com.ruoyi.aws.mapper.*;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyDraftDeletionTest {
    final MetadataAccess db=mock(MetadataAccess.class);
    final VersionReleaseMapper mapper=mock(VersionReleaseMapper.class);
    final VersionReleaseFileMapper links=mock(VersionReleaseFileMapper.class);
    final AwsReleaseService service=new AwsReleaseService(db,mapper,links,mock(ReleaseCacheEvictions.class));
    @BeforeEach void setup() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(1L,"test",Set.of()),null,List.of()));
    }
    @AfterEach void cleanup(){SecurityContextHolder.clearContext();}
    VersionRelease release(long id,ReleaseStatus status) {
        var row=new VersionRelease();row.setId(id);row.setProjectId(7L);row.setStatus(status);
        when(mapper.selectById(id)).thenReturn(row);when(mapper.selectByIdForUpdate(id)).thenReturn(row);
        return row;
    }
    @Test void deletionLocksProjectAndUnlinksWithAuditBeforeSoftDeletingDraft() {
        release(42,ReleaseStatus.DRAFT);
        var link=new VersionReleaseFile();link.setReleaseId(42L);link.setProjectId(7L);link.setFileId(9L);link.setFileRole(FileRole.PACKAGE);
        when(links.selectList(42)).thenReturn(List.of(link));
        when(links.unlink(7,42,9,FileRole.PACKAGE,"user:1")).thenReturn(1);
        when(mapper.softDeleteDraft(42,"user:1")).thenReturn(1);
        service.deleteDrafts(List.of(42L));
        var order=inOrder(db,mapper,links);
        order.verify(mapper,times(2)).selectById(42);
        order.verify(db).writable(7);order.verify(mapper).selectByIdForUpdate(42);
        order.verify(links).selectList(42);order.verify(links).unlink(7,42,9,FileRole.PACKAGE,"user:1");
        order.verify(mapper).softDeleteDraft(42,"user:1");
    }
    @Test void publishedAndOfflineRowsCannotBeDeleted() {
        for(var state:List.of(ReleaseStatus.PUBLISHED,ReleaseStatus.OFFLINE)) {
            release(42,state);
            assertThatThrownBy(()->service.deleteDrafts(List.of(42L))).isInstanceOf(StorageFailure.class);
        }
        verifyNoInteractions(links);verify(mapper,never()).softDeleteDraft(anyLong(),anyString());
    }
    @Test void entireBatchIsValidatedBeforeAnyUnlinkOrDelete() {
        release(42,ReleaseStatus.DRAFT);release(43,ReleaseStatus.PUBLISHED);
        assertThatThrownBy(()->service.deleteDrafts(List.of(43L,42L))).isInstanceOf(StorageFailure.class);
        verifyNoInteractions(links);verify(mapper,never()).softDeleteDraft(anyLong(),anyString());
    }
    @Test void lostLinkUnlinkOrLostDeleteAbortsInsteadOfClaimingSuccess() {
        release(42,ReleaseStatus.DRAFT);when(links.selectList(42)).thenReturn(List.of());
        assertThatThrownBy(()->service.deleteDrafts(List.of(42L))).isInstanceOf(StorageFailure.class);
    }
}
