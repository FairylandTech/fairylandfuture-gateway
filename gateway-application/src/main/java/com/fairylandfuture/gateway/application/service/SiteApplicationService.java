package com.fairylandfuture.gateway.application.service;

import com.fairylandfuture.gateway.application.contract.command.SiteCommand.RuleCommand;
import com.fairylandfuture.gateway.application.contract.command.SiteCommand;
import com.fairylandfuture.gateway.application.contract.result.site.SiteResult;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.contract.shared.RateLimitSetting;
import com.fairylandfuture.gateway.application.port.AuditNotes;
import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.model.plugin.PluginConfigDomain;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.IpRestrictionConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.KeyAuthConfig;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.PluginTarget;
import com.fairylandfuture.gateway.domain.model.plugin.valueobject.RateLimit;
import com.fairylandfuture.gateway.domain.model.site.SiteDomain;
import com.fairylandfuture.gateway.domain.model.site.valueobject.AdminHost;
import com.fairylandfuture.gateway.domain.model.site.valueobject.DomainName;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RuleMatches;
import com.fairylandfuture.gateway.domain.model.site.valueobject.RulePath;
import com.fairylandfuture.gateway.domain.model.site.valueobject.SiteRule;
import com.fairylandfuture.gateway.domain.port.ReleaseStorage;
import com.fairylandfuture.gateway.domain.repository.CertificateRepository;
import com.fairylandfuture.gateway.domain.repository.PluginRepository;
import com.fairylandfuture.gateway.domain.repository.SiteRepository;
import com.fairylandfuture.gateway.domain.repository.UpstreamRepository;
import com.fairylandfuture.gateway.domain.repository.UserRepository;
import com.fairylandfuture.gateway.domain.service.CertificateRetention;
import com.fairylandfuture.gateway.domain.service.DomainQuota;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.IntStream;

import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.joining;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

@Slf4j
@Service
@RequiredArgsConstructor
public class SiteApplicationService {

    private final SiteRepository sites;
    private final UpstreamRepository upstreams;
    private final UserRepository users;
    private final ReleaseStorage releases;
    private final ConfigPublisher publisher;
    private final AdminHost adminDomain;
    private final CertificateRepository certificates;
    private final PluginRepository plugins;
    private final PluginSettings pluginSettings;
    private final DomainQuota quota;
    private final CertificateRetention retention;
    private final AuditNotes audit;

    private static List<RulePath> parsePaths(SiteCommand command) {
        return RulePath.parseAll(command.getRules().stream().map(RuleCommand::getPath).toList());
    }

    private static List<Long> ruleIds(SiteCommand command) {
        return command.getRules().stream().map(RuleCommand::getRuleId).toList();
    }

    /**
     * 是否用了 0.2.x 的访问控制字段。
     */
    private static boolean usesLegacyFields(SiteCommand command) {
        return command.getIpAllow() != null || command.getIpDeny() != null || command.getRules().stream()
                .anyMatch(rule -> rule.getRequireKey() != null || rule.getRateLimit() != null);
    }

    private static boolean hasInitialPlugins(Map<String, ?> initialPlugins) {
        return initialPlugins != null && !initialPlugins.isEmpty();
    }

    private static boolean usesInitialPlugins(SiteCommand command) {
        return hasInitialPlugins(command.getInitialPlugins())
                || command.getRules().stream().anyMatch(rule -> hasInitialPlugins(rule.getInitialPlugins()));
    }

    /**
     * 旧的访问控制字段表示本层的覆盖,新页面用插件接口和 initialPlugins,两种方式不能混用。
     */
    private static void checkPluginFields(SiteCommand command, boolean creating) {
        if (usesLegacyFields(command) && (usesInitialPlugins(command) || command.isPreservePlugins())) {
            throw DomainException.invalid("ipAllow、ipDeny、requireKey、rateLimit 不能与 initialPlugins 或 preservePlugins "
                    + "一起使用,请改用插件接口");
        }
        if (creating) {
            return;
        }
        if (hasInitialPlugins(command.getInitialPlugins())) {
            throw DomainException.invalid("已有的站点不能使用 initialPlugins,站点的插件请用插件接口设置");
        }
        if (usesInitialPlugins(command) && !command.isPreservePlugins()) {
            throw DomainException.invalid("修改站点时使用 initialPlugins,要同时传 preservePlugins: true");
        }
    }

