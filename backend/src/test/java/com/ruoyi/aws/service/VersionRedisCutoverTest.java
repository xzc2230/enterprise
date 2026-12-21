package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.images.builder.Transferable;
import org.yaml.snakeyaml.Yaml;
import static org.assertj.core.api.Assertions.assertThat;

class VersionRedisCutoverTest {
    @Test void productionIngressIsPrivateByDefaultAndAppliesBrowserAndLoginControls() throws Exception {
        var root=Path.of("..").toAbsolutePath().normalize();
        var compose=new ObjectMapper().valueToTree(new Yaml().load(Files.readString(root.resolve("docker-compose.prod.yml"))));
        assertThat(compose.at("/services/nginx/ports/0").asText()).startsWith("${NGINX_BIND_ADDRESS:-127.0.0.1}:80:");
        String nginx=Files.readString(root.resolve("docker/nginx/nginx.conf"));
        assertThat(nginx).contains("limit_req_zone $binary_remote_addr", "location = /api/aws/auth/login",
                "X-Frame-Options", "DENY", "X-Content-Type-Options", "nosniff",
                "Content-Security-Policy", "frame-ancestors 'none'", "connect-src 'self' ${CSP_CONNECT_SRC}",
                "set_real_ip_from ${TRUSTED_PROXY_CIDR}", "real_ip_header X-Forwarded-For",
                "geo $realip_remote_addr $trusted_ingress", "if ($trusted_ingress = 0)",
                "proxy_set_header X-Forwarded-For $remote_addr");
        assertThat(compose.at("/services/nginx/environment/CSP_CONNECT_SRC").asText())
                .isEqualTo("${AWS_FILE_CENTER_CSP_CONNECT_SRC:?Set exact HTTPS upload origins}");
        assertThat(compose.at("/services/nginx/environment/TRUSTED_PROXY_CIDR").asText())
                .isEqualTo("${AWS_FILE_CENTER_TRUSTED_PROXY_CIDR:?Set the reviewed TLS proxy CIDR}");
        assertThat(compose.at("/services/nginx/volumes/0").asText()).contains("/etc/nginx/templates/nginx.conf.template");
    }

    @Test void productionAdminProvisioningIsCreateOnlyUnlessExactReuseIsExplicit() throws Exception {
        String script=Files.readString(Path.of("../backend/scripts/provision-production-admin.ps1"));
        assertThat(script).contains("ValidateSet('Create','ReuseExact')", "Role member set is not exact",
                "Permission set is not exact", "Merchant scope set is not exact", "Project scope set is not empty");
        assertThat(script).doesNotContain("ON DUPLICATE KEY UPDATE", "INSERT IGNORE");
    }

    @Test void renderedBrowserCspAllowsReviewedPresignedUploadOriginButNotOtherOrigins() throws Exception {
        String reviewed="https://bucket.s3.ap-southeast-1.amazonaws.com https://upload.example.test";
        String rendered=Files.readString(Path.of("../docker/nginx/nginx.conf"))
                .replace("${CSP_CONNECT_SRC}",reviewed);
        String policy=rendered.lines().filter(line->line.contains("Content-Security-Policy")).findFirst().orElseThrow();
        assertThat(policy).contains("style-src 'self' 'unsafe-inline'")
                .contains("script-src 'self' 'wasm-unsafe-eval';")
                .doesNotContain("script-src 'self' 'unsafe-inline'");
        var script=policy.substring(policy.indexOf("script-src")+"script-src".length(),
                policy.indexOf(';',policy.indexOf("script-src"))).trim();
        assertThat(List.of(script.split("\\s+"))).containsExactly("'self'","'wasm-unsafe-eval'");
        assertThat(policy).contains("default-src 'self';", "base-uri 'self';", "object-src 'none';",
                "frame-ancestors 'none';", "img-src 'self' data:;");
        var connect=policy.substring(policy.indexOf("connect-src")+"connect-src".length(),policy.lastIndexOf('"')).trim();
        var browserSources=List.of(connect.split("\\s+"));
        var signedPut=java.net.URI.create("https://bucket.s3.ap-southeast-1.amazonaws.com/key?X-Amz-Signature=redacted");
        String signedOrigin=signedPut.getScheme()+"://"+signedPut.getAuthority();
        assertThat(browserSources).contains("'self'",signedOrigin,"https://upload.example.test")
                .doesNotContain("*","https://unreviewed.example.test");
    }

