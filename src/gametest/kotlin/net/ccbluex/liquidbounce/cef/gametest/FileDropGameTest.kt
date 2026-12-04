package net.ccbluex.liquidbounce.cef.gametest

import net.ccbluex.liquidbounce.integration.backend.BrowserBackendManager
import net.ccbluex.liquidbounce.integration.backend.browser.Browser
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserState
import net.ccbluex.liquidbounce.integration.backend.browser.BrowserViewport
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext
import org.lwjgl.sdl.SDLEvents
import org.lwjgl.sdl.SDLVideo
import org.lwjgl.sdl.SDL_Event
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.HexFormat
import kotlin.io.path.name
import kotlin.io.path.writeText

private val RECORDING_PAGE = page(
    """
    let drops = 0;
    const seen = new Set();
    for (const type of ['dragenter', 'dragover', 'drop']) {
        addEventListener(type, async event => {
            event.preventDefault();
            seen.add(type);
            if (type === 'drop') {
                const file = event.dataTransfer.files[0];
                const report = [++drops, [...seen], event.dataTransfer.types, file.name];
                const bytes = new Uint8Array(await file.arrayBuffer());
                const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
                history.replaceState(null, '', '#' + [...report, hex].join('|'));
            }
        });
    }
    """
)

private val UNHANDLING_PAGE = page("addEventListener('dragenter', () => history.replaceState(null, '', '#entered'));")

private fun page(script: String) =
    "data:text/html," + URLEncoder.encode("<script>$script</script>", Charsets.UTF_8).replace("+", "%20")

class FileDropGameTest : FabricClientGameTest {

    override fun runTest(context: ClientGameTestContext) {
        val directory = Files.createTempDirectory("liquidbounce-cef-drop")
        val files = listOf("top", "covered", "unhandled file").map { name ->
            directory.resolve("$name.txt").apply { writeText("Dropped on $name: äöü\n") }
        }
        val paths = files.map { MemoryUtil.memUTF8(it.toString()) }
        val browsers = mutableListOf<Browser>()

        fun open(url: String, x: Int, width: Int, priority: Short, acceptsInput: Boolean = true) =
            context.computeOnClient<Browser, RuntimeException> {
                BrowserBackendManager.backend!!
                    .createBrowser(url, BrowserViewport(x, 0, width, 200), priority = priority) { acceptsInput }
                    .also(browsers::add)
            }

        try {
            val top = open(RECORDING_PAGE, x = 0, width = 200, priority = 2)
            val covered = open(RECORDING_PAGE, x = 0, width = 400, priority = 3)
            val deaf = open(RECORDING_PAGE, x = 200, width = 200, priority = 1, acceptsInput = false)
            val hidden = open(RECORDING_PAGE, x = 200, width = 200, priority = 1).apply { visible = false }
            val unhandling = open(UNHANDLING_PAGE, x = 400, width = 200, priority = 2)
            context.waitFor({ browsers.all { it.isInitialized && it.state is BrowserState.Success } }, 20 * 60)
            context.waitTicks(20)

            context.dropFile(paths[0], 100, 100)
            context.waitFor({ top.url == RECORDING_PAGE + report(files[0]) }, 20 * 30)

            context.dropFile(paths[2], 500, 100)
            context.waitFor({ unhandling.url == "$UNHANDLING_PAGE#entered" }, 20 * 30)

            context.dropFile(paths[1], 300, 100)
            context.waitFor({ covered.url == RECORDING_PAGE + report(files[1]) }, 20 * 30)
            context.waitTicks(40)

            context.runOnClient<RuntimeException> {
                check(top.url == RECORDING_PAGE + report(files[0])) { "The upper page got a second drop: ${top.url}" }
                check(covered.url == RECORDING_PAGE + report(files[1])) { "The covered page got ${covered.url}" }
                check(deaf.url == RECORDING_PAGE) { "A page that takes no input got ${deaf.url}" }
                check(hidden.url == RECORDING_PAGE) { "A hidden page got ${hidden.url}" }
                check(unhandling.url == "$UNHANDLING_PAGE#entered" && unhandling.state is BrowserState.Success) {
                    "The page that ignores drops went to ${unhandling.url} (${unhandling.state})"
                }
            }
        } finally {
            context.runOnClient<RuntimeException> { browsers.forEach(Browser::close) }
            paths.forEach(MemoryUtil::memFree)
            directory.toFile().deleteRecursively()
        }
    }

    private fun report(file: Path) =
        "#1|dragenter,dragover,drop|Files|${file.name}|${HexFormat.of().formatHex(Files.readAllBytes(file))}"

    private fun ClientGameTestContext.dropFile(path: ByteBuffer, x: Int, y: Int) = runOnClient<RuntimeException> { mc ->
        val window = mc.window

        fun push(type: Int, data: ByteBuffer? = null) = MemoryStack.stackPush().use { stack ->
            val event = SDL_Event.calloc(stack)
            val drop = event.drop()
                .type(type)
                .windowID(SDLVideo.SDL_GetWindowID(window.handle()))
                .x(x.toFloat() * window.screenWidth / window.width)
                .y(y.toFloat() * window.screenHeight / window.height)
            data?.let(drop::data)
            check(SDLEvents.SDL_PushEvent(event)) { "SDL did not take the drop event $type" }
        }

        push(SDLEvents.SDL_EVENT_DROP_BEGIN)
        push(SDLEvents.SDL_EVENT_DROP_POSITION)
        push(SDLEvents.SDL_EVENT_DROP_FILE, path)
        push(SDLEvents.SDL_EVENT_DROP_COMPLETE)
    }

}
