package com.ecofood.app.dashboard.service;

import static com.ecofood.core.dto.DashboardDtos.*;
import com.ecofood.app.dashboard.repository.DashboardData;
import com.ecofood.app.dashboard.security.DashboardAccess;
import com.ecofood.core.dto.DashboardActor;
import com.ecofood.core.dto.DashboardProposition;
import com.ecofood.core.enums.AccessEntityTypeEnum;
import com.ecofood.core.enums.DashboardPeriodEnum;
import com.ecofood.core.enums.PartnerTypeEnum;
import com.ecofood.core.service.DashboardQueryService;
import java.time.LocalDate;
import java.util.*;
import com.ecofood.core.client.CoreCurrencyClient;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service @RequiredArgsConstructor
public class DashboardServiceImpl implements DashboardQueryService {
  private static final Logger log = LoggerFactory.getLogger(DashboardServiceImpl.class);
  private static final AccessEntityTypeEnum BUSINESS = AccessEntityTypeEnum.BUSINESS_DASHBOARD;
  private final DashboardAccess access;
  private final DashboardData data;
  private final DashboardAggregation aggregation;
  private final CoreCurrencyClient currencyClient;
  private final DashboardInsights insights;
  /** propositionTarget: compare against the Proposition-level expected values instead of partner targets. */
  private record Context(Set<String> tenants, List<DashboardProposition> propositions, boolean propositionTarget,
                         Map<String, Set<String>> tenantPropositions) {}

  private void validate(Selection s) {
    validatePeriod(s);
    if (s.propositionTotal()) throw DashboardAccess.denied();
    if (s.tenantIds() != null && (s.tenantId() != null || s.tenantIds().isEmpty()
        || s.tenantIds().stream().anyMatch(id -> id == null || id.isBlank())))
      throw DashboardAccess.error(HttpStatus.BAD_REQUEST, "Select at least one Tenant; use tenantIds or tenantId, not both");
  }
  /** period, year and quarter, in that order: the first problem is reported. */
  private static void validatePeriod(Selection s) {
    if (s.period() == null) throw badRequest("Parameter period is required.");
    if (s.period() == DashboardPeriodEnum.MONTHLY) throw badRequest("Parameter period has an unsupported value.");
    if (s.year() < 1970 || s.year() > 9999) throw badRequest("year must be between 1970 and 9999.");
    if (s.period() != DashboardPeriodEnum.QUARTERLY) return;
    if (s.quarter() == null) throw badRequest("Parameter quarter is required.");
    if (s.quarter() < 1 || s.quarter() > 4) throw badRequest("quarter must be between 1 and 4.");
  }

  /** Figures are always reported in the viewing user's own Tenant currency, whatever the request says. */
  private Selection inViewerCurrency(Selection s) {
    String currency = currencyClient.tenantCurrency(access.current().tenant().id());
    return new Selection(s.tenantId(), s.propositionId(), currency, s.year(), s.period(), s.month(), s.quarter(),
        s.propositionTotal(), s.tenantIds());
  }

  private static RuntimeException badRequest(String message) {
    return DashboardAccess.error(HttpStatus.BAD_REQUEST, message);
  }

