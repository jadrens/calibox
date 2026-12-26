package dev.calibox.android

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Same-directory replacement: concurrent writers never share a staging file.  */
object AtomicFiles {
    @Throws(IOException::class)
    fun write(file: File, text: String) {
        val staged = stage(file)
        try {
            FileOutputStream(staged).use { output ->
                output.write(text.toByteArray(StandardCharsets.UTF_8))
                output.getFD().sync()
            }
            replace(staged, file)
        } finally {
            staged.delete()
        }
    }

    @Throws(IOException::class)
    fun stage(target: File): File {
        val parent = target.getAbsoluteFile().getParentFile()
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) throw IOException("Cannot create " + parent)
        return File.createTempFile(target.getName() + ".", ".new", parent)
    }

    @Throws(IOException::class)
    fun replace(staged: File, target: File) {
        Files.move(
            staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
        )
    }

    /** A failed backup or replacement leaves the original primary in place.  */
    @Throws(IOException::class)
    fun replaceWithBackup(staged: File, target: File) {
        if (target.isFile()) {
            val backup = File(target.getPath() + ".bak")
            val copy = stage(backup)
            try {
                Files.copy(target.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING)
                FileOutputStream(copy, true).use { out ->
                    out.getFD().sync()
                }
                replace(copy, backup)
            } finally {
                copy.delete()
            }
        }
        replace(staged, target)
    }
}
