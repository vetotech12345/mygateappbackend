package com.mygateapp.rbac.service;

import com.mygateapp.exception.ApiException;
import com.mygateapp.exception.ErrorCode;
import com.mygateapp.rbac.repository.RoleStore;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** A society always keeps at least one active Society Admin, whichever screen removes one. */
@Component
public class SocietyAdminGuard {

    private final RoleStore store;

    public SocietyAdminGuard(RoleStore store) {
        this.store = store;
    }

    /**
     * Call before {@code userId}'s Society Admin membership stops being active. Changes are serialised per society, so
     * two admins removing each other at the same time cannot both succeed.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void ensureAnotherAdmin(UUID societyId, UUID userId) {
        store.lockSociety(societyId);
        if (store.otherActiveAdmins(societyId, userId) == 0) {
            throw new ApiException(ErrorCode.LAST_SOCIETY_ADMIN);
        }
    }
}
