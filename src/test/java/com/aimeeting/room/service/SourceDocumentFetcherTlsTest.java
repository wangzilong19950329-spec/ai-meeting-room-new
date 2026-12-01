package com.aimeeting.room.service;

import okhttp3.OkHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.test.util.ReflectionTestUtils;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLContextSpi;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.security.KeyManagementException;
import java.security.KeyStoreSpi;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;

import static com.aimeeting.room.service.SourceDocumentTlsFixture.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

@ResourceLock("java.security.Security")
class SourceDocumentFetcherTlsTest {
    private AutoCloseable platformRoots;
    private X509Certificate root;
    private KeyStoreSpi spi;

    @BeforeEach
    void installInMemoryPlatformRoots() throws Exception {
        root = certificate();
        spi = rootStoreSpi(root);
        platformRoots = platformProvider(spi);
    }

    @AfterEach
    void restoreProviders() throws Exception {
        if (platformRoots != null) platformRoots.close();
    }

    @Test
    void defaultFetcherAcceptsPlatformRootsAndRetainsJavaRoots() throws Exception {
        X509TrustManager javaRoots = javaRoots();
        X509TrustManager actual = client(new SourceDocumentFetcher()).x509TrustManager();
        assertNotNull(actual);

        assertDoesNotThrow(() -> actual.checkServerTrusted(new X509Certificate[]{root}, "RSA"),
                "The fetcher's real default constructor must add KeychainStore-ROOT trust");
        assertDoesNotThrow(() -> actual.checkServerTrusted(new X509Certificate[]{javaRoots.getAcceptedIssuers()[0]}, "RSA"));
        assertTrue(Arrays.asList(actual.getAcceptedIssuers()).containsAll(Arrays.asList(javaRoots.getAcceptedIssuers())));
        verify(spi, times(1)).engineLoad(isNull(), isNull());
    }

    @Test
    void clientAndSocketFactoryUseTheSameCombinedTrustManager() throws Exception {
        Provider originalTls = SSLContext.getInstance("TLS").getProvider();
        Map<SSLSocketFactory, TrustManager[]> configuredFactories = new IdentityHashMap<>();
        Provider recording = new Provider("SourceDocumentTestTls", "1.0", "Records TLS initialization without connections") {
            {
                putService(new Service(this, "SSLContext", "TLS", RecordingTlsContext.class.getName(),
                        Arrays.asList("TLSv1.2", "TLSv1.3"), null) {
                    @Override
                    public Object newInstance(Object parameter) throws NoSuchAlgorithmException {
                        return new RecordingTlsContext(SSLContext.getInstance("TLS", originalTls), configuredFactories);
                    }
                });
            }
        };
        assertEquals(1, Security.insertProviderAt(recording, 1));
        try {
            OkHttpClient client = client(new SourceDocumentFetcher());

            TrustManager[] configured = configuredFactories.get(client.sslSocketFactory());
            assertNotNull(configured, "The installed socket factory must come from an explicitly initialized TLS context");
            assertArrayEquals(new TrustManager[]{client.x509TrustManager()}, configured,
                    "SSLContext and OkHttp must validate with the same combined manager");
            assertTrue(managerClass().isInstance(client.x509TrustManager()),
                    "The fetcher must install its combined trust manager into OkHttp");
        } finally {
            Security.removeProvider(recording.getName());
        }
    }

    @Test
    void hostnameVerificationAcceptsTheCertificateNameAndRejectsAnUnrelatedName() throws Exception {
        OkHttpClient client = client(new SourceDocumentFetcher());
        SSLSession session = mock(SSLSession.class);
        when(session.getPeerCertificates()).thenReturn(new Certificate[]{root});

        assertTrue(client.hostnameVerifier().verify("source-fetcher.test", session));
        assertFalse(client.hostnameVerifier().verify("unrelated.test", session),
                "Trusting platform roots must never disable hostname verification");
        assertSame(new OkHttpClient.Builder().build().hostnameVerifier(), client.hostnameVerifier(),
                "Keep OkHttp's standard hostname verifier without an override");
    }

    @Test
    void tlsConfigurationPreservesTimeoutsAndRedirectDefaults() {
        OkHttpClient client = client(new SourceDocumentFetcher());

        assertAll(
                () -> assertEquals(15_000, client.connectTimeoutMillis()),
                () -> assertEquals(40_000, client.readTimeoutMillis()),
                () -> assertEquals(60_000, client.callTimeoutMillis()),
                () -> assertTrue(client.followRedirects()),
                () -> assertTrue(client.followSslRedirects()));
    }

    private static OkHttpClient client(SourceDocumentFetcher fetcher) {
        OkHttpClient client = (OkHttpClient) ReflectionTestUtils.getField(fetcher, "client");
        assertNotNull(client);
        return client;
    }

    // Delegate to real JSSE and record which manager initialized the factory, without opening any sockets.
    private static final class RecordingTlsContext extends SSLContextSpi {
        private final SSLContext delegate;
        private final Map<SSLSocketFactory, TrustManager[]> configuredFactories;
        private TrustManager[] trustManagers;

        RecordingTlsContext(SSLContext delegate, Map<SSLSocketFactory, TrustManager[]> configuredFactories) {
            this.delegate = delegate;
            this.configuredFactories = configuredFactories;
        }

        @Override
        protected void engineInit(KeyManager[] keys, TrustManager[] trusts, SecureRandom random) throws KeyManagementException {
            trustManagers = trusts == null ? null : trusts.clone();
            delegate.init(keys, trusts, random);
        }

        @Override
        protected SSLSocketFactory engineGetSocketFactory() {
            SSLSocketFactory factory = delegate.getSocketFactory();
            configuredFactories.put(factory, trustManagers);
            return factory;
        }

        @Override
        protected SSLServerSocketFactory engineGetServerSocketFactory() {
            return delegate.getServerSocketFactory();
        }

        @Override
        protected SSLEngine engineCreateSSLEngine() {
            return delegate.createSSLEngine();
        }

        @Override
        protected SSLEngine engineCreateSSLEngine(String host, int port) {
            return delegate.createSSLEngine(host, port);
        }

        @Override
        protected SSLSessionContext engineGetServerSessionContext() {
            return delegate.getServerSessionContext();
        }

        @Override
        protected SSLSessionContext engineGetClientSessionContext() {
            return delegate.getClientSessionContext();
        }
    }
}