    /**
     * initialPlugins 只能用在对应后确定为新增的规则上。
     */
    private static void checkInitialOnNewRules(SiteCommand command, RuleMatches matches) {
        for (int i = 0; i < command.getRules().size(); i++) {
            int index = i;
            if (hasInitialPlugins(command.getRules().get(i).getInitialPlugins())) {
                matches.get(i).ifPresent(rule -> {
                    throw DomainException.invalid(ErrorCode.VALIDATION_FAILED, "规则 " + rule.getId()
                            + " 已经存在,不能使用 initialPlugins,请用插件接口设置", Map.of("ruleId", rule.getId(),
                            "index", index));
                });
            }
        }
    }

    /**
     * 空字符串表示没有标识。
     */
    private static String normalize(String externalRef) {
        return externalRef == null || externalRef.isBlank() ? null : externalRef.strip();
    }

    /**
     * 管理员看到全部站点,普通用户只看到自己的。externalRef 不为 null 时只返回有这个标识的站点。
     * 普通用户只读取自己的站点,不读取别人站点的域名和规则。
     */
    public List<SiteResult> list(CurrentUser caller, String externalRef) {
        Map<Long, List<PluginConfigDomain>> pluginsBySite = (caller.isAdmin()
                ? plugins.findAll() : plugins.findByOwner(caller.getUserId())).stream()
                .filter(config -> config.getTarget().getSiteId() != null)
                .collect(groupingBy(config -> config.getTarget().getSiteId()));
        return (caller.isAdmin() ? sites.findAll() : sites.findByOwner(caller.getUserId())).stream()
                .filter(site -> externalRef == null || externalRef.equals(site.getExternalRef()))
                .map(site -> SiteResult.of(site, pluginsBySite.getOrDefault(site.getId(), List.of()))).toList();
    }

    public SiteResult get(long id) {
        return result(find(id));
    }

    private SiteResult result(SiteDomain site) {
        return SiteResult.of(site, plugins.findBySite(site.getId()));
    }

    private SiteDomain find(long id) {
        return sites.findById(id).orElseThrow(() -> DomainException.siteNotFound(id));
    }

    public boolean isOwner(long siteId, CurrentUser caller) {
        return sites.isOwner(siteId, caller.getUserId());
    }

    public SiteResult create(CurrentUser caller, SiteCommand command) {
        List<DomainName> domains = DomainName.parseAll(command.getDomains());
        List<RulePath> paths = parsePaths(command);
        if (ruleIds(command).stream().anyMatch(Objects::nonNull)) {
            throw DomainException.invalid("新建站点时不能指定 ruleId,规则的编号由网关分配");
        }
        checkPluginFields(command, true);
        IpRestrictionConfig legacyIp = IpRestrictionConfig.legacy(command.getIpAllow(), command.getIpDeny());
        List<RateLimit> legacyLimits = legacyLimits(command);
        String externalRef = normalize(command.getExternalRef());
        quota.check(domains.size());
        SiteDomain created = publisher.change(() -> {
            long ownerId = resolveOwner(caller, command.getOwner(), caller.getUserId());
            // 先检查标识:重复提交同一个请求时,应该得到已有站点的编号,而不是域名冲突
            checkExternalRef(ownerId, externalRef, null);
            checkAvailable(domains, null);
            RuleMatches matches = RuleMatches.match(List.of(), ruleIds(command), paths);
            long id = sites.add(SiteDomain.create(command.getName(), ownerId, domains, command.isForceHttps(),
                    toRules(command, paths, matches), externalRef));
            SiteDomain site = find(id);
            // 用数据库分配的编号保存插件,和站点一起下发:新路径第一次生效时就带着指定的保护
            if (usesInitialPlugins(command)) {
                pluginSettings.saveInitial(caller, PluginTarget.site(id), null, command.getInitialPlugins());
                for (int i = 0; i < site.getRules().size(); i++) {
                    SiteRule rule = site.getRules().get(i);
                    pluginSettings.saveInitial(caller, PluginTarget.rule(id, rule.getId()), rule.getType(),
                            command.getRules().get(i).getInitialPlugins());
                }
            } else {
                saveLegacy(site, command, legacyIp, legacyLimits);
            }
            certificates.reuseRetained(id, retention.cutoff());
            return noted(site);
        });
        log.info("站点 {} 已创建,域名 {},所有者 {}", created.getId(), DomainName.summarize(created.getDomains()), created.getOwnerName());
        return result(created);
    }