  private Context context(Selection s) {
    long t0 = System.nanoTime();
    validate(s);
    Map<String, DashboardActor> actors = new LinkedHashMap<>();
    boolean propositionTarget = false;
    int scopedTenantsCalls = 0;
    long scopedTenantsNanos = 0;
    if (s.tenantIds() == null) {
      long callStart = System.nanoTime();
      var scope = access.scopedTenants(BUSINESS, s.tenantId());
      scopedTenantsNanos += System.nanoTime() - callStart; scopedTenantsCalls++;
      scope.forEach(a -> actors.put(a.tenant().id(), a));
      propositionTarget = enterpriseRoot(s.tenantId(), scope);
    }
    else for (String id : s.tenantIds()) {
      long callStart = System.nanoTime();
      var scope = access.scopedTenants(BUSINESS, id);
      scopedTenantsNanos += System.nanoTime() - callStart; scopedTenantsCalls++;
      if (scope.isEmpty()) throw DashboardAccess.denied();
      for (var actor : scope) actors.merge(actor.tenant().id(), actor, DashboardServiceImpl::mergeActor);
      propositionTarget |= enterpriseRoot(id, scope);
    }
    long t1 = System.nanoTime();
    // Authorize every selected Tenant before reading any Proposition data.
    Map<String, DashboardProposition> propositions = new LinkedHashMap<>();
    Set<String> tenants = new LinkedHashSet<>();
    Map<String, Set<String>> tenantPropositions = new LinkedHashMap<>();
    int dataPropositionsCalls = 0;
    long dataPropositionsNanos = 0;
    for (var actor : actors.values()) {
      tenants.add(actor.tenant().id());
      if (actor.tenantScope().isEmpty()) continue;
      long callStart = System.nanoTime();
      var actorPropositions = data.propositions(actor);
      dataPropositionsNanos += System.nanoTime() - callStart; dataPropositionsCalls++;
      for (var p : actorPropositions) {
        if (s.propositionId() != null && !s.propositionId().equals(p.id())) continue;
        propositions.merge(p.id(), p, DashboardServiceImpl::merge);
        tenantPropositions.computeIfAbsent(actor.tenant().id(), id -> new LinkedHashSet<>()).add(p.id());
      }
    }
    long t2 = System.nanoTime();
    log.info(
        "Dashboard context timing: scopedTenants={}ms (calls={}, tenantIds={}) "
            + "dataPropositions={}ms (calls={}, propositions={}) total={}ms",
        scopedTenantsNanos / 1_000_000, scopedTenantsCalls, s.tenantIds() == null ? 1 : s.tenantIds().size(),
        dataPropositionsNanos / 1_000_000, dataPropositionsCalls, propositions.size(),
        ms(t0, t2));
    return new Context(Set.copyOf(tenants), List.copyOf(propositions.values()), propositionTarget, tenantPropositions);
  }
  /**
   * Enterprise / Regional Enterprise (and the platform) are measured against the Proposition-level
   * target; Brands and Ecosystem Partners against the target configured for them on the Proposition.
   */
  private boolean enterpriseRoot(String selected, List<DashboardActor> scope) {
    PartnerTypeEnum type = null;
    if (selected != null) type = scope.stream().filter(a -> selected.equals(a.tenant().id()))
        .map(a -> a.tenant().partnerType()).filter(Objects::nonNull).findFirst().orElse(null);
    if (type == null) {
      // The selected tenant is absent from its own scope when its user has a rule only on child
      // tenants (no rule on the selected tenant itself); its type still decides the target.
      var root = selected == null ? access.current() : access.current(BUSINESS, selected);
      if (root != null && root.tenant() != null) type = root.tenant().partnerType();
    }
    return type == PartnerTypeEnum.ENTERPRISE || type == PartnerTypeEnum.REGIONAL_ENTERPRISE || type == PartnerTypeEnum.ECO;
  }
  private static DashboardActor mergeActor(DashboardActor a, DashboardActor b) {
    Set<String> ids = null;
    if (a.entityIds() != null && b.entityIds() != null) {
      ids = new HashSet<>(a.entityIds()); ids.addAll(b.entityIds()); ids = Set.copyOf(ids);
    }
    return new DashboardActor(a.userId(), a.tenant(), a.tenantScope(), false, ids);
  }
  private static DashboardProposition merge(DashboardProposition a, DashboardProposition b) {
    // Same Proposition may be returned for several Tenants. Legacy global rows must be counted once.
    var rows = java.util.stream.Stream.concat(a.actualMetrics().stream(), b.actualMetrics().stream()).distinct().toList();
    var expected = java.util.stream.Stream.concat(a.expectedMetrics().stream(), b.expectedMetrics().stream()).distinct().toList();
    return new DashboardProposition(a.id(), a.name(), a.currency(), rows, expected);
  }
  @Override public Summary summary(Selection request) {
    var context = context(request);
    var s = inViewerCurrency(request);
    return aggregation.embedded(s, context.tenants(), context.propositions(), context.propositionTarget());
  }
  @Override public List<Summary> trends(Selection request) {
    var context = context(request);
    var s = inViewerCurrency(request);
    List<Summary> result = new ArrayList<>();
    for (int q = 1; q <= (s.period() == DashboardPeriodEnum.YEARLY ? 1 : 4); q++) {
      var period = new Selection(s.tenantId(), s.propositionId(), s.currency(), s.year(), s.period(), null,
          s.period() == DashboardPeriodEnum.YEARLY ? null : q, false, s.tenantIds());
      result.add(aggregation.embedded(period, context.tenants(), context.propositions(), context.propositionTarget()));
    }
    return result;
  }
  @Override public Comparison comparison(Selection s) { return new Comparison(summary(s), List.of(), List.of()); }
  @Override public Insights insights(Selection request) {
    var context = context(request);
    var names = new HashMap<String, String>();
    access.tenantOptions(BUSINESS).forEach(a -> names.put(a.tenant().id(), a.tenant().name()));
    return insights.build(inViewerCurrency(request), context.tenantPropositions(), names);
  }
  @Override public Filters filters() {
    long t0 = System.nanoTime();
    var session = access.current();
    // tenantOptions and selectableTenants both evaluate the same Tenant
    // hierarchy (DAR edges, per-intermediate-Tenant member lookups) — calling
    // each separately pays for that walk twice; this does it once for both.
    var tenantAccess = access.tenantOptionsAndSelectable(BUSINESS);
    var options = tenantAccess.tenantOptions();
    long t1 = System.nanoTime();
    var actors = options.stream().filter(a -> !a.tenantScope().isEmpty()).toList();
    Map<String, DashboardProposition> props = new LinkedHashMap<>();
    Map<String, Set<String>> propTenants = new HashMap<>();
    long dataPropositionsNanos = 0;
    for (var actor : actors) {
      long callStart = System.nanoTime();
      var actorPropositions = data.propositions(actor);
      dataPropositionsNanos += System.nanoTime() - callStart;
      for (var p : actorPropositions) {
        props.merge(p.id(), p, DashboardServiceImpl::merge);
        propTenants.computeIfAbsent(p.id(), ignored -> new TreeSet<>()).add(actor.tenant().id());
      }
    }
    long t2 = System.nanoTime();
    Set<Integer> years = new TreeSet<>();
    years.add(LocalDate.now().getYear());
    for (var p : props.values()) {
      for (var row : p.actualMetrics()) {
        if (row.year() != null) years.add(row.year());
      }
    }
    var currencies = List.of(currencyClient.tenantCurrency(session.tenant().id()));
    var selectableTenants = tenantAccess.selectableTenants();
    long t3 = System.nanoTime();
    log.info(
        "Dashboard filters timing: tenantOptionsAndSelectable={}ms (options={}, actors={}) "
            + "propositionsLoop={}ms (ofWhichDataPropositionsCalls={}ms, propositions={}) "
            + "currenciesAndYears={}ms total={}ms",
        ms(t0, t1), options.size(), actors.size(),
        ms(t1, t2), dataPropositionsNanos / 1_000_000, props.size(),
        ms(t2, t3), ms(t0, t3));
    return new Filters(session.tenant().id(), selectableTenants,
        props.values().stream().map(p -> new PropositionOption(p.id(), p.name(), List.copyOf(propTenants.get(p.id())), p.currency(), false)).toList(),
        currencies, List.copyOf(years), false, false);
  }
  private static long ms(long fromNanos, long toNanos) {
    return (toNanos - fromNanos) / 1_000_000;
  }
}
