package com.microsoft.azure.vmagent;

import com.microsoft.azure.vmagent.image.BuiltInImage;
import com.microsoft.azure.vmagent.util.Constants;
import hudson.Util;
import org.apache.commons.io.IOUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The images the plugin offers as built-in images, and the scripts that install tools on them.
 */
public final class BuiltInImages {

    private static final Logger LOGGER = Logger.getLogger(BuiltInImages.class.getName());

    /**
     * A folder to read the bundled scripts from instead, if it has them.
     */
    private static final String SCRIPT_FOLDER_PROPERTY =
            "com.microsoft.azure.vmagent.AzureVMManagementServiceDelegate.scriptFolder";

    /**
     * The marketplace image, OS type and launch method of each built-in image, keyed by the constants in
     * {@link Constants}, such as {@link Constants#DEFAULT_IMAGE_PUBLISHER}. Looking up a null image gives null.
     */
    public static final Map<String, Map<String, String>> PROPERTIES = nullTolerant(Map.of(
            Constants.WINDOWS_SERVER_2016, windows("2016-Datacenter"),
            Constants.WINDOWS_SERVER_2019, windows("2019-Datacenter"),
            Constants.WINDOWS_SERVER_2022, windows("2022-datacenter-azure-edition-core"),
            Constants.WINDOWS_SERVER_2025, windows("2025-datacenter-azure-edition-core"),
            Constants.UBUNTU_2204_LTS, ubuntu("0001-com-ubuntu-server-jammy", "22_04-lts-gen2"),
            Constants.UBUNTU_2404_LTS, ubuntu("ubuntu-24_04-lts", "server"),
            Constants.UBUNTU_2604_LTS, ubuntu("ubuntu-26_04-lts", "server")));

    /**
     * The scripts that install tools on each built-in image, keyed by tool, such as {@link Constants#INSTALL_GIT}.
     */
    public static final Map<String, Map<String, String>> TOOL_SCRIPTS = toolScripts();

    private BuiltInImages() {
    }

    private static <V> Map<String, V> nullTolerant(Map<String, V> map) {
        return Collections.unmodifiableMap(new HashMap<>(map));
    }

    /**
     * Docker is not offered on Windows: the images that came with it are no longer published, and installing it
     * needs the Containers feature and a restart.
     */
    private static Map<String, String> windows(String sku) {
        return image("MicrosoftWindowsServer", "WindowsServer", sku, Constants.OS_TYPE_WINDOWS);
    }

    /**
     * Docker is installed on Ubuntu by a script, see {@link #TOOL_SCRIPTS}.
     */
    private static Map<String, String> ubuntu(String offer, String sku) {
        return image("canonical", offer, sku, Constants.OS_TYPE_LINUX);
    }

    private static Map<String, String> image(String publisher, String offer, String sku, String osType) {
        return Map.of(
                Constants.DEFAULT_IMAGE_PUBLISHER, publisher,
                Constants.DEFAULT_IMAGE_OFFER, offer,
                Constants.DEFAULT_IMAGE_SKU, sku,
                Constants.DEFAULT_IMAGE_VERSION, "latest",
                Constants.DEFAULT_OS_TYPE, osType,
                Constants.DEFAULT_LAUNCH_METHOD, Constants.LAUNCH_METHOD_SSH);
    }

    private static Map<String, Map<String, String>> toolScripts() {
        Map<String, String> windows = new HashMap<>();
        Map<String, String> ubuntu = new HashMap<>();
        try {
            windows.put(Constants.INSTALL_JAVA, script("windowsInstallJavaScript.ps1"));
            windows.put(Constants.INSTALL_MAVEN, script("windowsInstallMavenScript.ps1"));
            windows.put(Constants.INSTALL_QEMU, script("windowsInstallQemuScript.ps1"));
            windows.put(Constants.INSTALL_GIT, script("windowsInstallGitScript.ps1"));
            windows.put(Constants.INSTALL_JNLP, script("windowsInstallJnlpScript.ps1"));
            ubuntu.put(Constants.INSTALL_JAVA, script("ubuntuInstallJavaScript.sh"));
            ubuntu.put(Constants.INSTALL_MAVEN, script("ubuntuInstallMavenScript.sh"));
            ubuntu.put(Constants.INSTALL_QEMU, script("ubuntuInstallQemuScript.sh"));
            ubuntu.put(Constants.INSTALL_GIT, script("ubuntuInstallGitScript.sh"));
            ubuntu.put(Constants.INSTALL_DOCKER, script("ubuntuInstallDockerScript.sh"));
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Failed to load the scripts that install tools on built-in images", e);
        }
        Map<String, Map<String, String>> scripts = new HashMap<>();
        PROPERTIES.forEach((image, properties) -> scripts.put(image,
                Map.copyOf(Constants.OS_TYPE_WINDOWS.equals(properties.get(Constants.DEFAULT_OS_TYPE))
                        ? windows : ubuntu)));
        return nullTolerant(scripts);
    }

    /**
     * Reads one of the scripts bundled with the plugin.
     */
    static String script(String name) throws IOException {
        String folder = System.getProperty(SCRIPT_FOLDER_PROPERTY);
        if (folder != null) {
            Path script = Path.of(folder, name);
            if (Files.exists(script)) {
                return Files.readString(script, StandardCharsets.UTF_8);
            }
        }
        try (InputStream stream = BuiltInImages.class.getResourceAsStream("/scripts/" + name)) {
            if (stream == null) {
                throw new IOException("No script " + name);
            }
            return IOUtils.toString(stream, StandardCharsets.UTF_8);
        }
    }

    /**
     * @param template the template
     * @param image the template's built-in image
     * @param userScript the template's own init script, run after the tools are installed
     * @return the script that installs the tools the image asks for, then runs the template's own script
     */
    public static String initScript(AzureVMAgentTemplate template, BuiltInImage image, String userScript) {
        String builtInImage = image.getName();
        StringJoiner script = new StringJoiner(Constants.OS_TYPE_WINDOWS.equals(template.getOsType()) ? "\r\n" : "\n");
        try {
            Map<String, String> tools = TOOL_SCRIPTS.get(builtInImage);
            script.add(tools.get(Constants.INSTALL_JAVA));
            if (image.isInstallMaven()) {
                script.add(tools.get(Constants.INSTALL_MAVEN));
            }
            if (image.isInstallQemu()) {
                script.add(tools.get(Constants.INSTALL_QEMU));
            }
            if (image.isInstallGit()) {
                script.add(tools.get(Constants.INSTALL_GIT));
            }
            if (builtInImage.startsWith("Ubuntu") && image.isInstallDocker()) {
                script.add(tools.get(Constants.INSTALL_DOCKER)
                        .replace("${ADMIN}", template.getVMCredentials().getUsername()));
            }
            if (Util.fixEmpty(userScript) != null) {
                script.add(userScript);
            }
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Could not get the scripts that install tools on built-in image " + builtInImage,
                    e);
        }
        return script.toString();
    }
}
