package com.tutorials.kafka.producer;

import com.tutorials.kafka.broker.Errors;
import com.tutorials.kafka.core.Lz;
import com.tutorials.kafka.core.Message;
import com.tutorials.kafka.core.TopicPartition;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Records for one partition that travel and are retried together.
 *
 * @author Animesh Kumar Dubey
 */
public final class Batch {

    /** Fixed batch header size in bytes (offsets, CRC, producer id, epoch, sequence, count). */
    public static final int HEADER = 61;

    final long id;
    final TopicPartition tp;
    final List<Message> messages = new ArrayList<>();
    final List<Object> tags = new ArrayList<>();
    final long createdMicros;
    int bytes = HEADER;
    int attempts;
    int firstSeq = -1;
    long producerId = -1;
    long retryAtMicros;
    boolean closed;
    int wireBytes = -1;
    long sendIndex = -1;
    /** No earlier batch of the partition had an open outcome when this one was last sent. */
    boolean sentAsOldest;
    Errors lastError;

    Batch(long id, TopicPartition tp, long createdMicros) {
        this.id = id;
        this.tp = tp;
        this.createdMicros = createdMicros;
    }

    void add(Message m, Object tag) {
        messages.add(m);
        tags.add(tag);
        bytes += m.sizeBytes();
    }

    /** @return batch id, unique per producer */
    public long id() {
        return id;
    }

    /** @return the partition */
    public TopicPartition tp() {
        return tp;
    }

    /** @return the records (read-only) */
    public List<Message> messages() {
        return Collections.unmodifiableList(messages);
    }

    /** @return the caller's tag for each record, in order */
    public List<Object> tags() {
        return Collections.unmodifiableList(tags);
    }

    /** @return records */
    public int size() {
        return messages.size();
    }

    /** @return uncompressed bytes, header included */
    public int bytes() {
        return bytes;
    }

    /** @return when the first record was added */
    public long createdMicros() {
        return createdMicros;
    }

    /** @return send attempts so far */
    public int attempts() {
        return attempts;
    }

    /** @return sequence number of the first record (idempotent producer), or -1 */
    public int firstSeq() {
        return firstSeq;
    }

    /** @return id that {@link #firstSeq} counts for (idempotent producer), or -1 */
    public long producerId() {
        return producerId;
    }

    /**
     * Bytes on the wire: the header plus the records, compressed as one block if asked.
     * Computed once, when the batch is first sent.
     *
     * @param compress compress the records
     * @return bytes
     */
    public int wireBytes(boolean compress) {
        if (wireBytes < 0) {
            if (!compress) {
                wireBytes = bytes;
            } else {
                ByteArrayOutputStream raw = new ByteArrayOutputStream(bytes);
                for (Message m : messages) {
                    byte[] k = m.key() == null ? new byte[0] : m.key().getBytes(StandardCharsets.UTF_8);
                    byte[] v = m.value() == null ? new byte[0] : m.value().getBytes(StandardCharsets.UTF_8);
                    raw.write(k.length);
                    raw.writeBytes(k);
                    raw.write(v.length & 0xff);
                    raw.write(v.length >>> 8);
                    raw.writeBytes(v);
                    for (int i = 0; i < 12; i++) { // the record's offset and timestamp deltas, lengths
                        raw.write(0);
                    }
                }
                wireBytes = HEADER + Lz.compress(raw.toByteArray()).length;
            }
        }
        return wireBytes;
    }
}
