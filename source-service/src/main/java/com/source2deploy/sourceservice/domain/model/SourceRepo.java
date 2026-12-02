package com.source2deploy.sourceservice.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure Java Domain Entity (Aggregate Root) - Đại diện cho repository nguồn được đăng ký/đồng bộ theo Project.
 * Giúp tách thông tin cấu hình tĩnh và cache git mirror khỏi từng lần snapshot ({@link SourceSnapshot}).
 */
public class SourceRepo {

    /** Khóa chính định danh repository trong source-service. */
    private final UUID id;

    /** ID của project bên project-service (tham chiếu logic, không FK cứng giữa các microservice). */
    private final UUID projectId;

    /** Nhà cung cấp mã nguồn (GITHUB, GITLAB, BITBUCKET, ARCHIVE). */
    private final SourceProvider provider;

    /** URL gốc của repository (VD: https://github.com/org/repo.git). */
    private String repositoryUrl;

    /** Nhánh mặc định khi không chỉ định branch lúc fetch (mặc định: main). */
    private String defaultBranch;

    /** ID kết nối OAuth/Git credential bên project-service để lấy token khi clone private repo. */
    private UUID githubConnectionId;

    /** Đường dẫn thư mục bare git mirror cache trên worker để tối ưu git fetch các lần sau. */
    private String mirrorPath;

    /** Commit hash gần nhất đã đồng bộ thành công. */
    private String lastSyncedCommit;

    /** Thời điểm đồng bộ thành công gần nhất. */
    private Instant lastSyncedAt;

    /** Bật/tắt tự động nhận code & kích hoạt deploy khi nhận được webhook push. */
    private boolean autoSyncEnabled;

    /** Trạng thái hoạt động của repository (ACTIVE, DISCONNECTED, ARCHIVED). */
    private SourceRepositoryStatus status;

    /** Thời điểm tạo bản ghi. */
    private final Instant createdAt;

    /** Thời điểm cập nhật gần nhất. */
    private Instant updatedAt;

    /** Version phục vụ optimistic locking. */
    private Long version;

    public SourceRepo(UUID id,
                      UUID projectId,
                      SourceProvider provider,
                      String repositoryUrl,
                      String defaultBranch,
                      UUID githubConnectionId,
                      String mirrorPath,
                      String lastSyncedCommit,
                      Instant lastSyncedAt,
                      boolean autoSyncEnabled,
                      SourceRepositoryStatus status,
                      Instant createdAt,
                      Instant updatedAt,
                      Long version) {
        this.id = Objects.requireNonNull(id, "SourceRepo ID must not be null");
        this.projectId = Objects.requireNonNull(projectId, "Project ID must not be null");
        this.provider = provider != null ? provider : SourceProvider.GITHUB;
        this.repositoryUrl = validateUrl(repositoryUrl);
        this.defaultBranch = (defaultBranch == null || defaultBranch.isBlank()) ? "main" : defaultBranch.trim();
        this.githubConnectionId = githubConnectionId;
        this.mirrorPath = mirrorPath;
        this.lastSyncedCommit = lastSyncedCommit;
        this.lastSyncedAt = lastSyncedAt;
        this.autoSyncEnabled = autoSyncEnabled;
        this.status = status != null ? status : SourceRepositoryStatus.ACTIVE;
        this.createdAt = createdAt != null ? createdAt : Instant.now();
        this.updatedAt = updatedAt != null ? updatedAt : this.createdAt;
        this.version = version != null ? version : 0L;
    }

    public static SourceRepo register(UUID projectId,
                                      SourceProvider provider,
                                      String repositoryUrl,
                                      String defaultBranch,
                                      UUID githubConnectionId,
                                      boolean autoSyncEnabled) {
        Instant now = Instant.now();
        return new SourceRepo(
                UUID.randomUUID(),
                projectId,
                provider,
                repositoryUrl,
                defaultBranch,
                githubConnectionId,
                null,
                null,
                null,
                autoSyncEnabled,
                SourceRepositoryStatus.ACTIVE,
                now,
                now,
                0L
        );
    }

    private String validateUrl(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("Repository URL cannot be empty");
        }
        return url.trim();
    }

    public void recordSync(String commitHash, String mirrorPath) {
        this.lastSyncedCommit = commitHash;
        this.mirrorPath = mirrorPath;
        this.lastSyncedAt = Instant.now();
        this.updatedAt = this.lastSyncedAt;
    }

    public void updateSettings(String repositoryUrl,
                               String defaultBranch,
                               UUID githubConnectionId,
                               boolean autoSyncEnabled) {
        if (repositoryUrl != null && !repositoryUrl.isBlank()) {
            this.repositoryUrl = validateUrl(repositoryUrl);
        }
        if (defaultBranch != null && !defaultBranch.isBlank()) {
            this.defaultBranch = defaultBranch.trim();
        }
        this.githubConnectionId = githubConnectionId;
        this.autoSyncEnabled = autoSyncEnabled;
        if (this.status == SourceRepositoryStatus.DISCONNECTED) {
            this.status = SourceRepositoryStatus.ACTIVE;
        }
        this.updatedAt = Instant.now();
    }

    public void markDisconnected() {
        this.status = SourceRepositoryStatus.DISCONNECTED;
        this.updatedAt = Instant.now();
    }

    public void archive() {
        this.status = SourceRepositoryStatus.ARCHIVED;
        this.autoSyncEnabled = false;
        this.updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getProjectId() { return projectId; }
    public SourceProvider getProvider() { return provider; }
    public String getRepositoryUrl() { return repositoryUrl; }
    public String getDefaultBranch() { return defaultBranch; }
    public UUID getGithubConnectionId() { return githubConnectionId; }
    public String getMirrorPath() { return mirrorPath; }
    public String getLastSyncedCommit() { return lastSyncedCommit; }
    public Instant getLastSyncedAt() { return lastSyncedAt; }
    public boolean isAutoSyncEnabled() { return autoSyncEnabled; }
    public SourceRepositoryStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}
