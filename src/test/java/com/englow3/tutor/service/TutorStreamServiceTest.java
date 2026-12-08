package com.englow3.tutor.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.tutor.entity.TutorConversation;
import com.englow3.tutor.entity.TutorMessage;
import com.englow3.tutor.entity.TutorMessageRole;
import com.englow3.tutor.entity.TutorMessageStatus;
import com.englow3.tutor.repository.TutorConversationRepository;
import com.englow3.tutor.repository.TutorMessageRepository;
import com.englow3.user.api.UserDirectory;

/** What a client watching a tutor reply receives, and how many of those watches one user may hold. */
class TutorStreamServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID CONVERSATION = UUID.randomUUID();
    private static final UUID MESSAGE = UUID.randomUUID();
    private static final UUID EPOCH = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final TutorConversationRepository conversations = mock(TutorConversationRepository.class);
    private final TutorMessageRepository messages = mock(TutorMessageRepository.class);
    private final UserDirectory users = mock(UserDirectory.class);
    private final TutorMessage message = mock(TutorMessage.class);
    private final TutorStreamService service = new TutorStreamService(conversations, messages, users);

    TutorStreamServiceTest() {
        when(users.requireCurrentUserId()).thenReturn(USER);
        when(conversations.findByIdAndUserId(CONVERSATION, USER))
                .thenReturn(Optional.of(mock(TutorConversation.class)));
        when(messages.findByIdAndTutorConversationId(MESSAGE, CONVERSATION)).thenReturn(Optional.of(message));
        when(message.getRole()).thenReturn(TutorMessageRole.values()[0]);
        when(message.getRevision()).thenReturn(1);
        when(message.getStreamEpoch()).thenReturn(EPOCH);
    }

    @AfterEach
    void stop() {
        service.shutdown();
    }

    private List<TutorStreamService.Event> watchUntilFinished(String cursor) throws Exception {
        List<TutorStreamService.Event> events = new CopyOnWriteArrayList<>();
        CountDownLatch finished = new CountDownLatch(1);
        service.subscribe(CONVERSATION, MESSAGE, cursor, events::add, finished::countDown);
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        return events;
    }

    @Test
    void sendsTheWholeFinishedReplyToAClientWithNoCursor() throws Exception {
        when(message.getContent()).thenReturn("Use an.");
        when(message.getStatus()).thenReturn(TutorMessageStatus.READY);

        var events = watchUntilFinished("");

        assertThat(events).extracting(TutorStreamService.Event::type).containsExactly("ping", "reset", "delta", "done");
        assertThat(events.get(2).delta()).isEqualTo("Use an.");
        assertThat(events.get(3).id()).isEqualTo("1:" + EPOCH + ":7");
    }

    @Test
    void sendsOnlyTheTextAfterTheCursorOfTheSameEpoch() throws Exception {
        when(message.getContent()).thenReturn("Use an.");
        when(message.getStatus()).thenReturn(TutorMessageStatus.READY);

        var events = watchUntilFinished("1:" + EPOCH + ":4");

        assertThat(events).extracting(TutorStreamService.Event::type).containsExactly("ping", "delta", "done");
        assertThat(events.get(1).delta()).isEqualTo("an.");
    }

    /** Cutting between the two halves of an emoji would hand the client half a character. */
    @Test
    void neverStartsADeltaInsideAnEmoji() throws Exception {
        when(message.getContent()).thenReturn("Hi 😀");
        when(message.getStatus()).thenReturn(TutorMessageStatus.READY);

        var events = watchUntilFinished("1:" + EPOCH + ":4");

        assertThat(events.get(1).delta()).isEqualTo("😀");
    }

    @Test
    void tellsTheClientWhenTheMessageWasDeleted() throws Exception {
        when(messages.findByIdAndTutorConversationId(MESSAGE, CONVERSATION)).thenReturn(Optional.of(message),
                Optional.empty());

        var events = watchUntilFinished("");

        assertThat(events).extracting(TutorStreamService.Event::type).containsExactly("ping", "gone");
    }

    @Test
    void rejectsACursorItDidNotWrite() {
        assertThatThrownBy(() -> service.subscribe(CONVERSATION, MESSAGE, "abc", e -> {
        }, () -> {
        })).isInstanceOf(BadRequestException.class);
    }

    @Test
    void letsOneUserHoldTwoStreamsAndFreesTheSlotOnClose() throws Exception {
        when(message.getStatus()).thenReturn(TutorMessageStatus.PENDING);
        AutoCloseable first = service.subscribe(CONVERSATION, MESSAGE, "", e -> {
        }, () -> {
        });
        AutoCloseable second = service.subscribe(CONVERSATION, MESSAGE, "", e -> {
        }, () -> {
        });

        assertThatThrownBy(() -> service.subscribe(CONVERSATION, MESSAGE, "", e -> {
        }, () -> {
        })).isInstanceOf(ConflictException.class);

        first.close();
        second.close();
        service.subscribe(CONVERSATION, MESSAGE, "", e -> {
        }, () -> {
        }).close();
    }
}
