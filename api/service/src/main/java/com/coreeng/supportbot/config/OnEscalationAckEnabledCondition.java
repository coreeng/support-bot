package com.coreeng.supportbot.config;

import org.springframework.boot.autoconfigure.condition.ConditionMessage;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Backs {@link ConditionalOnEscalationAckEnabled}: reads the property as a boolean, as its binding does. */
class OnEscalationAckEnabledCondition extends SpringBootCondition {
    private static final String PROPERTY = "escalation-acknowledgement.enabled";

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        boolean enabled = context.getEnvironment().getProperty(PROPERTY, Boolean.class, false);
        return new ConditionOutcome(
                enabled,
                ConditionMessage.forCondition(ConditionalOnEscalationAckEnabled.class)
                        .because(PROPERTY + " is " + enabled));
    }
}
