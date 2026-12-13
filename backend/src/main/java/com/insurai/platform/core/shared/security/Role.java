package com.insurai.platform.core.shared.security;

/**
 * Anyone with a valid token is a customer unless the staff table says otherwise, or the platform token carries a
 * staff role (see CallerResolver). INVESTIGATOR works suspicious claims but is deliberately not in any of the
 * assess/approve checks: investigating and deciding are different jobs.
 */
public enum Role {
    CUSTOMER,
    AGENT,
    ASSESSOR,
    MANAGER,
    INVESTIGATOR;

    public boolean isStaff() {
        return this != CUSTOMER;
    }

    /** Assessors and managers work claims; agents sell policies. */
    public boolean worksClaims() {
        return this == ASSESSOR || this == MANAGER;
    }

    /** Who may open, work and close an investigation: investigators, and (as the plan says, "limited") assessors and managers. */
    public boolean investigates() {
        return this == INVESTIGATOR || this == ASSESSOR || this == MANAGER;
    }
}
