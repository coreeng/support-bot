package com.coreeng.supportbot.docanalysis;

import dev.langchain4j.model.chat.ChatModel;
import java.util.Objects;

/**
 * The client every model call of the documentation analysis is made with: the classification call
 * and, with the {@code routed} context mode, the routing call before it. It is the configured
 * provider and model, with no retries of its own and {@code documentation-analysis.call-timeout}.
 * The run retries a failed ticket itself, so a retry in the client would multiply the calls one
 * ticket can make.
 *
 * <p>A type of its own, not a second {@link ChatModel} bean, so the features that inject the shared
 * {@link ChatModel} keep getting it.
 */
public record DocClassificationModel(ChatModel chatModel) {

    public DocClassificationModel {
        Objects.requireNonNull(chatModel, "chatModel");
    }
}
