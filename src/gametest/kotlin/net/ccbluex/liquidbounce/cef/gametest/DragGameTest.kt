package net.ccbluex.liquidbounce.cef.gametest

import com.mojang.blaze3d.platform.InputConstants
import net.ccbluex.liquidbounce.integration.backend.BrowserBackendManager
import net.ccbluex.liquidbounce.integration.backend.browser.Browser
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserState
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserViewport
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import java.net.URLEncoder

private val PAGE = "data:text/html," + URLEncoder.encode(
    """
    <div id="source" draggable="true" style="position: fixed; left: 50px; top: 50px; width: 150px; height: 150px"></div>
    <div id="target" style="position: fixed; left: 450px; top: 250px; width: 300px; height: 200px"></div>
    <script>
    source.addEventListener('dragstart', event => event.dataTransfer.setData('text/plain', 'moved'));
    for (const type of ['dragenter', 'dragover']) target.addEventListener(type, event => event.preventDefault());
    target.addEventListener('drop', event => {
        event.preventDefault();
        history.replaceState(null, '', '#' + event.dataTransfer.getData('text/plain'));
    });
    </script>
    """.trimIndent(),
    Charsets.UTF_8
).replace("+", "%20")

class DragGameTest : FabricClientGameTest {

    override fun runTest(context: ClientGameTestContext) {
        val browser = context.computeOnClient<Browser, RuntimeException> {
            BrowserBackendManager.backend!!.createBrowser(PAGE, BrowserViewport(0, 0, 800, 600), priority = 1) { true }
        }
        try {
            context.waitFor({ browser.isInitialized && browser.state is BrowserState.Success }, 20 * 60)
            context.waitTicks(20)
            context.input.setCursorPos(124.0, 124.0)
            context.input.setCursorPos(125.0, 125.0)
            context.waitTicks(5)
            context.input.holdMouse(InputConstants.MOUSE_BUTTON_LEFT)
            context.waitTicks(5)
            for (step in 1..20) {
                context.input.setCursorPos(125.0 + step * 24, 125.0 + step * 12)
                context.waitTick()
            }
            context.waitTicks(10)
            context.input.releaseMouse(InputConstants.MOUSE_BUTTON_LEFT)
            context.waitFor({ browser.url == "$PAGE#moved" }, 20 * 10)
        } finally {
            context.runOnClient<RuntimeException> { browser.close() }
        }
    }

}
