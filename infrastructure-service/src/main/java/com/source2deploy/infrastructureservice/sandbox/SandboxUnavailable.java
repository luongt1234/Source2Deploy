package com.source2deploy.infrastructureservice.sandbox;

/** Transient Docker/daemon failures must not expose CLI arguments or inspected configuration. */
final class SandboxUnavailable extends RuntimeException {}
