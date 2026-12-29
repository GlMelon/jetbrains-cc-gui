package com.github.claudecodegui.hooks;

import com.github.claudecodegui.util.MarkerFileLock;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class HookLocalStorageUnsupportedLockTest {

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Before
    public void resetInjection() {
        HookLocalStorage.setChannelOpener(null);
        HookLocalStorage.setLockAttempt(null);
    }

    @After
    public void restoreRealFileSystem() {
        HookLocalStorage.setChannelOpener(null);
        HookLocalStorage.setLockAttempt(null);
    }

    @Test
    public void fallsBackToAMarkerLockWhenTheProviderCannotOpenTheLockFile() throws Exception {
        Path lockFile = this.temporaryFolder.getRoot().toPath().resolve("state.json.lock");
        HookLocalStorage.setChannelOpener(file -> {
            throw new UnsupportedOperationException("IJent: open with WRITE + NOFOLLOW_LINKS unsupported");
        });

        try (HookLocalStorage.SourceLock ignored = HookLocalStorage.tryLock(lockFile)) {
            assertNotNull(ignored);
            assertTrue(Files.exists(MarkerFileLock.markerOf(lockFile)));
        }

        // Release must remove the marker so the next contender acquires cleanly.
        assertFalse(Files.exists(MarkerFileLock.markerOf(lockFile)));
    }

    @Test
    public void fallsBackToAMarkerLockWhenTryLockIsNotImplemented() throws Exception {
        Path lockFile = this.temporaryFolder.getRoot().toPath().resolve("state.json.lock");
        HookLocalStorage.setLockAttempt(channel -> {
            throw new kotlin.NotImplementedError("Not yet implemented");
        });

        try (HookLocalStorage.SourceLock ignored = HookLocalStorage.tryLock(lockFile)) {
            assertNotNull(ignored);
        }

        assertFalse(Files.exists(MarkerFileLock.markerOf(lockFile)));
    }

    @Test
    public void returnsNullWhileAnotherProcessHoldsTheMarkerLock() throws Exception {
        Path lockFile = this.temporaryFolder.getRoot().toPath().resolve("state.json.lock");
        HookLocalStorage.setChannelOpener(file -> {
            throw new UnsupportedOperationException("IJent: open unsupported");
        });

        try (MarkerFileLock other = MarkerFileLock.acquire(lockFile, 0)) {
            assertNotNull(other);
            assertNull(HookLocalStorage.tryLock(lockFile));
        }

        try (HookLocalStorage.SourceLock acquired = HookLocalStorage.tryLock(lockFile)) {
            assertNotNull(acquired);
        }
    }
}
