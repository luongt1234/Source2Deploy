-- ============================================================================
-- V2: Mở rộng schema cho source-service
-- Gồm: source_repositories, mở rộng bảng sources, source_fetch_steps,
--      source_webhook_deliveries và outbox_events.
-- ============================================================================

-- 1. Bảng quản lý thông tin cấu hình tĩnh & git mirror cache của repository
CREATE TABLE IF NOT EXISTS source_repositories (
    id UUID PRIMARY KEY,                                                -- Khóa chính định danh repository
    project_id UUID NOT NULL,                                           -- ID project bên project-service (tham chiếu logic)
    provider VARCHAR(30) NOT NULL DEFAULT 'GITHUB',                     -- Nhà cung cấp: GITHUB, GITLAB, BITBUCKET, ARCHIVE
    repository_url VARCHAR(512) NOT NULL,                               -- URL gốc của repository
    default_branch VARCHAR(100) NOT NULL DEFAULT 'main',                -- Nhánh mặc định khi fetch
    github_connection_id UUID,                                          -- ID kết nối OAuth/Git bên project-service (private repo)
    mirror_path VARCHAR(512),                                           -- Đường dẫn bare git mirror cache trên worker
    last_synced_commit VARCHAR(64),                                     -- Commit SHA gần nhất đã đồng bộ thành công
    last_synced_at TIMESTAMP WITH TIME ZONE,                            -- Thời điểm đồng bộ thành công gần nhất
    auto_sync_enabled BOOLEAN NOT NULL DEFAULT FALSE,                   -- Bật/tắt tự động nhận code khi có webhook push
    status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',                       -- Trạng thái: ACTIVE, DISCONNECTED, ARCHIVED
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP, -- Thời điểm tạo bản ghi
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP, -- Thời điểm cập nhật gần nhất
    version BIGINT NOT NULL DEFAULT 0,                                  -- Version phục vụ optimistic locking
    CONSTRAINT chk_source_repos_provider CHECK (provider IN ('GITHUB', 'GITLAB', 'BITBUCKET', 'ARCHIVE')),
    CONSTRAINT chk_source_repos_status CHECK (status IN ('ACTIVE', 'DISCONNECTED', 'ARCHIVED'))
);

CREATE INDEX IF NOT EXISTS idx_source_repos_project_id ON source_repositories(project_id);
CREATE INDEX IF NOT EXISTS idx_source_repos_status ON source_repositories(status);

-- 2. Mở rộng bảng sources (từng phiên nhận mã nguồn / SourceSnapshot)
ALTER TABLE sources
    ADD COLUMN IF NOT EXISTS source_repository_id UUID,                   -- FK tới source_repositories.id (nullable nếu fetch ad-hoc)
    ADD COLUMN IF NOT EXISTS deployment_id UUID,                          -- ID phiên deploy bên deployment-service (tham chiếu logic)
    ADD COLUMN IF NOT EXISTS correlation_id UUID,                         -- Correlation ID trace xuyên suốt pipeline
    ADD COLUMN IF NOT EXISTS provider VARCHAR(30) NOT NULL DEFAULT 'GITHUB', -- Nhà cung cấp mã nguồn
    ADD COLUMN IF NOT EXISTS github_connection_id UUID,                   -- ID kết nối Git dùng để xác thực private repo
    ADD COLUMN IF NOT EXISTS storage_type VARCHAR(30) NOT NULL DEFAULT 'LOCAL', -- Nơi lưu trữ: LOCAL, SHARED_VOLUME, S3
    ADD COLUMN IF NOT EXISTS archive_checksum VARCHAR(128),               -- Mã băm SHA-256 của gói archive
    ADD COLUMN IF NOT EXISTS size_bytes BIGINT,                           -- Dung lượng mã nguồn/archive tính bằng byte
    ADD COLUMN IF NOT EXISTS error_message TEXT,                          -- Lý do lỗi chi tiết khi status = FAILED
    ADD COLUMN IF NOT EXISTS fetched_at TIMESTAMP WITH TIME ZONE,         -- Thời điểm tải code thành công
    ADD COLUMN IF NOT EXISTS expires_at TIMESTAMP WITH TIME ZONE;         -- Thời điểm hết hạn lưu trữ để dọn dẹp workspace

ALTER TABLE sources
    ADD CONSTRAINT fk_sources_repository
        FOREIGN KEY (source_repository_id) REFERENCES source_repositories(id) ON DELETE SET NULL,
    ADD CONSTRAINT chk_sources_provider
        CHECK (provider IN ('GITHUB', 'GITLAB', 'BITBUCKET', 'ARCHIVE')),
    ADD CONSTRAINT chk_sources_storage_type
        CHECK (storage_type IN ('LOCAL', 'SHARED_VOLUME', 'S3')),
    ADD CONSTRAINT chk_sources_status
        CHECK (status IN ('PENDING', 'FETCHING', 'READY', 'FAILED', 'EXPIRED'));

CREATE INDEX IF NOT EXISTS idx_sources_deployment_id
    ON sources(deployment_id) WHERE deployment_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_sources_project_commit_status
    ON sources(project_id, commit_hash, status);
CREATE INDEX IF NOT EXISTS idx_sources_expires_at
    ON sources(expires_at) WHERE expires_at IS NOT NULL;

