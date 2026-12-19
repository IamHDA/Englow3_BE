package com.englow3.user.service;

import com.englow3.shared.error.NotFoundException;

final class UserNotFound {

    private UserNotFound() {
    }

    /** The signed-in account has no user row. */
    static NotFoundException forSignIn() {
        return new NotFoundException("No user is linked to this sign-in");
    }

    /** A user looked up by id does not exist. */
    static NotFoundException byId() {
        return new NotFoundException("No such user");
    }
}
