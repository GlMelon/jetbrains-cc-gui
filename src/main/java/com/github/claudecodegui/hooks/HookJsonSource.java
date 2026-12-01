package com.github.claudecodegui.hooks;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.io.StringWriter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 只替换 settings.json 根级 {@code hooks} 值,其余字节原样保留(移植上游
 * {@code HookJsonSource}):手工扫描根对象定位 hooks 成员的字节区间,按原文件
 * 缩进与换行风格重排新值后做区间替换;无 hooks 成员时按原缩进风格插入。
 * 与「整体反序列化再序列化」相比,用户注释外的全部无关设置字节(键序、空格、
 * 其余成员)不被改动。
 */
final class HookJsonSource {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();
    private static final Pattern INDENT = Pattern.compile("(?:^|\\n)([ \\t]+)\"");

    private HookJsonSource() {
    }

    static String replaceHooks(String source, JsonObject hooks) throws IOException {
        int cursor = whitespace(source, 0);
        if (cursor >= source.length() || source.charAt(cursor++) != '{') {
            throw new IOException("Settings must be an object");
        }
        int valueStart = -1;
        int valueEnd = -1;
        boolean hasMembers = false;
        while (true) {
            cursor = whitespace(source, cursor);
            if (source.charAt(cursor) == '}') {
                break;
            }
            hasMembers = true;
            int keyEnd = stringEnd(source, cursor);
            String key = JsonParser.parseString(source.substring(cursor, keyEnd)).getAsString();
            cursor = whitespace(source, keyEnd);
            if (source.charAt(cursor++) != ':') {
                throw new IOException("Invalid settings member");
            }
            cursor = whitespace(source, cursor);
            int end = valueEnd(source, cursor);
            if ("hooks".equals(key)) {
                if (valueStart >= 0) {
                    throw new IOException("Duplicate hooks members are ambiguous");
                }
                valueStart = cursor;
                valueEnd = end;
            }
            cursor = whitespace(source, end);
            if (source.charAt(cursor) == ',') {
                cursor++;
            } else if (source.charAt(cursor) != '}') {
                throw new IOException("Invalid settings object");
            }
        }
        Matcher indentation = INDENT.matcher(source);
        String indent = indentation.find() ? indentation.group(1) : "";
        String newline = source.contains("\r\n") ? "\r\n" : "\n";
        StringWriter buffer = new StringWriter();
        JsonWriter writer = GSON.newJsonWriter(buffer);
        writer.setIndent(indent);
        GSON.toJson(hooks, writer);
        String replacement = buffer.toString().replace("\n", newline + indent);
        if (valueStart >= 0) {
            return source.substring(0, valueStart) + replacement + source.substring(valueEnd);
        }
        // 恢复场景:hooks 成员被外部删除后,重新启用禁用项需要重新插入该成员
        int insertion = cursor;
        while (insertion > 0 && Character.isWhitespace(source.charAt(insertion - 1))) {
            insertion--;
        }
        String prefix = (hasMembers ? "," : "") + (indent.isEmpty() ? "" : newline + indent);
        return source.substring(0, insertion) + prefix + "\"hooks\":" + (indent.isEmpty() ? "" : " ")
                + replacement + source.substring(insertion);
    }

    private static int whitespace(String text, int offset) {
        while (offset < text.length() && Character.isWhitespace(text.charAt(offset))) {
            offset++;
        }
        return offset;
    }

    private static int stringEnd(String text, int start) throws IOException {
        if (text.charAt(start) != '"') {
            throw new IOException("Expected a JSON string");
        }
        for (int i = start + 1; i < text.length(); i++) {
            if (text.charAt(i) == '\\') {
                i++;
            } else if (text.charAt(i) == '"') {
                return i + 1;
            }
        }
        throw new IOException("Unterminated JSON string");
    }

    private static int valueEnd(String text, int start) throws IOException {
        if (text.charAt(start) == '"') {
            return stringEnd(text, start);
        }
        int depth = 0;
        for (int i = start; i < text.length(); i++) {
            char current = text.charAt(i);
            if (current == '"') {
                i = stringEnd(text, i) - 1;
            } else if (current == '{' || current == '[') {
                depth++;
            } else if (current == '}' || current == ']') {
                if (depth == 0) {
                    return trimmedEnd(text, start, i);
                }
                if (--depth == 0) {
                    return i + 1;
                }
            } else if (current == ',' && depth == 0) {
                return trimmedEnd(text, start, i);
            }
        }
        throw new IOException("Unterminated JSON value");
    }

    private static int trimmedEnd(String text, int start, int end) {
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return end;
    }
}
