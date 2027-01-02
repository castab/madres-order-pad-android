import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSigner;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Checks whose key signs a release. release.py runs it, on JDK 17 or newer:
 *
 *     java CheckSigner.java key ALIAS SHA256          the keystore that the environment names
 *     java CheckSigner.java bundle FILE.aab SHA256    a signed bundle
 *
 * SHA256 is the certificate's fingerprint, in lower case without colons. A self-signed certificate
 * is normal for an upload key. Messages never hold a password, nor a cause that might.
 */
public class CheckSigner {
    static class Refused extends Exception {
        Refused(String message) {
            super(message);
        }
    }

    public static void main(String[] args) throws Exception {
        try {
            if (args.length == 3 && args[0].equals("key")) {
                key(args[1], args[2]);
            } else if (args.length == 3 && args[0].equals("bundle")) {
                bundle(Path.of(args[1]), args[2]);
            } else {
                throw new Refused("Use: key ALIAS SHA256, or bundle FILE SHA256.");
            }
        } catch (Refused e) {
            System.err.println(e.getMessage());
            System.exit(1);
        }
    }

    /** The keystore must hold this one private key and nothing else, so no other app's key is here. */
    static void key(String alias, String expected) throws Exception {
        String path = System.getenv("ORDERPAD_KEYSTORE");
        String password = System.getenv("ORDERPAD_KEYSTORE_PASSWORD");
        if (path == null || password == null) throw new Refused("The keystore or its password is missing.");
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(Path.of(path))) {
            store.load(in, password.toCharArray());
        } catch (Exception e) {
            throw new Refused("The keystore can't be opened: it isn't PKCS12, or the password is wrong.");
        }
        List<String> aliases = Collections.list(store.aliases());
        if (aliases.size() != 1) {
            throw new Refused("The keystore holds " + aliases.size() + " entries instead of one. Export only this app's key.");
        }
        if (!aliases.get(0).equals(alias)) throw new Refused("The keystore's one entry isn't named " + alias + ".");
        if (!store.entryInstanceOf(alias, KeyStore.PrivateKeyEntry.class)) {
            throw new Refused("The keystore's entry isn't a private key with its certificate.");
        }
        try {
            if (store.getKey(alias, password.toCharArray()) == null) throw new IllegalStateException();
        } catch (Exception e) {
            throw new Refused("The private key can't be opened with the keystore's password.");
        }
        check((X509Certificate) store.getCertificate(alias), expected, "The keystore's key");
    }

    static void bundle(Path file, String expected) throws Exception {
        Set<String> names = new HashSet<>();
        List<String> listed = new ArrayList<>();
        int signed = 0;
        try (JarFile jar = new JarFile(file.toFile(), true)) {
            if (jar.getManifest() == null) throw new Refused("The bundle isn't signed: it has no manifest.");
            for (JarEntry entry : Collections.list(jar.entries())) {
                String name = entry.getName();
                listed.add(name);
                if (!names.add(name)) throw new Refused("The bundle holds " + name + " twice.");
                // Reading an entry to its end verifies it: a changed one throws.
                try (InputStream in = jar.getInputStream(entry)) {
                    in.transferTo(OutputStream.nullOutputStream());
                }
                if (isSignatureFile(name)) continue;
                CodeSigner[] signers = entry.getCodeSigners();
                if (signers == null) throw new Refused("This part of the bundle isn't signed: " + name);
                if (signers.length != 1) throw new Refused("The bundle has more than one signer: " + name);
                check((X509Certificate) signers[0].getSignerCertPath().getCertificates().get(0), expected, "The bundle");
                signed++;
            }
            for (String name : jar.getManifest().getEntries().keySet()) {
                if (!names.contains(name)) throw new Refused("A signed part of the bundle was removed: " + name);
            }
        } catch (SecurityException e) {
            throw new Refused("The bundle was changed after signing, or its signature is wrong.");
        }
        if (signed == 0) throw new Refused("The bundle holds nothing that is signed.");
        // A program that reads from the start must see the same files as one that reads the list at the end.
        List<String> streamed = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(file))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) streamed.add(entry.getName());
        }
        Collections.sort(listed);
        Collections.sort(streamed);
        if (!listed.equals(streamed)) throw new Refused("The bundle holds files that its list doesn't name.");
        System.out.println("All " + signed + " files in the bundle are signed by the expected key.");
    }

    static boolean isSignatureFile(String name) {
        return name.matches("(?i)META-INF/(MANIFEST\\.MF|[^/]+\\.(SF|RSA|DSA|EC))");
    }

    static void check(X509Certificate certificate, String expected, String what) throws Exception {
        String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
        if (!actual.equals(expected)) {
            throw new Refused(what + " has another certificate. Its SHA-256 is " + actual + ", not the expected " + expected + ".");
        }
        if (certificate.getSubjectX500Principal().getName().contains("CN=Android Debug")) {
            throw new Refused(what + " is an Android debug key.");
        }
        try {
            certificate.checkValidity();
        } catch (Exception e) {
            throw new Refused(what + " has a certificate that isn't valid today.");
        }
    }
}
