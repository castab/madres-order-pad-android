import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.crypto.KeyGenerator;

/**
 * Checks that release builds are signed with the key they are given, and refused without one.
 * From the android folder, on any system with JDK 17 or newer:
 *
 *     java tools/CheckReleaseSigning.java
 *
 * It builds temporary copies of the project with throwaway keys. It never reads
 * keystore.properties or a real key, and touches no device. Its groups run at once, each in its
 * own copy; name some (file, environment, shared, refusals) to run only those.
 */
public class CheckReleaseSigning {
    static final String STORE = "ORDERPAD_KEYSTORE";
    static final String STORE_PASSWORD = "ORDERPAD_KEYSTORE_PASSWORD";
    static final String ALIAS = "ORDERPAD_KEY_ALIAS";
    static final String KEY_PASSWORD = "ORDERPAD_KEY_PASSWORD";
    static final List<String> NAMES = List.of(STORE, STORE_PASSWORD, ALIAS, KEY_PASSWORD);
    static final String[] PACKAGE = {":app:assembleRelease", ":app:bundleRelease"};
    /** What a Windows path with single backslashes looks like: the u starts an escape. */
    static final String MALFORMED = "ORDERPAD_KEYSTORE=C:\\users\\me";
    /** Gradle names each task it runs. */
    static final Pattern PACKAGING = Pattern.compile("Task :app:(packageRelease|packageReleaseBundle|signReleaseBundle)\\b");
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    static final Path JDK = Paths.get(System.getProperty("java.home"));

    static Path project;
    static Path sdk;
    static Path apksigner;

