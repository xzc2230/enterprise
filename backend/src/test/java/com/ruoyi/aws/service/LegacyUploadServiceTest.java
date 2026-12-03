package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.mapper.FileObjectMapper;
import java.io.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class LegacyUploadServiceTest {
    final LegacyProjectResolver resolver=mock(LegacyProjectResolver.class);
    final AwsMultipartUploadService uploads=mock(AwsMultipartUploadService.class);
    final FileObjectMapper files=mock(FileObjectMapper.class);
    final AwsFileService details=mock(AwsFileService.class);
    final LegacyUploadPartTransport transport=mock(LegacyUploadPartTransport.class);
    final AwsDownloadTokenService tokens=mock(AwsDownloadTokenService.class);
    final org.springframework.jdbc.core.JdbcTemplate jdbc=mock(org.springframework.jdbc.core.JdbcTemplate.class);
    final LegacyUploadService service=new LegacyUploadService(resolver,uploads,files,details,transport,tokens,jdbc);
    final LoginUser user=new LoginUser(7L,"test",Set.of("version:config:edit"));
    @BeforeEach void setup(){
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,List.of()));
        when(resolver.project(null,null,true)).thenReturn(1L);when(resolver.folder(1,null)).thenReturn(2L);
        when(uploads.initiate(any(),anyString(),eq(user))).thenReturn(new UploadInitiateResponse(3,"4",16L*1024*1024));
        when(uploads.sign(eq(4L),any(),eq(user))).thenAnswer(i->{var s=i.getArgument(1,UploadCompleteRequest.Sign.class);return new AwsMultipartUploadService.PartUrl(s.partNumber(),"https://example.test/part",Instant.now().plusSeconds(100),UUID.randomUUID().toString());});
        when(transport.put(anyString(),any(byte[].class))).thenReturn("etag");
        when(uploads.complete(eq(4L),any(),anyString(),eq(user))).thenAnswer(i->{var c=i.getArgument(1,UploadCompleteRequest.class);return new FileView(3,1,2,"a.zip","application/zip","zip",3L,"etag",null,"md5",c.sha256(),AwsValues.FileStatus.UPLOADING,null,null,null);});
        var row=new FileObject();row.setId(3L);row.setProjectId(1L);row.setObjectKey("merchant/m/project/p/object");when(files.selectById(3)).thenReturn(row);
    }
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @Test void oldMultipartStreamsThroughCurrentLifecycleAndPreservesRetryAndReplacement(){
        var file=new MockMultipartFile("file","a.zip","application/zip",new byte[]{1,2,3}){@Override public byte[] getBytes(){throw new AssertionError("Whole file buffering forbidden");}};
        var result=service.upload(file,null,null,null,7L,8L,"stable-key");
        assertThat(result.fileId()).isEqualTo(3);assertThat(result.projectId()).isEqualTo(1);assertThat(result.url()).isNull();assertThat(result.status()).isEqualTo(AwsValues.FileStatus.UPLOADING);
        var request=org.mockito.ArgumentCaptor.forClass(UploadInitiateRequest.class);verify(uploads).initiate(request.capture(),eq("stable-key"),eq(user));
        assertThat(request.getValue().sha256()).isEqualTo("039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81");
        assertThat(request.getValue().md5()).isEqualTo("5289df737df57326fcdd22597afb1fac");assertThat(request.getValue().retryFileId()).isEqualTo(7);assertThat(request.getValue().replaceFileId()).isEqualTo(8);
        var complete=org.mockito.ArgumentCaptor.forClass(UploadCompleteRequest.class);verify(uploads).complete(eq(4L),complete.capture(),anyString(),eq(user));assertThat(complete.getValue().results()).singleElement().satisfies(o->assertThat(o.outcome()).isEqualTo("SUCCEEDED"));
    }
    @Test void largerUploadsSendBoundedPartsAndAllObservations(){
        byte[] data=new byte[(int)UploadPolicy.PART_SIZE+9];
        service.upload(new MockMultipartFile("file","a.zip","application/zip",data),null,null,null,null,null,null);
        var buffers=org.mockito.ArgumentCaptor.forClass(byte[].class);verify(transport,times(2)).put(anyString(),buffers.capture());
        assertThat(buffers.getAllValues()).extracting(b->b.length).containsExactly((int)UploadPolicy.PART_SIZE,9);
        var request=org.mockito.ArgumentCaptor.forClass(UploadCompleteRequest.class);verify(uploads).complete(eq(4L),request.capture(),anyString(),eq(user));assertThat(request.getValue().parts()).hasSize(2);assertThat(request.getValue().results()).hasSize(2);
    }
    @Test void stableMultipartReplayDoesNotReuploadOrAbortAnAcceptedVerification(){
        var progress=new UploadProgress("VERIFYING","STREAM_SHA256",null,null,null,0,null,"4",false);
        var view=new FileView(3,1,2,"a.zip","application/zip","zip",3L,null,null,"md5","sha",AwsValues.FileStatus.UPLOADING,null,null,null,progress);
        when(details.get(3)).thenReturn(new AwsFileService.Detail(view,null,List.of(),null));
        var result=service.upload(new MockMultipartFile("file","a.zip","application/zip",new byte[]{1,2,3}),null,null,null,null,null,"stable-key");
        assertThat(result.progress()).isEqualTo(progress);
        verify(uploads,never()).sign(anyLong(),any(),any());verify(uploads,never()).complete(anyLong(),any(),anyString(),any());verify(uploads,never()).abort(anyLong(),anyList(),anyString(),any());
    }
    @Test void stableMultipartReplayReturnsAlreadyVerifiedResultWithoutWritingAgain(){
        var view=new FileView(3,1,2,"a.zip","application/zip","zip",3L,"etag",null,"md5","sha",AwsValues.FileStatus.AVAILABLE,null,null,null);
        when(details.get(3)).thenReturn(new AwsFileService.Detail(view,null,List.of(),null));
        when(tokens.link(1,3,null)).thenReturn("/download");
        var result=service.upload(new MockMultipartFile("file","a.zip","application/zip",new byte[]{1,2,3}),null,null,null,null,null,"stable-key");
        assertThat(result.status()).isEqualTo(AwsValues.FileStatus.AVAILABLE);assertThat(result.url()).isEqualTo("/download");
        verify(uploads,never()).sign(anyLong(),any(),any());verify(uploads,never()).complete(anyLong(),any(),anyString(),any());
    }
    @Test void statusRequiresAnUploadSessionOwnedByThisExactUserBeforeReturningDetails(){
        when(jdbc.queryForObject(anyString(),eq(Integer.class),eq(3L),eq(1L),eq("user:7"))).thenReturn(0);
        assertThatThrownBy(()->service.status(3)).isInstanceOf(StorageFailure.class);
        verifyNoInteractions(details,tokens);
    }
    @Test void statusEnforcesCurrentProjectAccessEvenForOwnedUploadSession(){
        when(jdbc.queryForObject(anyString(),eq(Integer.class),eq(3L),eq(1L),eq("user:7"))).thenReturn(1);
        when(details.get(3)).thenThrow(StorageFailure.missingProject());
        assertThatThrownBy(()->service.status(3)).isInstanceOf(StorageFailure.class);
        verifyNoInteractions(tokens);
    }
    @Test void statusDistinguishesVerificationAndFailureWithoutIssuingUnverifiedLinks(){
        when(jdbc.queryForObject(anyString(),eq(Integer.class),eq(3L),eq(1L),eq("user:7"))).thenReturn(1);
        for(var status:List.of(AwsValues.FileStatus.UPLOADING,AwsValues.FileStatus.FAILED)) {
            var progress=new UploadProgress(status==AwsValues.FileStatus.FAILED?"FAILED":"VERIFYING","STREAM_SHA256",null,null,null,0,null,"4",false);
            var view=new FileView(3,1,2,"a.zip","application/zip","zip",3L,null,null,"md5","sha",status,null,null,null,progress);
            when(details.get(3)).thenReturn(new AwsFileService.Detail(view,null,List.of(),null));
            var result=service.status(3);assertThat(result.status()).isEqualTo(status);assertThat(result.progress()).isEqualTo(progress);assertThat(result.url()).isNull();
        }
        verifyNoInteractions(tokens);
    }
    @Test void statusIssuesLegacyScopedLinkOnlyForOwnedAvailableFile(){
        when(jdbc.queryForObject(anyString(),eq(Integer.class),eq(3L),eq(1L),eq("user:7"))).thenReturn(1);
        var view=new FileView(3,1,2,"a.zip","application/zip","zip",3L,"etag",null,"md5","sha",AwsValues.FileStatus.AVAILABLE,null,null,null);
        when(details.get(3)).thenReturn(new AwsFileService.Detail(view,null,List.of(),null));when(tokens.link(1,3,null)).thenReturn("/scoped");
        var result=service.status(3);assertThat(result.url()).isEqualTo("/scoped");assertThat(result.fileId()).isEqualTo(3);assertThat(result.md5()).isEqualTo("md5");assertThat(result.size()).isEqualTo(3);assertThat(result.sha256()).isEqualTo("sha");
    }
    @Test void failedPartAbortsOnlyItsAuthenticatedSession(){
        when(transport.put(anyString(),any())).thenThrow(StorageFailure.unavailable());
        assertThatThrownBy(()->service.upload(new MockMultipartFile("file","a.zip","application/zip",new byte[]{1}),null,null,null,null,null,null)).isInstanceOf(StorageFailure.class);
        verify(uploads).abort(eq(4L),anyList(),anyString(),eq(user));verify(uploads,never()).complete(anyLong(),any(),anyString(),any());
    }
}
