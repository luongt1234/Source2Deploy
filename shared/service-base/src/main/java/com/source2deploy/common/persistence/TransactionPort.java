package com.source2deploy.common.persistence;

import java.util.function.Supplier;

/**
 * Output port giúp tầng Application (pure Java) chạy khối nghiệp vụ + outbox trong cùng 1 DB transaction.
 */
public interface TransactionPort {
    <T> T executeInTransaction(Supplier<T> action);

    default void executeInTransaction(Runnable action) {
        executeInTransaction(() -> {
            action.run();
            return null;
        });
    }
}
