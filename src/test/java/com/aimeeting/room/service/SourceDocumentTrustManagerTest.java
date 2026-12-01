package com.aimeeting.room.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.security.KeyStoreException;
import java.security.KeyStoreSpi;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import static com.aimeeting.room.service.SourceDocumentTlsFixture.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

class SourceDocumentTrustManagerTest {
    @Test
    void aChainTrustedByBothIsAccepted() throws Exception {
        X509Certificate[] chain = {certificate()};
        X509TrustManager combined = combined(accepting(chain[0]), accepting(chain[0]));

        assertDoesNotThrow(() -> combined.checkServerTrusted(chain, "RSA"));
        assertDoesNotThrow(() -> combined.checkClientTrusted(chain, "RSA"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void javaTrustedChainIsAcceptedEvenWhenPlatformRefuses(boolean clientCertificate) throws Exception {
        X509Certificate[] chain = {certificate()};
        X509TrustManager javaRoots = accepting(chain[0]);
        X509TrustManager platformRoots = refusing(chain, new CertificateException("platform rejected"));
        X509TrustManager combined = combined(javaRoots, platformRoots);

        assertDoesNotThrow(() -> check(combined, chain, clientCertificate));
        if (clientCertificate) verify(javaRoots).checkClientTrusted(same(chain), eq("RSA"));
        else verify(javaRoots).checkServerTrusted(same(chain), eq("RSA"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void platformTrustedChainIsAcceptedWhenJavaRefuses(boolean clientCertificate) throws Exception {
        X509Certificate[] chain = {certificate()};
        X509TrustManager javaRoots = refusing(chain, new CertificateException("Java rejected"));
        X509TrustManager platformRoots = accepting(chain[0]);
        X509TrustManager combined = combined(javaRoots, platformRoots);

        assertDoesNotThrow(() -> check(combined, chain, clientCertificate));
        if (clientCertificate) {
            verify(javaRoots).checkClientTrusted(same(chain), eq("RSA"));
            verify(platformRoots).checkClientTrusted(same(chain), eq("RSA"));
        } else {
            verify(javaRoots).checkServerTrusted(same(chain), eq("RSA"));
            verify(platformRoots).checkServerTrusted(same(chain), eq("RSA"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aChainRejectedByBothIsRejectedAndNamesBothTrustSources(boolean clientCertificate) throws Exception {
        X509Certificate[] chain = {certificate()};
        X509TrustManager javaRoots = refusing(chain, new CertificateException("Java rejected"));
        X509TrustManager platformRoots = refusing(chain, new CertificateException("platform rejected"));
        X509TrustManager combined = combined(javaRoots, platformRoots);

        CertificateException failure = assertThrows(CertificateException.class,
                () -> check(combined, chain, clientCertificate));

        String message = String.valueOf(failure.getMessage()).toLowerCase(Locale.ROOT);
        assertAll(
                () -> assertTrue(message.contains("neither"), message),
                () -> assertTrue(message.contains("java") && message.contains("default"), message),
                () -> assertTrue(message.contains("platform"), message));
    }

    @Test
    void acceptedIssuersContainBothTrustStores() throws Exception {
        X509Certificate javaRoot = certificate();
        X509Certificate platformRoot = mock(X509Certificate.class);

        X509TrustManager combined = combined(accepting(javaRoot), accepting(platformRoot));

        assertTrue(Arrays.asList(combined.getAcceptedIssuers()).containsAll(Arrays.asList(javaRoot, platformRoot)));
    }

    @Test
    void platformRootsAreLoadedWithNullInputAndPasswordAndAddTrustToJavaDefaults() throws Exception {
        X509Certificate platformRoot = certificate();
        X509Certificate[] chain = {platformRoot};
        X509TrustManager javaRoots = javaRoots();
        KeyStoreSpi spi = rootStoreSpi(platformRoot);
        AtomicInteger creations = new AtomicInteger();
        assertThrows(CertificateException.class, () -> javaRoots.checkServerTrusted(chain, "RSA"));

        X509TrustManager combined = load(javaRoots, type -> {
            assertEquals("KeychainStore-ROOT", type);
            creations.incrementAndGet();
            return store(spi);
        });

        assertDoesNotThrow(() -> combined.checkServerTrusted(chain, "RSA"));
        X509Certificate[] javaChain = {javaRoots.getAcceptedIssuers()[0]};
        assertDoesNotThrow(() -> combined.checkServerTrusted(javaChain, "RSA"));
        assertTrue(Arrays.asList(combined.getAcceptedIssuers()).containsAll(Arrays.asList(javaRoots.getAcceptedIssuers())));
        assertTrue(Arrays.asList(combined.getAcceptedIssuers()).contains(platformRoot));
        assertEquals(1, creations.get());
        verify(spi, times(1)).engineLoad(isNull(), isNull());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unavailablePlatformRootsKeepDefaultDecisionsWithoutRepeatedWarningOrError(boolean loadFails) throws Exception {
        X509Certificate accepted = certificate();
        X509Certificate[] acceptedChain = {accepted};
        X509Certificate[] rejectedChain = {mock(X509Certificate.class)};
        CertificateException defaultFailure = new CertificateException("default validation refused this chain");
        X509TrustManager javaRoots = refusing(rejectedChain, defaultFailure);
        when(javaRoots.getAcceptedIssuers()).thenReturn(new X509Certificate[]{accepted});
        KeyStoreSpi spi = rootStoreSpi(accepted);
        if (loadFails) doThrow(new IOException("platform roots cannot be loaded"))
                .when(spi).engineLoad(isNull(), isNull());
        AtomicInteger creations = new AtomicInteger();
        Logger logger = (Logger) LoggerFactory.getLogger("com.aimeeting.room.service");
        Level previousLevel = logger.getLevel();
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.INFO);
        try {
            X509TrustManager fallback = assertDoesNotThrow(() -> load(javaRoots, type -> {
                assertEquals("KeychainStore-ROOT", type);
                creations.incrementAndGet();
                if (!loadFails) throw new KeyStoreException("platform type is unavailable");
                return store(spi);
            }));

            for (int attempt = 0; attempt < 3; attempt++) {
                for (boolean clientCertificate : new boolean[]{false, true}) {
                    assertDoesNotThrow(() -> check(fallback, acceptedChain, clientCertificate));
                    assertSame(defaultFailure, assertThrows(CertificateException.class,
                            () -> check(fallback, rejectedChain, clientCertificate)));
                }
            }
            assertArrayEquals(javaRoots.getAcceptedIssuers(), fallback.getAcceptedIssuers());
            assertEquals(1, creations.get(), "Platform availability is checked at construction, not for each validation");
            if (loadFails) verify(spi, times(1)).engineLoad(isNull(), isNull());
            assertTrue(events.list.stream().noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.WARN)),
                    "An optional platform root store must not produce warnings or errors");
            assertTrue(events.list.stream().filter(event -> event.getLevel() == Level.INFO).count() <= 1,
                    "An optional platform root store may log at most one info message");
        } finally {
            logger.detachAppender(events);
            logger.setLevel(previousLevel);
            events.stop();
        }
    }

    private static X509TrustManager accepting(X509Certificate root) {
        X509TrustManager manager = mock(X509TrustManager.class);
        when(manager.getAcceptedIssuers()).thenReturn(new X509Certificate[]{root});
        return manager;
    }

    private static X509TrustManager refusing(X509Certificate[] chain, CertificateException failure) throws Exception {
        X509TrustManager manager = accepting(chain[0]);
        doThrow(failure).when(manager).checkServerTrusted(same(chain), eq("RSA"));
        doThrow(failure).when(manager).checkClientTrusted(same(chain), eq("RSA"));
        return manager;
    }

    private static void check(X509TrustManager manager, X509Certificate[] chain, boolean clientCertificate)
            throws CertificateException {
        if (clientCertificate) manager.checkClientTrusted(chain, "RSA");
        else manager.checkServerTrusted(chain, "RSA");
    }
}
