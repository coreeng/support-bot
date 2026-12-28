package com.coreeng.supportbot.config;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.context.annotation.Conditional;

/**
 * Registers the annotated bean only while escalation acknowledgements are captured, i.e. when
 * {@link EscalationAckProps#enabled()} is true.
 *
 * <p>{@code @ConditionalOnProperty} compares text, so it would take {@code yes} or {@code 1} as off where
 * {@link EscalationAckProps} binds them as on. Escalations would then be tracked but never acknowledged.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Conditional(OnEscalationAckEnabledCondition.class)
public @interface ConditionalOnEscalationAckEnabled {}
