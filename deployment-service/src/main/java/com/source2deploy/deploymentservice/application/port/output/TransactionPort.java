package com.source2deploy.deploymentservice.application.port.output;

import java.util.function.Supplier;

public interface TransactionPort {
    <T> T executeInTransaction(Supplier<T> action);

    default void executeInTransaction(Runnable action) {
        executeInTransaction(() -> {
            action.run();
            return null;
        });
    }
}
