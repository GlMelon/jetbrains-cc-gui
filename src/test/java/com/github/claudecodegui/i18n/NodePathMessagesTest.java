package com.github.claudecodegui.i18n;

import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 用户可见的 Node.js 路径与 Claude 配置目录文案不得硬编码中文,必须走 bundle key,
 * 且所有 locale 都要定义同一组 key、占位符一致(移植上游 760235799 的守护测试,
 * 并扩展到本地自有 {@code claudeConfigDir.*} 文案)。
 */
public class NodePathMessagesTest {

    private static final List<String> BUNDLE_FILES = List.of(
            "ClaudeCodeGuiBundle", "ClaudeCodeGuiBundle_en", "ClaudeCodeGuiBundle_es",
            "ClaudeCodeGuiBundle_fr", "ClaudeCodeGuiBundle_hi", "ClaudeCodeGuiBundle_ja",
            "ClaudeCodeGuiBundle_ru", "ClaudeCodeGuiBundle_zh", "ClaudeCodeGuiBundle_zh_TW");

    private static final List<Path> SOURCES = List.of(
            Path.of("src/main/java/com/github/claudecodegui/handler/settings/SetNodePathActionHandler.java"),
            Path.of("src/main/java/com/github/claudecodegui/handler/settings/GetNodePathActionHandler.java"),
            Path.of("src/main/java/com/github/claudecodegui/bridge/NodeDetector.java"),
            Path.of("src/main/java/com/github/claudecodegui/handler/settings/SetClaudeConfigDirActionHandler.java"));

    private static final Pattern KEY_USE =
            Pattern.compile("message\\(\"((?:nodePath|claudeConfigDir)\\.[A-Za-z.]+)\"");
    private static final Pattern FAILURE_LITERAL = Pattern.compile("failure\\(\"([^\"]*)\"");
    private static final Pattern TOAST_DISPATCH_LITERAL =
            Pattern.compile("value\\(\\),\\s*\"([^\"]*)\"");
    private static final Pattern CJK = Pattern.compile("[\\u3040-\\u30ff\\u3400-\\u9fff]");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\d+}");

    @Test
    public void theSettingsFlowShowsNoHardcodedChineseToTheUser() throws IOException {
        // 用户可见的失败文案不得出现 CJK 字面量(注释/日志中的中文不在检查范围)。
        String detector = Files.readString(SOURCES.get(2), StandardCharsets.UTF_8);
        Matcher literal = FAILURE_LITERAL.matcher(detector);
        while (literal.find()) {
            Assert.assertFalse(literal.group(), CJK.matcher(literal.group()).find());
        }
        for (Path source : List.of(SOURCES.get(0), SOURCES.get(1), SOURCES.get(3))) {
            String handler = Files.readString(source, StandardCharsets.UTF_8);
            Matcher dispatch = TOAST_DISPATCH_LITERAL.matcher(handler);
            while (dispatch.find()) {
                Assert.assertFalse(source + " " + dispatch.group(),
                        CJK.matcher(dispatch.group(1)).find());
            }
        }
    }

    @Test
    public void everyLocaleDefinesEverySettingsMessage() throws IOException {
        Set<String> keys = usedKeys();
        Assert.assertTrue(keys.contains("nodePath.saved"));
        Assert.assertTrue(keys.contains("claudeConfigDir.saved"));
        for (String bundleFile : BUNDLE_FILES) {
            Properties properties = loadBundle(bundleFile);
            for (String key : keys) {
                String value = properties.getProperty(key);
                Assert.assertTrue(bundleFile + " is missing " + key, value != null && !value.isBlank());
            }
        }
    }

    @Test
    public void theEnglishBundlesAreEnglish() throws IOException {
        for (String bundleFile : List.of("ClaudeCodeGuiBundle", "ClaudeCodeGuiBundle_en")) {
            Properties properties = loadBundle(bundleFile);
            for (String key : usedKeys()) {
                Assert.assertFalse(bundleFile + " " + key, CJK.matcher(properties.getProperty(key)).find());
            }
        }
        Assert.assertEquals("Node.js path saved and applied. No IDE restart needed.",
                loadBundle("ClaudeCodeGuiBundle").getProperty("nodePath.saved"));
    }

    @Test
    public void everyTranslationKeepsTheEnglishPlaceholdersAndFormats() throws IOException {
        Properties english = loadBundle("ClaudeCodeGuiBundle");
        for (String bundleFile : BUNDLE_FILES) {
            Properties properties = loadBundle(bundleFile);
            for (String key : usedKeys()) {
                String value = properties.getProperty(key);
                Assert.assertEquals(bundleFile + " " + key, placeholders(english.getProperty(key)), placeholders(value));
                String formatted = MessageFormat.format(value, "ARG");
                Assert.assertEquals(bundleFile + " " + key, !placeholders(value).isEmpty(), formatted.contains("ARG"));
            }
        }
    }

    @Test
    public void windowsPathExamplesKeepTheirBackslashes() throws IOException {
        for (String bundleFile : BUNDLE_FILES) {
            String value = loadBundle(bundleFile).getProperty("nodePath.invalidName.windows");
            Assert.assertTrue(bundleFile, value.contains("C:\\Program Files\\nodejs\\node.exe"));
        }
    }

    private static Set<String> usedKeys() throws IOException {
        Set<String> keys = new TreeSet<>();
        for (Path source : SOURCES) {
            Matcher matcher = KEY_USE.matcher(Files.readString(source, StandardCharsets.UTF_8));
            while (matcher.find()) {
                keys.add(matcher.group(1));
            }
        }
        return keys;
    }

    private static Set<String> placeholders(String value) {
        Set<String> found = new TreeSet<>();
        Matcher matcher = PLACEHOLDER.matcher(value);
        while (matcher.find()) {
            found.add(matcher.group());
        }
        return found;
    }

    private static Properties loadBundle(String bundleFile) throws IOException {
        String resource = "messages/" + bundleFile + ".properties";
        try (InputStream in = NodePathMessagesTest.class.getClassLoader().getResourceAsStream(resource)) {
            Assert.assertNotNull("Missing bundle " + resource, in);
            Properties properties = new Properties();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            return properties;
        }
    }
}
