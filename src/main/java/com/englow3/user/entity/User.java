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
import java.util.Objects;
import org.hibernate.annotations.DynamicUpdate;

@Entity
@Table(name = "users")
@DynamicUpdate
@Getter
public class User {
    @Id
    private UUID id;

    @Column(name = "tour_completed_at")
    private Instant tourCompletedAt;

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
        if (role != replacement)
            tourCompletedAt = null;
        role = Objects.requireNonNull(replacement);
    }

    public void completeTour(Instant now) {
        if (tourCompletedAt == null)
            tourCompletedAt = now;
    }

    public boolean hasCompletedTour() {
        return tourCompletedAt != null;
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

    public void selectLearningPurposes(Set<LearningPurpose> purposes, LearningPurpose primary) {
        // ------------- [1]. Work out which purpose comes first -------------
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
        // ------------- [2]. Replace the chosen purposes -------------
        Set<LearningPurposeChoice> choices = new HashSet<>();
        purposes.forEach(purpose -> choices.add(new LearningPurposeChoice(purpose, purpose == first)));
        purposeChoices = choices;
    }

    public Set<LearningPurpose> getLearningPurposes() {
        Set<LearningPurpose> purposes = EnumSet.noneOf(LearningPurpose.class);
        purposeChoices.forEach(choice -> purposes.add(choice.purpose()));
        return purposes;
    }

    public Optional<LearningPurpose> primaryLearningPurpose() {
        return purposeChoices.stream().filter(LearningPurposeChoice::primary).map(LearningPurposeChoice::purpose)
                .findFirst();
    }

    public boolean aimsAtCertificate() {
        return getLearningPurposes().contains(LearningPurpose.CERTIFICATE);
    }

    public void selectTargetSkills(Set<TargetSkill> skills) {
        targetSkills.clear();
        targetSkills.addAll(skills);
    }

    public void moveTo(OnboardingStep step) {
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
