package com.rockfort.fulfillment.messaging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * Decides what happens to a job whose processing threw an exception:
 * <ul>
 *   <li>temporary error and attempts left -> next retry tier (delay grows exponentially)</li>
 *   <li>NonRetryableException or attempts exhausted -> dead-letter queue</li>
 * </ul>
 * The retry count travels with the message in the {@code x-retry-count} header, so it
 * survives worker crashes and works across any number of worker instances.
 */
@Slf4j
@Component
public class FailureRouter {

    public static final String H_RETRY_COUNT = "x-retry-count";
    public static final String H_LAST_ERROR = "x-last-error";
    public static final String H_ORIGINAL_QUEUE = "x-original-queue";

    private final RabbitTemplate rabbit;
    private final MessagingProperties props;

    public FailureRouter(RabbitTemplate rabbit, MessagingProperties props) {
        this.rabbit = rabbit;
        this.props = props;
    }

    public void handleFailure(Message message, String queue, Exception error) {
        int retriesDone = retryCount(message);
        boolean retryable = !(error instanceof NonRetryableException);
        String errorText = abbreviate(error.getClass().getSimpleName() + ": " + error.getMessage());

        if (retryable && retriesDone < props.retryTiers()) {
            int tier = retriesDone + 1;
            String target = MessagingTopology.retryQueue(queue, tier);
            rabbit.send("", target, copyWithHeaders(message, tier, errorText, queue));
            log.warn("Job {} on {} failed (attempt {}/{}), retrying in {}: {}",
                    message.getMessageProperties().getMessageId(), queue, tier, props.maxAttempts(),
                    props.delayForTier(tier), errorText);
        } else {
            String target = MessagingTopology.deadLetterQueue(queue);
            rabbit.send("", target, copyWithHeaders(message, retriesDone, errorText, queue));
            log.error("Job {} on {} dead-lettered after {} attempt(s): {}",
                    message.getMessageProperties().getMessageId(), queue, retriesDone + 1, errorText);
        }
    }

    public static int retryCount(Message message) {
        Object value = message.getMessageProperties().getHeaders().get(H_RETRY_COUNT);
        return value instanceof Number n ? n.intValue() : 0;
    }

    private static Message copyWithHeaders(Message original, int retryCount, String error, String queue) {
        return MessageBuilder.fromMessage(original)
                .setHeader(H_RETRY_COUNT, retryCount)
                .setHeader(H_LAST_ERROR, error)
                .setHeader(H_ORIGINAL_QUEUE, queue)
                .build();
    }

    private static String abbreviate(String s) {
        return s.length() <= 500 ? s : s.substring(0, 500);
    }
}
