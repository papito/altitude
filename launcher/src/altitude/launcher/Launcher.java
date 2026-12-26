package altitude.launcher;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

public final class Launcher {

    public static final String TELEMETRY_VARIABLE = "ORT_DISABLE_TELEMETRY";
    public static final String TELEMETRY_OFF = "1";

    public static final int JAVA_FLOOR = 21;

    public static final String PLATFORM_ATTRIBUTE = "Altitude-Platform";

    public static final String APP = "altitude.core.App";

    public static final String MAIN_PROPERTY = "altitude.launcher.main";

    private static final Object LOCK = new Object();

    private static Process child;

    private static boolean stopping;

    private Launcher() {}

    public static void main(String[] args) throws Throwable {
        Attributes manifest = ownManifest();
        String problem = startProblem(
            System.getProperty("java.specification.version"),
            System.getProperty("java.home"),
            System.getProperty("os.name"),
            System.getProperty("os.arch"),
            manifest == null ? null : manifest.getValue(PLATFORM_ATTRIBUTE),
            manifest == null ? null : manifest.getValue(Attributes.Name.IMPLEMENTATION_VERSION));
        if (problem != null) {
            System.err.println(problem);
            System.exit(1);
        }

        if (TELEMETRY_OFF.equals(System.getenv(TELEMETRY_VARIABLE))) runApplication(args);
        // ONNX Runtime reads the variable as its library loads, and a running JVM cannot set its own environment
        else System.exit(relaunch(args));
    }

    public static String startProblem(
            String javaVersion, String javaHome, String osName, String osArch, String jarPlatform, String jarVersion) {
        List<String> problems = new ArrayList<String>();

        if (jarPlatform != null) {
            String platform = platformOf(osName, osArch);
            if (platform == null) {
                String noBuild = "Altitude has no build for " + osName + " on " + osArch + ". It runs with Docker on a 64-bit x86 or "
                    + "ARM machine (linux/amd64 or linux/arm64).";
                return is32Bit(osArch)
                    ? "This Java is a 32-bit one (" + osArch + "). If this machine is a 64-bit one, install a 64-bit Java "
                        + JAVA_FLOOR + " and start the jar with it. " + noBuild
                    : noBuild;
            } else if (platform.equals("macosx-x86_64")) {
                String rosetta = "If this is an Apple Silicon Mac, this Java is an Intel one that Rosetta runs: install an arm64 "
                    + "Java " + JAVA_FLOOR + " and start the jar with it.";
                String intelMac = "Altitude has no jar for an Intel Mac, for which ONNX Runtime ships no native libraries. Run it "
                    + "with Docker Desktop instead (macOS 14 or later).";
                return jarPlatform.equals("macosx-arm64")
                    ? "This Java reports an Intel Mac (" + osArch + "), and this jar is Apple Silicon's. " + rosetta + " On an "
                        + "Intel Mac, which has no jar, run Altitude with Docker Desktop (macOS 14 or later)."
                    : intelMac + " " + rosetta;
            } else if (platform.equals("windows-arm64")) {
                return "Altitude has no jar for Windows on ARM. Run it with Docker Desktop, or start the windows-x86_64 jar with "
                    + "an x64 Java " + JAVA_FLOOR + ", which Windows runs emulated (not verified).";
            } else if (!platform.equals(jarPlatform)) {
                String jar = jarVersion == null ? "the " + platform + " jar" : "altitude-" + jarVersion + "-" + platform + ".jar";
                problems.add("This is Altitude's jar for " + jarPlatform + ", and this machine is " + platform + ": download "
                    + jar + " and start that one.");
            }
        }

        int major = javaMajor(javaVersion);
        if (major > 0 && major < JAVA_FLOOR) {
            problems.add("Altitude needs Java " + JAVA_FLOOR + " or later, and this is Java " + major + " (" + javaHome + "). "
                + "Install a Java " + JAVA_FLOOR + " runtime, such as Eclipse Temurin " + JAVA_FLOOR + " from "
                + "https://adoptium.net, and start the jar with its java.");
        }

        return problems.isEmpty() ? null : join(problems);
    }

    public static int javaMajor(String specificationVersion) {
        if (specificationVersion == null) return 0;
        String version = specificationVersion.startsWith("1.") ? specificationVersion.substring(2) : specificationVersion;
        int end = 0;
        while (end < version.length() && Character.isDigit(version.charAt(end))) end++;
        return end == 0 ? 0 : Integer.parseInt(version.substring(0, end));
    }

    public static String platformOf(String osName, String osArch) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        String arch = osArch == null ? "" : osArch.toLowerCase(Locale.ROOT);

