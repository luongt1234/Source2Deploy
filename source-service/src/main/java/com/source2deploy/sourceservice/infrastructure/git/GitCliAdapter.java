package com.source2deploy.sourceservice.infrastructure.git;

import com.source2deploy.sourceservice.application.port.output.GitFetchPort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Adapter thực thi git clone/fetch bằng {@link ProcessBuilder} (không qua shell để tránh Command Injection),
 * kèm các cờ bảo mật chống symlink/file-protocol và timeout.
 */
@Component
public class GitCliAdapter implements GitFetchPort {

    private final long timeoutSeconds;

    public GitCliAdapter(@Value("${source.git.timeout-seconds:120}") long timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public String fetchRepository(String repositoryUrl, String branch, String commitHash, String accessToken, Path targetDir) {
        validateSafeRemoteUrl(repositoryUrl);
        try {
            Files.createDirectories(targetDir.getParent());

            String effectiveBranch = (branch == null || branch.isBlank()) ? "main" : branch.trim();
            List<String> cloneCmd = buildBaseGitCommand(accessToken);
            cloneCmd.add("clone");
            cloneCmd.add("--depth");
            cloneCmd.add("1");
            cloneCmd.add("--single-branch");
            cloneCmd.add("--branch");
            cloneCmd.add(effectiveBranch);
            cloneCmd.add("--");
            cloneCmd.add(repositoryUrl);
            cloneCmd.add(targetDir.toAbsolutePath().toString());

            runGit(cloneCmd, null, accessToken);

            if (commitHash != null && !commitHash.isBlank()) {
                String currentHead = resolveHead(targetDir);
                if (!currentHead.startsWith(commitHash.trim())) {
                    List<String> fetchCommitCmd = buildBaseGitCommand(accessToken);
                    fetchCommitCmd.add("-C");
                    fetchCommitCmd.add(targetDir.toAbsolutePath().toString());
                    fetchCommitCmd.add("fetch");
                    fetchCommitCmd.add("--depth");
                    fetchCommitCmd.add("1");
                    fetchCommitCmd.add("origin");
                    fetchCommitCmd.add(commitHash.trim());
                    runGit(fetchCommitCmd, null, accessToken);

                    runGit(List.of("git", "-C", targetDir.toAbsolutePath().toString(), "checkout", commitHash.trim()),
                            null, accessToken);
                }
            }

            return resolveHead(targetDir);
        } catch (IOException e) {
            throw new IllegalStateException("I/O error while fetching repository: " + e.getMessage(), e);
        }
    }

    private String resolveHead(Path repoDir) {
        String output = runGit(List.of("git", "-C", repoDir.toAbsolutePath().toString(), "rev-parse", "HEAD"),
                null, null);
        return output.trim();
    }

    private List<String> buildBaseGitCommand(String accessToken) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("-c");
        cmd.add("core.symlinks=false");
        cmd.add("-c");
        cmd.add("protocol.file.allow=never");
        if (accessToken != null && !accessToken.isBlank()) {
            String basic = Base64.getEncoder()
                    .encodeToString(("x-access-token:" + accessToken).getBytes(StandardCharsets.UTF_8));
            cmd.add("-c");
            cmd.add("http.extraHeader=AUTHORIZATION: basic " + basic);
        }
        return cmd;
    }

    private String runGit(List<String> command, Path workDir, String secretToMask) {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (workDir != null) {
            pb.directory(workDir.toFile());
        }
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        pb.redirectErrorStream(true);

        try {
            Process process = pb.start();
            String output = readAll(process.getInputStream());
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new IllegalStateException("Git command timed out after " + timeoutSeconds + "s");
            }
            if (process.exitValue() != 0) {
                String safeOutput = maskSecret(output, secretToMask);
                throw new IllegalStateException("Git command failed (exit " + process.exitValue() + "): " + safeOutput);
            }
            return output;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Git command interrupted", e);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to start git process: " + e.getMessage(), e);
        }
    }

    private String readAll(InputStream is) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        is.transferTo(buffer);
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private String maskSecret(String text, String secret) {
        if (text == null || secret == null || secret.isBlank()) {
            return text;
        }
        String basic = Base64.getEncoder()
                .encodeToString(("x-access-token:" + secret).getBytes(StandardCharsets.UTF_8));
        return text.replace(secret, "***").replace(basic, "***");
    }

    private void validateSafeRemoteUrl(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("Repository URL cannot be empty");
        }
        String trimmed = url.trim();
        if (trimmed.startsWith("git@")) {
            return;
        }
        URI uri = URI.create(trimmed);
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("Unsupported repository URL scheme: " + scheme);
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Repository URL missing host");
        }
        try {
            InetAddress addr = InetAddress.getByName(host);
            if (addr.isLoopbackAddress() || addr.isSiteLocalAddress() || addr.isLinkLocalAddress() || addr.isAnyLocalAddress()) {
                throw new IllegalArgumentException("Blocked internal/private repository host: " + host);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot resolve repository host: " + host, e);
        }
    }
}
