package net.ccbluex.liquidbounce.cef.backend

import kotlinx.coroutines.future.asCompletableFuture
import net.ccbluex.liquidbounce.api.core.HttpClient
import net.ccbluex.liquidbounce.api.interceptors.DefaultHeaderInterceptor
import net.ccbluex.liquidbounce.cef.browser.CefBackedBrowser
import net.ccbluex.liquidbounce.cef.browser.CefOffscreenBrowser
import net.ccbluex.liquidbounce.cef.download.CefNativesProgressForwarder
import net.ccbluex.liquidbounce.cef.download.HashValidator
import net.ccbluex.liquidbounce.cef.error.CefQuickFixes
import net.ccbluex.liquidbounce.cef.error.JcefIsntCompatible
import net.ccbluex.liquidbounce.cef.runtime.CefRuntime
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.integration.backend.BrowserBackend
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserSettings
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserState
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserViewport
import net.ccbluex.liquidbounce.integration.backend.input.InputAcceptor
import net.ccbluex.liquidbounce.integration.task.TaskManager
import net.ccbluex.liquidbounce.utils.client.env
import net.ccbluex.liquidbounce.utils.client.error.ErrorHandler
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.sortedInsert
import net.ccbluex.liquidbounce.utils.text.formatAsCapacity
import net.minecraft.util.Util
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.handler.*
import org.cef.network.CefRequest
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/**
 * The time threshold for cleaning up old cache directories.
 */
private const val CACHE_CLEANUP_THRESHOLD = 1000 * 60 * 60 * 24 * 7 // 7 days

/**
 * Uses a modified fork of the JCEF library browser backend made for Minecraft.
 * This browser backend is based on Chromium and is the most advanced browser backend.
 * JCEF is available through [CefRuntime], which makes it work inside Minecraft.
 *
 * @see <a href="https://github.com/CCBlueX/java-cef/">JCEF</a>
 *
 * @author Izuna <izuna.seikatsu@ccbluex.net>
 */
@Suppress("TooManyFunctions")
internal class CefBrowserBackend : BrowserBackend, EventListener {

    private val cefFolder = ConfigSystem.rootFolder.resolve("mcef")
    // The game tests keep it outside the game directory, which they wipe before every run
    private val librariesFolder = env("LB_BROWSER_LIBRARIES", "net.ccbluex.liquidbounce.browser.libraries")
        ?.let(::File) ?: cefFolder.resolve("libraries")
    private val cacheFolder = cefFolder.resolve("cache")
    private val processStart = ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli()

    private inline val logger get() = CefRuntime.INSTANCE.LOGGER

    override val isInitialized: Boolean
        get() = CefRuntime.INSTANCE.isInitialized
    override val browsers = mutableListOf<CefBackedBrowser>()

    @Suppress("ThrowingExceptionsWithoutMessageOrCause")
    override fun makeDependenciesAvailable(taskManager: TaskManager): CompletionStage<*> =
        // Clean up old cache directories
        CompletableFuture.runAsync(::cleanup, Util.ioPool())
            .thenComposeAsync({
                if (CefRuntime.INSTANCE.isInitialized) {
                    return@thenComposeAsync CompletableFuture.completedFuture(null)
                }

                CefRuntime.INSTANCE.settings.apply {
                    userAgent = HttpClient.DEFAULT_AGENT
                    // The natives download reads the status of its range probes itself,
                    // the API client would throw on them
                    okHttpClient = HttpClient.client.newBuilder()
                        .apply { interceptors().removeIf { it !is DefaultHeaderInterceptor } }
                        .build()
                    cacheDirectory = cacheFolder.resolve(processStart.toString(16)).apply {
                        deleteOnExit()
                    }
                    appendCefSwitches("--user-data-dir=${cacheDirectory.absolutePath}")
                    librariesDirectory = librariesFolder
                    logFile = cefFolder.resolve("chromium.log")

                    // CEF Switches
                    appendCefSwitches("--no-proxy-server")
                }

                if (CefRuntime.isRunning()) {
                    return@thenComposeAsync CompletableFuture.completedFuture(null)
                }

                val resourceManager = CefRuntime.INSTANCE.newResourceManager()

                // Check if system is compatible with JCEF
                if (!resourceManager.isSystemCompatible) {
                    throw JcefIsntCompatible()
                }

                taskManager.launch("CEF") { task ->
                    HashValidator.validateFolder(resourceManager.commitDirectory.toPath())
                    if (!resourceManager.requiresDownload()) {
                        return@launch
                    }

                    resourceManager.registerProgressListener(CefNativesProgressForwarder(task))

                    runCatching {
                        resourceManager.downloadJcef()
                    }.onFailure {
                        ErrorHandler.fatal(
                            error = it,
                            quickFix = CefQuickFixes.DOWNLOAD_JCEF_FAILED,
                            additionalMessage = "Downloading jcef"
                        )
                    }
                }.job!!.asCompletableFuture()
            }, mc)

