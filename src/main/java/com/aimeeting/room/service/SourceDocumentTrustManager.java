package com.aimeeting.room.service;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** Accepts a chain only when Java defaults or platform roots validate it. */
final class SourceDocumentTrustManager implements X509TrustManager {
    private final X509TrustManager javaRoots;
    private final X509TrustManager platformRoots;

    SourceDocumentTrustManager(X509TrustManager javaRoots, X509TrustManager platformRoots) {
        this.javaRoots = Objects.requireNonNull(javaRoots);
        this.platformRoots = Objects.requireNonNull(platformRoots);
    }

    static X509TrustManager create() throws GeneralSecurityException {
        return create(trustManager(null), KeyStore::getInstance);
    }

    static X509TrustManager create(X509TrustManager javaRoots, KeyStoreFactory factory) {
        Objects.requireNonNull(javaRoots);
        Objects.requireNonNull(factory);
        try {
            KeyStore roots = factory.create("KeychainStore-ROOT");
            roots.load(null, null);
            return new SourceDocumentTrustManager(javaRoots, trustManager(roots));
        } catch (GeneralSecurityException | IOException | RuntimeException unavailable) {
            // Platform roots are optional; keep Java validation without per-fetch fallback logging.
            return javaRoots;
        }
    }

    private static X509TrustManager trustManager(KeyStore roots) throws GeneralSecurityException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(roots);
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509TrustManager) return (X509TrustManager) manager;
        }
        throw new KeyStoreException("未找到 X509 证书信任管理器");
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        checkTrusted(chain, authType, true);
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
        checkTrusted(chain, authType, false);
    }

    private void checkTrusted(X509Certificate[] chain, String authType, boolean client) throws CertificateException {
        try {
            if (client) javaRoots.checkClientTrusted(chain, authType);
            else javaRoots.checkServerTrusted(chain, authType);
        } catch (CertificateException javaFailure) {
            try {
                if (client) platformRoots.checkClientTrusted(chain, authType);
                else platformRoots.checkServerTrusted(chain, authType);
            } catch (CertificateException platformFailure) {
                CertificateException failure = new CertificateException(
                        "Neither Java default nor platform roots trust the certificate chain", javaFailure);
                failure.addSuppressed(platformFailure);
                throw failure;
            }
        }
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        Set<X509Certificate> issuers = new LinkedHashSet<>(Arrays.asList(javaRoots.getAcceptedIssuers()));
        issuers.addAll(Arrays.asList(platformRoots.getAcceptedIssuers()));
        return issuers.toArray(new X509Certificate[0]);
    }

    @FunctionalInterface
    interface KeyStoreFactory {
        KeyStore create(String type) throws KeyStoreException;
    }
}
