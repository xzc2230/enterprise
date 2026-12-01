package com.ruoyi.aws.storage;

import com.ruoyi.aws.service.AwsDownloadTokenService;
import com.ruoyi.aws.service.ProjectHttpFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import java.net.URI;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Consumer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

class DownloadSignatureDeadlineTest extends ProjectHttpFixture {
    @Autowired AwsDownloadTokenService grants;
    @MockBean S3ClientFactory clients;
    @SpyBean S3ObjectGateway gateway;

    private long file() throws Exception {
        var project=created().get("id").asLong();
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,object_key,origin,size_bytes,sha256,
                    object_version_id,status,created_by,updated_by)
                SELECT ?,id,?,'file','test-versioned','S3',1,REPEAT('a',64),'v1','AVAILABLE','fixture','fixture'
                FROM tb_file_folder WHERE root_project=?
                """,project,config,project);
        var file=jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=?",Long.class,project);
        doReturn(new S3ObjectGateway.Identity("v1","etag",1,null,Map.of(),null)).when(gateway).headPublished(any(),any());
        return file;
    }

    private S3Presigner signer() {
        return S3Presigner.builder().region(Region.US_EAST_1).credentialsProvider(
                StaticCredentialsProvider.create(AwsBasicCredentials.create("fixture","fixture"))).build();
    }

    @Test void slowSignerSetupCannotExtendTheSignedUrlBeyondTheGrant() throws Exception {
        long file=file();
        doAnswer(call->{
            Thread.sleep(2200); // Endpoint resolution/credential setup before the SDK selects its signing instant.
            return signer();
        }).when(clients).presigner(any());
        var token=grants.issue(file,null,Duration.ofSeconds(12));
        var expires=grants.verify(token,file).expiresAt();
        var response=mvc.perform(get("/api/aws/files/"+file+"/download").param("token",token)).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(302);
        var signed=URI.create(response.getRedirectedUrl());
        var query=org.springframework.web.util.UriComponentsBuilder.fromUri(signed).build(true).getQueryParams();
        var issued=Instant.from(DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmssX").parse(query.getFirst("X-Amz-Date")));
        long seconds=Long.parseLong(query.getFirst("X-Amz-Expires"));
        assertThat(seconds).isBetween(1L,60L);
        assertThat(issued.plusSeconds(seconds)).isBeforeOrEqualTo(expires);
        var shortGrant=grants.issue(file,null,Duration.ofSeconds(2));
        var tooLate=mvc.perform(get("/api/aws/files/"+file+"/download").param("token",shortGrant)).andReturn().getResponse();
        assertThat(tooLate.getStatus()).isEqualTo(401);
        assertThat(tooLate.getHeader("Location")).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_download_record WHERE file_id=?",Integer.class,file)).isOne();
    }

    @Test void signatureStartingLateInsideTheSdkIsRejectedBeforeMetering() throws Exception {
        long file=file();
        try (var actual=signer()) {
            var slow=mock(S3Presigner.class);
            doAnswer(call->{
                Thread.sleep(2200); // The SDK signing clock advances after the request's lifetime was chosen.
                Consumer<GetObjectPresignRequest.Builder> builder=call.getArgument(0);
                return actual.presignGetObject(builder);
            }).when(slow).presignGetObject(org.mockito.ArgumentMatchers.<Consumer<GetObjectPresignRequest.Builder>>any());
            when(clients.presigner(any())).thenReturn(slow);
            var token=grants.issue(file,null,Duration.ofSeconds(12));
            var response=mvc.perform(get("/api/aws/files/"+file+"/download").param("token",token)).andReturn().getResponse();
            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getHeader("Location")).isNull();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tb_download_record WHERE file_id=?",Integer.class,file)).isZero();
        }
    }
}
