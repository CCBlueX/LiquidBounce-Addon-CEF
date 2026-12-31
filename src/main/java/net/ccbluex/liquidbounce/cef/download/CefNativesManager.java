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

package net.ccbluex.liquidbounce.cef.download;

import net.ccbluex.liquidbounce.cef.runtime.CefPlatform;
import net.ccbluex.liquidbounce.cef.runtime.CefRuntime;
import net.ccbluex.liquidbounce.cef.runtime.CefRuntimeSettings;
import net.ccbluex.liquidbounce.utils.io.PathExtKt;
import org.apache.commons.io.FileUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static net.ccbluex.liquidbounce.cef.download.FileUtils.downloadFile;
import static net.ccbluex.liquidbounce.cef.download.FileUtils.extractTarGz;

/**
 * A downloader and extraction tool for java-cef builds.
 * <p>
 * Downloads for <a href="https://github.com/CCBlueX/java-cef">CCBlueX java-cef</a> are provided by CCBlueX unless changed
 * in the CefRuntimeSettings properties file; see {@link CefRuntimeSettings}.
 * Questions or concerns regarding the file hosting: https://ccbluex.net/contact
 */
public class CefNativesManager {

    private static final String JAVA_CEF_DOWNLOAD_URL =
            "${host}/mcef-cef/${java-cef-commit}/${platform}";
    private static final String JAVA_CEF_CHECKSUM_DOWNLOAD_URL =
            "${host}/mcef-cef/${java-cef-commit}/${platform}/checksum";

    private final String[] hosts;
    private final String javaCefCommitHash;
    private final CefPlatform platform;
    public int hostCounter = 0;

    private final File commitDirectory;
    private final File platformDirectory;

    private final List<CefNativesProgressListener> progressListeners = new ArrayList<>();
    private final CefNativesProgressListener progressListener = new CefNativesProgressListener() {
        @Override
        public void onProgressUpdate(String task, float progress) {
            for (CefNativesProgressListener listener : progressListeners) {
                listener.onProgressUpdate(task, progress);
            }
        }

        @Override
        public void onFileStart(String task) {
            for (CefNativesProgressListener listener : progressListeners) {
                listener.onFileStart(task);
            }
        }

        @Override
        public void onFileProgress(String task, long bytesRead, long contentLength, boolean done) {
            for (CefNativesProgressListener listener : progressListeners) {
                listener.onFileProgress(task, bytesRead, contentLength, done);
            }
        }

        @Override
        public void onFileEnd(String task) {
            for (CefNativesProgressListener listener : progressListeners) {
                listener.onFileEnd(task);
            }
        }

        @Override
        public void onComplete() {
            for (CefNativesProgressListener listener : progressListeners) {
                listener.onComplete();
            }
        }
    };

    protected CefNativesManager(String[] hosts, String javaCefCommitHash, CefPlatform platform, File directory) {
        this.hosts = hosts;
        this.javaCefCommitHash = javaCefCommitHash;
        this.platform = platform;
        this.commitDirectory = new File(directory, javaCefCommitHash);
        this.platformDirectory = new File(commitDirectory, platform.getNormalizedName());
    }

    public File getPlatformDirectory() {
        return platformDirectory;
    }

    public File getCommitDirectory() {
        return commitDirectory;
    }

    public static CefNativesManager newResourceManager() throws IOException {
        var javaCefCommit = CefRuntime.INSTANCE.getJavaCefCommit();
        CefRuntime.INSTANCE.getLogger().info("JCEF Commit: {}", javaCefCommit);
        var settings = CefRuntime.INSTANCE.getSettings();

        var providedPath = System.getenv("PROVIDED_JCEF_PATH");

        if (providedPath != null && !providedPath.trim().isEmpty()) {
            return new CefProvidedNativesManager(new File(providedPath), settings.getHosts().toArray(new String[0]), javaCefCommit,
                    CefPlatform.getPlatform(), settings.getLibrariesDirectory());
        }

        return new CefNativesManager(settings.getHosts().toArray(new String[0]), javaCefCommit,
                CefPlatform.getPlatform(), settings.getLibrariesDirectory());
    }

