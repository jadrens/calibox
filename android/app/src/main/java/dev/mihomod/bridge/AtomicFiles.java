package dev.mihomod.bridge;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Same-directory replacement: concurrent writers never share a staging file. */
public final class AtomicFiles {
    private AtomicFiles() {}

    public static void write(File file, String text) throws IOException {
        File staged = stage(file);
        try {
            try (FileOutputStream output = new FileOutputStream(staged)) {
                output.write(text.getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            replace(staged, file);
        } finally {
            staged.delete();
        }
    }

    public static File stage(File target) throws IOException {
        File parent = target.getAbsoluteFile().getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory())
            throw new IOException("Cannot create " + parent);
        return File.createTempFile(target.getName() + ".", ".new", parent);
    }

    public static void replace(File staged, File target) throws IOException {
        Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    /** A failed backup or replacement leaves the original primary in place. */
    public static void replaceWithBackup(File staged, File target) throws IOException {
        if (target.isFile()) {
            File backup = new File(target.getPath() + ".bak");
            File copy = stage(backup);
            try {
                Files.copy(target.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
                try (FileOutputStream out = new FileOutputStream(copy, true)) {
                    out.getFD().sync();
                }
                replace(copy, backup);
            } finally {
                copy.delete();
            }
        }
        replace(staged, target);
    }
}