    /**
     * Cleans up old cache directories.
     *
     * TODO: Check if we have an active PID using the cache directory, if so, check if the LiquidBounce
     *   process attached to the JCEF PID is still running or not. If not, we could kill the JCEF process
     *   and clean up the cache directory.
     */
    fun cleanup() {
        if (cacheFolder.exists()) {
            runCatching {
                cacheFolder.listFiles { file ->
                    file.isDirectory && System.currentTimeMillis() - file.lastModified() > CACHE_CLEANUP_THRESHOLD
                }?.sumOf { file ->
                    try {
                        val fileSize = file.walkTopDown().sumOf { uFile -> uFile.length() }
                        file.deleteRecursively()
                        fileSize
                    } catch (e: Exception) {
                        logger.error("Failed to clean up old cache directory", e)
                        0
                    }
                } ?: 0
            }.onFailure {
                // Not a big deal, not fatal.
                logger.error("Failed to clean up old JCEF cache directories", it)
            }.onSuccess { size ->
                if (size > 0) {
                    logger.info("Cleaned up ${size.formatAsCapacity()} JCEF cache directories")
                }
            }
        }
    }

    override fun start() {
        if (!CefRuntime.INSTANCE.isInitialized) {
            CefRuntime.INSTANCE.initialize()

            CefRuntime.INSTANCE.client.handle.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
                override fun onAfterCreated(cefBrowser: CefBrowser) {
                    markInitialized(cefBrowser)
                    super.onAfterCreated(cefBrowser)
                }
            })

            CefRuntime.INSTANCE.client.handle.addRequestHandler(object : CefRequestHandlerAdapter() {
                override fun onRenderProcessTerminated(
                    cefBrowser: CefBrowser,
                    status: CefRequestHandler.TerminationStatus,
                    errorCode: Int,
                    errorString: String?
                ) {
                    logger.error(
                        "The render process of ${getBrowserByApi(cefBrowser) ?: cefBrowser} ended: " +
                            "$status (code $errorCode, $errorString)"
                    )
                }

                override fun onOpenURLFromTab(
                    cefBrowser: CefBrowser,
                    frame: CefFrame?,
                    targetUrl: String,
                    userGesture: Boolean
                ) = cefBrowser is CefOffscreenBrowser && cefBrowser.isOpeningDroppedFile(targetUrl)
            })

            CefRuntime.INSTANCE.client.addLoadHandler(object : CefLoadHandlerAdapter() {

                override fun onLoadStart(
                    cefBrowser: CefBrowser, frame: CefFrame?,
                    transitionType: CefRequest.TransitionType?
                ) {
                    updateStateForBrowser(cefBrowser, BrowserState.Loading)
                    super.onLoadStart(cefBrowser, frame, transitionType)
                }

                override fun onLoadEnd(cefBrowser: CefBrowser, frame: CefFrame?, httpStatusCode: Int) {
                    updateStateForBrowser(cefBrowser, BrowserState.Success(httpStatusCode))
                    super.onLoadEnd(cefBrowser, frame, httpStatusCode)
                }

                override fun onLoadError(
                    cefBrowser: CefBrowser, frame: CefFrame?,
                    errorCode: CefLoadHandler.ErrorCode?, errorText: String?, failedUrl: String?
                ) {
                    updateStateForBrowser(
                        cefBrowser,
                        BrowserState.Failure(
                            errorCode?.code ?: -1,
                            errorText ?: "Unknown Error",
                            failedUrl ?: "Unknown URL"
                        )
                    )
                    super.onLoadError(cefBrowser, frame, errorCode, errorText, failedUrl)
                }

            })
        }

        AcceleratedPaint.detect()
    }

    override fun stop() {
        CefRuntime.INSTANCE.terminate()
        CefRuntime.INSTANCE.settings.cacheDirectory?.deleteRecursively()
    }

    override fun release() {
        browsers.toList().forEach(CefBackedBrowser::close)
        CefRuntime.INSTANCE.release()
    }

    override fun update() {
        if (CefRuntime.INSTANCE.isInitialized) {
            try {
                CefRuntime.INSTANCE.app.N_DoMessageLoopWork()
            } catch (e: Exception) {
                logger.error("Failed to draw browser globally", e)
            }
        }
    }

    override val supportsIncognito = true

    override fun createBrowser(
        url: String,
        position: BrowserViewport,
        settings: BrowserSettings,
        priority: Short,
        incognito: Boolean,
        inputAcceptor: InputAcceptor?
    ) = CefBackedBrowser(this, url, position, settings, priority, incognito, inputAcceptor)
        .apply(::addBrowser)

    private fun addBrowser(browser: CefBackedBrowser) {
        browsers.sortedInsert(browser, CefBackedBrowser::priority)
    }

    internal fun removeBrowser(browser: CefBackedBrowser) {
        browsers.remove(browser)
    }

    fun getBrowserByApi(apiInstance: CefBrowser) = browsers.find { it.browserApi == apiInstance }

    private fun markInitialized(apiInstance: CefBrowser) {
        val browser = getBrowserByApi(apiInstance)
        if (browser != null) {
            if (!browser.isInitialized) {
                browser.isInitialized = true
            }
        } else {
            logger.warn("[CefBrowser-${apiInstance.hashCode()}] Browser Instance not present in BrowserManager")
        }
    }

    private fun updateStateForBrowser(apiInstance: CefBrowser, state: BrowserState) {
        val browser = getBrowserByApi(apiInstance)
        if (browser != null) {
            browser.state = state
        } else {
            logger.warn("[CefBrowser-${apiInstance.hashCode()}] Browser Instance not present in BrowserManager")
        }
    }

}
