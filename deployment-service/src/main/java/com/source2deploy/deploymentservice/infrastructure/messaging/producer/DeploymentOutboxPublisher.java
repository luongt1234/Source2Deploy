package com.source2deploy.deploymentservice.infrastructure.messaging.producer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentOutboxEventJpaEntity;
import com.source2deploy.deploymentservice.infrastructure.persistence.repository.SpringDataDeploymentOutboxRepository;
import com.source2deploy.event.DomainEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Outbox relay with multi-replica lease/claim locking (FOR UPDATE SKIP LOCKED).
 * Marks rows PUBLISHED only after Kafka broker ack; expired claims are re-sent with the exact same event/command ID.
 */
@Component
public class DeploymentOutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(DeploymentOutboxPublisher.class);

    private final SpringDataDeploymentOutboxRepository repository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactions;
    private final String instanceId;
    private final int batchSize;
    private final Duration claimLease;
    private final int maxRetries;

    public DeploymentOutboxPublisher(
            SpringDataDeploymentOutboxRepository repository,
            KafkaTemplate<String, Object> kafkaTemplate,
            ObjectMapper objectMapper,
            TransactionTemplate transactions,
            @Value("${deployment.outbox.batch-size:50}") int batchSize,
            @Value("${deployment.outbox.claim-lease-seconds:30}") long claimLeaseSeconds,
            @Value("${deployment.outbox.max-retries:5}") int maxRetries) {
        this.repository = repository;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.transactions = transactions;
        this.instanceId = "deploy-orch-" + UUID.randomUUID().toString().substring(0, 8);
        this.batchSize = batchSize;
        this.claimLease = Duration.ofSeconds(claimLeaseSeconds);
        this.maxRetries = maxRetries;
    }

    @Scheduled(fixedDelayString = "${deployment.outbox.poll-interval-ms:1000}")
    public void scheduledRelay() {
        claimAndPublishBatch();
    }

    public int claimAndPublishBatch() {
        Instant now = Instant.now();
        List<DeploymentOutboxEventJpaEntity> claimed = transactions.execute(status -> {
            List<DeploymentOutboxEventJpaEntity> batch = repository.lockClaimableBatch(now, batchSize);
            Instant leaseUntil = now.plus(claimLease);
            for (DeploymentOutboxEventJpaEntity row : batch) {
                row.setStatus(DeploymentOutboxEventJpaEntity.STATUS_CLAIMED);
                row.setClaimedBy(instanceId);
                row.setClaimExpiresAt(leaseUntil);
            }
            return repository.saveAll(batch);
        });

        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }

        logOldestPendingAge(now);

        int publishedCount = 0;
        for (DeploymentOutboxEventJpaEntity row : claimed) {
            try {
                DomainEvent<?> envelope = objectMapper.readValue(row.getPayload(), DomainEvent.class);
                kafkaTemplate.send(row.getTopic(), row.getPartitionKey(), envelope).get();

                transactions.executeWithoutResult(status -> repository.findById(row.getId()).ifPresent(current -> {
                    current.setStatus(DeploymentOutboxEventJpaEntity.STATUS_PUBLISHED);
                    current.setPublishedAt(Instant.now());
                    current.setClaimExpiresAt(null);
                    current.setLastError(null);
                    repository.save(current);
                }));
                publishedCount++;
                log.debug("Published outbox eventId={} type={} deploymentId={}",
                        row.getId(), row.getEventType(), row.getDeploymentId());
            } catch (Exception ex) {
                transactions.executeWithoutResult(status -> repository.findById(row.getId()).ifPresent(current -> {
                    int nextRetry = current.getRetryCount() + 1;
                    current.setRetryCount(nextRetry);
                    current.setClaimExpiresAt(null);
                    current.setClaimedBy(null);
                    current.setLastError(truncate(ex.getMessage(), 500));
                    if (nextRetry >= maxRetries) {
                        current.setStatus(DeploymentOutboxEventJpaEntity.STATUS_DEAD_LETTER);
                        log.error("Outbox eventId={} deploymentId={} moved to DEAD_LETTER after {} retries",
                                current.getId(), current.getDeploymentId(), nextRetry);
                    } else {
                        current.setStatus(DeploymentOutboxEventJpaEntity.STATUS_PENDING);
                        long backoffSec = Math.min(60L, (long) Math.pow(2, nextRetry));
                        current.setNextRetryAt(Instant.now().plusSeconds(backoffSec));
                        log.warn("Outbox eventId={} deploymentId={} retry {}/{} scheduled in {}s",
                                current.getId(), current.getDeploymentId(), nextRetry, maxRetries, backoffSec);
                    }
                    repository.save(current);
                }));
            }
        }
        return publishedCount;
    }

    private void logOldestPendingAge(Instant now) {
        repository.findFirstByStatusOrderByCreatedAtAsc(DeploymentOutboxEventJpaEntity.STATUS_PENDING)
                .ifPresent(oldest -> {
                    long ageMs = Duration.between(oldest.getCreatedAt(), now).toMillis();
                    if (ageMs > 5000) {
                        log.warn("Oldest pending outbox eventId={} deploymentId={} ageMs={}",
                                oldest.getId(), oldest.getDeploymentId(), ageMs);
                    }
                });
    }

    private String truncate(String msg, int max) {
        if (msg == null || msg.length() <= max) {
            return msg;
        }
        return msg.substring(0, max);
    }
}
