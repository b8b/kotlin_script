package kotlin_script;

import javax.net.ssl.*;
import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.KeyManagementException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class Launcher implements X509TrustManager, HostnameVerifier, Runnable {

    private final String javaVersion;
    private final boolean trace;
    private final boolean force;
    private final boolean progress;

    private String progressMsg;
    private long progressTotal;
    private long progressDone;
    private final Object progressLock = new Object();
    private Thread progressThread;

    private final String centralRepo;
    private final Path localMirror;
    private final Path localRepo;

    private final String kotlinVersion = "2.4.20";
    private final String kotlinScriptVersion = kotlinVersion + ".35";
    private final Path cacheDir;

    private final String[] dependencies = new String[] {
            // BEGIN_KOTLIN_SCRIPT_DEPENDENCY_FILE_NAMES
            "org/cikit/kotlin_script/2.4.20.35/kotlin_script-2.4.20.35.jar",
            "com/github/ajalt/mordant/mordant-jvm/3.1.0/mordant-jvm-3.1.0.jar",
            "com/github/ajalt/mordant/mordant-jvm-jna-jvm/3.1.0/mordant-jvm-jna-jvm-3.1.0.jar",
            "com/github/ajalt/mordant/mordant-jvm-ffm-jvm/3.1.0/mordant-jvm-ffm-jvm-3.1.0.jar",
            "com/github/ajalt/mordant/mordant-core-jvm/3.1.0/mordant-core-jvm-3.1.0.jar",
            "com/github/ajalt/colormath/colormath-jvm/3.7.0/colormath-jvm-3.7.0.jar",
            "org/jetbrains/kotlin/kotlin-stdlib/2.4.20/kotlin-stdlib-2.4.20.jar",
            "org/jetbrains/kotlin/kotlin-build-tools-api/2.4.20/kotlin-build-tools-api-2.4.20.jar",
            "net/java/dev/jna/jna/5.19.1/jna-5.19.1.jar",
            // END_KOTLIN_SCRIPT_DEPENDENCY_FILE_NAMES
    };

    private final byte[][] checksums = new byte[][] {
            // BEGIN_KOTLIN_SCRIPT_DEPENDENCY_CHECKSUMS
            new byte[]{-124, 27, 14, 78, -7, -77, -44, 125, -97, 120, -27, 72, -48, -43, 50, 38, 10, 122, 34, -108, 43, -24, 84, -19, -119, -58, 90, 18, 123, -65, 9, 45},
            new byte[]{-99, 27, 76, 10, -125, 8, -83, -39, -24, 59, -94, 117, -108, 57, 33, -36, -49, -106, -24, 85, -18, -56, 33, -48, 39, -84, 98, -103, 93, -77, 87, 5},
            new byte[]{-100, -24, 36, -80, -38, 13, 40, -94, -1, -51, 33, -128, 36, 21, 120, 41, -120, -82, -19, 66, -34, -82, -27, -59, -112, -107, 97, -51, 118, -53, -124, -18},
            new byte[]{-61, -111, 112, 65, 30, 115, -105, 23, 19, -81, -99, -114, 110, -127, 112, 56, -111, -110, 13, -10, -1, -42, 58, 120, 24, 22, -33, -67, -127, -128, 42, 17},
            new byte[]{88, 67, 115, 22, 33, -79, -8, -113, 71, -51, -92, -41, -92, -21, -114, -40, -13, 90, 102, 24, -117, -83, -124, 92, 52, 87, -115, -64, -39, 37, -37, 71},
            new byte[]{-31, 95, 4, -16, -85, 109, -96, -53, -6, 67, 50, 109, 18, -4, 94, 89, -47, 89, 32, 14, 40, -41, 47, -37, -14, -89, 43, 71, 34, 119, -111, 125},
            new byte[]{34, 38, -34, 70, 61, 48, -99, 74, 85, 0, -92, -127, 50, 11, 61, -22, 81, 90, 105, -127, -36, -82, 29, -17, 83, 31, -68, 21, -120, -124, -30, 95},
            new byte[]{71, -90, 34, -36, -25, 35, 27, 25, 22, 51, 75, 105, -96, 11, -63, 9, 74, -33, 101, 119, -26, 73, 47, -97, 6, -77, -39, -62, 69, 15, -28, 89},
            new byte[]{79, -79, 65, -35, -114, -10, -80, 88, 95, -4, -18, -92, -68, 73, 96, 47, -68, 99, 18, -6, -105, 126, 44, 72, -121, -108, -22, 62, 106, -81, -20, -82},
            // END_KOTLIN_SCRIPT_DEPENDENCY_CHECKSUMS
    };
    private final long[] sizes = new long[] {
            // BEGIN_KOTLIN_SCRIPT_DEPENDENCY_SIZES
            80317L,
            448L,
            40590L,
            232844L,
            648432L,
            394182L,
            1853314L,
            468126L,
            1950853L,
            // END_KOTLIN_SCRIPT_DEPENDENCY_SIZES
    };

    private SSLSocketFactory _sf = null;
    private final MessageDigest md;

    private final Path scriptFile;
    private final byte[] scriptFileData;
    private final String scriptFileSha256;
    private final Path scriptMetadata;

    private Launcher(Path scriptFile) throws NoSuchAlgorithmException, IOException {
        final String javaVersionProperty = System.getProperty("java.vm.specification.version");
        final String javaVersionDefault = "1.8";
        if (javaVersionProperty != null && isNotBlank(javaVersionProperty)) {
            //verify version string
            int st = 0;
            for (char ch : javaVersionProperty.toCharArray()) {
                if (st == 0) {
                    if (!Character.isDigit(ch)) {
                        st = -1;
                        break;
                    }
                    st = 1;
                } else {
                    if (ch == '.') {
                        st = 0;
                    } else if (!Character.isDigit(ch)) {
                        st = -1;
                        break;
                    }
                }
            }
            if (st != 1) {
                System.err.println("warning: ignored invalid java.vm.specification.version: " + javaVersionProperty);
                javaVersion = javaVersionDefault;
            } else {
                javaVersion = javaVersionProperty;
            }
        } else {
            javaVersion = javaVersionDefault;
        }

        final String kotlinScriptFlagsEnv = System.getProperty("kotlin_script.flags");
        if (kotlinScriptFlagsEnv != null) {
            this.trace = kotlinScriptFlagsEnv.contains("-x");
            this.force = kotlinScriptFlagsEnv.contains("-f");
            this.progress = kotlinScriptFlagsEnv.contains("-P");
        } else {
            this.trace = false;
            this.force = false;
            this.progress = false;
        }

        final String centralRepoEnv = System.getenv("M2_CENTRAL_REPO");
        if (centralRepoEnv != null && isNotBlank(centralRepoEnv)) {
            centralRepo = centralRepoEnv;
        } else {
            centralRepo = "https://repo1.maven.org/maven2";
        }

        final String localMirrorEnv = System.getenv("M2_LOCAL_MIRROR");
        if (localMirrorEnv != null && isNotBlank(localMirrorEnv)) {
            localMirror = Paths.get(localMirrorEnv);
        } else {
            localMirror = null;
        }

        final String localRepoEnv = System.getenv("M2_LOCAL_REPO");
        if (localRepoEnv != null && isNotBlank(localRepoEnv)) {
            localRepo = Paths.get(localRepoEnv.trim());
        } else {
            final Path userHome = Paths.get(System.getProperty("user.home"));
            localRepo = userHome.resolve(".m2/repository");
        }

        cacheDir = localRepo.resolve("org/cikit/kotlin_script_cache/" + kotlinScriptVersion);

        this.md = MessageDigest.getInstance("SHA-256");
        this.scriptFile = scriptFile;
        try (InputStream in = Files.newInputStream(scriptFile)) {
            try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                md.reset();
                copy(in, out, md);
                out.flush();
                this.scriptFileData = out.toByteArray();
                this.scriptFileSha256 = hexDigest(md);
            }
        }
        this.scriptMetadata = cacheDir.resolve("kotlin_script_cache-" +
                kotlinScriptVersion + "-sha256=" + scriptFileSha256 + ".metadata");
    }

    private SSLSocketFactory getSocketFactory() throws IOException {
        if (this._sf == null) {
            try {
                final SSLContext context = SSLContext.getInstance("TLS");
                context.init(null, new TrustManager[]{this}, new SecureRandom());
                this._sf = context.getSocketFactory();
            } catch (NoSuchAlgorithmException | KeyManagementException e) {
                throw new IOException(e);
            }
        }
        return this._sf;
    }

    @Override
    public boolean verify(String hostname, SSLSession session) {
        return true;
    }

    @Override
    public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
    }

    @Override
    public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
    }

    @Override
    public void run() {
        String spinner = "|/-\\";
        int offset = 0;
        long lastPrint = -1L;
        while (progressMsg != null) {
            try {
                synchronized (progressLock) {
                    final long thisPrint = System.currentTimeMillis();
                    if (thisPrint - lastPrint >= 100L) {
                        if (offset > 0) {
                            System.err.write((byte) 0x0d);
                        }
                        System.err.write((byte) spinner.charAt((offset / 2) % spinner.length()));
                        offset++;
                        final String msg = String.format("   %.2f%%  %s",
                                ((double) progressDone) / ((double) progressTotal) * 100.0,
                                progressMsg);
                        System.err.write(msg.getBytes(StandardCharsets.US_ASCII));
                        System.err.flush();
                        lastPrint = thisPrint;
                    }
                    progressLock.wait(200);
                }
            } catch (IOException e) {
                throw new RuntimeException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }
        if (offset > 0) {
            System.err.write((byte) 0x0d);
            System.err.flush();
        }
    }

    private void copy(InputStream in, OutputStream out, MessageDigest md) throws IOException {
        final byte[] buffer = new byte[4096];
        while (true) {
            int read = in.read(buffer);
            if (read < 0) {
                break;
            }
            if (progressTotal > 0L) {
                synchronized (progressLock) {
                    progressDone += read;
                    progressLock.notify();
                }
            }
            md.update(buffer, 0, read);
            out.write(buffer, 0, read);
        }
    }

    private Path createTempFile(Path target) throws IOException {
        final Path targetDir;
        if (target.getParent() == null) {
            targetDir = Paths.get(".");
        } else {
            targetDir = target.getParent();
        }
        if (!Files.isDirectory(targetDir)) {
            Files.createDirectories(targetDir);
        }
        return Files.createTempFile(targetDir, target.getFileName().toString(), "~");
    }

    private boolean copyFromLocalMirror(String sourcePath, Path target, byte[] sha256) throws IOException {
        final Path source = localMirror.resolve(sourcePath);
        if (!Files.isReadable(source)) {
            return false;
        }
        try (InputStream in = Files.newInputStream(source)) {
            final Path tmp = createTempFile(target);
            try {
                try (OutputStream out = Files.newOutputStream(tmp)) {
                    if (trace) {
                        System.err.println("++ cp " + source + " " + target);
                    }
                    md.reset();
                    copy(in, out, md);
                }
                final byte[] actualSha256 = md.digest();
                if (Arrays.equals(sha256, actualSha256)) {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    return true;
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
        return false;
    }

    private long fetch(String sourcePath, Path target, byte[] sha256, long size, boolean dry) throws IOException {
        if (localMirror != null && copyFromLocalMirror(sourcePath, target, sha256)) {
            return 0;
        }
        if (dry) {
            return size;
        }
        final URL source = new URL(centralRepo + "/" + sourcePath);
        final Path tmp = createTempFile(target);
        try {
            try (OutputStream out = Files.newOutputStream(tmp)) {
                if (trace) {
                    System.err.println("++ fetch -o " + target + " " + source);
                }
                final URLConnection cn = source.openConnection();
                if (cn instanceof HttpsURLConnection) {
                    ((HttpsURLConnection) cn).setSSLSocketFactory(getSocketFactory());
                    ((HttpsURLConnection) cn).setHostnameVerifier(this);
                }
                try (InputStream in = cn.getInputStream()) {
                    md.reset();
                    copy(in, out, md);
                    final byte[] actualSha256 = md.digest();
                    if (!Arrays.equals(sha256, actualSha256)) {
                        final String expected = hexString(sha256);
                        final String actual = hexString(actualSha256);
                        throw new RuntimeException(source + ": sha mismatch: " + actual + " != " + expected);
                    }
                }
            }
            Files.move(tmp, target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            return Files.size(target);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static boolean isNotBlank(String input) {
        for (int i = 0; i < input.length(); i++) {
            if (!Character.isWhitespace(input.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static String hexString(byte[] input) {
        final StringBuilder sb = new StringBuilder();
        for (byte b : input) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static String hexDigest(MessageDigest md) {
        return hexString(md.digest());
    }

    private static String hexDigest(MessageDigest md, Path f) throws IOException {
        md.reset();
        try (InputStream in = Files.newInputStream(f)) {
            final byte[] buffer = new byte[4096];
            while (true) {
                int read = in.read(buffer);
                if (read < 0) {
                    break;
                }
                md.update(buffer, 0, read);
            }
            return hexDigest(md);
        }
    }

    private void executeCachedJar(Path compiledJar, String[] args) throws IOException, ClassNotFoundException,
            NoSuchMethodException, InstantiationException, InvocationTargetException, IllegalAccessException {
        final Path scriptDir;
        if (scriptFile.getParent() == null) {
            scriptDir = Paths.get(".");
        } else {
            scriptDir = scriptFile.getParent();
        }

        // read metadata
        if (trace) {
            System.err.println("++ read_metadata " + scriptMetadata);
        }
        final List<String> dependencies = new ArrayList<>();
        final List<String> includes = new ArrayList<>();
        String mainClass = null;
        try (BufferedReader reader = Files.newBufferedReader(scriptMetadata)) {
            while (true) {
                final String line = reader.readLine();
                if (line == null) {
                    break;
                }
                if (line.startsWith("///RDEP=")) {
                    dependencies.add(line.substring(8));
                } else if (line.startsWith("///DEP=")) {
                    dependencies.add(line.substring(7));
                } else if (line.startsWith("///INC=")) {
                    includes.add(line.substring(7));
                } else if (line.startsWith("///MAIN=")) {
                    mainClass = line.substring(8);
                }
            }
        }

        if (mainClass == null) {
            final StringBuilder sb = new StringBuilder();
            final String fn = scriptFile.getFileName().toString();
            if (!fn.isEmpty()) {
                sb.append(fn.substring(0, 1).toUpperCase());
            }
            int fromIndex = 1;
            while (fromIndex < fn.length()) {
                int i = fn.indexOf('.', fromIndex);
                if (i < 0) {
                    sb.append(fn.substring(fromIndex));
                    break;
                }
                sb.append(fn, fromIndex, i);
                sb.append('_');
            }
            final String s = sb.toString();
            if (s.endsWith("_kt")) {
                mainClass = s.substring(0, s.length() - 3) + "Kt";
            } else {
                mainClass = s;
            }
        }

        // check dependencies
        final URL[] classPath = new URL[dependencies.size() + 1];
        int i = 1;
        for (String dependency : dependencies) {
            final Path dependencyFile = localRepo.resolve(dependency);
            if (!Files.isReadable(dependencyFile)) {
                throw new RuntimeException("dependency not readable: " + dependency);
            }
            classPath[i++] = dependencyFile.toUri().toURL();
        }

        final Path jarToExecute;

        if (compiledJar == null) {
            // check includes
            final String targetSha256;
            if (includes.isEmpty()) {
                targetSha256 = scriptFileSha256;
            } else {
                final StringBuilder sb = new StringBuilder();
                sb.append("sha256=").append(scriptFileSha256).append(" ")
                        .append(scriptFile.getFileName().toString());
                for (String inc : includes) {
                    final String sha256 = hexDigest(md, scriptDir.resolve(inc));
                    sb.append("\nsha256=").append(sha256).append(" ").append(inc);
                }
                sb.append("\n");
                md.reset();
                md.update(sb.toString().getBytes(StandardCharsets.UTF_8));
                targetSha256 = hexDigest(md);
            }

            Path cachedJar;
            String tryJavaVersion = javaVersion;
            while (true) {
                if (tryJavaVersion != null) {
                    cachedJar = cacheDir.resolve("kotlin_script_cache-" +
                            kotlinScriptVersion + "-java" + tryJavaVersion +
                            "-sha256=" + targetSha256 + ".jar");
                } else {
                    cachedJar = cacheDir.resolve("kotlin_script_cache-" +
                            kotlinScriptVersion + "-sha256=" + targetSha256 + ".jar");
                }
                if (trace) {
                    System.err.println("++ test -r " + cachedJar);
                }
                if (tryJavaVersion == null || Files.isReadable(cachedJar)) {
                    break;
                }
                if (tryJavaVersion.equals("1.8")) {
                    tryJavaVersion = null;
                } else if (tryJavaVersion.equals("9")) {
                    tryJavaVersion = "1.8";
                } else {
                    int javaVersionNum = Integer.parseInt(tryJavaVersion);
                    tryJavaVersion = Integer.toString(javaVersionNum - 1);
                }
            }

            jarToExecute = cachedJar;
        } else {
            jarToExecute = compiledJar;
        }

        if (trace) {
            System.err.println("++ " + mainClass + ".main(" + Arrays.toString(args) + ")");
        }
        classPath[0] = jarToExecute.toUri().toURL();
        final URLClassLoader cl = new URLClassLoader(classPath, Launcher.class.getClassLoader());
        Thread.currentThread().setContextClassLoader(cl);
        final Class<?> clazz = cl.loadClass(mainClass);
        final Method mainMethod = clazz.getMethod("main", String[].class);
        mainMethod.invoke(null, (Object) args);
    }

    private Path executeCompiler() throws IOException, ClassNotFoundException,
            NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        boolean skipJna = false;
        try {
            skipJna = System.getenv("KOTLIN_SCRIPT_JNA") == null && Integer.parseInt(javaVersion) >= 22;
        } catch (NumberFormatException ex) {
            // ignore
        }

        progressTotal = 0L;
        int classPathSize = 0;
        for (int i = 0; i < dependencies.length; i++) {
            final String relPath = dependencies[i];
            if (skipJna) {
                if (relPath.contains("jna")) {
                    continue;
                }
            } else {
                if (relPath.contains("ffm")) {
                    continue;
                }
            }
            classPathSize++;
            if (progress && !trace) {
                final byte[] sha256 = checksums[i];
                final long size = sizes[i];
                final Path targetPath = localRepo.resolve(relPath);
                if (!Files.isReadable(targetPath)) {
                    progressTotal += fetch(relPath, targetPath, sha256, size, true);
                }
            }
        }
        if (progressTotal > 0L) {
            progressMsg = "fetching kotlin_script compiler";
            progressThread = new Thread(this);
            progressThread.setDaemon(true);
            progressThread.start();
        }
        final URL[] classPath = new URL[classPathSize];
        classPathSize = 0;
        try {
            for (int i = 0; i < dependencies.length; i++) {
                final String relPath = dependencies[i];
                if (skipJna) {
                    if (relPath.contains("jna")) {
                        continue;
                    }
                } else {
                    if (relPath.contains("ffm")) {
                        continue;
                    }
                }
                final byte[] sha256 = checksums[i];
                final long size = sizes[i];
                final Path targetPath = localRepo.resolve(relPath);
                if (!Files.isReadable(targetPath)) {
                    fetch(relPath, targetPath, sha256, size, false);
                }
                classPath[classPathSize++] = targetPath.toUri().toURL();
            }
        } finally {
            if (progressTotal > 0L) {
                synchronized (progressLock) {
                    progressMsg = null;
                    progressLock.notify();
                }
                progressTotal = 0L;
            }
        }

        if (trace) {
            System.err.println("++ compileScript " +
                    scriptFile + " byte[" +
                    scriptFileData.length + "] " +
                    scriptFileSha256 + " " +
                    scriptMetadata);
        }

        final URLClassLoader cl = new URLClassLoader(classPath, Launcher.class.getClassLoader());
        Thread.currentThread().setContextClassLoader(cl);
        final Class<?> clazz = cl.loadClass("kotlin_script.KotlinScript");
        final Method compileScriptMethod = clazz.getMethod(
                "compileScript",
                Path.class,   //            scriptFile: Path,
                byte[].class, //            scriptData: ByteArray,
                String.class, //            scriptFileSha256: String,
                Path.class    //            scriptMetadata: Path
        );
        return (Path) compileScriptMethod.invoke(null, scriptFile, scriptFileData, scriptFileSha256, scriptMetadata);
    }

    public static void main(String[] args) throws IOException, NoSuchAlgorithmException, KeyManagementException, InvocationTargetException {
        if (args.length == 0) {
            System.err.println("usage: Launcher /path/to/script [ARG...]");
            System.exit(2);
        }

        final String scriptName = args[0];
        final String scriptFlags = System.getenv("KOTLIN_SCRIPT_FLAGS");
        System.setProperty("kotlin_script.name", scriptName);
        if (scriptFlags == null) {
            System.setProperty("kotlin_script.flags", "");
        } else {
            System.setProperty("kotlin_script.flags", scriptFlags);
        }

        final Launcher launcher = new Launcher(Paths.get(scriptName));
        final Path expectedLauncherPath = launcher.localRepo.resolve(
                "org/cikit/kotlin_script/" + launcher.kotlinScriptVersion +
                        "/kotlin_script-" + launcher.kotlinScriptVersion + ".sh");
        final URL launcherJarUrl = Launcher.class.getResource("/kotlin_script/Launcher.class");
        if (launcherJarUrl != null && launcherJarUrl.toString().startsWith("jar:file:")) {
            final String launcherJarFileUrl1 = launcherJarUrl.toString().substring(4);
            final int i = launcherJarFileUrl1.lastIndexOf('!');
            final String launcherJarFileUrl;
            if (i < 0) {
                launcherJarFileUrl = launcherJarFileUrl1;
            } else {
                launcherJarFileUrl = launcherJarFileUrl1.substring(0, i);
            }
            Path actualLauncherPath = Paths.get(URI.create(launcherJarFileUrl));
            if (!Files.exists(expectedLauncherPath) || !Files.isSameFile(expectedLauncherPath, actualLauncherPath)) {
                final Path targetDir = expectedLauncherPath.getParent();
                if (targetDir != null && !Files.isDirectory(targetDir)) {
                    Files.createDirectories(targetDir);
                }
                Files.copy(actualLauncherPath, expectedLauncherPath, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        final String[] scriptArgs = new String[args.length - 1];
        System.arraycopy(args, 1, scriptArgs, 0, args.length - 1);

        if (!launcher.force) {
            try {
                launcher.executeCachedJar(null, scriptArgs);
                return;
            } catch (InvocationTargetException e) {
                final Throwable cause = e.getCause();
                if (cause == null) {
                    throw e;
                }
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                throw new RuntimeException(cause);
            } catch (Exception e) {
                // execute cached jar failed -> run compiler
            }
        }

        final Path targetJar;

        try {
            targetJar = launcher.executeCompiler();
        } catch (InvocationTargetException e) {
            final Throwable cause = e.getCause();
            if (cause == null) {
                throw e;
            }
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            throw new RuntimeException(cause);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        try {
            launcher.executeCachedJar(targetJar, scriptArgs);
        } catch (InvocationTargetException e) {
            final Throwable cause = e.getCause();
            if (cause == null) {
                throw e;
            }
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            throw new RuntimeException(cause);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

}
