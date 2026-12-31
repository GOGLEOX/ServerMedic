package com.gogleox.servermedic.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * File access inside the mod's own folder. Links are refused, so nothing placed there can make the
 * mod read or write somewhere else.
 */
public final class LocalFiles {
    private static final int DAMAGED_COPIES = 3;

    private LocalFiles() {
    }

    public static void createFolder(Path folder) throws IOException {
        if (Files.isSymbolicLink(folder)) {
            throw new IOException("folder is a link");
        }
        Files.createDirectories(folder);
    }

    /** @return null if there is no such file */
    public static byte[] read(Path file, long maxBytes) throws IOException {
        return check(file, maxBytes) ? Files.readAllBytes(file) : null;
    }

    /**
     * @return false if there is no such file
     * @throws IOException if it is something the mod won't read
     */
    public static boolean check(Path file, long maxBytes) throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (Files.isSymbolicLink(file.getParent()) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("not a regular file");
        }
        if (Files.size(file) > maxBytes) {
            throw new IOException("file is too large");
        }
        return true;
    }

    /** @return the full length of the line, of which only the start fits in the buffer, or -1 at the end */
    public static int readLine(InputStream in, byte[] buffer) throws IOException {
        int length = 0;
        int next;
        while ((next = in.read()) >= 0 && next != '\n') {
            if (length < buffer.length) {
                buffer[length] = (byte) next;
            }
            length++;
        }
        return next < 0 && length == 0 ? -1 : length;
    }

    /** @return where the next write goes */
    public static long write(FileChannel channel, byte[] content, long at) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(content);
        while (buffer.hasRemaining()) {
            channel.write(buffer, at + buffer.position());
        }
        return at + content.length;
    }

    /** Replaces the file in one step, so a crash leaves either the old version or the new one. */
    public static void replace(Path file, byte[] content) throws IOException {
        createFolder(file.getParent());
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.deleteIfExists(temporary);
        create(temporary, content);
        moveOver(temporary, file);
    }

    /** Puts a finished temporary file in place of the real one. */
    public static void moveOver(Path temporary, Path file) throws IOException {
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("not a regular file");
        }
        try {
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Writes a new file and waits until it is on disk. Fails if the name is taken. */
    public static void create(Path file, byte[] content) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(content);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        } catch (IOException e) {
            if (!(e instanceof java.nio.file.FileAlreadyExistsException)) {
                Files.deleteIfExists(file);
            }
            throw e;
        }
    }

    /** Makes sure a new file's name is on disk too, where the system can do that. Windows can't. */
    public static void syncFolder(Path folder) {
        try (FileChannel channel = FileChannel.open(folder, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException e) {
            // The content was synced already, which is as far as such a system goes.
            return;
        }
    }

    /** Keeps a copy of a damaged file. Once there are a few, the last one is replaced. */
    public static void keepDamaged(Path file) throws IOException {
        for (int i = 1; i <= DAMAGED_COPIES; i++) {
            Path copy = file.resolveSibling(file.getFileName() + ".damaged-" + i);
            if (i == DAMAGED_COPIES || Files.notExists(copy, LinkOption.NOFOLLOW_LINKS)) {
                Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                return;
            }
        }
    }
}
