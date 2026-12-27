package dev.revaas.shutterline.profiles

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** One small text file that is never left half-written, and never overwritten while unreadable. */
class SafeFile(private val file: File) {

    /** True if an unreadable version was set aside, now or on an earlier start. */
    val hasDamagedCopy: Boolean get() = file.absoluteFile.parentFile?.list()?.any { it.startsWith(damagedPrefix) } == true

    private val damagedPrefix = "${file.name}.damaged-"

    /**
     * The parsed contents, or null if there is no file or it can't be parsed. An unparseable file is
     * renamed, so later saves can't replace it. Throws if it can't be read or set aside at all.
     */
    fun <T> read(parse: (String) -> T): T? {
        if (!file.exists()) return null
        val text = file.readText()
        return runCatching { parse(text) }.getOrElse {
            val aside = generateSequence(1) { it + 1 }.map { n -> file.resolveSibling("$damagedPrefix$n") }.first { !it.exists() }
            Files.move(file.toPath(), aside.toPath())
            null
        }
    }

    /** Writes a new copy and swaps it in, so an interruption leaves the previous version intact. */
    fun write(text: String) {
        val next = file.resolveSibling("${file.name}.new")
        FileOutputStream(next).use { out ->
            out.write(text.toByteArray())
            out.fd.sync()
        }
        Files.move(next.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }
}
