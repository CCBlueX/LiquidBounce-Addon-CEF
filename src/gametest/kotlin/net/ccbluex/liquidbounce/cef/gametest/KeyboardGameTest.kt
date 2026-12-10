package net.ccbluex.liquidbounce.cef.gametest

import net.ccbluex.liquidbounce.cef.backend.CefBrowserBackend
import net.ccbluex.liquidbounce.integration.backend.BrowserBackendManager
import net.ccbluex.liquidbounce.integration.backend.browser.Browser
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserState
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserViewport
import net.ccbluex.liquidbounce.integration.backend.input.InputHandler
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import org.lwjgl.sdl.SDLKeycode
import org.lwjgl.sdl.SDLScancode
import java.net.URLEncoder

private val RECORDING_PAGE = page(
    """
    const seen = [];
    addEventListener('keydown', event => {
        seen.push([event.key, event.code, event.keyCode].join(','));
        history.replaceState(null, '', '#' + seen.join('|'));
    });
    """
)

private fun page(script: String) =
    "data:text/html," + URLEncoder.encode("<script>$script</script>", Charsets.UTF_8).replace("+", "%20")

/**
 * Checks that the keys of the keypad reach the page as the keypad keys, not as the
 * navigation keys they share their scan codes with.
 */
class KeyboardGameTest : FabricClientGameTest {

    override fun runTest(context: ClientGameTestContext) {
        val browser = context.computeOnClient<Browser, RuntimeException> {
            check(BrowserBackendManager.backend is CefBrowserBackend) {
                "The client uses ${BrowserBackendManager.backend} instead of Chromium"
            }
            BrowserBackendManager.backend!!
                .createBrowser(RECORDING_PAGE, BrowserViewport(0, 0, 200, 200), priority = 2) { true }
        }
        val input = browser as InputHandler

        try {
            context.waitFor({ browser.isInitialized && browser.state is BrowserState.Success }, 20 * 60)
            context.waitTicks(20)

            val keys = listOf(
                // Num Lock on: SDL reports the key code of the keypad key.
                SDLKeycode.SDLK_KP_8 to SDLScancode.SDL_SCANCODE_KP_8,
                SDLKeycode.SDLK_KP_4 to SDLScancode.SDL_SCANCODE_KP_4,
                SDLKeycode.SDLK_KP_6 to SDLScancode.SDL_SCANCODE_KP_6,
                SDLKeycode.SDLK_KP_2 to SDLScancode.SDL_SCANCODE_KP_2,
                SDLKeycode.SDLK_KP_0 to SDLScancode.SDL_SCANCODE_KP_0,
                // Num Lock off: the same scan code, but SDL reports the navigation key.
                SDLKeycode.SDLK_UP to SDLScancode.SDL_SCANCODE_KP_8,
                // The navigation key itself.
                SDLKeycode.SDLK_UP to SDLScancode.SDL_SCANCODE_UP,
            )
            keys.forEach { (keyCode, scanCode) ->
                context.runOnClient<RuntimeException> {
                    input.keyPressed(keyCode, scanCode, 0)
                    input.keyReleased(keyCode, scanCode, 0)
                }
            }

            context.waitFor({ events(browser).size == keys.size }, 20 * 30)
            context.runOnClient<RuntimeException> {
                val seen = events(browser)

                listOf(
                    listOf("8", "Numpad8", "104"),
                    listOf("4", "Numpad4", "100"),
                    listOf("6", "Numpad6", "102"),
                    listOf("2", "Numpad2", "98"),
                    listOf("0", "Numpad0", "96"),
                ).forEachIndexed { index, expected ->
                    check(seen[index] == expected) { "keypad key $index reached the page as ${seen[index]}" }
                }

                // java-cef does not set the extended bit of the navigation keys, so only
                // the key and its code are asserted here.
                for (index in listOf(keys.size - 2, keys.size - 1)) {
                    check(seen[index][0] == "ArrowUp" && seen[index][2] == "38") {
                        "the navigation key $index reached the page as ${seen[index]}"
                    }
                }
            }
        } finally {
            context.runOnClient<RuntimeException> { browser.close() }
        }
    }

    private fun events(browser: Browser) =
        browser.url.substringAfter('#', "").split('|').filter(String::isNotEmpty).map { it.split(',') }

}