    public static void main(String[] args) throws Exception {
        project = Paths.get("").toAbsolutePath();
        if (!Files.isRegularFile(project.resolve("app/build.gradle.kts"))) {
            System.err.println("Run this from the android folder.");
            System.exit(2);
        }
        List<String> known = List.of("file", "environment", "shared", "refusals");
        List<String> groups = args.length == 0 ? known : List.of(args);
        if (!known.containsAll(groups)) {
            System.err.println("The groups are: " + String.join(", ", known));
            System.exit(2);
        }
        findSdk();

        ExecutorService pool = Executors.newFixedThreadPool(groups.size());
        List<Future<Integer>> runs = new ArrayList<>();
        for (String group : groups) runs.add(pool.submit((Callable<Integer>) () -> new Group(group).run()));
        pool.shutdown();
        int failures = 0;
        for (Future<Integer> run : runs) {
            try {
                failures += run.get();
            } catch (Exception e) {
                failures++;
                e.printStackTrace();
            }
        }
        System.out.println(failures == 0 ? "All passed" : failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void findSdk() throws IOException {
        Path local = project.resolve("local.properties");
        String dir = System.getenv("ANDROID_HOME");
        if (Files.exists(local)) {
            Properties properties = new Properties();
            try (InputStream in = Files.newInputStream(local)) {
                properties.load(in);
            }
            dir = properties.getProperty("sdk.dir", dir);
        }
        if (dir == null) throw new IOException("No Android SDK: set sdk.dir in local.properties, or ANDROID_HOME.");
        sdk = Paths.get(dir);
        Matcher version = Pattern.compile("buildToolsVersion = \"(.+?)\"")
            .matcher(Files.readString(project.resolve("app/build.gradle.kts")));
        if (!version.find()) throw new IOException("No buildToolsVersion in app/build.gradle.kts.");
        apksigner = sdk.resolve("build-tools/" + version.group(1) + "/lib/apksigner.jar");
        if (!Files.exists(apksigner)) throw new IOException("There is no " + apksigner);
    }

    static String jdkTool(String name) {
        return JDK.resolve("bin/" + name + (WINDOWS ? ".exe" : "")).toString();
    }

    static String fingerprint(Certificate certificate) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded()));
    }

    /** A copy of a key's settings with one changed; null removes it. */
    static Map<String, String> with(Map<String, String> key, String name, String value) {
        Map<String, String> edited = new LinkedHashMap<>(key);
        if (value == null) edited.remove(name); else edited.put(name, value);
        return edited;
    }

    record Build(boolean failed, String output) {}

    /** One copy of the project, its throwaway keys, and the checks made on it in order. */
    static class Group {
        final String name;
        final Path work;
        final Path copy;
        final Path settings;
        final Path outputs;
        final List<String> secrets = new ArrayList<>();
        Map<String, String> environment = Map.of();
        int builds;
        int failures;

        Group(String name) throws IOException {
            this.name = name;
            work = Files.createTempDirectory("opsign-").toRealPath();
            copy = work.resolve("android");
            settings = copy.resolve("keystore.properties");
            outputs = copy.resolve("app/build/outputs");
        }

        int run() throws Exception {
            try {
                copyProject();
                // The first has what a properties file must escape, and spaces at both ends.
                String random = UUID.randomUUID().toString();
                secrets.add(" a\\#=:!$x " + random + " ");
                secrets.add("b${x} " + random);
                Map<String, String> a = newKey("a.p12", "key-a", secrets.get(0), "CN=Test A");
                Map<String, String> b = newKey("b.p12", "key-b", secrets.get(1), "CN=Test B");
                if (fingerprint(a).equals(fingerprint(b))) throw new IllegalStateException("The test keys are the same.");
                switch (name) {
                    case "file" -> file(a, b);
                    case "environment" -> environment(a, b);
                    case "shared" -> shared();
                    default -> refusals(a, b);
                }
            } finally {
                delete();
            }
            return failures;
        }

        /** Signing from the settings file, without cleaning between builds. */
        void file(Map<String, String> a, Map<String, String> b) throws Exception {
            refused("no settings", true, PACKAGE, "Selected source: none");
            write(a);
            signed("settings file created, with key A", fingerprint(a), false);
            signed("the same again", fingerprint(a), true);
            Files.delete(settings);
            refused("settings removed after a good build", false, PACKAGE, "Selected source: none");
            write(a);
            signed("file A restored", fingerprint(a), false);
            write(b);
            signed("file changed to key B", fingerprint(b), false);
            // The same path, password and alias as before, but another key.
            Files.delete(Paths.get(b.get(STORE)));
            b = newKey("b.p12", "key-b", secrets.get(1), "CN=Test B2");
            signed("keystore B replaced by a new key", fingerprint(b), false);
        }

        /** Signing from the environment, without cleaning between builds. */
        void environment(Map<String, String> a, Map<String, String> b) throws Exception {
            environment = b;
            signed("environment B alone", fingerprint(b), false);
            write(a);
            signed("environment B over file A", fingerprint(b), false);
            environment = Map.of();
            signed("environment cleared, leaving file A", fingerprint(a), false);
            Files.writeString(settings, MALFORMED);
            environment = b;
            signed("environment B over a malformed file", fingerprint(b), false);
        }

        /** One keystore with a key for each of two apps, where only the alias changes between builds. */
        void shared() throws Exception {
            Map<String, String> a = newKey("shared.p12", "app-a-upload", secrets.get(0), "CN=Test App A");
            String signerA = fingerprint(a);
            Map<String, String> b = newKey("shared.p12", "app-b-upload", secrets.get(0), "CN=Test App B");
            String signerB = fingerprint(b);
            List<String> problems = new ArrayList<>();
            if (!with(a, ALIAS, b.get(ALIAS)).equals(b)) problems.add("more than the alias differs");
            if (signerA.equals(signerB)) problems.add("both keys have the same certificate");
            if (!fingerprint(a).equals(signerA)) problems.add("adding key B changed key A");
            report("two keys in one keystore", problems);
            Map<String, String> nobody = with(a, ALIAS, "app-c-upload");
            String unknown = "no private key named by ORDERPAD_KEY_ALIAS";

            write(a);
            signed("file with alias A", signerA, false);
            write(b);
            signed("file changed to alias B", signerB, false);
            signed("alias B again", signerB, true);
            write(a);
            signed("file changed back to alias A", signerA, false);
            write(nobody);
            refused("file changed to an unknown alias", false, PACKAGE, unknown);

            write(a);
            environment = b;
            signed("environment with alias B, over file with alias A", signerB, false);
            environment = a;
            signed("environment changed to alias A", signerA, false);
            environment = b;
            signed("environment changed back to alias B", signerB, false);
            environment = nobody;
            refused("environment changed to an unknown alias", false, PACKAGE, unknown);
        }

        void refusals(Map<String, String> a, Map<String, String> b) throws Exception {
            refused("aggregate and unqualified tasks", true,
                new String[] {"assemble", "bundle", "packageReleaseUniversalApk"}, "Selected source: none");
            for (String missing : NAMES) {
                write(with(a, missing, null));
                refused("file without " + missing, true, PACKAGE,
                    "Selected source: android/keystore.properties", "Missing: " + missing);
            }
            write(a);
            for (String missing : NAMES) {
                environment = with(b, missing, null);
                refused("environment without " + missing + ", over file A", true, PACKAGE,
                    "Selected source: environment", "Missing: " + missing);
            }
            environment = with(b, KEY_PASSWORD, "  ");
            refused("blank environment variable, over file A", true, PACKAGE,
                "Selected source: environment", "Missing: " + KEY_PASSWORD);
            environment = Map.of(ALIAS, "");
            refused("only an empty environment variable, over file A", true, PACKAGE,
                "Selected source: environment", "Missing: " + String.join(", ", NAMES));
            environment = Map.of();

            String unreadable = "doesn't name a readable file";
            wrong("missing keystore", with(a, STORE, slashes(work.resolve("none.p12"))), unreadable);
            wrong("a folder as keystore", with(a, STORE, slashes(work)), unreadable);
            wrong("impossible keystore path", with(a, STORE, "C:Users<me>?.p12"), unreadable);
            wrong("wrong keystore password", with(a, STORE_PASSWORD, secrets.get(1)), "The keystore can't be opened");
            wrong("wrong key password", with(a, KEY_PASSWORD, secrets.get(1)), "The private key can't be opened");
            wrong("unknown alias", with(a, ALIAS, "nobody"), "no private key named by ORDERPAD_KEY_ALIAS");
            KeyGenerator aes = KeyGenerator.getInstance("AES");
            aes.init(256);
            wrong("a symmetric AES key, beside a good key",
                addEntry(a, "aes.p12", "aes", new KeyStore.SecretKeyEntry(aes.generateKey())),
                "Task :app:checkReleaseSigning FAILED", "ORDERPAD_KEY_ALIAS names a secret key");
            Certificate certificate = open(b).getCertificate(b.get(ALIAS));
            wrong("a certificate without its key, beside a good key",
                addEntry(a, "certificate.p12", "certificate", new KeyStore.TrustedCertificateEntry(certificate)),
                "Task :app:checkReleaseSigning FAILED", "ORDERPAD_KEY_ALIAS names a certificate");
            wrong("a debug key under another name",
                newKey("upload.p12", "upload", secrets.get(0), "CN=Android Debug, O=Android, C=US"),
                "This is an Android debug key");

            Files.writeString(settings, MALFORMED);
            refused("malformed file", true, PACKAGE, "can't be read as a properties file");
            Build build = gradle("help", ":app:signingReport", ":app:assembleDebug");
            List<String> problems = new ArrayList<>();
            if (build.failed) problems.add(build.output);
            else if (!apkCertificates(outputs.resolve("apk/debug/app-debug.apk")).contains("CN=Android Debug")) {
                problems.add("the debug APK lacks the debug key");
            }
            report("debug build and signing report with a malformed file", problems);
            write(with(a, STORE, "C:Users<me>?.p12"));
            build = gradle("help", ":app:signingReport");
            report("signing report with an impossible path", build.failed ? List.of(build.output) : List.of());
        }

        void wrong(String check, Map<String, String> values, String... expected) throws Exception {
            write(values);
            refused(check, true, PACKAGE, expected);
        }

        void signed(String check, String signer, boolean reused) throws Exception {
            Build build = gradle(PACKAGE);
            List<String> problems = leaks(build);
            if (build.failed) {
                problems.add("the build failed: " + build.output);
            } else {
                Matcher apk = Pattern.compile("certificate SHA-256 digest: ([0-9a-f]{64})")
                    .matcher(apkCertificates(outputs.resolve("apk/release/app-release.apk")));
                if (!apk.find()) problems.add("the APK is not signed");
                else if (!apk.group(1).equals(signer)) problems.add("the APK has another signer");
                problems.addAll(bundleProblems(outputs.resolve("bundle/release/app-release.aab"), signer));
                if (reused && !build.output.contains("Configuration cache entry reused")) {
                    problems.add("the configuration cache was not reused");
                }
            }
            report(check, problems);
        }

        void refused(String check, boolean clean, String[] tasks, String... expected) throws Exception {
            Build build = gradle(tasks);
            List<String> problems = leaks(build);
            if (!build.failed) problems.add("the build succeeded");
            for (String text : expected) {
                if (!build.output.contains(text)) problems.add("the output lacks: " + text);
            }
            if (PACKAGING.matcher(build.output).find()) problems.add("packaging went ahead");
            if (clean && Files.exists(outputs)) {
                try (Stream<Path> files = Files.walk(outputs)) {
                    files.filter(file -> file.toString().matches(".*\\.(apk|aab)"))
                        .filter(file -> !file.getFileName().toString().contains("debug"))
                        .forEach(file -> problems.add("it made " + file.getFileName()));
                }
            }
            if (!problems.isEmpty()) problems.add(build.output);
            report(check, problems);
        }

        List<String> leaks(Build build) {
            boolean leaked = secrets.stream().anyMatch(secret -> build.output.contains(secret.strip()));
            return new ArrayList<>(leaked ? List.of("the output shows a password") : List.of());
        }

        void report(String check, List<String> problems) {
            StringBuilder text = new StringBuilder(problems.isEmpty() ? "ok    " : "FAIL  ").append(name).append(": ").append(check);
            for (String problem : problems) text.append("\n      ").append(problem);
            if (!problems.isEmpty()) failures++;
            System.out.println(text);
        }

        /** Every file in a signed bundle must carry the one expected signer. */
        List<String> bundleProblems(Path bundle, String signer) throws Exception {
            try (JarFile jar = new JarFile(bundle.toFile(), true)) {
                for (JarEntry entry : Collections.list(jar.entries())) {
                    if (entry.isDirectory()) continue;
                    // Reading an entry verifies it: a changed one throws.
                    try (InputStream in = jar.getInputStream(entry)) {
                        in.transferTo(OutputStream.nullOutputStream());
                    }
                    if (entry.getName().startsWith("META-INF/")) continue;
                    Certificate[] certificates = entry.getCertificates();
                    if (certificates == null) return List.of("the AAB is not signed: " + entry.getName());
                    if (!fingerprint(certificates[0]).equals(signer)) return List.of("the AAB has another signer");
                }
            } catch (SecurityException e) {
                return List.of("the AAB's signature is wrong: " + e.getMessage());
            }
            return List.of();
        }

        String apkCertificates(Path apk) throws Exception {
            Path log = work.resolve("apksigner.log");
            int code = start(log, Map.of(), jdkTool("java"), "-jar", apksigner.toString(),
                "verify", "--print-certs", apk.toString());
            return code == 0 ? Files.readString(log) : "";
        }

        /**
         * Lint has nothing to do with signing, and is slow. The small heap lets the
         * groups build at once. A background Gradle keeps the folder it was started from and any pipe
         * it was given, so it starts outside the copy and writes to a file.
         */
        Build gradle(String... tasks) throws Exception {
            List<String> command = new ArrayList<>();
            if (!WINDOWS) command.add("sh");
            command.add(copy.resolve(WINDOWS ? "gradlew.bat" : "gradlew").toString());
            command.addAll(List.of("-p", copy.toString()));
            command.addAll(Arrays.asList(tasks));
            command.addAll(List.of("--continue", "--console=plain", "--no-watch-fs",
                "-Dorg.gradle.jvmargs=-Xmx1536m",
                // Signing doesn't care for which processors, and one builds sooner.
                "-PorderpadAbis=x86_64", "-x", ":app:lintVitalRelease"));
            Path log = work.resolve("build-" + ++builds + ".log");
            int code = start(log, environment, command.toArray(new String[0]));
            return new Build(code != 0, new String(Files.readAllBytes(log)));
        }

        int start(Path log, Map<String, String> extra, String... command) throws Exception {
            ProcessBuilder builder = new ProcessBuilder(command)
                .directory(work.getParent().toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile());
            Map<String, String> variables = builder.environment();
            variables.keySet().removeIf(NAMES::contains);
            variables.put("JAVA_HOME", JDK.toString());
            // Gives the copy a debug key of its own.
            variables.put("ANDROID_USER_HOME", work.resolve("android-home").toString());
            variables.putAll(extra);
            Process process = builder.start();
            process.getOutputStream().close();
            return process.waitFor();
        }

        /**
         * Copies the app, and the station that is built into it. Only what Git tracks or would track,
         * so never the owner's settings, keys or orders.
         */
        void copyProject() throws Exception {
            Files.createDirectories(copy);
            Files.createDirectories(work.resolve("android-home"));
            Path list = work.resolve("files.txt");
            Process git = new ProcessBuilder("git", "ls-files", "-z", "--cached", "--others", "--exclude-standard",
                    "--", "android", "server", "docs/privacy.html")
                .directory(project.getParent().toFile())
                .redirectOutput(list.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
            if (git.waitFor() != 0) throw new IOException("Git couldn't list the project's files.");
            for (String file : Files.readString(list).split("\0")) {
                Path from = project.getParent().resolve(file);
                if (!Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS)) continue;
                Path to = work.resolve(file);
                Files.createDirectories(to.getParent());
                Files.copy(from, to);
            }
            Files.writeString(copy.resolve("local.properties"), "sdk.dir=" + slashes(sdk) + "\n");
        }

        /** Makes a key, in a new keystore or beside the keys already in it. */
        Map<String, String> newKey(String file, String alias, String password, String owner) throws Exception {
            Path path = work.resolve(file);
            int code = start(work.resolve("keytool.log"), Map.of("CHECK_PASSWORD", password), jdkTool("keytool"),
                "-genkeypair", "-keystore", path.toString(), "-storetype", "PKCS12", "-alias", alias,
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "30", "-dname", owner,
                "-storepass:env", "CHECK_PASSWORD");
            if (code != 0) throw new IOException("keytool couldn't make " + alias + " in " + file);
            return new TreeMap<>(Map.of(STORE, slashes(path), STORE_PASSWORD, password, ALIAS, alias, KEY_PASSWORD, password));
        }

        /** Settings that name another entry, in a copy of the key's keystore that has both. */
        Map<String, String> addEntry(Map<String, String> key, String file, String alias, KeyStore.Entry entry) throws Exception {
            KeyStore store = open(key);
            char[] password = key.get(STORE_PASSWORD).toCharArray();
            boolean secret = !(entry instanceof KeyStore.TrustedCertificateEntry);
            store.setEntry(alias, entry, secret ? new KeyStore.PasswordProtection(password) : null);
            Path path = work.resolve(file);
            try (OutputStream out = Files.newOutputStream(path)) {
                store.store(out, password);
            }
            return with(with(key, STORE, slashes(path)), ALIAS, alias);
        }

        KeyStore open(Map<String, String> key) throws Exception {
            return KeyStore.getInstance(Paths.get(key.get(STORE)).toFile(), key.get(STORE_PASSWORD).toCharArray());
        }

        String fingerprint(Map<String, String> key) throws Exception {
            return fingerprint(open(key).getCertificate(key.get(ALIAS)));
        }

        String fingerprint(Certificate certificate) throws Exception {
            return CheckReleaseSigning.fingerprint(certificate);
        }

        void write(Map<String, String> values) throws IOException {
            StringBuilder text = new StringBuilder();
            values.forEach((key, value) ->
                text.append(key).append('=').append(value.replace("\\", "\\\\").replaceFirst("^ ", "\\\\ ")).append('\n'));
            Files.writeString(settings, text);
        }

        static String slashes(Path path) {
            return path.toString().replace('\\', '/');
        }

        void delete() throws Exception {
            // Gradle can hold a file for a moment after a build.
            for (int attempt = 0; attempt < 5 && Files.exists(work); attempt++) {
                if (attempt > 0) Thread.sleep(1000);
                try (Stream<Path> files = Files.walk(work)) {
                    for (Path file : files.sorted(Collections.reverseOrder()).toList()) {
                        try {
                            Files.delete(file);
                        } catch (IOException e) {
                            // Tried again.
                        }
                    }
                }
            }
            if (Files.exists(work)) System.out.println("Delete " + work + ", which holds throwaway keys.");
        }
    }
}
