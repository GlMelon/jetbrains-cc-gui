package com.github.claudecodegui.util;

/**
 * JavaScript utility class.
 * Provides helper methods for JavaScript string escaping.
 */
public class JsUtils {

    /**
     * Escape a string for safe embedding in JavaScript code.
     * Handles special characters including line separators, paragraph separators, etc.
     */
    public static String escapeJs(String str) {
        if (str == null) {
            return "";
        }
        return str
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\"", "\\\"")
            .replace("`", "\\`")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")          // Tab
            .replace("\b", "\\b")          // Backspace
            .replace("\f", "\\f")          // Form feed
            .replace("\u0085", "\\u0085")  // Next Line (NEL)
            .replace("\u2028", "\\u2028")  // Line separator
            .replace("\u2029", "\\u2029")  // Paragraph separator
            .replace("\0", "\\0")          // Null character
            .replace("</", "<\\/");        // Prevent </script> breakout in HTML context
    }
}
