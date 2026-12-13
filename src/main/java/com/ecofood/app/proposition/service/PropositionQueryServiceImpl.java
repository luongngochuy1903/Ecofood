package com.ecofood.app.proposition.service;

import com.ecofood.app.proposition.entity.*;
import com.ecofood.app.proposition.repository.PropositionRepository;
import com.ecofood.core.client.CoreProductProcessClient;
import com.ecofood.core.client.CoreProductQueryClient;
import com.ecofood.core.dto.*;
import com.ecofood.core.enums.*;
import com.ecofood.core.service.PropositionQueryService;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PropositionQueryServiceImpl implements PropositionQueryService {
    private static final Logger log = LoggerFactory.getLogger(PropositionQueryServiceImpl.class);

    private final PropositionRepository repository;
    private final PropositionAccess access;
    private final PropositionMapper mapper;
    private final PropositionParties parties;
    private final PropositionCurrencies currencies;
    private final CoreProductQueryClient products;
    private final CoreProductProcessClient productProcesses;

    @Override
    public Page<PropositionResponse> list(String search, Pageable page) {
        long t0 = System.nanoTime();
        var actor = access.current();
        page(page);
        var scope = List.copyOf(actor.readScope());
        var candidates =
                actor.enterprise()
                        ? repository.findByEnterpriseIdInAndDeletedFalse(
                                actor.enterpriseReadScope().stream().map(ObjectId::new).toList())
                        : actor.platform()
                                ? repository.findByDeletedFalse()
                                : repository
                                        .findByDefinitionDistributionPartnerIdsInOrDefinitionBrandIdInOrPlansTenantIdsIn(
                                                scope, scope, scope);
        long t1 = System.nanoTime();
        var needle = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        var result =
                candidates.stream()
                        .filter(p -> access.canRead(actor, p))
                        .filter(
                                p ->
                                        needle.isBlank()
                                                || p.getDefinition()
                                                        .name()
                                                        .toLowerCase(Locale.ROOT)
                                                        .contains(needle))
                        .sorted(
                                Comparator.comparing(
                                                PropositionEntity::getUpdatedAt,
                                                Comparator.nullsLast(Comparator.reverseOrder()))
                                        .thenComparing(PropositionEntity::getIdAsString))
                        .toList();
        long t2 = System.nanoTime();
        int from = (int) Math.min(page.getOffset(), result.size()),
                to = Math.min(from + page.getPageSize(), result.size());
        var pageRows = result.subList(from, to);
        // Batch-resolve every Plan's content in 2 queries total instead of one
        // CoreProductProcessClient.get() call per Plan — a list page can hold
        // many Propositions, each with several Plans. Fetches a plan's
        // content even where it ends up not being visible to this actor;
        // harmless over-fetch, simpler than threading visibility through here.
        var planIds =
                pageRows.stream()
                        .flatMap(p -> p.getPlans().stream())
                        .map(Plan::getIdAsString)
                        .toList();
        var contentByPlanId = productProcesses.getAll(planIds);
        long t3 = System.nanoTime();
        // Batch-resolve each distinct owner Tenant's eligible distribution
        // partners once per request instead of once per Proposition —
        // PropositionParties.directoryPartners() fetches every Tenant, then
        // one more scope query per Tenant, so repeating it per Proposition on
        // a page is the dominant cost of this endpoint otherwise.
        var directoryPartnersByOwnerId =
                pageRows.stream()
                        .map(p -> p.getOwningTenantId().toHexString())
                        .distinct()
                        .collect(
                                Collectors.toMap(
                                        ownerId -> ownerId, parties::directoryPartnersForOwner));
        long t4 = System.nanoTime();
        var content =
                pageRows.stream()
                        .map(p -> mapper.response(p, actor, contentByPlanId, directoryPartnersByOwnerId))
                        .toList();
        long t5 = System.nanoTime();
        log.info(
                "Proposition list timing: candidates={}ms (n={}) filter+sort={}ms (n={}) "
                        + "planContentBatch={}ms (plans={}) directoryPartnersBatch={}ms (owners={}) "
                        + "mapping={}ms (rows={}) total={}ms",
                ms(t0, t1),
                candidates.size(),
                ms(t1, t2),
                result.size(),
                ms(t2, t3),
                planIds.size(),
                ms(t3, t4),
                directoryPartnersByOwnerId.size(),
                ms(t4, t5),
                pageRows.size(),
                ms(t0, t5));
        return new PageImpl<>(content, page, result.size());
    }

    private static long ms(long fromNanos, long toNanos) {
        return (toNanos - fromNanos) / 1_000_000;
    }

    @Override
    public PropositionResponse getById(String id) {
        var actor = access.current();
        var p = load(id);
        access.read(actor, p);
        return mapper.response(p, actor);
    }

    @Override
    public PlanResponse getPlan(String id, String planId) {
        var p = getById(id);
        return p.plans().stream()
                .filter(plan -> plan.id().equals(planId))
                .findFirst()
                .orElseThrow(() -> PropositionAccess.error(HttpStatus.NOT_FOUND, "Plan not found"));
    }

    /**
     * Same visibility rule PropositionMapper.response() already applies to
     * p.plans() (owner sees every Plan, a non-owner only the ones touching
     * their own scope) — paginated/searched/sorted in memory, since a
     * Proposition's Plans are an embedded list, not their own Mongo
     * collection. Same "/{resource}/directory" endpoint shape as every
     * other directory in this platform (see TenantController), just backed
     * differently given the data model.
     */
    @Override
    public PageResponse<PlanResponse> planDirectory(String id, int page, int size, String sort, String search) {
        var actor = access.current();
        var p = load(id);
        access.read(actor, p);
        var needle = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        var all =
                p.getPlans().stream()
                        .filter(plan -> access.visiblePlan(actor, p, plan))
                        .map(plan -> mapper.plan(p, plan, actor))
                        .filter(
                                row ->
                                        needle.isBlank()
                                                || (row.name() != null
                                                        && row.name().toLowerCase(Locale.ROOT).contains(needle))
                                                || (row.code() != null
                                                        && row.code().toLowerCase(Locale.ROOT).contains(needle)))
                        .sorted(planDirectorySort(sort))
                        .toList();
        int pageSize = Math.min(Math.max(size, 1), 100);
        int from = Math.min(page * pageSize, all.size()), to = Math.min(from + pageSize, all.size());
        return PageResponse.<PlanResponse>builder()
                .content(all.subList(from, to))
                .page(page)
                .size(pageSize)
                .totalElements(all.size())
                .totalPages((int) Math.ceil(all.size() / (double) pageSize))
                .build();
    }

    private Comparator<PlanResponse> planDirectorySort(String sort) {
        var parts = (sort == null || sort.isBlank() ? "name,asc" : sort).split(",", 2);
        String field = parts[0].trim();
        boolean descending = parts.length > 1 && parts[1].trim().equalsIgnoreCase("desc");
        Comparator<PlanResponse> comparator =
                switch (field) {
                    case "code" -> Comparator.comparing(
                            PlanResponse::code, Comparator.nullsLast(Comparator.naturalOrder()));
                    case "status" -> Comparator.comparing(
                            p -> p.status() == null ? "" : p.status().name());
                    case "updatedAt" -> Comparator.comparing(
                            PlanResponse::updatedAt, Comparator.nullsLast(Comparator.naturalOrder()));
                    default -> Comparator.comparing(
                            PlanResponse::name, Comparator.nullsLast(Comparator.naturalOrder()));
                };
        return descending ? comparator.reversed() : comparator;
    }

    @Override
    public PropositionOptionsResponse options() {
        var actor = access.current();
        if (!actor.enterprise())
            return new PropositionOptionsResponse(
                    false, List.of(), List.of(), "USD", List.of("USD"));
        var policy = currencies.settings(new ObjectId(actor.tenant().enterpriseId()));
        return new PropositionOptionsResponse(
                true,
                parties.linked(actor.tenant(), PartnerTypeEnum.BRAND),
                parties.directoryPartners(actor.tenant()),
                currencies.tenantCurrency(new ObjectId(actor.tenant().id())),
                policy.availableCurrencies());
    }

    @Override
    public PropositionCurrencySettingsResponse currencySettings() {
        var actor = access.enterprise();
        var stored = currencies.settings(new ObjectId(actor.tenant().enterpriseId()));
        // Currency is not chosen: new Propositions and Plans always take the Tenant's own.
        return new PropositionCurrencySettingsResponse(stored.revision(), stored.availableCurrencies(),
                currencies.tenantCurrency(new ObjectId(actor.tenant().id())));
    }

    @Override
    public Page<ApprovedProductProcessReference> approvedProcesses(
            String search, Pageable pageable) {
        access.enterprise();
        page(pageable);
        var result = new ArrayList<ApprovedProductProcessReference>();
        int next = 0;
        Page<ProductResponse> batch;
        do {
            batch = products.list(search, null, null, PageRequest.of(next++, 100));
            for (var product : batch.getContent())
                for (var process : products.processes(product.id()))
                    if (process.status() == ProductStatusEnum.APPROVED)
                        result.add(
                                new ApprovedProductProcessReference(
                                        product.id(),
                                        process.version(),
                                        process.id(),
                                        process.definition()
                                                .processElementAttribute()
                                                .get(0)
                                                .productName(),
                                        process));
        } while (next < batch.getTotalPages());
        int from = (int) Math.min(pageable.getOffset(), result.size()),
                to = Math.min(from + pageable.getPageSize(), result.size());
        return new PageImpl<>(result.subList(from, to), pageable, result.size());
    }

    private void page(Pageable page) {
        if (page.isUnpaged() || page.getPageSize() > 100)
            throw PropositionAccess.error(
                    HttpStatus.BAD_REQUEST, "Page size must be between 1 and 100");
    }

    private PropositionEntity load(String id) {
        if (id == null || !ObjectId.isValid(id))
            throw PropositionAccess.error(HttpStatus.NOT_FOUND, "Proposition not found");
        return repository
                .findById(new ObjectId(id))
                .filter(p -> !Boolean.TRUE.equals(p.getDeleted()))
                .orElseThrow(
                        () ->
                                PropositionAccess.error(
                                        HttpStatus.NOT_FOUND, "Proposition not found"));
    }
}
