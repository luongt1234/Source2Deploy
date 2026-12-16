package com.source2deploy.sourceservice.application.port.output;

import java.nio.file.Path;

public interface GitFetchPort {

    /**
     * Clone/fetch repository về thư mục đích và checkout đúng branch/commit.
     *
     * @return commit SHA thực tế tại HEAD sau khi checkout.
     */
    String fetchRepository(String repositoryUrl, String branch, String commitHash, String accessToken, Path targetDir);
}
