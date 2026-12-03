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

package net.ccbluex.liquidbounce.cef;

import com.mojang.blaze3d.systems.RenderSystem;
import net.ccbluex.liquidbounce.cef.browser.*;
import net.minecraft.client.Minecraft;
import org.cef.CefApp;
import org.cef.browser.CefRequestContext;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import sun.misc.Signal;

/**
 * An API to create Chromium web browsers in Minecraft. Uses
 * a modified version of java-cef (Java Chromium Embedded Framework).
 */
@NullMarked
public enum CefRuntime {

    INSTANCE;

    public final Logger LOGGER = LoggerFactory.getLogger("LiquidBounce/CEF");
    private @Nullable CefRuntimeSettings settings;
    private @Nullable CefAppWrapper app;
    private @Nullable CefClientWrapper client;
    private @Nullable CefNativesManager resourceManager;
    private @Nullable ChromiumLog chromiumLog;
    private @Nullable Thread shutdownHook;
    private final List<CefOffscreenBrowser> browsers = new ArrayList<>();
    
    public Logger getLogger() {
        return LOGGER;
    }

    public static final Minecraft mc = Minecraft.getInstance();

    /**
     * Get access to various settings for CefRuntime.
     * @return Returns the existing {@link CefRuntimeSettings} or creates a new {@link CefRuntimeSettings} and loads from disk (blocking)
     */
    public CefRuntimeSettings getSettings() {
        if (settings == null) {
            settings = new CefRuntimeSettings();
        }

        return settings;
    }

    public CefNativesManager newResourceManager() throws IOException {
        return resourceManager = CefNativesManager.newResourceManager();
    }

    public boolean initialize() {
        boolean isRunning = isRunning();
        var logFile = getSettings().getLogFile();
        if (logFile != null && chromiumLog == null) {
            // Chromium appends to it
            if (!isRunning) {
                logFile.delete();
            }
            chromiumLog = ChromiumLog.start(logFile);
        }

        if (isRunning) {
            LOGGER.info("Taking up the Chromium Embedded Framework that already runs in this game");
            logJavaCefMismatch();
            CefHelper.attach();
        } else {
            LOGGER.info("Initializing CEF on " + CefPlatform.getPlatform().getNormalizedName() + "...");
            if (!CefHelper.init()) {
                LOGGER.info("Could not initialize Chromium Embedded Framework");
                shutdown();
                return false;
            }
            LOGGER.info("Chromium Embedded Framework initialized");
            takeBackSignals();
        }
        app = new CefAppWrapper(CefHelper.getCefApp());
        client = new CefClientWrapper(CefHelper.getCefClient());

        // Handle shutdown events, macOS is special
        // These are important; the jcef process will linger around if not done
        CefPlatform platform = CefPlatform.getPlatform();
        if (platform.isLinux() || platform.isWindows()) {
            shutdownHook = new Thread(this::shutdown, "CEF-Shutdown");
            Runtime.getRuntime().addShutdownHook(shutdownHook);
        } else if (platform.isMacOS()) {
            CefHelper.getCefApp().macOSTerminationRequestRunnable = () -> {
                shutdown();
                Minecraft.getInstance().stop();
            };
        }
        return true;
    }

