package com.github.claudecodegui.util;

import org.junit.After;
import org.junit.Test;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.function.UnaryOperator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * {@link ClaudeConfigDir} 纯解析逻辑单测(不触 IDE 服务;setting reader 经
 * {@link ClaudeConfigDir#setSettingReaderForTests} 注入)。
 *
 * <p>解析优先级:插件设置 → IDE env {@code CLAUDE_CONFIG_DIR} → {@code ~/.claude};
 * WSL 节点忽略 env(那是 Windows Claude 的目录),仅认设置。
 */
public class ClaudeConfigDirTest {

    private static final String HOME = "C:\\Users\\me";

    @After
    public void restoreSettingReader() {
        ClaudeConfigDir.setSettingReaderForTests(null);
    }

    @Test
    public void defaultsToHomeDotClaude() {
        ClaudeConfigDir.setSettingReaderForTests(() -> null);
        Path resolved = ClaudeConfigDir.resolve(null, null, HOME);
        assertEquals(Paths.get(HOME, ".claude"), resolved);
    }

    @Test
    public void settingBeatsEnvBeatsDefault() {
        ClaudeConfigDir.setSettingReaderForTests(() -> null);
        Path viaEnv = ClaudeConfigDir.resolve(null, "D:\\claude-data", HOME);
        assertEquals(Paths.get("D:\\claude-data"), viaEnv);

        Path viaSetting = ClaudeConfigDir.resolve("E:\\claude-profile", "D:\\claude-data", HOME);
        assertEquals(Paths.get("E:\\claude-profile"), viaSetting);
    }

    @Test
    public void expandsTildeAgainstHome() {
        Path tilde = ClaudeConfigDir.resolve("~", null, HOME);
        assertEquals(Paths.get(HOME), tilde);

        Path sub = ClaudeConfigDir.resolve("~/claude-work", null, HOME);
        assertEquals(Paths.get(HOME, "claude-work"), sub);
    }

    @Test
    public void ignoresRelativeAndBlankCandidates() {
        Path resolved = ClaudeConfigDir.resolve("relative/dir", null, HOME);
        assertEquals(Paths.get(HOME, ".claude"), resolved);

        Path blank = ClaudeConfigDir.resolve("   ", null, HOME);
        assertEquals(Paths.get(HOME, ".claude"), blank);
    }

    @Test
    public void wslNodeUsesSettingOnlyWithUncConversion() {
        UnaryOperator<String> linuxToUnc = linux -> linux.startsWith("/home/")
                ? "\\\\wsl.localhost\\Ubuntu" + linux.replace('/', '\\')
                : null;

        Path fromSetting = ClaudeConfigDir.resolve("/home/me/.claude-work", "D:\\windows-claude", HOME,
                true, linuxToUnc);
        assertEquals(Paths.get("\\\\wsl.localhost\\Ubuntu\\home\\me\\.claude-work"), fromSetting);

        Path envIgnored = ClaudeConfigDir.resolve(null, "D:\\windows-claude", HOME, true, linuxToUnc);
        assertEquals(Paths.get(HOME, ".claude"), envIgnored);

        // UNC 转换不可用时显式候选落空,回到默认目录。
        assertNull(ClaudeConfigDir.explicit("/unmapped/path", null, HOME, true, linuxToUnc));
    }

    @Test
    public void claudeJsonFollowsOverride() {
        Path withOverride = ClaudeConfigDir.claudeJson(Paths.get("D:\\claude-data"), HOME);
        assertEquals(Paths.get("D:\\claude-data", ".claude.json"), withOverride);

        Path withoutOverride = ClaudeConfigDir.claudeJson(null, HOME);
        assertEquals(Paths.get(HOME, ".claude.json"), withoutOverride);
    }

    @Test
    public void forNodeKeepsNativeFormUntouched() {
        Path dir = Paths.get("D:\\claude-data");
        String nativeForm = ClaudeConfigDir.forNode(dir, false);
        assertEquals("D:\\claude-data", nativeForm);
        // WSL 分支依赖 WslPathUtil 的外部转换,这里只断言原生分支不误转换。
        assertTrue(nativeForm.contains("claude-data"));
    }
}
