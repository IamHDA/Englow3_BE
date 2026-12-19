package com.englow3.tutor;

import static org.assertj.core.api.Assertions.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.util.ReflectionTestUtils;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.LearnerFixture;
import com.englow3.support.SignedIn;
import com.englow3.tutor.service.TutorDataService;
import com.englow3.tutor.service.TutorService;
import com.englow3.tutor.service.TutorAccessService;
import com.englow3.tutor.service.TutorReplyWriter;
import com.englow3.tutor.dto.command.SendTutorMessageCommand;
import com.englow3.ai.api.AiJobQueue;

class TutorDataIntegrationTest extends PostgresIntegrationTest {
    @Autowired
    TutorService tutor;
    @Autowired
    TutorAccessService access;
    @Autowired
    TutorDataService data;
    @Autowired
    TutorReplyWriter writer;
    @Autowired
    AiJobQueue jobs;
    @Autowired
    JdbcClient jdbc;

    @AfterEach
    void cleanup() {
        SignedIn.out();
    }

    @Test
    void exportIsOwnedAndPurgeFencesWorkersScrubsJobsAndPreventsOutboxResurrection() {
        var fixture = new LearnerFixture(jdbc);
        UUID user = fixture.learner(), other = fixture.learner();
        SignedIn.as(jdbc, user);
        ReflectionTestUtils.setField(access, "enabled", true);
        UUID key = UUID.randomUUID();
        var command = new SendTutorMessageCommand(null, "Explain articles.", null, key, "GENERAL", false);
        var sent = tutor.send(command);
        assertThat(data.export("MESSAGES", 0).items()).hasSize(2);
        SignedIn.as(jdbc, other);
        assertThat(data.export("MESSAGES", 0).items()).isEmpty();
        SignedIn.as(jdbc, user);
        data.purge();
        writer.storeReply(sent.messages().get(1).id(), 0, "Late provider completion", "test", 1, 1);
        assertThat(data.export("CONVERSATIONS", 0).items()).isEmpty();
        assertThat(data.export("MESSAGES", 0).items()).isEmpty();
        assertThat(jobs.usage(user).used()).isEqualTo(1);
        assertThatThrownBy(() -> tutor.send(command)).hasMessageContaining("deleted Tutor data");
        assertThat(
                jdbc.sql("select count(*) from ai_jobs where requested_by_user_id=:user and input_payload<>'{}'::jsonb")
                        .param("user", user).query(Long.class).single()).isZero();
    }

    @Test
    void deletingOneConversationKeepsTheOthersAndOnlyItsOwnerCanDoIt() {
        var fixture = new LearnerFixture(jdbc);
        UUID user = fixture.learner(), other = fixture.learner();
        SignedIn.as(jdbc, user);
        ReflectionTestUtils.setField(access, "enabled", true);
        var command = new SendTutorMessageCommand(null, "Explain articles.", null, UUID.randomUUID(), "GENERAL", false);
        var doomed = tutor.send(command);
        var kept = tutor
                .send(new SendTutorMessageCommand(null, "Explain tenses.", null, UUID.randomUUID(), "GENERAL", false));
        UUID doomedId = doomed.conversation().id(), doomedAnswer = doomed.messages().get(1).id();

        SignedIn.as(jdbc, other);
        assertThatThrownBy(() -> data.purgeConversation(doomedId)).hasMessageContaining("Conversation not found");
        SignedIn.as(jdbc, user);
        data.purgeConversation(doomedId);
        writer.storeReply(doomedAnswer, 0, "Late provider completion", "test", 1, 1);

        assertThat(jdbc.sql("select id from tutor_conversations where user_id=:user").param("user", user)
                .query(UUID.class).list()).containsExactly(kept.conversation().id());
        assertThat(jdbc.sql("select count(*) from tutor_messages where tutor_conversation_id=:id").param("id", doomedId)
                .query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select input_payload::text from ai_jobs where target_id=:id").param("id", doomedAnswer)
                .query(String.class).single()).isEqualTo("{}");
        assertThat(jdbc.sql("select input_payload::text from ai_jobs where target_id=:id")
                .param("id", kept.messages().get(1).id()).query(String.class).single()).isNotEqualTo("{}");
        assertThat(jobs.usage(user).used()).isEqualTo(2);
        assertThatThrownBy(() -> tutor.send(command)).hasMessageContaining("deleted Tutor data");
        assertThatThrownBy(() -> data.purgeConversation(doomedId)).hasMessageContaining("Conversation not found");
    }
}
