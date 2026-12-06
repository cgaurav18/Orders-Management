package com.rockfort.fulfillment.messaging;

import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Listener containers = the consumer threads of a worker.
 * <ul>
 *   <li>CONCURRENCY: {@code WORKER_CONCURRENCY} threads per queue per instance, growing up to
 *       {@code WORKER_MAX_CONCURRENCY} under load (spring.rabbitmq.listener.simple.*).
 *       Total parallelism = instances x threads.</li>
 *   <li>PREFETCH: each thread holds at most {@code WORKER_PREFETCH} unacked messages.</li>
 *   <li>GRACEFUL SHUTDOWN: on SIGTERM the container stops taking new messages, waits up to
 *       {@code app.worker.shutdown-timeout} for in-flight jobs to finish and ack, then closes the
 *       channel – prefetched-but-unstarted messages go back to the queue for other workers.
 *       (Docker's stop_grace_period is set longer than this, so we are not SIGKILLed first.)</li>
 * </ul>
 */
@Configuration
public class WorkerContainerConfig {

    @Bean
    SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            SimpleRabbitListenerContainerFactoryConfigurer configurer,
            ConnectionFactory connectionFactory,
            @Value("${app.worker.shutdown-timeout:30s}") Duration shutdownTimeout) {
        var factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory); // applies spring.rabbitmq.listener.simple.*
        factory.setContainerCustomizer(container -> container.setShutdownTimeout(shutdownTimeout.toMillis()));
        return factory;
    }
}