    public boolean isSystemCompatible() {
        return platform.isSystemCompatible();
    }

    public boolean requiresDownload() throws IOException {
        if (!commitDirectory.exists() && !commitDirectory.mkdirs()) {
            throw new IOException("Failed to create directory");
        }

        var checksumFile = new File(commitDirectory, platform.getNormalizedName() + ".tar.gz.sha256");

        // If checksum file doesn't exist, we need to download JCEF
        if (!checksumFile.exists()) {
            return true;
        }

        // We always download the checksum for the java-cef build
        // We will compare this with <platform>.tar.gz.sha256
        // If the contents of the files differ (or it doesn't exist locally), we know we need to redownload JCEF
        boolean checksumMatches;
        try {
            checksumMatches = compareChecksum(checksumFile.toPath());
        } catch (IOException e) {
            CefRuntime.INSTANCE.getLogger().error("Failed to compare checksum", e);

            // Assume checksum matches if we can't compare
            checksumMatches = true;
        }
        var platformDirectoryExists = platformDirectory.exists();

        CefRuntime.INSTANCE.getLogger().info("Checksum matches: {}", checksumMatches);
        CefRuntime.INSTANCE.getLogger().info("Platform directory exists: {}", platformDirectoryExists);

        return !checksumMatches || !platformDirectoryExists;
    }

    public void downloadJcef() throws IOException {
        hostCounter = 0;

        var settings = CefRuntime.INSTANCE.getSettings();
        var tarGzArchive = new File(commitDirectory, platform.getNormalizedName() + ".tar.gz");
        var checksumFile = new File(commitDirectory, platform.getNormalizedName() + ".tar.gz.sha256");

        while (true) {
            if (checksumFile.exists()) {
                try {
                    FileUtils.forceDelete(checksumFile);
                } catch (Exception e) {
                    CefRuntime.INSTANCE.getLogger().warn("Failed to delete existing checksum file", e);
                }
            }

            // Download checksum file
            CefRuntime.INSTANCE.getLogger().info("Downloading checksum file... [{}/{}]", hostCounter + 1, hosts.length);

            try {
                downloadFile(progressListener, "Downloading Checksum", getJavaCefChecksumDownloadUrl(), checksumFile.toPath(),
                        MultiPartDownloadConfig.DISABLED, settings.getOkHttpClient());
            } catch (Exception e) {
                CefRuntime.INSTANCE.getLogger().error("Failed to download checksum file from host {}", hosts[hostCounter], e);
                hostCounter++;
                if (hostCounter >= hosts.length) {
                    throw new IOException("Failed to download checksum from all available hosts", e);
                }
            }

            // If we reach this point,
            // we have successfully downloaded the checksum file
            if (checksumFile.exists()) {
                break;
            }
        }

        while (true) {
            if (tarGzArchive.exists()) {
                try {
                    FileUtils.forceDelete(tarGzArchive);
                } catch (Exception e) {
                    CefRuntime.INSTANCE.getLogger().warn("Failed to delete existing .tar.gz file", e);
                }
            }

            try {
                // Download JCEF from file hosting
                CefRuntime.INSTANCE.getLogger().info("Downloading JCEF... [{}/{}]", hostCounter + 1, hosts.length);
                downloadFile(progressListener, "Downloading JCEF", getJavaCefDownloadUrl(), tarGzArchive.toPath(),
                        settings.getMultiPartDownloadConfig(), settings.getOkHttpClient());

                // Compare checksum of archive file with remote checksum file
                progressListener.onProgressUpdate("Comparing Checksum", 0.0f);
                if (!compareChecksum(checksumFile.toPath(), tarGzArchive.toPath())) {
                    throw new IOException("Checksum mismatch");
                }
                progressListener.onProgressUpdate("Comparing Checksum", 1.0f);
            } catch (Exception e) {
                CefRuntime.INSTANCE.getLogger().error("Failed to download JCEF from host {}", hosts[hostCounter], e);
                hostCounter++;
                if (hostCounter >= hosts.length) {
                    throw new IOException("Failed to download JCEF from all available hosts", e);
                }
            }

            // If we reach this point,
            // we have successfully downloaded the JCEF build
            if (tarGzArchive.exists()) {
                break;
            }
        }

        // Delete existing platform directory
        if (platformDirectory.exists()) {
            CefRuntime.INSTANCE.getLogger().info("Deleting existing platform directory...");
            FileUtils.deleteQuietly(platformDirectory);
        }

        // Extract JCEF from tar.gz
        try {
            CefRuntime.INSTANCE.getLogger().info("Extracting JCEF...");
            extractTarGz(progressListener, "Extracting JCEF...", tarGzArchive, commitDirectory);
        } catch (IOException e) {
            throw new IOException("Failed to extract JCEF", e);
        }

        if (tarGzArchive.exists() && !FileUtils.deleteQuietly(tarGzArchive)) {
            try {
                FileUtils.forceDeleteOnExit(tarGzArchive);
            } catch (Exception ignored) {
            }
        }

        progressListener.onComplete();
    }