    @Test void eachBackendChecksTheClientReadPathBeforeNginxCanStart() throws Exception {
        var root=Path.of("..").toAbsolutePath().normalize();
        var compose=new ObjectMapper().valueToTree(new Yaml().load(Files.readString(root.resolve("docker-compose.prod.yml"))));
        for (String service:List.of("backend-1","backend-2","backend-3")) {
            assertThat(compose.at("/services/"+service+"/healthcheck/test").toString()).contains("check-version.sh");
            assertThat(compose.at("/services/nginx/depends_on/"+service+"/condition").asText()).isEqualTo("service_healthy");
        }
        assertThat(Files.readString(root.resolve("docker/health/check-version.sh"))).contains("/api/v1/version","X-Merchant-No","wget");
    }

    @Test void rollbackAclAndAlpineReadinessProbeExerciseTheChosenIdentityAndHttpEnvelope() throws Exception {
        var root=Path.of("..").toAbsolutePath().normalize();
        var mapper=new ObjectMapper();
        var overlay=mapper.valueToTree(new Yaml().load(Files.readString(root.resolve("docker-compose.rollback.yml"))));
        String credential=overlay.at("/services/redis/environment/REDIS_PASSWORD_V2").asText();
        for(String name:List.of("backend-1","backend-2","backend-3")) {
            assertThat(overlay.at("/services/"+name+"/environment/REDIS_PASSWORD_V2").asText()).isEqualTo(credential);
            assertThat(overlay.at("/services/"+name+"/pull_policy").asText()).isEqualTo("never");
        }
        assertThat(credential).startsWith("${REDIS_PASSWORD:?");
        try(var server=new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)
                .withCopyToContainer(MountableFile.forHostPath(root.resolve("docker/redis")),"/usr/local/etc/redis")
                .withCopyToContainer(MountableFile.forHostPath(root.resolve("docker/health/check-version.sh")),"/tmp/check-version.sh")
                .withEnv("REDIS_PASSWORD_V2",UUID.randomUUID().toString())
                .withEnv("VERSION_PROBE_MERCHANT","canary").withEnv("VERSION_PROBE_PLATFORM","ios")
                .withEnv("VERSION_PROBE_CHANNEL","café/release")
                .withCommand("sh","/usr/local/etc/redis/start-version-cache.sh")) {
            server.start();
            assertThat(server.execInContainer("redis-cli","-e","PING").getExitCode()).isNotZero();
            assertThat(server.execInContainer("sh","-c","REDISCLI_AUTH=old-credential redis-cli --user version-v2 -e PING").getExitCode()).isNotZero();
            assertThat(server.execInContainer("sh","-c","REDISCLI_AUTH=$REDIS_PASSWORD_V2 redis-cli --user version-v2 -e PING").getExitCode()).isZero();
            var bodies=List.of("""
                    {"code":0,"message":"success","data":{"hot":null,"package":{"version":"3"}}}
                    ""","{\"code\":500}","{\"code\":0,\"message\":\"success\",\"data\":{\"hot\":null,\"package\":null}}",
                    "{\"code\":0,\"message\":\"success\",\"data\":{\"hot\":{},\"package\":null}}");
            for(int i=0;i<bodies.size();i++){
                String port=Integer.toString(8101+i);
                server.copyFileToContainer(Transferable.of(bodies.get(i)),"/tmp/sample-response");
                server.execInContainer("sh","-ec","""
                        ( { printf 'HTTP/1.1 200 OK\\r\\nContent-Length: %s\\r\\nConnection: close\\r\\n\\r\\n' "$(wc -c </tmp/sample-response)";
                            cat /tmp/sample-response; } | nc -l -p "$1" >/tmp/sample-request ) </dev/null >/tmp/sample-http.log 2>&1 &
                        ""","serve",port);
                var check=server.execInContainer("sh","/tmp/check-version.sh","http://127.0.0.1:"+port,"--json");
                assertThat(check.getExitCode()==0).as("response %s: %s",i,check.getStderr()).isEqualTo(i==0);
                assertThat(server.execInContainer("cat","/tmp/sample-request").getStdout()).contains("GET /api/v1/version?","%2F","X-Merchant-No: canary");
            }
        }
    }

    @Test void productionRestartRejectsOldReaderAndLateSetAfterScanAndLeaseExpiry() throws Exception {
        var root=Path.of("..").toAbsolutePath().normalize();
        var compose=new ObjectMapper().valueToTree(new Yaml().load(Files.readString(root.resolve("docker-compose.prod.yml"))));
        List<String> rollout=new ArrayList<>();
        compose.at("/services/redis/command").forEach(word->rollout.add(word.asText()));
        String password=UUID.randomUUID().toString();
        try(var server=new GenericContainer<>("redis:7-alpine").withExposedPorts(6379)
                .withCopyToContainer(MountableFile.forHostPath(root.resolve("docker/redis")),"/usr/local/etc/redis")
                .withEnv("REDIS_PASSWORD_V2",password)
                .withCommand("sh","-c","redis-server /usr/local/etc/redis/redis.conf --daemonize yes && exec tail -f /dev/null")) {
            server.start();
            String raw="app:prod:version:cfg:shop:íos:stáble";
            String lock="app:prod:version:lock:cfg:shop:íos:stáble";
            assertThat(server.execInContainer("redis-cli","-e","SET",lock,"busy","PX","10000").getExitCode()).isZero();
            server.execInContainer("redis-cli","SCAN","0","MATCH","app:prod:version:cfg:*");
            assertThat(server.execInContainer("redis-cli","-e","SET",raw,"published before disable").getExitCode()).isZero();
            server.execInContainer("redis-cli","PEXPIRE",lock,"0");
            try(var oldSocket=new java.net.Socket(server.getHost(),server.getMappedPort(6379))){
                oldSocket.setSoTimeout(3000);
                oldSocket.getOutputStream().write("PING\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                var oldInput=new java.io.BufferedReader(new java.io.InputStreamReader(oldSocket.getInputStream()));
                assertThat(oldInput.readLine()).isEqualTo("+PONG");
                server.execInContainer("redis-cli","SHUTDOWN","SAVE");
                assertThat(oldInput.readLine()).isNull();
            }
            var boot=new ArrayList<>(List.of("sh","-c","exec \"$@\" >/tmp/cutover.log 2>&1 </dev/null &","boot"));
            boot.addAll(rollout);
            server.execInContainer(boot.toArray(String[]::new));
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10)).until(()->
                    server.execInContainer("sh","-c","redis-cli PING 2>&1 | grep -Eq 'PONG|NOAUTH'").getExitCode()==0);
            assertThat(server.execInContainer("redis-cli","-e","GET",raw).getExitCode()).isNotZero();
            assertThat(server.execInContainer("redis-cli","-e","SET",raw,"late stale publication").getExitCode()).isNotZero();
            assertThat(server.execInContainer("sh","-c","REDISCLI_AUTH=$REDIS_PASSWORD_V2 redis-cli --user version-v2 -e SET app:prod:version:v2:test current").getExitCode()).isZero();
            assertThat(server.execInContainer("sh","-c","REDISCLI_AUTH=$REDIS_PASSWORD_V2 redis-cli --user version-v2 -e ACL SETUSER default on").getExitCode()).isNotZero();
            var config=new org.redisson.config.Config();
            config.useSingleServer().setAddress("redis://"+server.getHost()+":"+server.getMappedPort(6379));
            var credentials=new org.springframework.boot.autoconfigure.data.redis.RedisProperties();
            credentials.setUsername("version-v2");
            credentials.setPassword(password);
            new com.ruoyi.framework.config.ProductionRedisCredentials().versionRedisCredentials(credentials).customize(config);
            var client=org.redisson.Redisson.create(config);
            try {
                var newLock=client.getLock("app:prod:version:v2:lock:test");
                assertThat(newLock.tryLock()).isTrue();
                newLock.unlock();
            } finally { client.shutdown(); }
        }
    }
}