    public SiteResult update(CurrentUser caller, long id, SiteCommand command) {
        List<DomainName> domains = DomainName.parseAll(command.getDomains());
        List<RulePath> paths = parsePaths(command);
        checkPluginFields(command, false);
        IpRestrictionConfig legacyIp = IpRestrictionConfig.legacy(command.getIpAllow(), command.getIpDeny());
        List<RateLimit> legacyLimits = legacyLimits(command);
        quota.check(domains.size());
        SiteDomain updated = publisher.change(() -> {
            SiteDomain site = find(id);
            // 在锁里对应:读到的原有规则不会被其他修改改变
            RuleMatches matches = site.matchRules(ruleIds(command), paths);
            checkInitialOnNewRules(command, matches);
            if (command.isPreservePlugins()) {
                checkPluginsNotLost(id, command, paths, matches);
            }
            Map<Long, SiteRuleType> previousTypes = site.getRules().stream()
                    .collect(toMap(SiteRule::getId, SiteRule::getType));
            long ownerId = resolveOwner(caller, command.getOwner(), site.getOwnerId());
            checkAvailable(domains, id);
            String externalRef = command.getExternalRef() == null
                    ? site.getExternalRef() : normalize(command.getExternalRef());
            checkExternalRef(ownerId, externalRef, id);
            certificates.retain(site.getDomains().stream().filter(domain -> !domains.contains(domain)).toList());
            site.modify(command.getName(), ownerId, domains, command.isForceHttps(),
                    toRules(command, paths, matches), externalRef);
            sites.update(site);
            SiteDomain saved = find(id);
            if (command.isPreservePlugins()) {
                // 保留站点和原有规则的插件,只为新增的规则保存 initialPlugins
                for (int i = 0; i < saved.getRules().size(); i++) {
                    if (matches.get(i).isEmpty()) {
                        SiteRule rule = saved.getRules().get(i);
                        pluginSettings.saveInitial(caller, PluginTarget.rule(id, rule.getId()), rule.getType(),
                                command.getRules().get(i).getInitialPlugins());
                    }
                }
            } else {
                saveLegacy(saved, command, legacyIp, legacyLimits);
            }
            for (SiteRule rule : saved.getRules()) {
                SiteRuleType previous = previousTypes.get(rule.getId());
                if (previous != null && previous != rule.getType()) {
                    pluginSettings.checkApplicable(id, rule);
                }
            }
            certificates.reuseRetained(id, retention.cutoff());
            return noted(saved);
        });
        log.info("站点 {} 已修改,域名 {},所有者 {}", id, DomainName.summarize(updated.getDomains()), updated.getOwnerName());
        return result(updated);
    }

