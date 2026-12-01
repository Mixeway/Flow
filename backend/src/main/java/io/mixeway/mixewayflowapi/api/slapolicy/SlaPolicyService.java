package io.mixeway.mixewayflowapi.api.slapolicy;

import io.mixeway.mixewayflowapi.db.entity.Criticality;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.SlaPolicy;
import io.mixeway.mixewayflowapi.db.entity.Team;
import io.mixeway.mixewayflowapi.db.entity.UserInfo;
import io.mixeway.mixewayflowapi.db.repository.SlaPolicyRepository;
import io.mixeway.mixewayflowapi.domain.user.FindUserService;
import io.mixeway.mixewayflowapi.exceptions.UnauthorizedException;
import io.mixeway.mixewayflowapi.utils.PermissionFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The SLA findings are measured against. ADMIN sets the global SLA; a TEAM_MANAGER may give a team they belong
 * to its own SLA for some severities. Everyone sees the global SLA and the own SLAs of the teams they may see.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class SlaPolicyService {

    private final SlaPolicyRepository slaPolicyRepository;
    private final PermissionFactory permissionFactory;
    private final FindUserService findUserService;

    public record Rule(Finding.Severity severity, int days, int atRiskDays) {
    }

    public record TeamRules(long teamId, String teamName, List<Rule> rules) {
    }

    public record CriticalityRules(Criticality criticality, List<Rule> rules) {
    }

    /**
     * @param byCriticality the global SLA of assets of one criticality, where it differs from the global one
     * @param teams         the own SLA of the teams the user may see
     */
    public record Policies(List<Rule> global, List<CriticalityRules> byCriticality, List<TeamRules> teams) {
    }

    @Transactional(readOnly = true)
    public Policies policies(Principal principal) {
        List<Team> teams = permissionFactory.findTeams(principal);
        List<SlaPolicy> teamPolicies = teams.isEmpty() ? List.of() : slaPolicyRepository.findByTeamIn(teams);
        Map<Team, List<SlaPolicy>> byTeam = teamPolicies.stream().collect(Collectors.groupingBy(SlaPolicy::getTeam));
        List<TeamRules> teamRules = byTeam.entrySet().stream()
                .map(entry -> new TeamRules(entry.getKey().getId(), entry.getKey().getName(), rules(entry.getValue())))
                .sorted(Comparator.comparing(TeamRules::teamName))
                .toList();
        List<CriticalityRules> byCriticality = slaPolicyRepository.findByTeamIsNullAndCriticalityIsNotNull().stream()
                .collect(Collectors.groupingBy(SlaPolicy::getCriticality))
                .entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> new CriticalityRules(entry.getKey(), rules(entry.getValue())))
                .toList();
        return new Policies(rules(slaPolicyRepository.findByTeamIsNullAndCriticalityIsNull()), byCriticality, teamRules);
    }

    @Transactional
    public void replaceGlobal(List<Rule> rules, Principal principal) {
        if (!"ADMIN".equals(user(principal).getHighestRole())) {
            throw new UnauthorizedException("Only an administrator sets the global SLA");
        }
        validate(rules);
        slaPolicyRepository.deleteGlobal();
        slaPolicyRepository.saveAll(rules.stream().map(rule -> toPolicy(null, rule)).toList());
        log.info("[SlaPolicy] {} set the global SLA: {}", principal.getName(), rules);
    }

    /**
     * Replaces the global SLA of the repositories and subscriptions of one criticality; no rules leave them on the
     * global SLA. NORMAL is the global SLA itself.
     */
    @Transactional
    public void replaceForCriticality(Criticality criticality, List<Rule> rules, Principal principal) {
        if (!"ADMIN".equals(user(principal).getHighestRole())) {
            throw new UnauthorizedException("Only an administrator sets the global SLA");
        }
        if (criticality == null || criticality == Criticality.NORMAL) {
            throw badRequest("The SLA of normal criticality is the global SLA");
        }
        validate(rules);
        slaPolicyRepository.deleteForCriticality(criticality);
        slaPolicyRepository.saveAll(rules.stream()
                .map(rule -> new SlaPolicy(null, criticality, rule.severity(), rule.days(), rule.atRiskDays())).toList());
        log.info("[SlaPolicy] {} set the SLA of {} criticality: {}", principal.getName(), criticality, rules);
    }

    /** Replaces the team's own SLA; no rules leave the team on the global SLA. */
    @Transactional
    public void replaceForTeam(long teamId, List<Rule> rules, Principal principal) {
        Team team = permissionFactory.findById(teamId, principal)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        String role = user(principal).getHighestRole();
        if (!"ADMIN".equals(role) && !"TEAM_MANAGER".equals(role)) {
            throw new UnauthorizedException("Only a team manager sets the SLA of a team");
        }
        permissionFactory.canUserManageTeam(team, principal);
        validate(rules);
        slaPolicyRepository.deleteByTeam(team);
        slaPolicyRepository.saveAll(rules.stream().map(rule -> toPolicy(team, rule)).toList());
        log.info("[SlaPolicy] {} set the SLA of team {}: {}", principal.getName(), team.getName(), rules);
    }

    private UserInfo user(Principal principal) {
        return findUserService.findUser(principal.getName());
    }

    private static void validate(List<Rule> rules) {
        Set<Finding.Severity> severities = new HashSet<>();
        for (Rule rule : rules) {
            if (rule.severity() == null || !severities.add(rule.severity())) {
                throw badRequest("Each severity needs exactly one rule");
            }
            if (rule.days() <= 0) {
                throw badRequest("The SLA of " + rule.severity() + " has to be at least one day");
            }
            if (rule.atRiskDays() < 0 || rule.atRiskDays() >= rule.days()) {
                throw badRequest("The at-risk days of " + rule.severity() + " have to be fewer than its SLA days");
            }
        }
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private static SlaPolicy toPolicy(Team team, Rule rule) {
        return new SlaPolicy(team, rule.severity(), rule.days(), rule.atRiskDays());
    }

    private static List<Rule> rules(List<SlaPolicy> policies) {
        return policies.stream()
                .sorted(Comparator.comparing(SlaPolicy::getSeverity))
                .map(policy -> new Rule(policy.getSeverity(), policy.getDays(), policy.getAtRiskDays()))
                .toList();
    }
}
