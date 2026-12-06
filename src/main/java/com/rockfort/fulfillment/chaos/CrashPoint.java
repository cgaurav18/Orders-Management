package com.rockfort.fulfillment.chaos;

/** Where a worker can be made to crash on purpose (for the failure-recovery demo/tests). */
public enum CrashPoint {
    /** Stock reserved inside the transaction, but the transaction has not committed yet. */
    AFTER_RESERVE_BEFORE_COMMIT,
    /** Transaction committed, but the RabbitMQ message has not been acknowledged yet. */
    AFTER_COMMIT_BEFORE_ACK
}