    /**
     * 忘了带 ruleId 就修改路径时,规则会变成新规则,原来的访问密钥等插件随旧规则删除,新路径直接公开。
     * 所以同时删除有插件的规则、又新增规则时,新增的规则要写明 initialPlugins,表示确实是新规则。
     */
    private void checkPluginsNotLost(long siteId, SiteCommand command, List<RulePath> paths, RuleMatches matches) {
        List<String> added = IntStream.range(0, paths.size())
                .filter(i -> matches.get(i).isEmpty() && command.getRules().get(i).getInitialPlugins() == null)
                .mapToObj(i -> paths.get(i).getValue()).toList();
        if (added.isEmpty() || matches.getUnmatched().isEmpty()) {
            return;
        }
        Set<Long> configured = plugins.findBySite(siteId).stream().map(config -> config.getTarget().getRuleId())
                .filter(Objects::nonNull).collect(toSet());
        List<SiteRule> removed = matches.getUnmatched().stream()
                .filter(rule -> configured.contains(rule.getId())).toList();
        if (removed.isEmpty()) {
            return;
        }
        throw DomainException.conflict(ErrorCode.CONFLICT, "规则 " + removed.stream()
                        .map(rule -> rule.getId() + "(" + rule.getPath() + ")").collect(joining("、"))
                        + " 会连同它的插件设置一起删除,同时新增了 " + String.join("、", added)
                        + "。如果是修改路径,请带上 ruleId;如果是新规则,请填写 initialPlugins,没有插件时填写 {}",
                Map.of("removedRuleIds", removed.stream().map(SiteRule::getId).toList(), "newPaths", added));
    }

    private List<RateLimit> legacyLimits(SiteCommand command) {
        return command.getRules().stream().map(rule -> toRateLimit(rule.getRateLimit())).toList();
    }

    /**
     * 0.2.x 的调用方按原来的全量语义保存这三项:站点的 IP 名单、规则的访问密钥和限流。
     * 它们只表示本层的覆盖:有值时覆盖,没有值时恢复继承,已有的禁用不变。其他插件和其他层级不受影响。
     */
    private void saveLegacy(SiteDomain site, SiteCommand command, IpRestrictionConfig ip, List<RateLimit> limits) {
        pluginSettings.replaceLegacy(PluginTarget.site(site.getId()), IpRestrictionConfig.NAME, ip);
        for (int i = 0; i < site.getRules().size(); i++) {
            PluginTarget target = PluginTarget.rule(site.getId(), site.getRules().get(i).getId());
            pluginSettings.replaceLegacy(target, KeyAuthConfig.NAME,
                    Boolean.TRUE.equals(command.getRules().get(i).getRequireKey()) ? KeyAuthConfig.INSTANCE : null);
            pluginSettings.replaceLegacy(target, RateLimit.NAME, limits.get(i));
        }
    }

    public void delete(long id) {
        publisher.change(() -> {
            certificates.retain(noted(find(id)).getDomains());
            sites.remove(id);
            return null;
        });
        releases.deleteSite(id);
        log.info("站点 {} 已删除", id);
    }

    private long resolveOwner(CurrentUser caller, String owner, long defaultId) {
        if (owner == null) {
            return defaultId;
        }
        if (!caller.isAdmin() && !owner.equals(caller.getName())) {
            throw DomainException.forbidden("只有管理员可以把站点交给其他用户");
        }
        return users.findByName(owner).orElseThrow(() -> DomainException.invalid("用户不存在:" + owner)).getId();
    }

    private void checkAvailable(List<DomainName> domains, Long exceptSiteId) {
        if (domains.stream().anyMatch(adminDomain::matches)) {
            throw DomainException.conflict(ErrorCode.DOMAIN_CONFLICT, "该域名保留给管理 API",
                    Map.of("domains", List.of(adminDomain.getName().orElseThrow().getValue())));
        }
        List<String> occupied = sites.findOccupied(domains, exceptSiteId);
        if (!occupied.isEmpty()) {
            throw DomainException.conflict(ErrorCode.DOMAIN_CONFLICT,
                    "域名已被占用:" + String.join("、", occupied), Map.of("domains", occupied));
        }
    }

