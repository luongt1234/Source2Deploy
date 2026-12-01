package com.source2deploy.sourceservice.domain.model;

/**
 * Nhà cung cấp / nguồn gốc của mã nguồn.
 */
public enum SourceProvider {
    /** Repository trên GitHub (HTTPS hoặc SSH). */
    GITHUB,
    /** Repository trên GitLab. */
    GITLAB,
    /** Repository trên Bitbucket. */
    BITBUCKET,
    /** Gói mã nguồn được upload trực tiếp (VD: file .zip / .tar.gz). */
    ARCHIVE
}
