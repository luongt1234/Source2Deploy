package com.source2deploy.sourceservice.application.port.output;

import java.util.function.Supplier;

/**
 * Output port giúp tầng Application thực thi các thao tác (lưu entity + outbox)
 * trong cùng một transaction DB mà không phụ thuộc trực tiếp vào Spring.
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
