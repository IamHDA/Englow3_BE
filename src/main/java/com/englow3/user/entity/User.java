package com.englow3.user.entity;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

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
    @Column(name = "purpose", nullable = false)
    @Enumerated(EnumType.STRING)
    private Set<LearningPurpose> learningPurposes = new HashSet<>();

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

    public void selectLearningPurposes(Set<LearningPurpose> purposes) {
        if (purposes.isEmpty()) {
            throw new ConflictException("ONBOARDING_PURPOSE_REQUIRED", "At least one learning purpose is required");
        }
        learningPurposes.clear();
        learningPurposes.addAll(purposes);
    }

    /** Whether the learner is on the certificate branch of onboarding. */
    public boolean aimsAtCertificate() {
        return learningPurposes.contains(LearningPurpose.CERTIFICATE);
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
        if (learningPurposes.isEmpty()) {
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
