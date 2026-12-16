package com.source2deploy.sourceservice.domain.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure Java Domain Entity - Aggregate Root đại diện cho một phiên nhận mã nguồn (Source Snapshot).
 * Không phụ thuộc JPA, Spring hay thư viện hạ tầng.
 */
public class SourceSnapshot {

    /** Khóa chính định danh snapshot. */
    private final UUID id;

    /** ID repository nguồn đã đăng ký trong bảng source_repositories (nullable nếu fetch ad-hoc). */
    private final UUID sourceRepositoryId;

    /** ID project bên project-service (tham chiếu logic). */
    private final UUID projectId;

    /** ID phiên deploy bên deployment-service (nullable nếu fetch thủ công trước khi deploy). */
    private final UUID deploymentId;

    /** Correlation ID xuyên suốt pipeline để trace log & Kafka events. */
    private final UUID correlationId;

    /** Nhà cung cấp mã nguồn (GITHUB, GITLAB, BITBUCKET, ARCHIVE). */
    private final SourceProvider provider;

    /** URL repository nguồn cần clone/fetch. */
    private final String repositoryUrl;

    /** Nhánh Git được yêu cầu lấy code (mặc định: main). */
    private final String branch;

    /** Mã commit SHA cụ thể (nếu chưa truyền sẽ được resolve sau khi clone). */
    private String commitHash;

    /** ID kết nối Git bên project-service dùng để xác thực private repo. */
    private final UUID githubConnectionId;

    /** Trạng thái vòng đời của snapshot (PENDING, FETCHING, READY, FAILED, EXPIRED). */
    private SourceStatus status;

    /** Loại hình lưu trữ artifact/workspace (LOCAL, SHARED_VOLUME, S3). */
    private StorageType storageType;

    /** Đường dẫn thư mục workspace hoặc URI archive trên S3 (VD: s3://bucket/sources/...). */
    private String storagePath;

    /** Mã băm SHA-256 của gói mã nguồn để downstream kiểm tra toàn vẹn dữ liệu. */
    private String archiveChecksum;

    /** Dung lượng mã nguồn/archive tính bằng byte. */
    private Long sizeBytes;

    /** Lý do lỗi chi tiết khi status = FAILED. */
    private String errorMessage;

    /** Thời điểm hoàn tất nhận code và sẵn sàng cho analyzer/build. */
    private Instant fetchedAt;

    /** Thời điểm hết hạn lưu trữ để worker dọn dẹp workspace/archive cũ. */
    private Instant expiresAt;

    /** Danh sách các bước thực thi chi tiết thuộc aggregate SourceSnapshot. */
    private final List<SourceFetchStep> steps;

    /** Thời điểm khởi tạo bản ghi. */
    private final Instant createdAt;

    /** Thời điểm cập nhật gần nhất. */
    private Instant updatedAt;

    /** Version phục vụ optimistic locking. */
    private Long version;

    public SourceSnapshot(UUID id, UUID projectId, String repositoryUrl, String branch,
                          String commitHash, SourceStatus status, String storagePath,
                          Instant createdAt, Instant updatedAt, Long version) {
        this(id, null, projectId, null, null, SourceProvider.GITHUB,
                repositoryUrl, branch, commitHash, null, status, StorageType.LOCAL,
                storagePath, null, null, null, null, null, List.of(),
                createdAt, updatedAt, version);
    }

    public SourceSnapshot(UUID id,
                          UUID sourceRepositoryId,
                          UUID projectId,
                          UUID deploymentId,
                          UUID correlationId,
                          SourceProvider provider,
                          String repositoryUrl,
                          String branch,
                          String commitHash,
                          UUID githubConnectionId,
                          SourceStatus status,
                          StorageType storageType,
                          String storagePath,
                          String archiveChecksum,
                          Long sizeBytes,
                          String errorMessage,
                          Instant fetchedAt,
                          Instant expiresAt,
                          List<SourceFetchStep> steps,
                          Instant createdAt,
                          Instant updatedAt,
                          Long version) {
        this.id = Objects.requireNonNull(id, "Source ID must not be null");
        this.sourceRepositoryId = sourceRepositoryId;
        this.projectId = Objects.requireNonNull(projectId, "Project ID must not be null");
        this.deploymentId = deploymentId;
        this.correlationId = correlationId;
        this.provider = provider != null ? provider : SourceProvider.GITHUB;
        this.repositoryUrl = validateUrl(this.provider, repositoryUrl);
        this.branch = (branch == null || branch.isBlank()) ? "main" : branch.trim();
        this.commitHash = commitHash;
        this.githubConnectionId = githubConnectionId;
        this.status = status != null ? status : SourceStatus.PENDING;
        this.storageType = storageType != null ? storageType : StorageType.LOCAL;
        this.storagePath = storagePath;
        this.archiveChecksum = archiveChecksum;
        this.sizeBytes = sizeBytes;
        this.errorMessage = errorMessage;
        this.fetchedAt = fetchedAt;
        this.expiresAt = expiresAt;
        this.steps = new ArrayList<>(steps != null ? steps : List.of());
        this.createdAt = createdAt != null ? createdAt : Instant.now();
        this.updatedAt = updatedAt != null ? updatedAt : this.createdAt;
        this.version = version != null ? version : 0L;
    }

