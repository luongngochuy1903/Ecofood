package com.ecofood.app.proposition.service;

import com.ecofood.app.proposition.entity.*;
import com.ecofood.core.enums.*;
import java.time.Instant;

/** A Proposition has no review status of its own — only its effective dates gate it. Plans have no dates. */
public final class PlanAvailability {
    private PlanAvailability() {}

    public static boolean propositionActive(PropositionEntity p, Instant now) {
        return !Boolean.TRUE.equals(p.getDeleted())
                && within(p.getDefinition().startDate(), p.getDefinition().endDate(), now);
    }

    public static boolean active(PropositionEntity p, Plan plan, Instant now) {
        return reason(p, plan, now) == Reason.ACTIVE;
    }

    /** Distinguishes exactly why a Plan isn't sellable right now — see PlanSaleAccess.active's per-reason message. */
    public enum Reason {
        ACTIVE,
        PROPOSITION_DELETED,
        PROPOSITION_NOT_STARTED,
        PROPOSITION_ENDED,
        PLAN_DELETED,
        PLAN_NOT_APPROVED,
        PLAN_SUPERSEDED,
    }

    public static Reason reason(PropositionEntity p, Plan plan, Instant now) {
        if (Boolean.TRUE.equals(p.getDeleted())) return Reason.PROPOSITION_DELETED;
        var d = p.getDefinition();
        if (d.startDate() != null && now.isBefore(d.startDate())) return Reason.PROPOSITION_NOT_STARTED;
        if (d.endDate() != null && !now.isBefore(d.endDate())) return Reason.PROPOSITION_ENDED;
        if (Boolean.TRUE.equals(plan.getDeleted())) return Reason.PLAN_DELETED;
        if (plan.getStatus() != PlanStatusEnum.APPROVED) return Reason.PLAN_NOT_APPROVED;
        boolean superseded = p.getPlans().stream()
                .anyMatch(
                        next ->
                                !Boolean.TRUE.equals(next.getDeleted())
                                        && next.getStatus() == PlanStatusEnum.APPROVED
                                        && plan.getIdAsString().equals(next.getPreviousVersionId()));
        return superseded ? Reason.PLAN_SUPERSEDED : Reason.ACTIVE;
    }

    private static boolean within(Instant start, Instant end, Instant now) {
        return (start == null || !now.isBefore(start)) && (end == null || now.isBefore(end));
    }
}
