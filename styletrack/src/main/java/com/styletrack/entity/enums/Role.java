package com.styletrack.entity.enums;

public enum Role {
    /** Owner — full access to all system features and user/role management. */
    SUPER_ADMIN,
    /** Staff/Manager — administrative access to appointments and assigned admin functions. */
    ADMIN,
    STYLIST,
    /** A salon customer signed in from the mobile app. */
    CUSTOMER;

    /** Back-office logins need an emailed code on top of the password. */
    public boolean requiresLoginOtp() {
        return this != CUSTOMER;
    }

    /** The owner must never be locked out of their own system, and customers are outside this rule. */
    public boolean locksOnFailedLogin() {
        return this == ADMIN || this == STYLIST;
    }
}