-- 3. Bảng chi tiết từng bước thực thi của một phiên nhận mã nguồn
CREATE TABLE IF NOT EXISTS source_fetch_steps (
    id UUID PRIMARY KEY,                                                -- Khóa chính bước thực thi
    source_id UUID NOT NULL,                                            -- FK tới bảng cha sources(id)
    step_name VARCHAR(50) NOT NULL,                                     -- Tên bước: VALIDATE_URL, RESOLVE_CREDENTIAL, GIT_CLONE, ...
    status VARCHAR(30) NOT NULL,                                        -- Trạng thái bước: PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED
    started_at TIMESTAMP WITH TIME ZONE,                                -- Thời điểm bắt đầu bước
    completed_at TIMESTAMP WITH TIME ZONE,                              -- Thời điểm kết thúc bước
    duration_ms BIGINT,                                                 -- Thời gian chạy bước (ms)
    message TEXT,                                                       -- Log tóm tắt hoặc thông báo lỗi
    CONSTRAINT fk_source_fetch_steps_source
        FOREIGN KEY (source_id) REFERENCES sources(id) ON DELETE CASCADE,
    CONSTRAINT chk_fetch_steps_status
        CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'SKIPPED'))
);

CREATE INDEX IF NOT EXISTS idx_source_fetch_steps_source_id ON source_fetch_steps(source_id);

-- 4. Bảng lưu vết webhook nhận từ Git provider (chống xử lý trùng & audit)
CREATE TABLE IF NOT EXISTS source_webhook_deliveries (
    id UUID PRIMARY KEY,                                                -- Khóa chính bản ghi webhook
    source_repository_id UUID,                                          -- FK tới source_repositories(id) (nullable nếu chưa map được)
    delivery_id VARCHAR(128) NOT NULL,                                  -- Mã delivery duy nhất (VD: X-GitHub-Delivery)
    provider VARCHAR(30) NOT NULL,                                      -- Nhà cung cấp gửi webhook
    event_type VARCHAR(64) NOT NULL,                                    -- Loại sự kiện Git (push, pull_request, ping)
    ref_branch VARCHAR(100),                                            -- Tên nhánh Git nhận từ payload
    commit_hash VARCHAR(64),                                            -- Commit SHA trong sự kiện push
    signature_valid BOOLEAN NOT NULL,                                   -- Kết quả xác thực chữ ký HMAC
    processing_status VARCHAR(30) NOT NULL,                             -- Trạng thái: RECEIVED, PROCESSED, IGNORED, FAILED
    snapshot_id UUID,                                                   -- FK tới sources(id) được tạo từ webhook (nếu có)
    payload_summary TEXT,                                               -- Tóm tắt payload JSON phục vụ debug/audit
    error_message TEXT,                                                 -- Thông báo lỗi hoặc lý do bỏ qua
    received_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP, -- Thời điểm nhận webhook
    CONSTRAINT uq_webhook_delivery_id UNIQUE (delivery_id),
    CONSTRAINT fk_webhook_repository
        FOREIGN KEY (source_repository_id) REFERENCES source_repositories(id) ON DELETE SET NULL,
    CONSTRAINT fk_webhook_snapshot
        FOREIGN KEY (snapshot_id) REFERENCES sources(id) ON DELETE SET NULL,
    CONSTRAINT chk_webhook_provider
        CHECK (provider IN ('GITHUB', 'GITLAB', 'BITBUCKET', 'ARCHIVE')),
    CONSTRAINT chk_webhook_status
        CHECK (processing_status IN ('RECEIVED', 'PROCESSED', 'IGNORED', 'FAILED'))
);

CREATE INDEX IF NOT EXISTS idx_webhook_repo_id ON source_webhook_deliveries(source_repository_id);
CREATE INDEX IF NOT EXISTS idx_webhook_status ON source_webhook_deliveries(processing_status);

-- 5. Bảng Outbox đảm bảo gửi Kafka event tin cậy (Transactional Outbox Pattern)
CREATE TABLE IF NOT EXISTS outbox_events (
    id UUID PRIMARY KEY,                                                -- Khóa chính outbox (eventId)
    aggregate_type VARCHAR(100) NOT NULL,                               -- Loại aggregate (VD: SourceSnapshot)
    aggregate_id UUID NOT NULL,                                         -- ID aggregate phát sinh sự kiện (VD: sources.id)
    event_type VARCHAR(100) NOT NULL,                                   -- Loại sự kiện (VD: SourceFetchedEvent)
    topic VARCHAR(100) NOT NULL,                                        -- Kafka topic đích (VD: source.events)
    payload TEXT NOT NULL,                                              -- Payload JSON của sự kiện
    status VARCHAR(30) NOT NULL DEFAULT 'PENDING',                      -- Trạng thái: PENDING, PUBLISHED, FAILED
    retry_count INT NOT NULL DEFAULT 0,                                 -- Số lần đã thử gửi lại
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP, -- Thời điểm tạo outbox event
    published_at TIMESTAMP WITH TIME ZONE,                              -- Thời điểm gửi Kafka thành công
    CONSTRAINT chk_outbox_status CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED'))
);

CREATE INDEX IF NOT EXISTS idx_outbox_status_created_at ON outbox_events(status, created_at);
CREATE INDEX IF NOT EXISTS idx_outbox_aggregate_id ON outbox_events(aggregate_id);
