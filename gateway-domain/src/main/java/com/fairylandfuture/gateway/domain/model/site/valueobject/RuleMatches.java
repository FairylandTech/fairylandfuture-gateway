package com.fairylandfuture.gateway.domain.model.site.valueobject;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.exception.DomainException;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 修改站点时,提交的规则与原有规则的对应关系。对应上的规则保留原来的编号,没有对应的原有规则在保存时删除。
 * <p>
 * 分两遍对应,结果与提交的顺序无关:
 * <ol>
 *     <li>带编号的规则按编号对应。编号必须属于本站点,不能重复,无效时不会改为按路径对应。</li>
 *     <li>没有编号的规则,对应还没有被对应的、路径完全相同的原有规则。/api 和 /api/ 是不同的路径。</li>
 * </ol>
 * 例如原有规则 7 的路径是 /a,提交的内容先是没有编号的 /a,然后是编号 7、路径 /b:第一遍规则 7 已经对应到 /b,
 * 所以 /a 是新的规则。
 */
public final class RuleMatches {

    /**
     * 与提交的规则一一对应,没有对应的为 null。
     */
    private final List<SiteRule> matched;
    /**
     * 没有被对应的原有规则,按原来的顺序。
     */
    private final List<SiteRule> unmatched;

    private RuleMatches(List<SiteRule> matched, List<SiteRule> unmatched) {
        this.matched = matched;
        this.unmatched = unmatched;
    }

    /**
     * existing 是原有的规则,都已保存、有编号。ruleIds 与 paths 一一对应,没有编号的为 null。paths 不重复。
     */
    public static RuleMatches match(List<SiteRule> existing, List<Long> ruleIds, List<RulePath> paths) {
        SiteRule[] matched = new SiteRule[paths.size()];
        Set<SiteRule> used = new HashSet<>();
        for (int i = 0; i < paths.size(); i++) {
            Long id = ruleIds.get(i);
            if (id == null) {
                continue;
            }
            SiteRule rule = existing.stream().filter(candidate -> id.equals(candidate.getId())).findFirst()
                    .orElseThrow(() -> DomainException.invalid(ErrorCode.VALIDATION_FAILED,
                            "规则不存在或不属于该站点:" + id, Map.of("ruleId", id)));
            if (!used.add(rule)) {
                throw DomainException.invalid(ErrorCode.VALIDATION_FAILED, "ruleId 重复:" + id, Map.of("ruleId", id));
            }
            matched[i] = rule;
        }
        for (int i = 0; i < paths.size(); i++) {
            if (ruleIds.get(i) != null) {
                continue;
            }
            RulePath path = paths.get(i);
            Optional<SiteRule> rule = existing.stream()
                    .filter(candidate -> !used.contains(candidate) && candidate.getPath().equals(path)).findFirst();
            if (rule.isPresent()) {
                used.add(rule.get());
                matched[i] = rule.get();
            }
        }
        return new RuleMatches(Arrays.asList(matched), existing.stream().filter(rule -> !used.contains(rule)).toList());
    }

    /**
     * 第 index 条提交的规则对应的原有规则。
     */
    public Optional<SiteRule> get(int index) {
        return Optional.ofNullable(matched.get(index));
    }

    /**
     * 没有被对应的原有规则,保存时会删除。
     */
    public List<SiteRule> getUnmatched() {
        return unmatched;
    }

    /**
     * 旧的调用方不传编号,只增删路径末尾的 / 时,找到原来那条静态规则。只有一条时才返回,只用来沿用它的 stripPrefix,
     * 不沿用编号。
     */
    public Optional<SiteRule> slashVariant(RulePath path) {
        List<SiteRule> candidates = unmatched.stream()
                .filter(rule -> rule.getType() == SiteRuleType.STATIC && !rule.getPath().equals(path)
                        && rule.getPath().withSlash().equals(path.withSlash()))
                .toList();
        return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
    }
}
