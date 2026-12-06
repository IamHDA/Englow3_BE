package com.englow3.user.entity;

import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import lombok.Getter;

/**
 * Rows are created by the Supabase trigger on auth.users, never by this application - so there is no factory here, only
 * reads and updates.
 */
@Entity
@Table(name = "users")
@org.hibernate.annotations.DynamicUpdate
@Getter
public class User {
    @jakarta.persistence.Version
    private long version;

    @Id
    private UUID id;

    /** Read-only: the database stamps it when the Supabase trigger creates the row. It is the wall's "joined" date. */
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "auth_provider_id", nullable = false, updatable = false)
    private UUID authProviderId;

    @Column(nullable = false, updatable = false)
    private String email;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role;

    @Column(name = "full_name", nullable = false)
    private String fullName;

    @Column(name = "display_name", nullable = false)
    private String displayName;

    @Column(name = "avatar_object_key")
    private String avatarObjectKey;

    @Column(name = "banner_object_key")
    private String bannerObjectKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "gender")
    private Gender gender;

    @Column(name = "birth_date")
    private LocalDate birthDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "onboarding_step", nullable = false)
    private OnboardingStep onboardingStep;

    @ElementCollection
    @CollectionTable(name = "user_learning_purposes", joinColumns = @JoinColumn(name = "user_id"))
    private Set<LearningPurposeChoice> purposeChoices = new HashSet<>();

    @ElementCollection
    @CollectionTable(name = "user_target_skills", joinColumns = @JoinColumn(name = "user_id"))
    @Column(name = "skill", nullable = false)
    @Enumerated(EnumType.STRING)
    private Set<TargetSkill> targetSkills = new HashSet<>();

    protected User() {
    }

    public void changeRole(Role expected, Role replacement) {
        if (role != expected)
            throw new ConflictException("USER_ROLE_CHANGED", "The role changed; reload before editing");
        role = java.util.Objects.requireNonNull(replacement);
    }

    public void changeFullName(String fullName) {
        this.fullName = fullName;
    }

    public void rename(String displayName) {
        this.displayName = displayName;
    }

    public void changeAvatar(String objectKey) {
        this.avatarObjectKey = objectKey;
    }

    public void changeBanner(String objectKey) {
        this.bannerObjectKey = objectKey;
    }

    public void changeGender(Gender gender) {
        this.gender = gender;
    }

    public void changeBirthDate(LocalDate birthDate) {
        this.birthDate = birthDate;
    }

    /**
     * Replaces the learner's purposes. With more than one, the learner names the one that comes first; with one, it is
     * that one. The work purpose comes with the field the learner works in, and only it does; {@link WorkField#OTHER}
     * comes with the learner's own words for it, which no other field takes.
     */
    public void selectLearningPurposes(Set<LearningPurpose> purposes, LearningPurpose primary, WorkField workField,
            String workFieldOther) {
        if (purposes.isEmpty()) {
            throw new ConflictException("ONBOARDING_PURPOSE_REQUIRED", "At least one learning purpose is required");
        }
        LearningPurpose first = primary != null ? primary : purposes.size() == 1 ? purposes.iterator().next() : null;
        if (first == null) {
            throw new BadRequestException("PRIMARY_PURPOSE_REQUIRED",
                    "Choose which of the learning purposes comes first");
        }
        if (!purposes.contains(first)) {
            throw new BadRequestException("PRIMARY_PURPOSE_NOT_SELECTED",
                    "The purpose that comes first must be one of those chosen");
        }
        boolean work = purposes.contains(LearningPurpose.WORK);
        if (work && workField == null) {
            throw new BadRequestException("WORK_FIELD_REQUIRED", "Choose the field you work in");
        }
        if (!work && workField != null) {
            throw new BadRequestException("WORK_FIELD_NOT_APPLICABLE", "A work field goes with the work purpose only");
        }
        String other = workFieldOther == null || workFieldOther.isBlank() ? null : workFieldOther.strip();
        if (workField == WorkField.OTHER && other == null) {
            throw new BadRequestException("WORK_FIELD_OTHER_REQUIRED", "Say which field you work in");
        }
        if (workField != WorkField.OTHER && other != null) {
            throw new BadRequestException("WORK_FIELD_OTHER_NOT_APPLICABLE",
                    "Your own description goes with the \"other\" field only");
        }
        Set<LearningPurposeChoice> choices = new HashSet<>();
        for (LearningPurpose purpose : purposes) {
            boolean isWork = purpose == LearningPurpose.WORK;
            choices.add(new LearningPurposeChoice(purpose, purpose == first, isWork ? workField : null,
                    isWork ? other : null));
        }
        // A new set rather than clear-and-add: Hibernate then deletes the learner's rows and writes the new ones,
        // instead of matching old rows by their values, which a null work field does not do reliably.
        purposeChoices = choices;
    }

    public Set<LearningPurpose> getLearningPurposes() {
        Set<LearningPurpose> purposes = EnumSet.noneOf(LearningPurpose.class);
        purposeChoices.forEach(choice -> purposes.add(choice.purpose()));
        return purposes;
    }

    /** The purpose that comes first; empty before any is chosen, and for a choice saved before V127 asked for one. */
    public Optional<LearningPurpose> primaryLearningPurpose() {
        return purposeChoices.stream().filter(LearningPurposeChoice::primary).map(LearningPurposeChoice::purpose)
                .findFirst();
    }

    /** The field a learner who studies for work is in; null without the work purpose. */
    public WorkField workField() {
        return workChoice().map(LearningPurposeChoice::workField).orElse(null);
    }

    /** The learner's own words for an {@link WorkField#OTHER} field; null otherwise. */
    public String workFieldOther() {
        return workChoice().map(LearningPurposeChoice::workFieldOther).orElse(null);
    }

    private Optional<LearningPurposeChoice> workChoice() {
        return purposeChoices.stream().filter(choice -> choice.purpose() == LearningPurpose.WORK).findFirst();
    }

    /** Whether the learner is on the certificate branch of onboarding. */
    public boolean aimsAtCertificate() {
        return getLearningPurposes().contains(LearningPurpose.CERTIFICATE);
    }

    /** An empty set means "I don't know yet" - a legitimate answer. */
    public void selectTargetSkills(Set<TargetSkill> skills) {
        targetSkills.clear();
        targetSkills.addAll(skills);
    }

    /**
     * The step is a resume pointer, not a state machine - the flow branches, so the service decides what comes next.
     */
    public void moveTo(OnboardingStep step) {
        // A finished onboarding stays finished. The steps can be answered again - to change a goal, say - but that is
        // an edit, not a trip back through the flow: moving a completed learner back to LEARNING_GOAL reopened the
        // onboarding popup on every page.
        if (onboardingStep == OnboardingStep.COMPLETED) {
            return;
        }
        this.onboardingStep = step;
    }

    public void completeOnboarding(CertificateLevel currentLevel, boolean certificatePurposeSelected,
            CertificateType certificateType) {
        if (purposeChoices.isEmpty()) {
            throw new ConflictException("ONBOARDING_PURPOSE_REQUIRED", "At least one learning purpose is required");
        }
        if (currentLevel == null) {
            throw new ConflictException("ONBOARDING_LEVEL_REQUIRED",
                    "Current level must be known before finishing onboarding");
        }
        if (certificatePurposeSelected && certificateType == null) {
            throw new ConflictException("ONBOARDING_CERTIFICATE_TARGET_REQUIRED",
                    "A certificate learner must pick which certificate to aim for");
        }
        this.onboardingStep = OnboardingStep.COMPLETED;
    }
}