    private static void takeBackSignals() {
        for (String name : new String[]{"TERM", "INT"}) {
            try {
                Signal.handle(new Signal(name), signal -> Runtime.getRuntime().exit(128 + signal.getNumber()));
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void logJavaCefMismatch() {
        try {
            var running = getJavaCefCommit();
            var bundled = readCommit(CefRuntime.class.getResource("jcef.commit"));
            if (bundled != null && !bundled.equals(running)) {
                LOGGER.info("java-cef {} runs in this game, this add-on comes with {}", running, bundled);
            }
        } catch (IOException e) {
            LOGGER.warn("Failed to read the java-cef commit", e);
        }
    }

    /**
     * Will assert that CEF has been initialized; throws a {@link RuntimeException} if not.
     * @return the {@link CefAppWrapper} instance
     */
    public CefAppWrapper getApp() {
        assertInitialized();
        assert app != null;
        return app;
    }

    /**
     * Will assert that CEF has been initialized; throws a {@link RuntimeException} if not.
     * @return the {@link CefClientWrapper} instance
     */
    public CefClientWrapper getClient() {
        assertInitialized();
        assert client != null;
        return client;
    }

    public @Nullable CefNativesManager getResourceManager() {
        return resourceManager;
    }

    /**
     * Will assert that CEF has been initialized; throws a {@link RuntimeException} if not.
     * Creates a new Chromium web browser with some starting URL. Can set it to be transparent rendering.
     * @return the {@link CefOffscreenBrowser} web browser instance
     */
    public CefOffscreenBrowser createBrowser(String url, boolean transparent, @Nullable CefOffscreenBrowserSettings browserSettings) {
        return createBrowser(url, transparent, browserSettings, null);
    }

    /**
     * Will assert that CEF has been initialized; throws a {@link RuntimeException} if not.
     * Creates a new Chromium web browser in the given request context.
     * @param requestContext the request context to load the browser in, or null for the global one.
     *                       A context from {@link CefRequestContext#createContext} keeps its cookies
     *                       and storage in memory only, which is how a private session is made.
     * @return the {@link CefOffscreenBrowser} web browser instance
     */
    public CefOffscreenBrowser createBrowser(String url, boolean transparent, @Nullable CefOffscreenBrowserSettings browserSettings,
                                     @Nullable CefRequestContext requestContext) {
        assertInitialized();
        assert client != null;
        if (browserSettings == null) {
            browserSettings = new CefOffscreenBrowserSettings(60, false);
        }
        CefOffscreenBrowser browser = new CefOffscreenBrowser(client, url, transparent, browserSettings, requestContext);
        browser.setCloseAllowed();
        browser.createImmediately();
        browsers.removeIf(CefOffscreenBrowser::isClosed);
        browsers.add(browser);
        return browser;
    }

    /**
     * Will assert that CEF has been initialized; throws a {@link RuntimeException} if not.
     * Creates a new Chromium web browser with some starting URL, width, and height.
     * Can set it to be transparent rendering.
     * @return the {@link CefOffscreenBrowser} web browser instance
     */
    public CefOffscreenBrowser createBrowser(String url, boolean transparent, int width, int height,
                                     @Nullable CefOffscreenBrowserSettings browserSettings) {
        return createBrowser(url, transparent, width, height, browserSettings, null);
    }

    /**
     * Will assert that CEF has been initialized; throws a {@link RuntimeException} if not.
     * Creates a new Chromium web browser with some starting URL, width, and height, in the given
     * request context.
     * @return the {@link CefOffscreenBrowser} web browser instance
     */
    public CefOffscreenBrowser createBrowser(String url, boolean transparent, int width, int height,
                                     @Nullable CefOffscreenBrowserSettings browserSettings,
                                     @Nullable CefRequestContext requestContext) {
        var browser = createBrowser(url, transparent, browserSettings, requestContext);
        browser.resize(width, height);
        return browser;
    }

    /**
     * Check if CEF is initialized.
     * @return true if CEF is initialized correctly, false if not
     */
    public boolean isInitialized() {
        return client != null;
    }

    /**
     * Request a shutdown of CEF. Nothing will happen if not initialized.
     */
    public void shutdown() {
        if (isInitialized()) {
            CefHelper.shutdown();
            client = null;
            app = null;
        }

        if (chromiumLog != null) {
            chromiumLog.stop();
            chromiumLog = null;
        }
    }

    public static boolean isRunning() {
        return CefApp.getState() == CefApp.CefAppState.INITIALIZED;
    }

    public void release() {
        @Nullable CefApp cefApp = CefHelper.getCefApp();
        if (!isInitialized() || cefApp == null) {
            return;
        }
        CefHelper.release();
        client = null;
        app = null;
        pumpUntil(cefApp, () -> browsers.stream().allMatch(CefOffscreenBrowser::isClosed), "close its browsers");
        browsers.clear();

        if (shutdownHook != null) {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
            shutdownHook = null;
        }
        cefApp.macOSTerminationRequestRunnable = () -> { };
        if (chromiumLog != null) {
            chromiumLog.stop();
            chromiumLog = null;
        }
    }

    public void terminate() {
        @Nullable CefApp cefApp = CefHelper.getCefApp();
        shutdown();
        if (cefApp == null || !RenderSystem.isOnRenderThread()) {
            return;
        }
        if (shutdownHook != null) {
            Runtime.getRuntime().removeShutdownHook(shutdownHook);
            shutdownHook = null;
        }

        pumpUntil(cefApp, () -> CefApp.getState() != CefApp.CefAppState.SHUTTING_DOWN, "shut down");

        ProcessHandle.current().descendants()
                .filter(process -> process.info().command()
                        .filter(command -> command.contains("jcef_helper") || command.contains("jcef Helper"))
                        .isPresent())
                .forEach(ProcessHandle::destroy);
    }

    private void pumpUntil(CefApp cefApp, BooleanSupplier isDone, String what) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!isDone.getAsBoolean() && System.nanoTime() < deadline) {
            cefApp.N_DoMessageLoopWork();
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (!isDone.getAsBoolean()) {
            LOGGER.warn("Chromium did not {} in time, it is in state {}", what, CefApp.getState());
        }
    }

    /**
     * Check if CEF has been initialized, throws a {@link RuntimeException} if not.
     */
    private void assertInitialized() {
        if (!isInitialized()) {
            throw new RuntimeException("Chromium Embedded Framework was never initialized.");
        }
    }

    public @Nullable String getJavaCefCommit() throws IOException {
        return readCommit(CefApp.class.getClassLoader().getResource("jcef.commit"));
    }

    private static @Nullable String readCommit(@Nullable URL resource) throws IOException {
        if (resource == null) {
            return null;
        }
        try (var reader = new BufferedReader(new InputStreamReader(resource.openStream()))) {
            return reader.readLine();
        }
    }

}
