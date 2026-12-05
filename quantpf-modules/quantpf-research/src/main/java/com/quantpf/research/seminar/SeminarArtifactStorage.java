package com.quantpf.research.seminar;

/** Storage port for private, bounded reads. The object key is taken from a verified artifact, never the request. */
public interface SeminarArtifactStorage {
    byte[] read(long ossId, String objectKey, int expectedBytes);

    /** Stages a content-addressed object. Metadata registration belongs to the caller's final DB transaction. */
    Staged stage(String objectKey, byte[] bytes, String mime);

    /** No network I/O. Called in the same transaction as the artifact and its draft-link insert. */
    void register(long ossId, long owner, Staged staged);

    record Staged(String service, String key, String url, String mime, int size) {}
}
