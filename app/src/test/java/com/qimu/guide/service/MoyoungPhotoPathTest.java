package com.qimu.guide.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

public class MoyoungPhotoPathTest {
    @Rule public TemporaryFolder storage = new TemporaryFolder();

    @Test public void cleanOnlyTheSdkPhotoDirectory() throws Exception {
        File files = storage.newFolder("files");
        assertEquals(new File(files, "moyoung/ai/photo").getCanonicalFile(),
                MoyoungAiImageReceiver.photoDirectory(files));
    }

    @Test public void neverFollowARedirectToAnotherAlbum() throws Exception {
        File parent = storage.newFolder("files", "moyoung", "ai");
        File gallery = storage.newFolder("unrelated");
        Files.createSymbolicLink(new File(parent, "photo").toPath(), gallery.toPath());
        assertThrows(IOException.class,
                () -> MoyoungAiImageReceiver.photoDirectory(new File(storage.getRoot(), "files")));
    }
}
