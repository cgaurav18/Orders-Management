package com.rockfort.fulfillment.messaging;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * Transaction wrapper for worker jobs with a JOB TIMEOUT: if a job's database work runs longer
 * than {@code app.worker.job-timeout}, the transaction is aborted and rolled back, the job counts
 * as failed and goes through the normal retry/backoff path. A stuck job can therefore never
 * hold row locks or a consumer thread forever.
 */
@Component
public class JobTransaction {

    private final TransactionTemplate template;

    public JobTransaction(PlatformTransactionManager txManager,
                          @Value("${app.worker.job-timeout:30s}") Duration timeout) {
        this.template = new TransactionTemplate(txManager);
        this.template.setTimeout((int) timeout.toSeconds());
    }

    public <T> T execute(Supplier<T> work) {
        return template.execute(status -> work.get());
    }

    public void run(Runnable work) {
        template.executeWithoutResult(status -> work.run());
    }
}
