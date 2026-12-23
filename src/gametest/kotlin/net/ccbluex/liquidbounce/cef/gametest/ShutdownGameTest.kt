package net.ccbluex.liquidbounce.cef.gametest

import net.ccbluex.liquidbounce.cef.browser.CefBackedBrowser
import net.ccbluex.liquidbounce.integration.backend.BrowserBackendManager
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserState
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserViewport
import net.ccbluex.liquidbounce.integration.screen.ScreenManager
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext

class ShutdownGameTest : FabricClientGameTest {

    override fun runTest(context: ClientGameTestContext) {
        val page = context.openUnloadingPage()
        context.runOnClient<RuntimeException> {
            val backend = BrowserBackendManager.backend!!
            backend.release()
            check(page.browserApi.isClosed) { "The page is still open after the release" }
            backend.start()
            ScreenManager.restart()
        }

        context.openUnloadingPage()
    }

    private fun ClientGameTestContext.openUnloadingPage(): CefBackedBrowser {
        val page = computeOnClient<CefBackedBrowser, RuntimeException> {
            BrowserBackendManager.backend!!.createBrowser(
                "data:text/html,<script>addEventListener('beforeunload', () => {})</script>",
                BrowserViewport(0, 0, 200, 200)
            ) { false } as CefBackedBrowser
        }
        waitFor({ page.isInitialized && page.state is BrowserState.Success }, 20 * 60)
        return page
    }

}
