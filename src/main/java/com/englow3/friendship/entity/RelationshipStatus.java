package com.englow3.friendship.entity;

/**
 * How a viewer stands with another person, for the "Add friend" button on a learner's wall and wherever else one is
 * shown. Only {@code NONE} offers "Add friend"; a request offers cancel or accept, a friend offers unfriend, and the
 * last two offer nothing at all.
 * <ul>
 * <li>{@code SELF}: the viewer is looking at their own page.</li>
 * <li>{@code NOT_APPLICABLE}: the viewer or the other person is not a learner (staff, or an id that names no account),
 * so no friend action exists between them.</li>
 * </ul>
 */
public enum RelationshipStatus {
    NONE, FRIENDS, REQUEST_SENT, REQUEST_RECEIVED, SELF, NOT_APPLICABLE
}
