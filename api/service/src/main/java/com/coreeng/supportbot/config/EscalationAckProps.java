package com.coreeng.supportbot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Whether escalation acknowledgements are captured and shown. When off, replies and reactions are not recorded as
 * acknowledgements, new escalations are not tracked for one, and the dashboard hides the acknowledgement figures.
 *
 * <p>Whether an escalation is tracked is decided once, when it is created: those opened while this is off stay
 * untracked after it is turned on, and those opened while it is on stay tracked after it is turned off. See ADR-014.
 */
@ConfigurationProperties(prefix = "escalation-acknowledgement")
public record EscalationAckProps(boolean enabled) {}
