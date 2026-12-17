package com.tutorials.springboot3.ssl;

import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.stereotype.Component;

/**
 * Reads an SSL bundle by name and lists the certificates it trusts.
 *
 * <p>SSL bundles (Boot 3.1) describe key material once, under {@code spring.ssl.bundle.pem.<name>} or
 * {@code spring.ssl.bundle.jks.<name>}, and let any component use it by name: the embedded server
 * ({@code server.ssl.bundle=...}), HTTP clients ({@code ClientHttpRequestFactorySettings.ofSslBundle}),
 * Redis, Kafka, data stores... PEM files are read directly, no keytool conversion needed.
 * Boot 3.2 added hot reloading of changed certificate files ({@code reload-on-update: true}).
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class TrustedCertificates {

    private final SslBundles bundles;

    /**
     * @param bundles registry of every configured bundle (auto-configured)
     */
    public TrustedCertificates(SslBundles bundles) {
        this.bundles = bundles;
    }

    /**
     * @param bundleName name used under {@code spring.ssl.bundle.*}
     * @return subject names of the trusted certificates, sorted
     */
    public List<String> subjects(String bundleName) {
        SslBundle bundle = bundles.getBundle(bundleName); // throws NoSuchSslBundleException for unknown names
        KeyStore trustStore = bundle.getStores().getTrustStore();
        if (trustStore == null) {
            return List.of();
        }
        try {
            List<String> subjects = new ArrayList<>();
            for (String alias : Collections.list(trustStore.aliases())) {
                if (trustStore.getCertificate(alias) instanceof X509Certificate certificate) { // pattern matching for instanceof (Java 16)
                    subjects.add(certificate.getSubjectX500Principal().getName());
                }
            }
            return subjects.stream().sorted().toList();
        } catch (KeyStoreException e) {
            throw new IllegalStateException("cannot read trust store of bundle " + bundleName, e);
        }
    }
}
