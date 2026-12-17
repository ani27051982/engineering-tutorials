package integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import com.tutorials.springboot3.ssl.TrustedCertificates;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings;
import org.springframework.boot.ssl.NoSuchSslBundleException;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Real TLS, offline: the server uses SSL bundle {@code catalog-server} ({@code server.ssl.bundle}) and
 * the client trusts it through bundle {@code catalog-client}. Both bundles are declared once in
 * application.yml from PEM files.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot3TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.ssl.bundle=catalog-server")
class SslBundleIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private SslBundles bundles;

    @Autowired
    private TrustedCertificates trusted;

    @Test
    void clientWithTheTrustBundleTalksHttps() {
        RestClient client = RestClient.builder()
                .baseUrl("https://localhost:" + port)
                .requestFactory(ClientHttpRequestFactoryBuilder.jdk()
                        .build(ClientHttpRequestFactorySettings.ofSslBundle(bundles.getBundle("catalog-client"))))
                .build();

        JsonNode about = client.get().uri("/api/about").retrieve().body(JsonNode.class);

        assertThat(about.get("name").asText()).isEqualTo("City Library");
    }

    @Test
    void clientWithoutTheBundleRejectsTheSelfSignedCertificate() {
        RestClient client = RestClient.builder().baseUrl("https://localhost:" + port)
                .requestFactory(ClientHttpRequestFactoryBuilder.jdk().build()).build();

        assertThatThrownBy(() -> client.get().uri("/api/about").retrieve().toBodilessEntity())
                .isInstanceOf(ResourceAccessException.class)
                .hasMessageContaining("PKIX path building failed"); // the JDK does not trust a self-signed certificate
    }

    @Test
    void bundlesAreLookedUpByName() {
        assertThat(trusted.subjects("catalog-client")).containsExactly("O=Spring Boot Tutorial (test only),CN=localhost");
        assertThat(trusted.subjects("catalog-server")).isEmpty(); // a key store only, no trust store
        assertThatThrownBy(() -> trusted.subjects("nope")).isInstanceOf(NoSuchSslBundleException.class);
    }
}
