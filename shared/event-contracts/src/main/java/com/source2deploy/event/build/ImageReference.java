package com.source2deploy.event.build;

public final class ImageReference {
    private ImageReference() {}

    public static String resolve(String repository, String tag, String digest) {
        if (repository != null
                && !repository.isBlank()
                && digest != null
                && digest.matches("sha256:[a-f0-9]{64}")) {
            return repository + "@" + digest;
        }
        // Older producers stored repository:tag as a single field.
        if (tag != null && tag.contains(":")) return tag;
        if (digest != null
                && digest.startsWith("simulated:")
                && repository != null
                && tag != null) {
            return repository + ":" + tag;
        }
        throw new IllegalArgumentException("Missing verified image reference");
    }
}
