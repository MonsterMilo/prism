package prism.core;

import java.io.InputStream;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collection;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * HTTPS for Get plugins: Java's own trusted roots plus a few newer ones (roots.pem). The Minecraft
 * launcher still runs 1.8.9 on Java 8u51, which predates the roots behind Let's Encrypt, Google
 * and newer GitHub certificates, so without these the catalog or a download could fail there.
 */
final class Tls {
    private static volatile SSLSocketFactory factory;

    private Tls() {}

    /** The socket factory to use, or null to keep Java's default (when building one failed). */
    static SSLSocketFactory factory() {
        SSLSocketFactory f = factory;
        if (f != null) return f;
        try {
            X509TrustManager both = combined(defaultTrust(), bundledTrust());
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[] {both}, null);
            factory = f = ctx.getSocketFactory();
            return f;
        } catch (Exception e) {
            return null;
        }
    }

    static X509TrustManager defaultTrust() throws Exception {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((KeyStore) null);
        return first(tmf);
    }

    static X509TrustManager bundledTrust() throws Exception {
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        try (InputStream in = Tls.class.getResourceAsStream("/prism/core/roots.pem")) {
            if (in == null) throw new IllegalStateException("roots.pem missing");
            Collection<? extends Certificate> certs = CertificateFactory.getInstance("X.509").generateCertificates(in);
            int i = 0;
            for (Certificate c : certs) ks.setCertificateEntry("prism-root-" + i++, c);
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        return first(tmf);
    }

    /** Trusts a server when either trust manager does. */
    static X509TrustManager combined(X509TrustManager a, X509TrustManager b) {
        return new X509TrustManager() {
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                try {
                    a.checkServerTrusted(chain, authType);
                } catch (CertificateException e) {
                    try {
                        b.checkServerTrusted(chain, authType);
                    } catch (CertificateException e2) {
                        throw e;   // Java's own reason reads better
                    }
                }
            }

            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                a.checkClientTrusted(chain, authType);
            }

            public X509Certificate[] getAcceptedIssuers() {
                X509Certificate[] x = a.getAcceptedIssuers(), y = b.getAcceptedIssuers();
                X509Certificate[] all = java.util.Arrays.copyOf(x, x.length + y.length);
                System.arraycopy(y, 0, all, x.length, y.length);
                return all;
            }
        };
    }

    private static X509TrustManager first(TrustManagerFactory tmf) {
        for (TrustManager t : tmf.getTrustManagers()) {
            if (t instanceof X509TrustManager) return (X509TrustManager) t;
        }
        throw new IllegalStateException("no X509TrustManager");
    }
}
