package com.github.claudecodegui.util;

import org.jetbrains.annotations.Nullable;

/**
 * The chat tab a toast notification belongs to.
 * <p>
 * With several tabs running at once, a bare "Task complete" toast does not say which
 * conversation finished. The toast shows {@code tabName} as its subtitle and offers
 * {@code focusAction} as a notification action, so the user lands on the tab that
 * raised it instead of only getting the IDE window back.
 *
 * @param tabName     the tab name to show, or {@code null} to show none
 * @param focusAction selects the tab (or brings its detached window to the front),
 *                    or {@code null} for no focus action
 */
public record NotificationSource(@Nullable String tabName, @Nullable Runnable focusAction) {

    /** Convenience factory: the notification belongs to no specific tab. */
    public static NotificationSource none() {
        return new NotificationSource(null, null);
    }
}
