package com.ruoyi.aws.storage;

import java.util.Base64;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class BatchChecksumReportTest {
    private String read(String algorithm,String type,String etag,String key) {
        String payload = "{\"checksumAlgorithm\":\""+algorithm+"\",\"checksumType\":\""+type+"\",\"checksum_base64\":\""
                +Base64.getEncoder().encodeToString(new byte[32])+"\",\"etag\":\""+etag+"\"}";
        String row = "bucket,"+key+",v1,succeeded,200,,\""+payload.replace("\"","\"\"")+"\"";
        return S3BatchChecksum.report(row,"bucket","key","v1","\"tag\"");
    }
    @Test void verifiesScopedFullObjectChecksumInTheAwsCsvReport() {
        assertThat(read("SHA256","FULL_OBJECT","tag","key")).isEqualTo("00".repeat(32));
        for (String[] bad : new String[][]{{"SHA256","COMPOSITE","tag","key"},{"SHA1","FULL_OBJECT","tag","key"},
                {"SHA256","FULL_OBJECT","other","key"},{"SHA256","FULL_OBJECT","tag","other"}})
            assertThatThrownBy(()->read(bad[0],bad[1],bad[2],bad[3])).isInstanceOf(S3ObjectGateway.IntegrityFailure.class);
    }
}
