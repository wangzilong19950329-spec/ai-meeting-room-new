package com.aimeeting.room.service;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.KeyStoreSpi;
import java.security.Provider;
import java.security.Security;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class SourceDocumentTlsFixture {
    static final String ROOT_STORE_TYPE = "KeychainStore-ROOT";
    private static final String MANAGER_CLASS = "com.aimeeting.room.service.SourceDocumentTrustManager";

    private SourceDocumentTlsFixture() {
    }

    // Reflection keeps the tests executable before the production class exists; missing seams fail, never skip.
    // Contract: constructor(javaRoots, platformRoots), create(javaRoots, KeyStoreFactory), factory.create(type).
    static Class<?> managerClass() {
        try {
            return Class.forName(MANAGER_CLASS);
        } catch (ClassNotFoundException missing) {
            return fail("Slice C requires SourceDocumentTrustManager", missing);
        }
    }

    static X509TrustManager combined(X509TrustManager javaRoots, X509TrustManager platformRoots) throws Exception {
        Constructor<?> constructor = managerClass().getDeclaredConstructor(X509TrustManager.class, X509TrustManager.class);
        constructor.setAccessible(true);
        return (X509TrustManager) constructor.newInstance(javaRoots, platformRoots);
    }

    static X509TrustManager load(X509TrustManager javaRoots, StoreFactory factory) throws Exception {
        Class<?> type = managerClass();
        Class<?> factoryType = Class.forName(MANAGER_CLASS + "$KeyStoreFactory");
        Object injectable = Proxy.newProxyInstance(factoryType.getClassLoader(), new Class<?>[]{factoryType},
                (proxy, method, args) -> {
                    assertEquals("create", method.getName());
                    return factory.create((String) args[0]);
                });
        Method create = type.getDeclaredMethod("create", X509TrustManager.class, factoryType);
        create.setAccessible(true);
        try {
            return (X509TrustManager) create.invoke(null, javaRoots, injectable);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof Exception) throw (Exception) failure.getCause();
            throw failure;
        }
    }

    static X509Certificate certificate() throws Exception {
        try (InputStream input = SourceDocumentTlsFixture.class.getResourceAsStream("/tls/source-document-test-root.pem")) {
            assertNotNull(input, "The public test root fixture must exist");
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(input);
        }
    }

    static X509TrustManager javaRoots() throws Exception {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        for (javax.net.ssl.TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509TrustManager) return (X509TrustManager) manager;
        }
        return fail("The JDK must supply its default X509 trust manager");
    }

    static KeyStoreSpi rootStoreSpi(X509Certificate root) {
        KeyStoreSpi spi = mock(KeyStoreSpi.class);
        when(spi.engineAliases()).thenAnswer(invocation -> Collections.enumeration(Collections.singleton("test-root")));
        when(spi.engineSize()).thenReturn(1);
        when(spi.engineContainsAlias("test-root")).thenReturn(true);
        when(spi.engineIsCertificateEntry("test-root")).thenReturn(true);
        when(spi.engineGetCertificate("test-root")).thenReturn(root);
        return spi;
    }

    static KeyStore store(KeyStoreSpi spi) {
        return new KeyStore(spi, new Provider("SourceDocumentTestStore", "1.0", "In-memory roots") { }, ROOT_STORE_TYPE) { };
    }

    static AutoCloseable platformProvider(KeyStoreSpi spi) {
        Provider provider = new Provider("SourceDocumentTestRoots", "1.0", "In-memory platform roots") {
            {
                putService(new Service(this, "KeyStore", ROOT_STORE_TYPE, KeyStoreSpi.class.getName(), null, null) {
                    @Override
                    public Object newInstance(Object parameter) {
                        return spi;
                    }
                });
            }
        };
        assertEquals(1, Security.insertProviderAt(provider, 1));
        return () -> Security.removeProvider(provider.getName());
    }

    @FunctionalInterface
    interface StoreFactory {
        KeyStore create(String type) throws KeyStoreException;
    }
}