    /**
     * 返回已有站点的编号,便于调用方找回。它与这次的站点属于同一个人,不会透露其他用户的信息。
     */
    private void checkExternalRef(long ownerId, String externalRef, Long exceptSiteId) {
        if (externalRef == null) {
            return;
        }
        sites.findIdByExternalRef(ownerId, externalRef).filter(id -> !id.equals(exceptSiteId)).ifPresent(id -> {
            throw DomainException.conflict(ErrorCode.EXTERNAL_REF_CONFLICT,
                    "externalRef 已被站点 " + id + " 使用:" + externalRef, Map.of("externalRef", externalRef, "siteId", id));
        });
    }

    /**
     * matches 是与原有规则的对应关系,新建时都没有对应。对应上的规则保留原来的编号。
     */
    private List<SiteRule> toRules(SiteCommand command, List<RulePath> paths, RuleMatches matches) {
        List<SiteRule> rules = new ArrayList<>();
        for (int i = 0; i < paths.size(); i++) {
            RuleCommand rule = command.getRules().get(i);
            SiteRule previous = matches.get(i).orElse(null);
            rules.add(toRule(rule, paths.get(i), previous, matches)
                    .withId(previous == null ? null : previous.getId()));
        }
        return rules;
    }

    /**
     * previous 是对应的原有规则,没有时为 null。
     */
    private SiteRule toRule(RuleCommand rule, RulePath path, SiteRule previous, RuleMatches matches) {
        return switch (rule.getType()) {
            case PROXY -> {
                if (rule.getUpstream() == null || rule.getSpaFallback() != null || rule.getStripPrefix() != null) {
                    throw DomainException.invalid("PROXY 规则需要 upstream,不能设置 spaFallback 和 stripPrefix:" + path);
                }
                long upstreamId = upstreams.findIdByName(rule.getUpstream())
                        .orElseThrow(() -> DomainException.invalid(ErrorCode.UPSTREAM_NOT_FOUND,
                                "后端不存在:" + rule.getUpstream(), Map.of("upstream", rule.getUpstream())));
                yield SiteRule.proxy(path, upstreamId, rule.getUpstream(), Boolean.TRUE.equals(rule.getWebsocket()))
                        .withReadTimeout(rule.getReadTimeout());
            }
            case STATIC -> {
                if (rule.getUpstream() != null || rule.getWebsocket() != null || rule.getRequireKey() != null
                        || rule.getReadTimeout() != null) {
                    throw DomainException.invalid("STATIC 规则不能设置 upstream、websocket、requireKey 和 readTimeout:" + path);
                }
                yield SiteRule.staticFiles(path, Boolean.TRUE.equals(rule.getSpaFallback()))
                        .withStripPrefix(rule.getStripPrefix() == null
                                ? stripsPrefix(rule, path, previous, matches) : rule.getStripPrefix());
            }
        };
    }

    /**
     * 没有指定 stripPrefix 时,原有的静态规则保持不变,包括带编号改了路径的;新的规则去掉前缀。
     * 以前没有这个设置,旧的调用方修改站点时不会传,不能因此改变网站的文件路径。
     * 旧的调用方不传编号,只增删路径末尾的 / 时,规则按新的规则处理,但仍沿用原来那条静态规则的 stripPrefix。
     */
    private static boolean stripsPrefix(RuleCommand rule, RulePath path, SiteRule previous, RuleMatches matches) {
        if (previous != null && previous.getType() == SiteRuleType.STATIC) {
            return previous.isStripPrefix();
        }
        if (rule.getRuleId() == null) {
            return matches.slashVariant(path).map(SiteRule::isStripPrefix).orElse(true);
        }
        return true;
    }

    private RateLimit toRateLimit(RateLimitSetting limit) {
        return limit == null ? null : RateLimit.parse(limit.getSecond(), limit.getMinute(), limit.getHour());
    }

    private SiteDomain noted(SiteDomain site) {
        audit.note(site.describe());
        return site;
    }
}
