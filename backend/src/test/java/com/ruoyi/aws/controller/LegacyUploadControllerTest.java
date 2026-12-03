package com.ruoyi.aws.controller;

import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.service.*;
import com.ruoyi.version.controller.admin.VersionUploadController;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LegacyUploadControllerTest {
    final LegacyUploadService uploads=mock(LegacyUploadService.class);
    final MockMvc mvc=MockMvcBuilders.standaloneSetup(new VersionUploadController(uploads)).build();
    final MockMultipartFile file=new MockMultipartFile("file","a.zip","application/zip",new byte[]{1});
    @Test void packageAndHotBindLegacyParametersAndReturnAcceptedWithoutUnverifiedDownloadUrl() throws Exception {
        when(uploads.upload(any(),eq(1L),eq(2L),eq("m"),eq(7L),eq(8L),eq("key"))).thenReturn(new LegacyUploadService.Result("key",null,1,"md5",3,1,FileStatus.UPLOADING,null,"sha"));
        for(String route:new String[]{"package","hot"}) {
            mvc.perform(multipart("/version/upload/"+route).file(file).param("projectId","1").param("folderId","2").param("merchantNo","m").param("retryFileId","7").param("replaceFileId","8").header("Idempotency-Key","key"))
                .andExpect(status().isAccepted()).andExpect(header().string("Retry-After","15"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.fileId").value(3)).andExpect(jsonPath("$.data.projectId").value(1)).andExpect(jsonPath("$.data.url").isEmpty());
        }
        verify(uploads,times(2)).upload(any(),eq(1L),eq(2L),eq("m"),eq(7L),eq(8L),eq("key"));
    }
    @Test void verifiedResultPreservesOldFieldsAndOriginalEnvelope() throws Exception {
        when(uploads.upload(any(),isNull(),isNull(),isNull(),isNull(),isNull(),isNull())).thenReturn(new LegacyUploadService.Result("object","/scoped-download",1,"md5",3,1,FileStatus.AVAILABLE,null,"sha"));
        mvc.perform(multipart("/version/upload/package").file(file)).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.objectKey").value("object")).andExpect(jsonPath("$.data.url").value("/scoped-download")).andExpect(jsonPath("$.data.size").value(1)).andExpect(jsonPath("$.data.md5").value("md5"));
    }
    @Test void missingFileAndMalformedProjectReturnUsefulLegacyBadRequestEnvelope() throws Exception {
        mvc.perform(multipart("/version/upload/package")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400)).andExpect(jsonPath("$.errorCode").value("INVALID_ARGUMENT"));
        mvc.perform(multipart("/version/upload/hot").file(file).param("projectId","not-a-project")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400)).andExpect(jsonPath("$.errorCode").value("INVALID_ARGUMENT"));
        verifyNoInteractions(uploads);
    }
    @Test void oldStatusRouteReturnsTheOwnedUploadProgressEnvelope() throws Exception {
        when(uploads.status(3)).thenReturn(new LegacyUploadService.Result("object",null,1,"md5",3,1,FileStatus.UPLOADING,null,"sha"));
        mvc.perform(get("/version/upload/files/3")).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.fileId").value(3)).andExpect(jsonPath("$.data.status").value("UPLOADING")).andExpect(jsonPath("$.data.url").isEmpty());
    }
    @Test void scopedFailureKeepsHttpStatusAndLegacyErrorEnvelope() throws Exception {
        when(uploads.upload(any(),any(),any(),any(),any(),any(),any())).thenThrow(StorageFailure.metadataMissing());
        mvc.perform(multipart("/version/upload/hot").file(file)).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value(404)).andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }
}
