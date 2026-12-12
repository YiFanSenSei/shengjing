import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Base64;

/** Run only inside the service's private temporary directory, never print a key. */
final class ExportKey {
    private static String pem(String type, byte[] der) {
        String body = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(der);
        return "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n";
    }

    public static void main(String[] args) throws Exception {
        var store = KeyStore.getInstance("PKCS12");
        char[] password = System.getenv("SJ_TEMP_STORE").toCharArray();
        try (var source = Files.newInputStream(Path.of("session.p12"))) {
            store.load(source, password);
            var cert = (X509Certificate) store.getCertificate("phone");
            cert.checkValidity();
            cert.verify(cert.getPublicKey());
            if (cert.getBasicConstraints() != -1 || !cert.getKeyUsage()[0] ||
                    !cert.getExtendedKeyUsage().contains("1.3.6.1.5.5.7.3.1")) {
                throw new IllegalStateException("Unexpected certificate profile");
            }
            var key = store.getKey("phone", password);
            Files.writeString(Path.of("leaf.pem"), pem("CERTIFICATE", cert.getEncoded()), StandardCharsets.US_ASCII);
            Files.writeString(Path.of("session.pem"), pem("PRIVATE KEY", key.getEncoded()), StandardCharsets.US_ASCII);
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