        String family;
        if (os.startsWith("linux")) family = "linux";
        else if (os.startsWith("mac") || os.startsWith("darwin")) family = "macosx";
        else if (os.startsWith("windows")) family = "windows";
        else return null;

        if (arch.equals("aarch64") || arch.equals("arm64")) return family + "-arm64";
        else if (arch.equals("amd64") || arch.equals("x86_64")) return family + "-x86_64";
        else return null;
    }

    private static boolean is32Bit(String osArch) {
        String arch = osArch == null ? "" : osArch.toLowerCase(Locale.ROOT);
        return arch.matches("x86|i[3-6]86|arm|armv[5-7].*|aarch32");
    }

    public static String relaunchHint(List<String> inputArguments) {
        for (String argument : inputArguments) {
            if (argument.startsWith("-javaagent:") || argument.startsWith("-agentlib:") || argument.startsWith("-agentpath:")
                    || argument.contains("jdwp") || argument.contains("jmxremote.port")
                    || argument.startsWith("-XX:StartFlightRecording")) {
                return "Altitude starts this JVM once more with " + TELEMETRY_VARIABLE + "=" + TELEMETRY_OFF + " and the same "
                    + "options, so an agent, a debugger's or JMX port, or a flight recording among them runs in both. Set "
                    + TELEMETRY_VARIABLE + "=" + TELEMETRY_OFF + " yourself, and Altitude runs in this JVM alone.";
            }
        }
        return null;
    }

    private static Attributes ownManifest() throws Exception {
        File jar = ownJar();
        if (jar == null) return null;
        JarFile file = new JarFile(jar);
        try {
            Manifest manifest = file.getManifest();
            return manifest == null ? null : manifest.getMainAttributes();
        } finally {
            file.close();
        }
    }

    private static File ownJar() throws Exception {
        URL location = Launcher.class.getProtectionDomain().getCodeSource().getLocation();
        // new File(URI) refuses the file://server/share/ form of a jar on a Windows share
        File file = Paths.get(location.toURI()).toFile();
        return file.isFile() ? file : null;
    }

    private static void runApplication(String[] args) throws Throwable {
        Method main = Class.forName(System.getProperty(MAIN_PROPERTY, APP)).getMethod("main", String[].class);
        try {
            main.invoke(null, (Object) args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static int relaunch(String[] args) throws Exception {
        List<String> inputArguments = ManagementFactory.getRuntimeMXBean().getInputArguments();
        String hint = relaunchHint(inputArguments);
        if (hint != null) System.err.println(hint);

        List<String> command = new ArrayList<String>();
        command.add(new File(new File(System.getProperty("java.home"), "bin"), isWindows() ? "java.exe" : "java").getPath());
        command.addAll(inputArguments);
        File jar = startedJar();
        if (jar != null) {
            // The manifest's Enable-Native-Access applies to a java -jar start alone
            command.add("-jar");
            command.add(jar.getPath());
        } else {
            command.add("-cp");
            command.add(System.getProperty("java.class.path"));
            command.add(Launcher.class.getName());
        }
        command.addAll(Arrays.asList(args));

        ProcessBuilder builder = new ProcessBuilder(command).inheritIO();
        Map<String, String> environment = builder.environment();
        environment.put(TELEMETRY_VARIABLE, TELEMETRY_OFF);
        // getInputArguments() holds these variables' options already: the second JVM would take them twice
        environment.remove("JDK_JAVA_OPTIONS");
        environment.remove("JAVA_TOOL_OPTIONS");
        environment.remove("_JAVA_OPTIONS");

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Process running;
            synchronized (LOCK) {
                stopping = true;
                running = child;
            }
            if (running == null) return;
            // On Windows destroy() kills the server outright, and a console's Ctrl-C reaches both processes by itself
            if (!isWindows()) running.destroy();
            waitFor(running);
        }, "altitude-launcher-stop"));

        Process started;
        synchronized (LOCK) {
            if (stopping) return 143;
            child = builder.start();
            started = child;
        }
        return waitFor(started);
    }

    private static File startedJar() throws Exception {
        File jar = ownJar();
        String classpath = System.getProperty("java.class.path", "");
        if (jar == null || classpath.isEmpty() || classpath.contains(File.pathSeparator)) return null;
        return new File(classpath).getCanonicalFile().equals(jar.getCanonicalFile()) ? jar.getAbsoluteFile() : null;
    }

    private static int waitFor(Process process) {
        while (true) {
            try {
                return process.waitFor();
            } catch (InterruptedException ignored) {
            }
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    private static String join(List<String> lines) {
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            if (text.length() > 0) text.append(System.lineSeparator());
            text.append(line);
        }
        return text.toString();
    }
}
