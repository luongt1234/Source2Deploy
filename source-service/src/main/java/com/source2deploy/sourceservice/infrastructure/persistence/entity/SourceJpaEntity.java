package com.source2deploy.sourceservice.infrastructure.persistence.entity;

import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceStatus;
import com.source2deploy.sourceservice.domain.model.StorageType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Bảng {@code sources}: Lưu thông tin từng phiên nhận mã nguồn (Source Snapshot)
 * phục vụ một lần phân tích/build/deploy cụ thể.
 */
@Entity
@Table(name = "sources", indexes = {
        @Index(name = "idx_sources_project_id", columnList = "project_id"),
        @Index(name = "idx_sources_status", columnList = "status"),
        @Index(name = "idx_sources_deployment_id", columnList = "deployment_id"),
        @Index(name = "idx_sources_project_commit_status", columnList = "project_id, commit_hash, status")
})
@Getter
@Setter
@NoArgsConstructor
public class SourceJpaEntity {

    /** Khóa chính định danh phiên snapshot mã nguồn. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /** Khóa ngoại tham chiếu tới repository nguồn trong bảng source_repositories (nullable nếu fetch ad-hoc). */
    @Column(name = "source_repository_id")
    private UUID sourceRepositoryId;

    /** ID project bên project-service (tham chiếu logic). */
    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    /** ID phiên deploy bên deployment-service kích hoạt lần lấy code này (nullable). */
    @Column(name = "deployment_id")
    private UUID deploymentId;

    /** Correlation ID dùng để trace xuyên suốt các microservice và Kafka topics. */
    @Column(name = "correlation_id")
    private UUID correlationId;

    /** Nhà cung cấp mã nguồn (GITHUB, GITLAB, BITBUCKET, ARCHIVE). */
    @Enumerated(EnumType.STRING)
    @Column(name = "provider", nullable = false, length = 30)
    private SourceProvider provider;

    /** URL repository được clone/fetch ở phiên này. */
    @Column(name = "repository_url", nullable = false, length = 512)
    private String repositoryUrl;

    /** Nhánh Git được lấy mã nguồn (mặc định: main). */
    @Column(name = "branch", nullable = false, length = 100)
    private String branch;

    /** Mã commit SHA-1/SHA-256 đã checkout thành công. */
    @Column(name = "commit_hash", length = 64)
    private String commitHash;

    /** ID kết nối Git/OAuth bên project-service dùng để xác thực nếu là private repository. */
    @Column(name = "github_connection_id")
    private UUID githubConnectionId;

    /** Trạng thái vòng đời của snapshot (PENDING, FETCHING, READY, FAILED, EXPIRED). */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    private SourceStatus status;

    /** Loại lưu trữ nơi chứa mã nguồn sau khi lấy về (LOCAL, SHARED_VOLUME, S3). */
    @Enumerated(EnumType.STRING)
    @Column(name = "storage_type", nullable = false, length = 30)
    private StorageType storageType;

    /** Đường dẫn thư mục workspace hoặc URI archive trên S3 cho analyzer/build đọc. */
    @Column(name = "storage_path", length = 512)
    private String storagePath;

    /** Mã băm SHA-256 của gói archive nhằm kiểm tra tính toàn vẹn dữ liệu. */
    @Column(name = "archive_checksum", length = 128)
    private String archiveChecksum;

    /** Dung lượng mã nguồn hoặc gói archive tính bằng byte. */
    @Column(name = "size_bytes")
    private Long sizeBytes;

    /** Chi tiết thông điệp lỗi nếu quá trình tải mã nguồn thất bại (status = FAILED). */
    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    /** Thời điểm hoàn tất tải và sẵn sàng sử dụng mã nguồn. */
    @Column(name = "fetched_at")
    private Instant fetchedAt;

    /** Thời điểm hết hạn lưu trữ để job dọn dẹp workspace/archive cũ. */
    @Column(name = "expires_at")
    private Instant expiresAt;

    /** Danh sách các bước thực thi chi tiết (1 SourceSnapshot có nhiều SourceFetchStep). */
    @OneToMany(mappedBy = "source", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    private List<SourceFetchStepJpaEntity> steps = new ArrayList<>();

    /** Thời điểm tạo bản ghi. */
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Thời điểm cập nhật bản ghi gần nhất. */
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Cột version phục vụ optimistic locking. */
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    public SourceJpaEntity(UUID id,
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
                           Instant createdAt,
                           Instant updatedAt,
                           Long version) {
        this.id = id;
        this.sourceRepositoryId = sourceRepositoryId;
        this.projectId = projectId;
        this.deploymentId = deploymentId;
        this.correlationId = correlationId;
        this.provider = provider;
        this.repositoryUrl = repositoryUrl;
        this.branch = branch;
        this.commitHash = commitHash;
        this.githubConnectionId = githubConnectionId;
        this.status = status;
        this.storageType = storageType;
        this.storagePath = storagePath;
        this.archiveChecksum = archiveChecksum;
        this.sizeBytes = sizeBytes;
        this.errorMessage = errorMessage;
        this.fetchedAt = fetchedAt;
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.version = version;
    }
}
