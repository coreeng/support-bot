package com.coreeng.supportbot.escalation.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.coreeng.supportbot.config.EscalationAckProps;
import com.coreeng.supportbot.escalation.EscalationAckService;
import com.coreeng.supportbot.slack.SlackEventHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class EscalationAckHandlersConditionTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropsConfig.class)
            .withBean(EscalationAckService.class, () -> mock(EscalationAckService.class))
            .withUserConfiguration(
                    EscalationAckMessageHandler.class,
                    EscalationAckBroadcastHandler.class,
                    EscalationAckFileShareHandler.class,
                    EscalationAckReactionHandler.class);

    // The handlers must agree with EscalationAckProps on every value: otherwise escalations would be tracked but never
    // acknowledged.
    @ParameterizedTest
    @ValueSource(strings = {"true", "TRUE", "on", "yes", "1"})
    void handlersAreRegisteredWhileCaptureIsOn(String value) {
        runner.withPropertyValues("escalation-acknowledgement.enabled=" + value).run(context -> {
            assertThat(context.getBean(EscalationAckProps.class).enabled()).isTrue();
            assertThat(context.getBeansOfType(SlackEventHandler.class)).hasSize(4);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "off", "no", "0"})
    void handlersAreNotRegisteredWhileCaptureIsOff(String value) {
        runner.withPropertyValues("escalation-acknowledgement.enabled=" + value).run(context -> {
            assertThat(context.getBean(EscalationAckProps.class).enabled()).isFalse();
            assertThat(context.getBeansOfType(SlackEventHandler.class)).isEmpty();
        });
    }

    @Test
    void handlersAreNotRegisteredWhenCaptureIsNotConfigured() {
        runner.run(context ->
                assertThat(context.getBeansOfType(SlackEventHandler.class)).isEmpty());
    }

    @Test
    void captureIsOffInTheShippedConfiguration() {
        withShippedConfiguration().run(context -> {
            assertThat(context.getBean(EscalationAckProps.class).enabled()).isFalse();
            assertThat(context.getBeansOfType(SlackEventHandler.class)).isEmpty();
        });
    }

    @Test
    void theDocumentedVariableTurnsCaptureOn() {
        withShippedConfiguration()
                .withSystemProperties("ESCALATION_ACKNOWLEDGEMENT_ENABLED=true")
                .run(context -> {
                    assertThat(context.getBean(EscalationAckProps.class).enabled())
                            .isTrue();
                    assertThat(context.getBeansOfType(SlackEventHandler.class)).hasSize(4);
                });
    }

    // By path, because the test application.yaml hides the shipped one on the classpath.
    private ApplicationContextRunner withShippedConfiguration() {
        return runner.withSystemProperties("spring.config.location=file:src/main/resources/application.yaml")
                .withInitializer(new ConfigDataApplicationContextInitializer());
    }

    @Configuration
    @EnableConfigurationProperties(EscalationAckProps.class)
    static class PropsConfig {}
}
