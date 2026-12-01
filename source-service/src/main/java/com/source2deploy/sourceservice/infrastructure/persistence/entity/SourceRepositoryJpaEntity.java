package com.source2deploy.sourceservice.infrastructure.persistence.entity;

import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceRepositoryStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Bảng {@code source_repositories}: Lưu thông tin cấu hình tĩnh của từng repository nguồn
 * gắn với Project, giúp tái sử dụng bare git mirror cache và cấu hình auto-sync qua webhook.
 */
@Entity
@Table(name = "source_repositories", indexes = {
        @Index(name = "idx_source_repos_project_id", columnList = "project_id"),
        @Index(name = "idx_source_repos_status", columnList = "status")
})
@Getter
@Setter
@NoArgsConstructor
public class SourceRepositoryJpaEntity {

    /** Khóa chính định danh repository trong source_db. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /** ID project bên project-service (tham chiếu logic, không tạo FK vật lý giữa các DB). */
    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    /** Nhà cung cấp mã nguồn (GITHUB, GITLAB, BITBUCKET, ARCHIVE). */
    @Enumerated(EnumType.STRING)
    @Column(name = "provider", nullable = false, length = 30)
    private SourceProvider provider;

    /** URL gốc của repository cần đồng bộ. */
    @Column(name = "repository_url", nullable = false, length = 512)
    private String repositoryUrl;

    /** Nhánh mặc định khi không chỉ định branch cụ thể (mặc định: main). */
    @Column(name = "default_branch", nullable = false, length = 100)
    private String defaultBranch;

    /** ID kết nối Git/OAuth bên project-service dùng để lấy token khi clone private repo. */
    @Column(name = "github_connection_id")
    private UUID githubConnectionId;

    /** Đường dẫn bare git mirror cache trên worker để tối ưu git fetch các lần sau. */
    @Column(name = "mirror_path", length = 512)
    private String mirrorPath;

    /** Mã commit SHA gần nhất đã đồng bộ thành công. */
    @Column(name = "last_synced_commit", length = 64)
    private String lastSyncedCommit;

    /** Thời điểm đồng bộ thành công gần nhất. */
    @Column(name = "last_synced_at")
    private Instant lastSyncedAt;

    /** Cờ bật/tắt tự động nhận code khi có sự kiện push từ webhook. */
    @Column(name = "auto_sync_enabled", nullable = false)
    private boolean autoSyncEnabled;

    /** Trạng thái hoạt động của repository (ACTIVE, DISCONNECTED, ARCHIVED). */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private SourceRepositoryStatus status;

    /** Thời điểm tạo bản ghi. */
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Thời điểm cập nhật bản ghi gần nhất. */
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Cột version phục vụ optimistic locking khi cập nhật đồng thời. */
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    public SourceRepositoryJpaEntity(UUID id,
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
        this.id = id;
        this.projectId = projectId;
        this.provider = provider;
        this.repositoryUrl = repositoryUrl;
        this.defaultBranch = defaultBranch;
        this.githubConnectionId = githubConnectionId;
        this.mirrorPath = mirrorPath;
        this.lastSyncedCommit = lastSyncedCommit;
        this.lastSyncedAt = lastSyncedAt;
        this.autoSyncEnabled = autoSyncEnabled;
        this.status = status;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.version = version;
    }
}
