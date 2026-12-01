package com.ruoyi.aws.controller;

import com.ruoyi.aws.service.AwsDownloadTokenService;
import com.ruoyi.aws.service.ProjectHttpFixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties="aws.download.trusted-proxies=127.0.0.1,::1")
class DownloadProxyAddressTest extends ProjectHttpFixture {
    @LocalServerPort int port;
    @Autowired AwsDownloadTokenService grants;

    @Test void ingressOverwritesSuppliedAddressesAndOnlyTrustedPeersCanForward() throws Exception {
        long project=created().get("id").asLong();
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,origin,external_url,status,created_by,updated_by)
                SELECT ?,id,?,'import','EXTERNAL','/health','AVAILABLE','fixture','fixture' FROM tb_file_folder WHERE root_project=?
                """,project,config,project);
        long file=jdbc.queryForObject("SELECT id FROM tb_file_object WHERE project_id=?",Long.class,project);
        var token=grants.issue(file,null,Duration.ofMinutes(3));
        var path="/api/aws/files/"+file+"/download";
        Testcontainers.exposeHostPorts(port);
        var nginx=Files.readString(Path.of("../docker/nginx/nginx.conf"))
                .replaceAll("backend-[123]:8080","host.testcontainers.internal:"+port)
                .replace("${CSP_CONNECT_SRC}","https://uploads.example.test")
                .replace("${TRUSTED_PROXY_CIDR}","127.0.0.1/32")
                // This test exercises the untrusted direct-peer overwrite contract;
                // production separately gates every peer to the reviewed TLS proxy.
                .replace("if ($trusted_ingress = 0) { return 444; }","");
        try (var network=Network.newNetwork();
             var edge=new GenericContainer<>("nginx:1.27-alpine").withNetwork(network).withNetworkAliases("edge")
                     .withAccessToHost(true).withExposedPorts(80).waitingFor(Wait.forHttp("/health"))
                     .withCopyToContainer(Transferable.of(nginx),"/etc/nginx/nginx.conf");
             var first=client(network); var second=client(network)) {
            edge.start(); first.start(); second.start();
            for (var client:List.of(first,second)) {
                var response=client.execInContainer("wget","-qO","/dev/null","--header","X-Forwarded-For: 192.0.2.200",
                        "--header","X-Real-IP: 192.0.2.201","http://edge"+path+"?token="+token);
                assertThat(response.getExitCode()).isZero();
            }
            mvc.perform(get(path).param("token",token).with(req->{req.setRemoteAddr("198.51.100.32");return req;})
                    .header("X-Forwarded-For","192.0.2.200").header("X-Real-IP","192.0.2.201")).andExpect(status().isFound());
            var hashes=jdbc.queryForList("SELECT client_ip_hash FROM tb_download_record WHERE file_id=? ORDER BY id",String.class,file);
            assertThat(hashes).containsExactly(hash(address(first,network)),hash(address(second,network)),hash("198.51.100.32"));
            mvc.perform(get(path).param("token",token).with(req->{req.setRemoteAddr("127.0.0.1");return req;})
                    .header("X-Forwarded-For","unknown, 2001:db8::40, 198.51.100.7")).andExpect(status().isFound());
            assertThat(jdbc.queryForObject("SELECT client_ip_hash FROM tb_download_record WHERE file_id=? ORDER BY id DESC LIMIT 1",
                    String.class,file)).isEqualTo(hash(java.net.InetAddress.getByName("2001:db8::40").getHostAddress()));
        }
    }

    private GenericContainer<?> client(Network network) {
        return new GenericContainer<>("nginx:1.27-alpine").withNetwork(network).withCommand("sleep","300");
    }

    private String address(GenericContainer<?> client,Network network) {
        return client.getContainerInfo().getNetworkSettings().getNetworks().values().stream()
                .filter(settings->network.getId().equals(settings.getNetworkID())).findFirst().orElseThrow().getIpAddress();
    }

    private String hash(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    @Test void contractDescribesRelativeAndAllowlistedExternalRedirects() throws Exception {
        var contract=json.valueToTree(new org.yaml.snakeyaml.Yaml().load(Files.readString(Path.of("../.ai-factory/api/openapi/aws-file-center-api.yaml"))));
        var location=contract.at("/paths/~1api~1aws~1files~1{fileId}~1download/get/responses/302/headers/Location");
        assertThat(location.at("/schema/format").asText()).isEqualTo("uri-reference");
        assertThat(location.path("description").asText()).contains("同源","HTTPS");
    }
}
