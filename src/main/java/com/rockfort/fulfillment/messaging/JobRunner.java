package com.rockfort.fulfillment.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.rockfort.fulfillment.chaos.ChaosService;
import com.rockfort.fulfillment.chaos.CrashPoint;
import com.rockfort.fulfillment.common.Correlation;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.UUID;

/**
 * Common skeleton of every consumer (manual acknowledgements):
 * <pre>
 *   parse envelope -> run job (job commits its own DB transaction) -> ACK
 *   job throws     -> FailureRouter: retry tier or DLQ -> ACK the original
 *   routing fails  -> NACK without requeue -> RabbitMQ moves it to the queue's DLQ
 * </pre>
 * The ACK is sent only AFTER the job's transaction committed. If the worker dies before the
 * ACK, RabbitMQ re-delivers the message to another worker – the job's idempotency guard then
 * decides whether there is anything left to do.
 */
@Slf4j
@Component
public class JobRunner {

    @FunctionalInterface
    public interface Job {
        void execute(EventEnvelope envelope) throws Exception;
    }

    private final ObjectMapper objectMapper;
    private final FailureRouter failureRouter;
    private final ChaosService chaos;

    public JobRunner(ObjectMapper objectMapper, FailureRouter failureRouter, ChaosService chaos) {
        this.objectMapper = objectMapper;
        this.failureRouter = failureRouter;
        this.chaos = chaos;
    }

    public void run(Message message, Channel channel, String queue, Job job) throws IOException {
        MessageProperties props = message.getMessageProperties();
        long deliveryTag = props.getDeliveryTag();
        if (props.getCorrelationId() != null) {
            Correlation.set(UUID.fromString(props.getCorrelationId()));
        }
        MDC.put("messageId", props.getMessageId());
        MDC.put("queue", queue);
        long started = System.nanoTime();
        try {
            EventEnvelope envelope = parse(message);
            log.info("[{}] Processing {} v{} (order {}) attempt={} redelivered={}",
                    queue.replace("fulfillment.", ""), envelope.eventType(), envelope.eventVersion(), envelope.aggregateId(),
                    FailureRouter.retryCount(message) + 1, Boolean.TRUE.equals(props.getRedelivered()));

            job.execute(envelope);

            chaos.maybeCrash(CrashPoint.AFTER_COMMIT_BEFORE_ACK, queue);
            channel.basicAck(deliveryTag, false);
            log.info("[{}] Done {} in {} ms", queue.replace("fulfillment.", ""), envelope.eventType(),
                    (System.nanoTime() - started) / 1_000_000);
        } catch (Exception e) {
            try {
                failureRouter.handleFailure(message, queue, e);
                channel.basicAck(deliveryTag, false);
            } catch (Exception routingError) {
                log.error("Could not route failed message, rejecting to DLQ", routingError);
                channel.basicNack(deliveryTag, false, false);
            }
        } finally {
            MDC.remove("messageId");
            MDC.remove("queue");
            Correlation.clear();
        }
    }

    private EventEnvelope parse(Message message) {
        try {
            return objectMapper.readValue(message.getBody(), EventEnvelope.class);
        } catch (IOException e) {
            throw new NonRetryableException("Malformed message body", e);
        }
    }

    /** Converts the envelope payload to the expected type, rejecting unknown versions. */
    public <T> T payload(EventEnvelope envelope, Class<T> type, int expectedVersion) {
        if (envelope.eventVersion() != expectedVersion) {
            throw new NonRetryableException("Unsupported " + envelope.eventType() + " version "
                    + envelope.eventVersion() + " (expected " + expectedVersion + ")");
        }
        try {
            return objectMapper.treeToValue(envelope.payload(), type);
        } catch (IOException e) {
            throw new NonRetryableException("Invalid " + envelope.eventType() + " payload", e);
        }
    }
}
