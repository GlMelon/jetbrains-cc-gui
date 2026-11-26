package com.github.claudecodegui.provider.common;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * {@link GitRepositorySessionMatcher} 纯逻辑单测:remote 身份归一(scp/https/ssh 传输、
 * 凭据、端口、github 大小写不敏感)与基于真实 .git/config 文件的跨目录匹配(不依赖 git 可执行)。
 */
public class GitRepositorySessionMatcherTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    // ── repositoryIdentityFromRemote ──

    @Test
    public void httpsAndScpRemotesShareIdentity() {
        String viaHttps = GitRepositorySessionMatcher.repositoryIdentityFromRemote("https://github.com/team/game.git");
        String viaScp = GitRepositorySessionMatcher.repositoryIdentityFromRemote("git@github.com:team/game.git");
        assertEquals(viaHttps, viaScp);
        assertEquals("github.com/team/game", viaHttps);
    }

    @Test
    public void credentialsAndTrailingSlashDoNotAffectIdentity() {
        String plain = GitRepositorySessionMatcher.repositoryIdentityFromRemote("https://gitlab.com/team/game.git");
        String withCreds = GitRepositorySessionMatcher.repositoryIdentityFromRemote("https://user:token@gitlab.com/team/game/");
        assertEquals(plain, withCreds);
    }

    @Test
    public void differentHostsOrReposDoNotMatch() {
        assertFalse(GitRepositorySessionMatcher.repositoryIdentityFromRemote("https://host/team/game.git")
                .equals(GitRepositorySessionMatcher.repositoryIdentityFromRemote("https://other/team/game.git")));
        assertFalse(GitRepositorySessionMatcher.repositoryIdentityFromRemote("https://host/team/game.git")
                .equals(GitRepositorySessionMatcher.repositoryIdentityFromRemote("https://host/team/different.git")));
    }

    @Test
    public void nonStandardPortIsPartOfIdentity() {
        String standard = GitRepositorySessionMatcher.repositoryIdentityFromRemote("ssh://git@host:22/team/game.git");
        String custom = GitRepositorySessionMatcher.repositoryIdentityFromRemote("ssh://git@host:2222/team/game.git");
        assertEquals("host/team/game", standard);
        assertEquals("host:2222/team/game", custom);
    }

    @Test
    public void invalidOrUnsupportedRemotesYieldNull() {
        assertNull(GitRepositorySessionMatcher.repositoryIdentityFromRemote(null));
        assertNull(GitRepositorySessionMatcher.repositoryIdentityFromRemote("  "));
        assertNull(GitRepositorySessionMatcher.repositoryIdentityFromRemote("file:///tmp/repo.git"));
        assertNull(GitRepositorySessionMatcher.repositoryIdentityFromRemote("https://host/../etc.git"));
    }

    // ── filesystem matching against real .git/config files ──

    private static Path createRepository(Path root, String remoteUrl) throws Exception {
        Files.createDirectories(root);
        Path gitDir = root.resolve(".git");
        Files.createDirectories(gitDir);
        String config = "[core]\n\trepositoryformatversion = 0\n"
                + "[remote \"origin\"]\n\turl = " + remoteUrl + "\n\tfetch = +refs/heads/*:refs/remotes/origin/*\n";
        Files.writeString(gitDir.resolve("config"), config);
        return root;
    }

    @Test
    public void sessionsFromAnotherCheckoutOfSameRepositoryMatch() throws Exception {
        Path project = createRepository(tmp.newFolder("project").toPath(), "https://host/team/game.git");
        Path clone = createRepository(tmp.newFolder("clone").toPath(), "git@host:team/game.git");
        Path other = createRepository(tmp.newFolder("other").toPath(), "https://host/team/different.git");

        GitRepositorySessionMatcher matcher = new GitRepositorySessionMatcher(project.toString());
        assertTrue(matcher.hasRepository());
        assertTrue(matcher.test(project.toString()));
        assertTrue("scp-style clone of the same repo must match", matcher.test(clone.toString()));
        assertFalse(matcher.test(other.toString()));
        assertFalse(matcher.test(tmp.getRoot().toString()));
    }

    @Test
    public void projectWithoutRemoteDisablesMatching() throws Exception {
        Path bare = tmp.newFolder("bare").toPath();
        Files.createDirectories(bare.resolve(".git"));

        GitRepositorySessionMatcher matcher = new GitRepositorySessionMatcher(bare.toString());
        assertFalse(matcher.hasRepository());
        assertFalse(matcher.test(bare.toString()));
    }
}
