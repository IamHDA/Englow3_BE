package com.englow3.tutor.service;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.tutor.dto.result.TutorMessageResult;
import com.englow3.tutor.entity.TutorMessage;
import com.englow3.tutor.entity.TutorMessageStatus;
import com.englow3.tutor.repository.TutorConversationRepository;
import com.englow3.tutor.repository.TutorMessageRepository;
import com.englow3.user.api.UserDirectory;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class TutorStreamService {
    // Each open stream polls the database; past these limits the client falls back to plain polling.
    private static final int MAX_STREAMS = 64;
    private static final int MAX_STREAMS_PER_USER = 2;
    // Ends just before the controller's 50 s SseEmitter timeout, so the client reconnects with its cursor.
    private static final Duration MAX_STREAM_AGE = Duration.ofSeconds(48);
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);
    // "<revision>:<stream epoch, or - before streaming starts>:<characters the client already has>".
    private static final Pattern CURSOR = Pattern.compile("[0-9]{1,8}:([a-fA-F0-9-]{36}|-):[0-9]{1,8}");

    private final TutorConversationRepository conversationRepo;
    private final TutorMessageRepository messageRepo;
    private final UserDirectory users;
    private final ScheduledExecutorService executor = Executors.newScheduledThreadPool(2);
    private final Map<UUID, Integer> connections = new ConcurrentHashMap<>();
    private final AtomicInteger total = new AtomicInteger();

    public AutoCloseable subscribe(UUID conversationId, UUID messageId, String cursor, Consumer<Event> consumer,
            Runnable finish) {
        // ------------- [1]. The caller owns the message and sent a well-formed cursor -------------
        UUID user = users.requireCurrentUserId();
        conversationRepo.findByIdAndUserId(conversationId, user)
                .orElseThrow(() -> new NotFoundException("TUTOR_CONVERSATION_NOT_FOUND", "Conversation not found"));
        messageRepo.findByIdAndTutorConversationId(messageId, conversationId)
                .orElseThrow(() -> new NotFoundException("TUTOR_MESSAGE_NOT_FOUND", "Message not found"));
        if (cursor != null && !cursor.isEmpty() && !CURSOR.matcher(cursor).matches()) {
            throw new BadRequestException("TUTOR_CURSOR_INVALID", "Invalid stream cursor");
        }

        // ------------- [2]. Take a stream slot, then poll until the reply is finished -------------
        reserveSlot(user);
        Subscription subscription = new Subscription(user, conversationId, messageId, cursor == null ? "" : cursor,
                consumer, finish);
        subscription.start();
        return subscription::close;
    }

    private void reserveSlot(UUID user) {
        // ------------- [1]. Under the global stream limit -------------
        if (total.incrementAndGet() > MAX_STREAMS) {
            total.decrementAndGet();
            throw new ConflictException("TUTOR_STREAM_LIMIT", "Use polling while the stream is busy");
        }
        // ------------- [2]. and under the per-user limit; give the global slot back if not -------------
        try {
            connections.compute(user, (id, count) -> {
                if (count != null && count >= MAX_STREAMS_PER_USER) {
                    throw new ConflictException("TUTOR_STREAM_LIMIT", "Close an extra tutor tab");
                }
                return count == null ? 1 : count + 1;
            });
        } catch (RuntimeException failure) {
            total.decrementAndGet();
            throw failure;
        }
    }

    private void releaseSlot(UUID user) {
        connections.computeIfPresent(user, (id, count) -> count <= 1 ? null : count - 1);
        total.decrementAndGet();
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    public record Event(String type, String id, String delta, TutorMessageResult message) {
    }

    private final class Subscription {
        private final UUID user;
        private final UUID conversationId;
        private final UUID messageId;
        private final Consumer<Event> consumer;
        private final Runnable finish;
        private final long startedAt = System.nanoTime();
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile ScheduledFuture<?> task;
        // Read and written only by poll(); a fixed-delay schedule never runs two polls at once.
        private String cursor;

        Subscription(UUID user, UUID conversationId, UUID messageId, String cursor, Consumer<Event> consumer,
                Runnable finish) {
            this.user = user;
            this.conversationId = conversationId;
            this.messageId = messageId;
            this.cursor = cursor;
            this.consumer = consumer;
            this.finish = finish;
        }

        void start() {
            try {
                consumer.accept(new Event("ping", null, null, null));
                task = executor.scheduleWithFixedDelay(this::poll, 0, POLL_INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
                if (closed.get()) {
                    task.cancel(false);
                }
            } catch (RuntimeException failure) {
                close();
                throw failure;
            }
        }

        void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            ScheduledFuture<?> scheduled = task;
            if (scheduled != null) {
                scheduled.cancel(false);
            }
            releaseSlot(user);
            finish.run();
        }

        private void poll() {
            // ------------- [1]. Stop once closed or too old -------------
            if (closed.get()) {
                return;
            }
            if (System.nanoTime() - startedAt > MAX_STREAM_AGE.toNanos()) {
                close();
                return;
            }
            try {
                // ------------- [2]. The message was deleted: say so and stop -------------
                TutorMessage message = messageRepo.findByIdAndTutorConversationId(messageId, conversationId)
                        .orElse(null);
                if (message == null) {
                    consumer.accept(new Event("gone", null, null, null));
                    close();
                    return;
                }

                // ------------- [3]. Send the new text, then either the final message or a keep-alive -------------
                sendNewText(message);
                if (message.getStatus() != TutorMessageStatus.PENDING) {
                    consumer.accept(new Event("done", cursor, null, TutorMessageResult.of(message)));
                    close();
                } else {
                    consumer.accept(new Event("ping", cursor, null, null));
                }
            } catch (RuntimeException failure) {
                close();
            }
        }

        private void sendNewText(TutorMessage message) {
            // ------------- [1]. A new revision or stream epoch restarts the text: tell the client to clear it
            // -------------
            String epoch = message.getRevision() + ":"
                    + (message.getStreamEpoch() == null ? "-" : message.getStreamEpoch());
            String text = message.getContent() == null ? "" : message.getContent();
            int offset = sentLength(epoch);
            if (offset < 0 || offset > text.length()) {
                offset = 0;
                consumer.accept(new Event("reset", epoch + ":0", "", null));
            }

            // ------------- [2]. Never start between the two UTF-16 halves of an emoji -------------
            if (offset > 0 && offset < text.length() && Character.isLowSurrogate(text.charAt(offset))) {
                offset--;
            }

            // ------------- [3]. Send what the client does not have yet and move the cursor -------------
            String next = epoch + ":" + text.length();
            if (offset < text.length()) {
                consumer.accept(new Event("delta", next, text.substring(offset), null));
            }
            cursor = next;
        }

        /** How many characters of this epoch's text the client has, or -1 if its cursor is for another epoch. */
        private int sentLength(String epoch) {
            if (!cursor.startsWith(epoch + ":")) {
                return -1;
            }
            try {
                return Integer.parseInt(cursor.substring(epoch.length() + 1));
            } catch (NumberFormatException invalid) {
                return 0;
            }
        }
    }
}
