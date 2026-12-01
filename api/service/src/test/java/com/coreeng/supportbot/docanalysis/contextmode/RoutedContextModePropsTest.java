package com.coreeng.supportbot.docanalysis.contextmode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class RoutedContextModePropsTest {

    @Test
    void allowsTwoAreasPerTicketByDefault() {
        assertThat(bind(Map.of()).maxAreasPerTicket()).isEqualTo(2);
    }

    @Test
    void bindsTheAreasPerTicket() {
        assertThat(bind(Map.of("documentation-analysis.routed.max-areas-per-ticket", "3"))
                        .maxAreasPerTicket())
                .isEqualTo(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1"})
    void refusesAreasPerTicketThatAreNotPositiveNamingTheSetting(String value) {
        assertThatThrownBy(() -> bind(Map.of("documentation-analysis.routed.max-areas-per-ticket", value)))
                .hasStackTraceContaining("documentation-analysis.routed.max-areas-per-ticket must be positive");
    }

    private static RoutedContextModeProps bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values))
                .bindOrCreate(RoutedContextModeProps.PREFIX, RoutedContextModeProps.class);
    }
}
