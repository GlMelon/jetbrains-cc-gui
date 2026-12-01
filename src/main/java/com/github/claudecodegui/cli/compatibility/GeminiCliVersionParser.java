package com.github.claudecodegui.cli.compatibility;

import com.github.claudecodegui.session.runtime.ProviderType;

import java.util.regex.Pattern;

/**
 * Parses Antigravity CLI (agy) version output. The wire provider id is
 * {@code gemini} while the binary prints the {@code agy} label, so the
 * pattern accepts both labels before the numeric token.
 */
public final class GeminiCliVersionParser extends AbstractCliVersionParser {

    private static final Pattern PATTERN = Pattern.compile(
            "(?i)(?:" + Pattern.quote(ProviderType.GEMINI.value()) + "|agy)"
                    + "(?:-cli|\\s+cli)?[^0-9]*v?" + VERSION_CAPTURE);

    public GeminiCliVersionParser() {
        super(PATTERN);
    }

    @Override
    public ProviderType provider() {
        return ProviderType.GEMINI;
    }
}