    public static SourceSnapshot create(UUID projectId, String repositoryUrl, String branch, String commitHash) {
        return create(null, projectId, null, null, SourceProvider.GITHUB, repositoryUrl, branch, commitHash, null);
    }

    public static SourceSnapshot create(UUID sourceRepositoryId,
                                        UUID projectId,
                                        UUID deploymentId,
                                        UUID correlationId,
                                        SourceProvider provider,
                                        String repositoryUrl,
                                        String branch,
                                        String commitHash,
                                        UUID githubConnectionId) {
        return createWithId(UUID.randomUUID(), sourceRepositoryId, projectId, deploymentId, correlationId,
                provider, repositoryUrl, branch, commitHash, githubConnectionId);
    }

    public static SourceSnapshot createWithId(UUID id,
                                              UUID sourceRepositoryId,
                                              UUID projectId,
                                              UUID deploymentId,
                                              UUID correlationId,
                                              SourceProvider provider,
                                              String repositoryUrl,
                                              String branch,
                                              String commitHash,
                                              UUID githubConnectionId) {
        Instant now = Instant.now();
        return new SourceSnapshot(
                id != null ? id : UUID.randomUUID(),
                sourceRepositoryId,
                projectId,
                deploymentId,
                correlationId,
                provider,
                repositoryUrl,
                branch,
                commitHash,
                githubConnectionId,
                SourceStatus.PENDING,
                StorageType.LOCAL,
                null,
                null,
                null,
                null,
                null,
                null,
                List.of(),
                now,
                now,
                0L
        );
    }

    private String validateUrl(SourceProvider provider, String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("Repository URL cannot be empty");
        }
        String trimmed = url.trim();
        if (provider == SourceProvider.GITHUB
                && !trimmed.startsWith("https://github.com/")
                && !trimmed.startsWith("git@github.com:")) {
            throw new IllegalArgumentException("Invalid GitHub repository URL: " + url);
        }
        return trimmed;
    }

    public void startFetching() {
        this.status = SourceStatus.FETCHING;
        this.errorMessage = null;
        this.updatedAt = Instant.now();
    }

    public void markReady(String commitHash, String storagePath) {
        markReady(commitHash, this.storageType, storagePath, null, null, null);
    }

    public void markReady(String commitHash,
                          StorageType storageType,
                          String storagePath,
                          String archiveChecksum,
                          Long sizeBytes,
                          Instant expiresAt) {
        Instant now = Instant.now();
        this.status = SourceStatus.READY;
        if (commitHash != null && !commitHash.isBlank()) {
            this.commitHash = commitHash.trim();
        }
        if (storageType != null) {
            this.storageType = storageType;
        }
        this.storagePath = storagePath;
        this.archiveChecksum = archiveChecksum;
        this.sizeBytes = sizeBytes;
        this.errorMessage = null;
        this.fetchedAt = now;
        this.expiresAt = expiresAt;
        this.updatedAt = now;
    }

    public void markFailed() {
        markFailed("Source fetch failed");
    }

    public void markFailed(String errorMessage) {
        this.status = SourceStatus.FAILED;
        this.errorMessage = errorMessage;
        this.updatedAt = Instant.now();
    }

    public void markExpired() {
        this.status = SourceStatus.EXPIRED;
        this.storagePath = null;
        this.updatedAt = Instant.now();
    }

    public void addStep(SourceFetchStep step) {
        this.steps.add(Objects.requireNonNull(step, "Step must not be null"));
        this.updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getSourceRepositoryId() { return sourceRepositoryId; }
    public UUID getProjectId() { return projectId; }
    public UUID getDeploymentId() { return deploymentId; }
    public UUID getCorrelationId() { return correlationId; }
    public SourceProvider getProvider() { return provider; }
    public String getRepositoryUrl() { return repositoryUrl; }
    public String getBranch() { return branch; }
    public String getCommitHash() { return commitHash; }
    public UUID getGithubConnectionId() { return githubConnectionId; }
    public SourceStatus getStatus() { return status; }
    public StorageType getStorageType() { return storageType; }
    public String getStoragePath() { return storagePath; }
    public String getArchiveChecksum() { return archiveChecksum; }
    public Long getSizeBytes() { return sizeBytes; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getFetchedAt() { return fetchedAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public List<SourceFetchStep> getSteps() { return Collections.unmodifiableList(steps); }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}
