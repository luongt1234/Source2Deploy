package com.source2deploy.buildservice.application.port.output;

import com.source2deploy.event.build.BuildRequestedEvent;

public interface BuildRunner {
    record Image(String repository, String tag, String digest, Long bytes, String logs) {}

    record Intent(String repository, String digest, byte[] manifest, long size) {}

    interface Context {
        boolean active();

        default void checkpoint() {
            if (!active()) throw new Failure("BUILD_INTERRUPTED", false);
        }

        void log(String step);

        Intent intent();

        void beforePush(Intent intent);
    }

    class Failure extends RuntimeException {
        public final boolean retryable;

        public Failure(String code, boolean retryable) {
            super(code);
            this.retryable = retryable;
        }
    }

    String mode();

    Image run(BuildRequestedEvent request, Context context);
}
