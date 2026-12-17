package net.ccbluex.liquidbounce.cef.download

import net.ccbluex.liquidbounce.cef.runtime.CefRuntime
import net.ccbluex.liquidbounce.config.gson.util.readJson
import net.ccbluex.liquidbounce.utils.io.digest
import net.minecraft.util.Util
import java.nio.file.Path
import java.util.*
import java.util.concurrent.CompletableFuture
import kotlin.io.path.*

internal object HashValidator {

    private const val HASH_FILE_NAME = ".hash"

    private inline val logger get() = CefRuntime.INSTANCE.LOGGER

    private fun containsHashFile(f: Path) = f.resolve(HASH_FILE_NAME).isRegularFile()

    fun validateFolder(file: Path): CompletableFuture<*> {
        if (!file.exists()) {
            return CompletableFuture.completedFuture(null)
        }

        if (!file.isDirectory() || !containsHashFile(file)) {
            deleteFolder(file)
        }

        return Util.sequence(
            file.walk(PathWalkOption.INCLUDE_DIRECTORIES).mapNotNull {
                it.resolve(HASH_FILE_NAME).takeIf { p -> p.isRegularFile() && p.isReadable() }
            }.mapTo(ArrayList()) {
                CompletableFuture.runAsync({ validateHashFile(it) }, Util.backgroundExecutor())
            }
        )
    }

    private fun validateHashFile(hashFile: Path) {
        val delete = try {
            val hashes = hashFile.readJson<Map<String, String>>()
            shouldDelete(hashFile, hashes)
        } catch (e: Exception) {
            logger.warn("Invalid hash file ${hashFile.toAbsolutePath()}", e)
            false
        }

        if (delete) {
            val folderToDelete = hashFile.parent

            logger.warn("Verification of ${folderToDelete.toAbsolutePath()} failed. Deleting folder..")
            deleteFolder(folderToDelete)
        }
    }

    @OptIn(ExperimentalPathApi::class)
    private fun deleteFolder(folderToDelete: Path) {
        try {
            folderToDelete.deleteRecursively()
        } catch (e: Exception) {
            logger.warn("Failed to delete ${folderToDelete.toAbsolutePath()}. Retrying on exit...", e)

            Runtime.getRuntime().addShutdownHook(Thread {
                runCatching {
                    folderToDelete.deleteRecursively()
                }.onFailure {
                    logger.error("Failed to delete ${folderToDelete.toAbsolutePath()}.", it)
                }
            })
        }
    }

    private fun shouldDelete(hashFile: Path, hashes: Map<String, String>): Boolean {
        try {
            val folder = hashFile.parent
            val hashAndFile = hashes.mapKeys { (k, _) -> folder.resolve(k) }
            hashAndFile.keys.find {
                !it.isRegularFile() || !it.isReadable()
            }?.let {
                // A file went missing? A file is not a file anymore? Better delete it.
                logger.warn("File ${it.toAbsolutePath()} went missing.")

                return true
            }

            return hashAndFile.entries.any { (file, expected) ->
                val sha256Hex = HexFormat.of().formatHex(file.digest("SHA-256"))
                !sha256Hex.equals(expected, ignoreCase = true)
            }
        } catch (e: Exception) {
            logger.error("Failed to validate ${hashFile.toAbsolutePath()}", e)

            return true
        }
    }

}
