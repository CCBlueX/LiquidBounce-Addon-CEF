/*
 * MCEF (Minecraft Chromium Embedded Framework)
 * Copyright (C) 2025 CCBlueX
 * Copyright (C) 2023 CinemaMod Group
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301
 * USA
 */

package net.ccbluex.liquidbounce.cef.runtime;

import org.cef.CefApp;
import org.cef.CefClient;
import org.cef.CefSettings;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.Set;

/**
 * This class mostly just interacts with org.cef.* for internal use in {@link CefRuntime}
 */
public final class CefHelper {

    private CefHelper() {
    }

    private static boolean initialized;
    private static CefApp cefAppInstance;
    private static CefClient cefClientInstance;

    private static void setUnixExecutable(File file) {
        Set<PosixFilePermission> perms = EnumSet.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE
        );

        try {
            Files.setPosixFilePermissions(file.toPath(), perms);
        } catch (IOException e) {
            CefRuntime.INSTANCE.getLogger().error("Failed to set file permissions for " + file.getPath(), e);
        }
    }

    public static boolean init() {
        var platform = CefPlatform.getPlatform();
        var natives = platform.requiredLibraries();
        var settings = CefRuntime.INSTANCE.getSettings();
        var platformDirectory = CefRuntime.INSTANCE.getResourceManager().getPlatformDirectory();

        // Ensure binaries are executable
        if (platform.isLinux()) {
            var jcefHelperFile = new File(platformDirectory, "jcef_helper");
            setUnixExecutable(jcefHelperFile);
        } else if (platform.isMacOS()) {
            var jcefHelperFile = new File(platformDirectory, "jcef_app.app/Contents/Frameworks/jcef Helper.app/Contents/MacOS/jcef Helper");
            var jcefHelperGPUFile = new File(platformDirectory, "jcef_app.app/Contents/Frameworks/jcef Helper (GPU).app/Contents/MacOS/jcef Helper (GPU)");
            var jcefHelperPluginFile = new File(platformDirectory, "jcef_app.app/Contents/Frameworks/jcef Helper (Plugin).app/Contents/MacOS/jcef Helper (Plugin)");
            var jcefHelperRendererFile = new File(platformDirectory, "jcef_app.app/Contents/Frameworks/jcef Helper (Renderer).app/Contents/MacOS/jcef Helper (Renderer)");
            setUnixExecutable(jcefHelperFile);
            setUnixExecutable(jcefHelperGPUFile);
            setUnixExecutable(jcefHelperPluginFile);
            setUnixExecutable(jcefHelperRendererFile);
        }

        if (platform.isLinux()) {
            var switches = settings.getCefSwitches();
            if (switches.stream().noneMatch(s -> s.startsWith("--password-store"))) {
                switches.add("--password-store=basic");
            }

            if (switches.stream().noneMatch(s -> s.startsWith("--use-angle"))) {
                switches.add("--use-angle=gl");
            }

            if (switches.stream().noneMatch(s -> s.startsWith("--ozone-platform"))) {
                var ozonePlatform = "x11";
                // wayland ozone platform has issues with clipboard copy and paste ON WAYLAND(???)
                // var ozonePlatform = System.getenv("WAYLAND_DISPLAY") != null ? "wayland" : "x11";
                switches.add("--ozone-platform=" + ozonePlatform);
            }

            // Chrome's memory log reads glibc's int-sized mallinfo(), which goes negative once the game's native heap
            // passes 2 GiB, and Chromium then kills the process (chromiumembedded/cef#3963). Push its timer a year out.
            if (switches.stream().noneMatch(s -> s.startsWith("--test-memory-log-delay-in-minutes"))) {
                switches.add("--test-memory-log-delay-in-minutes=525600");
            }
        }

        var cefSwitches = settings.getCefSwitches().toArray(new String[0]);

        for (var nativeLibrary : natives) {
            var nativeFile = new File(platformDirectory, nativeLibrary);

            if (!nativeFile.exists()) {
                CefRuntime.INSTANCE.getLogger().error("Missing native library: " + nativeFile.getPath());
                throw new RuntimeException("Missing native library: " + nativeFile.getPath());
            }
        }

        System.setProperty("jcef.path", platformDirectory.getAbsolutePath());
        var logger = CefRuntime.INSTANCE.getLogger();
        logger.info("CEF switches: {}", String.join(" ", cefSwitches));
        if (platform.isLinux()) {
            // Chromium runs on X11 (see --ozone-platform), which a Wayland session only offers through XWayland
            logger.info("Display: DISPLAY={}, WAYLAND_DISPLAY={}, XDG_SESSION_TYPE={}",
                    System.getenv("DISPLAY"), System.getenv("WAYLAND_DISPLAY"), System.getenv("XDG_SESSION_TYPE"));
        }
        if (!CefApp.startup(cefSwitches)) {
            return false;
        }

        var cefSettings = new CefSettings();
        // The host process command line carries game launcher switches such as --version, which Chromium exits on
        cefSettings.command_line_args_disabled = true;
        cefSettings.windowless_rendering_enabled = true;
        cefSettings.background_color = cefSettings.new ColorType(0, 255, 255, 255);
        cefSettings.cache_path = settings.getCacheDirectory() != null ? settings.getCacheDirectory().getAbsolutePath() : null;
        var logFile = settings.getLogFile();
        if (logFile != null) {
            cefSettings.log_file = logFile.getAbsolutePath();
            cefSettings.log_severity = CefSettings.LogSeverity.LOGSEVERITY_WARNING;
        }
        // Set the user agent if there's one defined in CefRuntimeSettings
        if (settings.getUserAgent() != null) {
            cefSettings.user_agent = settings.getUserAgent();
        } else {
            // If there is no custom defined user agent, set a user agent product.
            // Work around for Google sign-in "This browser or app may not be secure."
            cefSettings.user_agent_product = "MCEF/2";
        }

        cefAppInstance = CefApp.getInstance(cefSwitches, cefSettings);
        cefClientInstance = cefAppInstance.createClient();

        return initialized = true;
    }

    public static void attach() {
        cefAppInstance = CefApp.getInstance();
        cefClientInstance = cefAppInstance.createClient();
        initialized = true;
    }

    public static void release() {
        if (isInitialized()) {
            initialized = false;
            cefClientInstance.dispose();
        }
    }

    public static void shutdown() {
        if (isInitialized()) {
            initialized = false;

            try {
                cefClientInstance.dispose();
            } catch (Exception e) {
                CefRuntime.INSTANCE.getLogger().error("Failed to dispose CefClient", e);
            }

            try {
                cefAppInstance.dispose();
            } catch (Exception e) {
                CefRuntime.INSTANCE.getLogger().error("Failed to dispose CefApp", e);
            }
        }
    }

    public static boolean isInitialized() {
        return initialized;
    }

    public static CefApp getCefApp() {
        return cefAppInstance;
    }

    public static CefClient getCefClient() {
        return cefClientInstance;
    }
}