    public String[] getHosts() {
        return hosts;
    }

    public String getJavaCefDownloadUrl() {
        return formatURL(JAVA_CEF_DOWNLOAD_URL);
    }

    public String getJavaCefChecksumDownloadUrl() {
        return formatURL(JAVA_CEF_CHECKSUM_DOWNLOAD_URL);
    }

    private String formatURL(String url) {
        return url
                .replace("${host}", hosts[hostCounter])
                .replace("${java-cef-commit}", javaCefCommitHash)
                .replace("${platform}", platform.getNormalizedName());
    }

    /**
     * @return true if the jcef build checksum file matches the remote checksum file (for the {@link CefNativesManager#javaCefCommitHash}),
     * false if the jcef build checksum file did not exist or did not match; this means we should redownload JCEF
     * @throws IOException
     */
    private boolean compareChecksum(Path checksumFile) throws IOException {
        // Create temporary checksum file with the same name as the real checksum file and .temp appended
        var tempChecksumFile = checksumFile.resolveSibling(checksumFile.getFileName() + ".temp");
        var settings = CefRuntime.INSTANCE.getSettings();
        downloadFile(progressListener, "Downloading Checksum", getJavaCefChecksumDownloadUrl(), tempChecksumFile,
                MultiPartDownloadConfig.DISABLED, settings.getOkHttpClient());

        if (Files.exists(checksumFile)) {
            if (Files.readString(checksumFile, StandardCharsets.US_ASCII).trim()
                    .equals(Files.readString(tempChecksumFile, StandardCharsets.US_ASCII).trim())) {
                Files.deleteIfExists(tempChecksumFile);
                return true;
            }

            // Delete existing checksum file if it doesn't match the new checksum
            Files.deleteIfExists(checksumFile);
        }

        PathExtKt.atomicMoveTo(tempChecksumFile, checksumFile);
        return false;
    }

    private boolean compareChecksum(Path checksumFile, Path archiveFile) {
        progressListener.onProgressUpdate("Comparing Checksum", 0.0f);

        if (!Files.exists(checksumFile)) {
            throw new RuntimeException("Checksum file does not exist");
        }

        try {
            var checksum = Files.readString(checksumFile, StandardCharsets.US_ASCII).trim();
            var actualChecksum = HexFormat.of().formatHex(PathExtKt.digest(archiveFile, "SHA-256"));

            progressListener.onProgressUpdate("Comparing Checksum", 1.0f);
            return checksum.equals(actualChecksum);
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new RuntimeException("Error comparing checksum", e);
        }
    }

    public void registerProgressListener(CefNativesProgressListener listener) {
        if (listener != null && !progressListeners.contains(listener)) {
            progressListeners.add(listener);
        }
    }

}
