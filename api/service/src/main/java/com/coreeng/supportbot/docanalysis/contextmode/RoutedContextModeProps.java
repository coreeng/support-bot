package com.coreeng.supportbot.docanalysis.contextmode;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Settings of the {@code routed} context mode, bound and checked only when it is selected. */
@ConfigurationProperties(prefix = RoutedContextModeProps.PREFIX)
record RoutedContextModeProps(@DefaultValue("2") int maxAreasPerTicket) {

    static final String PREFIX = "documentation-analysis.routed";

    RoutedContextModeProps {
        if (maxAreasPerTicket <= 0) {
            throw new IllegalArgumentException(PREFIX + ".max-areas-per-ticket must be positive");
        }
    }
}
