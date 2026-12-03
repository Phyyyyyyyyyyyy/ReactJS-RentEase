package com.rentease.media;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.http.MediaTypeFactory;

import com.rentease.http.UploadedFile;

/** Images kept in a folder on this computer. */
public class DiskStorage implements MediaStorage {
    private final Path dir;

    public DiskStorage(Path dir) {
        this.dir = dir.toAbsolutePath().normalize();
    }

    @Override
    public String kind() {
        return "disk";
    }

    @Override
    public String save(String folder, UploadedFile file) throws IOException {
        String relative = MediaStorage.newPath(folder, file);
        Files.createDirectories(dir.resolve(folder));
        Files.write(dir.resolve(relative), file.bytes());
        return relative;
    }

    @Override
    public void remove(String relative) {
        if (relative == null || relative.isEmpty()) return;
        Path target = inside(relative);
        if (target == null) return;
        try {
            Files.deleteIfExists(target);
        } catch (IOException e) {
            // already gone, or not ours to delete
        }
    }

    /** Any file in the folder (like express.static); paths leaving it, and dotfiles, are refused. */
    @Override
    public Stored load(String relative) {
        Path target = inside(relative);
        if (target == null || !Files.isRegularFile(target)) return null;
        try {
            String type = MediaTypeFactory.getMediaType(target.getFileName().toString())
                .map(Object::toString).orElse("application/octet-stream");
            return new Stored(Files.readAllBytes(target), type, "public, max-age=0");
        } catch (IOException e) {
            return null;
        }
    }

    private Path inside(String relative) {
        for (String part : relative.split("[/\\\\]")) {
            if (part.startsWith(".")) return null;
        }
        Path target = dir.resolve(relative).normalize();
        return target.startsWith(dir) && !target.equals(dir) ? target : null;
    }
}
