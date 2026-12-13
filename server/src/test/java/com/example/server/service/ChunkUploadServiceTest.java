package com.example.server.service;

import com.example.server.exception.BusinessException;
import com.example.server.utils.MinioUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RReadWriteLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.io.InputStream;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChunkUploadServiceTest {
    private final String uploadId = UUID.randomUUID().toString();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
    private final RedissonClient redisson = mock(RedissonClient.class);
    private final MinioUtils minio = mock(MinioUtils.class);
    private final MediaService media = mock(MediaService.class);
    private final RLock reader = mock(RLock.class);
    private final RLock writer = mock(RLock.class);
    private final RLock chunkLock = mock(RLock.class);
    private final ChunkUploadService service = new ChunkUploadService(redis, redisson, minio, media);

    @BeforeEach
    void setUp() {
        RReadWriteLock session = mock(RReadWriteLock.class);
        when(redisson.getReadWriteLock(anyString())).thenReturn(session);
        when(session.readLock()).thenReturn(reader);
        when(session.writeLock()).thenReturn(writer);
        when(reader.tryLock()).thenReturn(true);
        when(reader.isHeldByCurrentThread()).thenReturn(true);
        when(redisson.getLock(anyString())).thenReturn(chunkLock);
        when(chunkLock.tryLock()).thenReturn(true);
        when(chunkLock.isHeldByCurrentThread()).thenReturn(true);
        when(redis.opsForHash().entries("upload:chunked:" + uploadId))
                .thenReturn(Map.of("filename", "lesson.mp4", "userId", "7", "totalChunks", "1", "totalBytes", "3"));
    }

    @Test
    void rejectsDeclaredSizeThatDoesNotMatchChunkCount() {
        assertThrows(IllegalArgumentException.class, () -> service.initialize("lesson.mp4", 2, 7L, 3L));
        verifyNoInteractions(minio);
    }

    @Test
    void rejectsTruncatedChunkBeforeWritingStorage() {
        assertThrows(IllegalArgumentException.class, () -> service.uploadChunk(uploadId, 0, 1,
                new MockMultipartFile("file", new byte[] {1, 2}), 7L));
        verifyNoInteractions(minio);
        verify(reader).unlock();
        verify(chunkLock).unlock();
    }

    @Test
    void rejectsWrongChecksumBeforeWritingStorage() {
        assertThrows(IllegalArgumentException.class, () -> service.uploadChunk(uploadId, 0, 1,
                new MockMultipartFile("file", new byte[] {1, 2, 3}), 7L, "0".repeat(64)));
        verifyNoInteractions(minio);
    }

    @Test
    void acceptsValidChecksumAndRecordsProgressOnlyAfterStorageSucceeds() throws Exception {
        byte[] bytes = {1, 2, 3};
        String checksum = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        service.uploadChunk(uploadId, 0, 1, new MockMultipartFile("file", bytes), 7L, checksum);
        var sets = redis.opsForSet();
        var ordered = inOrder(minio, sets);
        ordered.verify(minio).uploadObject(eq("chunk-uploads/" + uploadId + "/part-0"),
                any(InputStream.class), eq(3L), eq("application/octet-stream"));
        ordered.verify(sets).add("upload:chunked:" + uploadId + ":parts", "0");
    }

    @Test
    void rejectsWrongIndexesEvenWhenTheNumberOfPartsMatches() {
        when(writer.tryLock()).thenReturn(true);
        when(writer.isHeldByCurrentThread()).thenReturn(true);
        when(redis.opsForSet().members("upload:chunked:" + uploadId + ":parts"))
                .thenReturn(java.util.Set.of("9"));
        assertThrows(BusinessException.class, () -> service.complete(uploadId, 7L));
        verifyNoInteractions(minio);
        verify(writer).unlock();
    }

    @Test
    void doesNotOverwriteAcknowledgedChunk() throws Exception {
        when(redis.opsForSet().isMember("upload:chunked:" + uploadId + ":parts", "0")).thenReturn(true);
        service.uploadChunk(uploadId, 0, 1, new MockMultipartFile("file", new byte[] {1, 2, 3}), 7L);
        verifyNoInteractions(minio);
        verify(chunkLock).unlock();
    }

    @Test
    void storageFailureDoesNotMarkChunkAsCompleted() throws Exception {
        when(minio.uploadObject(anyString(), any(InputStream.class), anyLong(), anyString()))
                .thenThrow(new IllegalStateException("storage unavailable"));
        assertThrows(IllegalStateException.class, () -> service.uploadChunk(uploadId, 0, 1,
                new MockMultipartFile("file", new byte[] {1, 2, 3}), 7L));
        verify(redis.opsForSet(), never()).add(anyString(), any(String[].class));
        verify(reader).unlock();
    }

    @Test
    void mergingRejectsNewChunkWrites() {
        when(reader.tryLock()).thenReturn(false);
        assertThrows(BusinessException.class, () -> service.uploadChunk(uploadId, 0, 1,
                new MockMultipartFile("file", new byte[] {1, 2, 3}), 7L));
        verifyNoInteractions(minio);
    }

    @Test
    void activeChunkWritesPreventMerge() {
        when(writer.tryLock()).thenReturn(false);
        assertThrows(BusinessException.class, () -> service.complete(uploadId, 7L));
        verifyNoInteractions(minio);
    }
}
